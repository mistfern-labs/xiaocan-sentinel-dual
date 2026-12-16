import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import worker, { SQL, publicFetch, privateIngestFetch } from "../worker.mjs";

const READ_TOKEN = randomBytes(32).toString("base64url");
const INGEST_TOKEN = randomBytes(32).toString("base64url");
const keys = { READ_TOKEN, INGEST_TOKEN };
const get = "/v1/snapshot?area=schema-inspection&source=xiaocan";
const post = "/v1/snapshots";
function request(path, { method = "GET", token, body, headers = {} } = {}) {
  const init = { method, headers: { ...headers }, body };
  if (token) init.headers.Authorization = "Bearer " + token;
  if (body instanceof ReadableStream) init.duplex = "half";
  return new Request("https://sentinel.invalid" + path, init);
}

async function expect(response, status, code) {
  assert.equal(response.status, status);
  assert.equal(response.headers.get("cache-control"), "private, no-store");
  if (code) assert.deepEqual(await response.json(), { error: code });
}

function denyDatabase() {
  const calls = [];
  return {
    calls,
    binding: {
      prepare() { calls.push("prepare"); throw new Error("unexpected database access"); },
      batch() { calls.push("batch"); throw new Error("unexpected database access"); },
    },
  };
}

test("health returns no data and does not touch storage", async () => {
  const db = denyDatabase();
  const response = await publicFetch(request("/health"), { DB: db.binding });
  await expect(response, 204);
  assert.equal(await response.text(), "");
  assert.deepEqual(db.calls, []);
});

test("public ingestion is closed unless opted in", async () => {
  const db = denyDatabase();
  await expect(await publicFetch(request(post, { method: "POST", token: INGEST_TOKEN }),
    { ...keys, DB: db.binding }), 404, "NOT_FOUND");
  await expect(await publicFetch(request(post, { method: "POST", token: INGEST_TOKEN }), {
    ...keys, DB: db.binding, ENABLE_HTTP_INGEST: "true",
  }), 415, "UNSUPPORTED_MEDIA_TYPE");
  assert.deepEqual(db.calls, []);
});

test("service binding cannot be used to read or to disclose health", async () => {
  const db = denyDatabase();
  for (const path of [get, "/health"]) {
    await expect(await privateIngestFetch(request(path, { token: READ_TOKEN }), { ...keys, DB: db.binding }),
      404, "NOT_FOUND");
  }
  assert.deepEqual(db.calls, []);
});

test("credentials are distinct, enforced before parsing and before storage", async () => {
  const db = denyDatabase();
  const env = { ...keys, DB: db.binding };
  for (const token of [undefined, INGEST_TOKEN]) {
    const response = await publicFetch(request(get, { token }), env);
    assert.equal(response.headers.get("www-authenticate"), "Bearer");
    await expect(response, 401, "UNAUTHORIZED");
  }
  for (const token of [undefined, READ_TOKEN]) {
    await expect(await privateIngestFetch(request(post, { method: "POST", token, body: "not JSON" }), env),
      401, "UNAUTHORIZED");
  }
  await expect(await publicFetch(request(get, { headers: { Authorization: "Basic " + READ_TOKEN } }), env),
    401, "UNAUTHORIZED");
  assert.deepEqual(db.calls, []);
});

test("missing, short or reused credentials fail closed", async () => {
  const db = denyDatabase();
  for (const credentials of [{}, { ...keys, READ_TOKEN: "too-short" }, { ...keys, READ_TOKEN: INGEST_TOKEN }]) {
    const env = { ...credentials, DB: db.binding };
    await expect(await publicFetch(request(get, { token: READ_TOKEN }), env), 503, "AUTH_UNAVAILABLE");
    await expect(await privateIngestFetch(request(post, { token: INGEST_TOKEN, method: "POST" }), env),
      503, "AUTH_UNAVAILABLE");
  }
  assert.deepEqual(db.calls, []);
});

test("invalid scope is rejected without storage access", async () => {
  const db = denyDatabase();
  const env = { ...keys, DB: db.binding };
  for (const query of [
    "", "?area=valid", "?area=invalid%20area&source=xiaocan", "?area=valid&source=other",
    "?area=valid&source=xiaocan&area=duplicate", "?area=valid&source=xiaocan&extra=x",
    "?area=" + "x".repeat(65) + "&source=waimai",
  ]) {
    await expect(await publicFetch(request("/v1/snapshot" + query, { token: READ_TOKEN }), env), 400, "INVALID_SCOPE");
  }
  assert.deepEqual(db.calls, []);
});

test("missing snapshot is not a 200 empty list, even with a wildcard validator", async () => {
  const db = new DatabaseSync(":memory:");
  try {
    db.exec(readFileSync(new URL("../migrations/0001_snapshots.sql", import.meta.url), "utf8"));
    const binding = {
      prepare(query) {
        assert.equal(query, SQL.find);
        return { bind: (area, source) => ({
          first: () => db.prepare(query).get({ "?1": area, "?2": source }) ?? null,
        }) };
      },
      batch() { throw new Error("reads must not write"); },
    };
    for (const source of ["xiaocan", "waimai"]) {
      const response = await publicFetch(request("/v1/snapshot?area=schema-inspection&source=" + source, {
        token: READ_TOKEN, headers: { "If-None-Match": "*" },
      }), { ...keys, DB: binding });
      await expect(response, 404, "SNAPSHOT_NOT_FOUND");
      assert.equal(response.headers.has("etag"), false);
    }
  } finally {
    db.close();
  }
});

test("POST rejects invalid media types, payloads, and queries before storage", async () => {
  const db = denyDatabase();
  const env = { ...keys, DB: db.binding };
  const common = { token: INGEST_TOKEN, method: "POST" };
  const json = { "Content-Type": "application/json" };
  for (const [url, body, headers, status, error] of [
    [post, "{", {}, 415, "UNSUPPORTED_MEDIA_TYPE"],
    [post, "{}", { ...json, "Content-Encoding": "gzip" }, 415, "UNSUPPORTED_MEDIA_TYPE"],
    [post, undefined, json, 400, "MALFORMED_JSON"],
    [post, "{", json, 400, "MALFORMED_JSON"],
    [post, new Uint8Array([0xff]), json, 400, "MALFORMED_JSON"],
    [post, "null", json, 400, "INVALID_SNAPSHOT"],
    [post, "[]", json, 400, "INVALID_SNAPSHOT"],
    [post, "{}", json, 400, "INVALID_SNAPSHOT"],
    [post + "?unexpected=1", "{}", json, 400, "UNEXPECTED_QUERY"],
    [post, "{}", { ...json, "Content-Length": "123K" }, 400, "INVALID_CONTENT_LENGTH"],
    [post, "{}", { ...json, "Content-Length": "131073" }, 413, "PAYLOAD_TOO_LARGE"],
  ]) {
    await expect(await privateIngestFetch(request(url, { ...common, body, headers }), env), status, error);
  }
  const oversize = new ReadableStream({ start(controller) {
    controller.enqueue(new Uint8Array(80 * 1024));
    controller.enqueue(new Uint8Array(80 * 1024));
    controller.close();
  } });
  await expect(await privateIngestFetch(request(post, { ...common, body: oversize, headers: json }), env),
    413, "PAYLOAD_TOO_LARGE");
  assert.deepEqual(db.calls, []);
});

test("incomplete, malformed and expired observations cannot reach storage", async () => {
  const db = denyDatabase();
  const env = { ...keys, DB: db.binding };
  const now = Date.now();
  // Rejected metadata envelopes: no activity records, sources, or staff credentials are used.
  const scope = { area: "schema-inspection", source: "xiaocan", observedAt: now - 1000, expiresAt: now + 10000, cards: [] };
  for (const [payload, status, error] of [
    [{ ...scope, complete: false }, 422, "INCOMPLETE_SNAPSHOT"],
    [{ ...scope }, 400, "INVALID_SNAPSHOT"],
    [{ ...scope, complete: true, unsupported: null }, 400, "INVALID_SNAPSHOT"],
    [{ ...scope, complete: true, observedAt: String(now) }, 422, "INVALID_TIMESTAMPS"],
    [{ ...scope, complete: true, expiresAt: now - 1 }, 422, "INGEST_SNAPSHOT_EXPIRED"],
    [{ ...scope, complete: true, observedAt: now + 121000, expiresAt: now + 122000 }, 422, "INVALID_TIMESTAMPS"],
    [{ ...scope, complete: true, expiresAt: now + 86400000 }, 422, "INVALID_TIMESTAMPS"],
  ]) {
    await expect(await privateIngestFetch(request(post, {
      method: "POST", token: INGEST_TOKEN, body: JSON.stringify(payload), headers: { "Content-Type": "application/json" },
    }), env), status, error);
  }
  assert.deepEqual(db.calls, []);
});

test("unavailable or failed storage never manufactures a listing", async () => {
  for (const env of [keys, { ...keys, DB: denyDatabase().binding }]) {
    await expect(await publicFetch(request(get, { token: READ_TOKEN }), env), 503, "STORE_UNAVAILABLE");
  }
});

test("method and path checks expose no protected data", async () => {
  const denied = await worker.fetch(request("/v1/snapshot", { method: "POST", token: READ_TOKEN }), keys);
  assert.equal(denied.headers.get("allow"), "GET");
  await expect(denied, 405, "METHOD_NOT_ALLOWED");
  await expect(await privateIngestFetch(request(post, { method: "GET", token: INGEST_TOKEN }), keys),
    405, "METHOD_NOT_ALLOWED");
  await expect(await publicFetch(request("/not-a-route", { token: READ_TOKEN }), keys), 404, "NOT_FOUND");
});

test("migration and indexed queries compile on an empty SQLite database", () => {
  const db = new DatabaseSync(":memory:");
  try {
    db.exec(readFileSync(new URL("../migrations/0001_snapshots.sql", import.meta.url), "utf8"));
    for (const query of Object.values(SQL)) assert.ok(db.prepare(query));
    const columns = db.prepare("PRAGMA table_info(snapshots)").all();
    assert.equal(columns.find((x) => x.name === "area").pk, 1);
    assert.equal(columns.find((x) => x.name === "source").pk, 2);
    const search = db.prepare("EXPLAIN QUERY PLAN " + SQL.find).all({ "?1": "schema-inspection", "?2": "waimai" });
    assert.match(search[0].detail, /PRIMARY KEY/);
    assert.equal(db.prepare("SELECT count(*) AS n FROM snapshots").get().n, 0);
    assert.equal(db.prepare("PRAGMA quick_check").get().quick_check, "ok");
  } finally {
    db.close();
  }
});
