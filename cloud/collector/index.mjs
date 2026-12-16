import { normalizeSnapshot } from "../server/worker.mjs";
const INDEX = [
  ["xiaocan", "XIAOCAN"],
  ["waimai", "WAIMAI"],
];
const DAY = 86400000;
const MAX_BYTES = 128 * 1024;
const areaPattern = /^[a-z0-9][a-z0-9_-]{0,63}$/;
const dnsName = /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$/;

class CollectorError extends Error {
  constructor(code) { super(code); this.name = "CollectorError"; }
}
function stop(code) { throw new CollectorError(code); }

export function checkedUrl(raw, origin) {
  if (typeof raw !== "string" || typeof origin !== "string") stop("EXPORT_NOT_CONFIGURED");
  let url;
  try { url = new URL(raw); } catch { stop("BAD_EXPORT_URL"); }
  if (url.protocol !== "https:" || url.port || url.username || url.password || url.hash ||
      url.search || !dnsName.test(url.hostname) || url.pathname === "/" ||
      url.origin !== origin || url.hostname.endsWith(".local") ||
      url.hostname.endsWith(".internal") || url.hostname.endsWith(".localhost") ||
      url.hostname.endsWith(".test") || url.hostname.endsWith(".invalid")) stop("BAD_EXPORT_URL");
  return url;
}

function checkedToken(value, errorCode) {
  if (typeof value !== "string" || !/^[!-~]{24,1024}$/.test(value)) stop(errorCode);
  return value;
}

export async function limitBody(response, limit = MAX_BYTES) {
  if (!response.body) stop("EXPORT_EMPTY_RESPONSE");
  const bytesHint = response.headers.get("Content-Length");
  if (bytesHint && (!/^\d+$/.test(bytesHint) || Number(bytesHint) > limit)) {
    await response.body.cancel().catch(() => {});
    stop("EXPORT_RESPONSE_TOO_LARGE");
  }
  const reader = response.body.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > limit) {
        await reader.cancel().catch(() => {});
        stop("EXPORT_RESPONSE_TOO_LARGE");
      }
      chunks.push(value);
    }
  } catch (error) {
    if (error instanceof CollectorError) throw error;
    stop("EXPORT_STREAM_FAILED");
  } finally {
    reader.releaseLock();
  }
  const bytes = new Uint8Array(total);
  let pos = 0;
  for (const chunk of chunks) { bytes.set(chunk, pos); pos += chunk.byteLength; }
  return bytes;
}

export function checkEnvelope(bytes, source, area, now = Date.now(), maxAge = DAY) {
  let envelope;
  try { envelope = JSON.parse(new TextDecoder("utf-8", {fatal:true}).decode(bytes)); }
  catch { stop("EXPORT_INVALID_JSON"); }
  if (!envelope || envelope.source !== source || envelope.area !== area ||
      envelope.complete !== true || !Array.isArray(envelope.cards)) stop("EXPORT_SCOPE_OR_COMPLETENESS");
  const a = envelope.observedAt, b = envelope.expiresAt;
  if (!Number.isSafeInteger(a) || !Number.isSafeInteger(b) ||
      a > now + 60_000 || a < now - maxAge || b <= now || b <= a) stop("EXPORT_NOT_FRESH");
  return envelope;
}

const CLAIM = `INSERT INTO collector_state (source, area, not_before_ms, leased, attempted_ms, result) VALUES (?1, ?2, ?3, 1, ?4, 'running')
  ON CONFLICT(source, area) DO UPDATE SET not_before_ms=excluded.not_before_ms, leased=1, attempted_ms=?4,result='running'
  WHERE collector_state.paused=0 AND collector_state.leased=0 AND collector_state.not_before_ms <= ?4`;
const RELEASE = `UPDATE collector_state SET not_before_ms = max(not_before_ms, ?3), paused = max(paused, ?4), leased=0,
  result=?5, succeeded_ms=coalesce(?6,succeeded_ms)
  WHERE source=?1 AND area=?2 AND leased=1`;

export function retryInstruction(header, now = Date.now()) {
  let until = 0;
  if (!header) return {until: now + 15 * 60000, paused: 0};
  const value = header.trim();
  if (/^\d+$/.test(value)) {
    const seconds = value.replace(/^0+/, "") || "0";
    if (seconds.length > 12) return {until: now, paused: 1};
    until = now + Number(seconds) * 1000;
  } else if (value.length <= 80 && /^[A-Za-z]{3}, \d{2} [A-Za-z]{3} \d{4} \d{2}:\d{2}:\d{2} GMT$/.test(value)) {
    until = Date.parse(value);
    if (Number.isSafeInteger(until) && new Date(until).toUTCString() !== value) return {until: now, paused: 1};
  } else return {until: now, paused: 1};
  if (!Number.isSafeInteger(until)) return {until: now, paused: 1};
  if (until <= now) return {until: now + 15 * 60000, paused: 0};
  return {until, paused: until > now + 30 * DAY ? 1 : 0};
}

async function defer(db, source, area, until, paused, result) {
  const outcome = await db.prepare(RELEASE).bind(source, area, until, paused, result, result==="accepted"?Date.now():null).run();
  if (!outcome.success || outcome.meta?.changes !== 1) stop("COLLECTOR_STATE_WRITE_FAILED");
}

export async function runSource(env, source, prefix, fetchExport = fetch) {
  if (env[`${prefix}_ENABLED`] !== "true") return { source, result: "disabled" };
  if (env[`${prefix}_AUTHORIZATION_REF`] !== "VERIFIED_BY_OPERATOR") stop("EXPORT_AUTHORIZATION_UNVERIFIED");
  const area = env[`${prefix}_AREA`];
  if (typeof area !== "string" || !areaPattern.test(area)) stop("BAD_AREA");
  const exportUrl = checkedUrl(env[`${prefix}_EXPORT_URL`], env[`${prefix}_ALLOWED_ORIGIN`]);
  const sourceToken = checkedToken(env[`${prefix}_EXPORT_TOKEN`], "EXPORT_TOKEN_MISSING");
  const ingestToken = checkedToken(env.INGEST_TOKEN, "INGEST_TOKEN_MISSING");
  if (!/^[A-Za-z0-9._~-]{32,128}$/.test(ingestToken)) stop("INGEST_TOKEN_MISSING");
  if (sourceToken === ingestToken) stop("TOKENS_MUST_DIFFER");
  if (!env.INGEST_WORKER || typeof env.INGEST_WORKER.fetch !== "function") stop("PRIVATE_RECEIVER_NOT_BOUND");
  const state = env.SOURCE_STATE;
  if (!state || typeof state.prepare !== "function") stop("COLLECTOR_STATE_NOT_BOUND");
  const rawInterval = env[`${prefix}_MIN_INTERVAL_SECONDS`];
  const interval = Number(rawInterval);
  if (typeof rawInterval !== "string" || !/^\d{2,5}$/.test(rawInterval) ||
      !Number.isSafeInteger(interval) || interval < 60 || interval > 86400) stop("APPROVED_INTERVAL_REQUIRED");
  const now = Date.now();
  const claim = await state.prepare(CLAIM).bind(source, area, now + interval * 1000, now).run();
  if (!claim.success || ![0, 1].includes(claim.meta?.changes)) stop("COLLECTOR_STATE_WRITE_FAILED");
  if (claim.meta.changes === 0) return { source, result: "not_due_or_paused" };
  let releaseAt = now + interval * 1000, releasePaused = 0, outcome="failed";

  try {
  let resp;
  try {
    resp = await fetchExport(exportUrl.href, {
      method: "GET", redirect: "manual", signal: AbortSignal.timeout(15_000),
      headers: { Accept: "application/json", Authorization: `Bearer ${sourceToken}`, "Cache-Control": "no-cache" },
    });
  } catch { stop("EXPORT_UNREACHABLE"); }
  if ([401, 403, 429, 503].includes(resp.status)) {
    const header = resp.headers.get("Retry-After");
    if (resp.body) await resp.body.cancel().catch(() => {});
    if (resp.status === 401 || resp.status === 403) {
      releasePaused = 1;
      stop("EXPORT_AUTH_REJECTED_PAUSED");
    }
    if (resp.status === 429 || header) {
      const next = retryInstruction(header);
      releaseAt = Math.max(releaseAt, next.until);
      releasePaused = next.paused;
      stop(next.paused ? "EXPORT_LONG_BACKOFF_PAUSED" : "EXPORT_BACKOFF");
    }
    stop("EXPORT_TEMPORARILY_UNAVAILABLE");
  }
  if (resp.status !== 200 || !/^application\/json(?:\s*;|$)/i.test(resp.headers.get("Content-Type") || "")) {
    if (resp.body) await resp.body.cancel().catch(() => {});
    stop("EXPORT_BAD_RESPONSE");
  }
  const bytes = await limitBody(resp);
  const envelope = checkEnvelope(bytes, source, area);
  const canonical = normalizeSnapshot(envelope, Date.now());
  const hash = await crypto.subtle.digest("SHA-256",new TextEncoder().encode(JSON.stringify(canonical)));
  const version = Array.from(new Uint8Array(hash),x=>x.toString(16).padStart(2,"0")).join("");
  let post;
  try {
    post = await env.INGEST_WORKER.fetch(new Request("https://sentinel.internal/v1/snapshots", {
      method: "POST", redirect: "manual", signal: AbortSignal.timeout(15_000),
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${ingestToken}` },
      body: bytes,
    }));
  } catch { stop("RECEIVER_UNREACHABLE"); }
  if (![200, 201].includes(post.status)) stop(
    post.status === 409 ? "RECEIVER_REJECTED_VERSION" :
    post.status === 401 || post.status === 403 ? "RECEIVER_AUTH_REJECTED" : "RECEIVER_REJECTED_PAYLOAD"
  );
  let receipt;
  try { receipt = JSON.parse(new TextDecoder().decode(await limitBody(post,4096))); }
  catch { stop("BAD_RECEIPT"); }
  if (receipt?.version !== version || receipt.area !== area || receipt.source !== source ||
      receipt.complete !== true || receipt.observedAt !== envelope.observedAt ||
      receipt.expiresAt !== envelope.expiresAt) stop("BAD_RECEIPT");
  outcome="accepted";
  return { source, result: "accepted" };
  } catch (error) {
    outcome = error instanceof CollectorError ? error.message : "failed";
    throw error;
  } finally {
    // If this acknowledgement fails or the isolate dies, the lease remains set.
    // Do not automatically forget a potentially long provider backoff.
    await defer(state, source, area, releaseAt, releasePaused, outcome);
  }
}

export async function collect(env, fetchExport = fetch) {
  const all = await Promise.allSettled(INDEX.map(([source, prefix]) => runSource(env, source, prefix, fetchExport)));
  return all.map((item, i) => item.status === "fulfilled" ? item.value : {
    source: INDEX[i][0],
    result: "error",
    code: item.reason instanceof CollectorError ? item.reason.message : "COLLECTOR_ERROR",
  });
}

export default {
  async fetch() { return new Response(null, { status: 404, headers: { "Cache-Control": "no-store" } }); },
  async scheduled(_event, env, ctx) {
    ctx.waitUntil(collect(env).then(results => {
      for (const r of results) {
        if (r.result === "error") console.error("collector", r.source, r.code);
        else if (r.result === "accepted") console.info("collector", r.source, "accepted");
      }
      if (results.some(r => r.result === "error")) throw new Error("AUTHORIZED_EXPORT_RUN_FAILED");
    }));
  },
};
