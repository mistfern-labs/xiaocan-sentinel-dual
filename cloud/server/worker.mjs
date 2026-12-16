import { wake } from "./fcm.mjs";
import { page } from "./events.mjs";
const MAX_BODY_BYTES = 128 * 1024;
const MAX_CARDS = 500;
const MAX_VALIDITY_MS = 24 * 60 * 60 * 1000;
const MAX_CLOCK_SKEW_MS = 2 * 60 * 1000;
const AREA_RE = /^[a-z0-9][a-z0-9_-]{0,63}$/u;
const ID_RE = /^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/u;
const TOKEN_RE = /^[A-Za-z0-9._~-]{32,128}$/u;
const UNSAFE_TEXT_RE = /[\p{Cc}\p{Cs}\u2028\u2029\u202a-\u202e\u2066-\u2069]/u;
const SOURCES = new Set(["xiaocan", "waimai"]);
const SNAPSHOT_KEYS = new Set(["area", "source", "observedAt", "expiresAt", "complete", "cards"]);
const CARD_KEYS = new Set(["id", "name", "active", "detail", "platform"]);
const BASE_HEADERS = { "Cache-Control": "private, no-store", "X-Content-Type-Options": "nosniff" };
const textEncoder = new TextEncoder();

export const SQL = Object.freeze({
  find: `
    SELECT version, observed_at, expires_at, cards_json
    FROM snapshots
    WHERE area = ?1 AND source = ?2
  `,
  upsert: `
    INSERT INTO snapshots (area, source, observed_at, expires_at, version, cards_json)
    VALUES (?1, ?2, ?3, ?4, ?5, ?6)
    ON CONFLICT (area, source) DO UPDATE SET
      observed_at = excluded.observed_at,
      expires_at = excluded.expires_at,
      version = excluded.version,
      cards_json = excluded.cards_json
    WHERE excluded.observed_at > snapshots.observed_at
  `,
  marker: `
    SELECT version, observed_at
    FROM snapshots
    WHERE area = ?1 AND source = ?2
  `,
});

class RequestError extends Error {
  constructor(status, code, headers = {}) {
    super(code);
    this.status = status;
    this.code = code;
    this.headers = headers;
  }
}

function fail(status, code, headers) {
  throw new RequestError(status, code, headers);
}

function respond(status, body, headers = {}) {
  if (body === null) return new Response(null, { status, headers: { ...BASE_HEADERS, ...headers } });
  return new Response(JSON.stringify(body), {
    status,
    headers: { ...BASE_HEADERS, "Content-Type": "application/json; charset=utf-8", ...headers },
  });
}

async function digest(value) {
  return new Uint8Array(await crypto.subtle.digest("SHA-256", textEncoder.encode(value)));
}

function digestMatches(a, b) {
  if (typeof crypto.subtle.timingSafeEqual === "function") return crypto.subtle.timingSafeEqual(a, b);
  let difference = 0;
  for (let i = 0; i < a.length; i += 1) difference |= a[i] ^ b[i];
  return difference === 0;
}

async function authorize(request, env, kind) {
  const read = env?.READ_TOKEN;
  const ingest = env?.INGEST_TOKEN;
  if (typeof read !== "string" || !TOKEN_RE.test(read) ||
      typeof ingest !== "string" || !TOKEN_RE.test(ingest) || read === ingest) {
    fail(503, "AUTH_UNAVAILABLE");
  }
  const header = request.headers.get("Authorization") || "";
  const match = header.length <= 145 && /^Bearer +([^ ]+)$/iu.exec(header);
  if (!match || !TOKEN_RE.test(match[1])) {
    fail(401, "UNAUTHORIZED", { "WWW-Authenticate": "Bearer" });
  }
  const [presented, expected] = await Promise.all([digest(match[1]), digest(kind === "read" ? read : ingest)]);
  if (!digestMatches(presented, expected)) {
    fail(401, "UNAUTHORIZED", { "WWW-Authenticate": "Bearer" });
  }
}

function validScope(area, source) {
  return typeof area === "string" && AREA_RE.test(area) && SOURCES.has(source);
}

function objectWithAllowedKeys(value, allowed) {
  return value !== null && typeof value === "object" && !Array.isArray(value) &&
    Object.keys(value).every((key) => allowed.has(key));
}

function validText(value, maximum) {
  return typeof value === "string" && value.length > 0 && value.length <= maximum &&
    value.trim() === value && !UNSAFE_TEXT_RE.test(value);
}

function validTimestamp(value) {
  return Number.isSafeInteger(value) && value > 0;
}

function readScope(url) {
  const fields = url.searchParams;
  if ([...fields.keys()].length !== 2 || fields.getAll("area").length !== 1 ||
      fields.getAll("source").length !== 1) fail(400, "INVALID_SCOPE");
  const area = fields.get("area");
  const source = fields.get("source");
  if (!validScope(area, source)) fail(400, "INVALID_SCOPE");
  return { area, source };
}

async function readJson(request) {
  const contentType = request.headers.get("Content-Type") || "";
  const encoding = request.headers.get("Content-Encoding");
  if (!/^application\/json(?:\s*;|\s*$)/i.test(contentType) || (encoding && encoding.toLowerCase() !== "identity")) {
    fail(415, "UNSUPPORTED_MEDIA_TYPE");
  }

  const declaredLength = request.headers.get("Content-Length");
  if (declaredLength !== null) {
    if (!/^[0-9]+$/u.test(declaredLength)) fail(400, "INVALID_CONTENT_LENGTH");
    if (Number(declaredLength) > MAX_BODY_BYTES) fail(413, "PAYLOAD_TOO_LARGE");
  }
  if (!request.body) fail(400, "MALFORMED_JSON");

  const reader = request.body.getReader();
  const decoder = new TextDecoder("utf-8", { fatal: true });
  let total = 0;
  let decoded = "";
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > MAX_BODY_BYTES) {
        reader.cancel().catch(() => {});
        fail(413, "PAYLOAD_TOO_LARGE");
      }
      decoded += decoder.decode(value, { stream: true });
    }
    decoded += decoder.decode();
    return JSON.parse(decoded);
  } catch (error) {
    if (error instanceof RequestError) throw error;
    reader.cancel().catch(() => {});
    fail(400, "MALFORMED_JSON");
  } finally {
    reader.releaseLock();
  }
}

function normalizeCard(card) {
  if (!objectWithAllowedKeys(card, CARD_KEYS) || typeof card.id !== "string" || !ID_RE.test(card.id) ||
      !validText(card.name, 120) ||
      (Object.hasOwn(card, "active") && typeof card.active !== "boolean") ||
      (Object.hasOwn(card, "detail") && !validText(card.detail, 320))) fail(400, "INVALID_CARD");
  const normalized = { id: card.id, name: card.name };
  if (Object.hasOwn(card, "platform")) {
    if (!["meituan","other"].includes(card.platform)) fail(400,"INVALID_CARD");
    normalized.platform = card.platform;
  }
  if (Object.hasOwn(card, "detail")) normalized.detail = card.detail;
  if (Object.hasOwn(card, "active")) normalized.active = card.active;
  return normalized;
}

export function normalizeSnapshot(value, now) {
  if (!objectWithAllowedKeys(value, SNAPSHOT_KEYS) || !validScope(value.area, value.source) ||
      typeof value.complete !== "boolean" || !Array.isArray(value.cards) || value.cards.length > MAX_CARDS) {
    fail(400, "INVALID_SNAPSHOT");
  }
  if (!value.complete) fail(422, "INCOMPLETE_SNAPSHOT");
  if (!validTimestamp(value.observedAt) || !validTimestamp(value.expiresAt) ||
      value.observedAt > now + MAX_CLOCK_SKEW_MS || value.expiresAt <= value.observedAt ||
      value.expiresAt - value.observedAt > MAX_VALIDITY_MS) fail(422, "INVALID_TIMESTAMPS");
  if (value.expiresAt <= now) fail(422, "INGEST_SNAPSHOT_EXPIRED");

  return {
    area: value.area,
    source: value.source,
    observedAt: value.observedAt,
    expiresAt: value.expiresAt,
    complete: true,
    cards: normalizeCards(value.cards),
  };
}

function normalizeCards(cards) {
  if (!Array.isArray(cards) || cards.length > MAX_CARDS) fail(400, "INVALID_CARDS");
  const seen = new Set();
  return cards.map((raw) => {
    const card = normalizeCard(raw);
    if (seen.has(card.id)) fail(400, "DUPLICATE_CARD");
    seen.add(card.id);
    return card;
  });
}

function etagMatches(header, etag) {
  if (!header || header.length > 2048) return false;
  if (header.trim() === "*") return true;
  const list = header.split(",").map((item) => item.trim());
  return !list.includes("*") && list.some((tag) => tag === etag || tag === "W/" + etag);
}

function binding(env) {
  if (!env?.DB || typeof env.DB.prepare !== "function" || typeof env.DB.batch !== "function") {
    fail(503, "STORE_UNAVAILABLE");
  }
  return env.DB;
}

async function publish(request, url, env, ctx) {
  await authorize(request, env, "ingest");
  if (url.search) fail(400, "UNEXPECTED_QUERY");
  const snapshot = normalizeSnapshot(await readJson(request), Date.now());
  const version = Array.from(await digest(JSON.stringify(snapshot)), (x) => x.toString(16).padStart(2, "0")).join("");
  const db = binding(env);

  // D1 executes both statements in a single transaction, so the decision uses the same committed state.
  const head = () => db.prepare("SELECT coalesce(max(seq),0) AS n FROM events WHERE area=?1").bind(snapshot.area);
  const [before, write, marker, after] = await db.batch([
    head(),
    db.prepare(SQL.upsert).bind(snapshot.area, snapshot.source, snapshot.observedAt, snapshot.expiresAt,
      version, JSON.stringify(snapshot.cards)),
    db.prepare(SQL.marker).bind(snapshot.area, snapshot.source), head(),
  ]);
  const current = marker.results?.[0];
  if (!write.success || !marker.success || !current) fail(503, "STORE_UNAVAILABLE");
  if (current.version !== version) {
    if (current.observed_at > snapshot.observedAt) fail(409, "STALE_SNAPSHOT");
    fail(409, "OBSERVATION_CONFLICT");
  }
  const changed = write.meta?.changes > 0;
  if (ctx && after.results[0].n > before.results[0].n)
    ctx.waitUntil(wake(env).catch(()=>console.error("FCM_WAKE_FAILED")));
  const { area, source, observedAt, expiresAt } = snapshot;
  return respond(changed ? 201 : 200, { area, source, version, observedAt, expiresAt, complete: true });
}

async function readSnapshot(request, url, env) {
  await authorize(request, env, "read");
  const { area, source } = readScope(url);
  const row = await binding(env).prepare(SQL.find).bind(area, source).first();
  if (!row) fail(404, "SNAPSHOT_NOT_FOUND");
  if (!validTimestamp(row.observed_at) || !validTimestamp(row.expires_at) ||
      typeof row.version !== "string" || !/^[0-9a-f]{64}$/u.test(row.version)) fail(503, "STORE_UNAVAILABLE");
  if (row.expires_at <= Date.now()) fail(410, "SNAPSHOT_EXPIRED");

  const etag = '"' + row.version + '"';
  if (etagMatches(request.headers.get("If-None-Match"), etag)) return respond(304, null, { ETag: etag });
  let cards;
  try {
    // Fail closed if a manual edit or migration violates the public schema.
    cards = normalizeCards(JSON.parse(row.cards_json));
  } catch {
    fail(503, "STORE_UNAVAILABLE");
  }
  return respond(200, {
    area, source, version: row.version, observedAt: row.observed_at, expiresAt: row.expires_at, complete: true, cards,
  }, { ETag: etag });
}

const worker = {
  async fetch(request, env, ctx) {
    let storageRoute = false;
    try {
      const url = new URL(request.url);
      if (url.pathname === "/v1/events") {
        if (request.method !== "GET") fail(405,"METHOD_NOT_ALLOWED");
        await authorize(request,env,"read");
        storageRoute = true;
        return await page(url,binding(env),fail,respond);
      }
      if (url.pathname === "/v1/snapshot") {
        if (request.method !== "GET") fail(405, "METHOD_NOT_ALLOWED", { Allow: "GET" });
        storageRoute = true;
        return await readSnapshot(request, url, env);
      }
      if (url.pathname === "/v1/snapshots") {
        if (request.method !== "POST") fail(405, "METHOD_NOT_ALLOWED", { Allow: "POST" });
        storageRoute = true;
        return await publish(request, url, env, ctx);
      }
      if (url.pathname === "/health") {
        if (request.method !== "GET") fail(405, "METHOD_NOT_ALLOWED", { Allow: "GET" });
        return respond(204, null);
      }
      fail(404, "NOT_FOUND");
    } catch (error) {
      if (error instanceof RequestError) return respond(error.status, { error: error.code }, error.headers);
      return respond(storageRoute ? 503 : 500, { error: storageRoute ? "STORE_UNAVAILABLE" : "INTERNAL_ERROR" });
    }
  },
};

export default worker;

// These dispatchers intentionally separate the optionally reachable HTTP route from
// the ingest-only service binding. They share validation, auth, and D1 semantics.
export function publicFetch(request, env, ctx) {
  if (new URL(request.url).pathname === "/v1/snapshots" && env?.ENABLE_HTTP_INGEST !== "true") {
    return respond(404, { error: "NOT_FOUND" });
  }
  return worker.fetch(request, env, ctx);
}

export function privateIngestFetch(request, env, ctx) {
  if (new URL(request.url).pathname !== "/v1/snapshots") return respond(404, { error: "NOT_FOUND" });
  return worker.fetch(request, env, ctx);
}
