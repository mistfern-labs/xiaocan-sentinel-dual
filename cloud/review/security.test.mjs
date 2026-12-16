/*
 * Independent negative-input + empty-database integration check.
 * Run: node --test review/security.test.mjs   (Node 24+, from project root)
 * This calls the real Worker fetch entry point, uses its real migration in
 * in-memory SQLite, forbids any writes, and makes no network requests.
 */
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import worker, { privateIngestFetch, publicFetch } from "../server/worker.mjs";

test("private snapshot Worker: invalid inputs and an empty real SQL schema only", async (t) => {
  const db = new DatabaseSync(":memory:");
  t.after(() => db.close());
  db.exec(readFileSync(new URL("../server/migrations/0001_snapshots.sql", import.meta.url), "utf8"));

  const target = "https://snapshot.invalid";
  const readPath = "/v1/snapshot?area=empty&source=xiaocan";
  const writePath = "/v1/snapshots";
  const READ_TOKEN = randomBytes(32).toString("base64url");
  const INGEST_TOKEN = randomBytes(32).toString("base64url");
  let reads = 0;
  let writes = 0;
  const DB = {
    prepare(sql) {
      const stmt = db.prepare(sql);
      return { bind(...values) {
        const params = Object.fromEntries(values.map((value, i) => [String(i + 1), value]));
        return { first: async () => { reads++; return stmt.get(params) ?? null; } };
      } };
    },
    batch() { writes++; throw new Error("writes forbidden in empty-state security review"); },
  };
  const defaultEnv = { READ_TOKEN, INGEST_TOKEN, DB };
  const bearer = Authorization => ({ Authorization: "Bearer " + Authorization });
  const readHeaders = bearer(READ_TOKEN);
  const invalidBytes = new Uint8Array([123, 255, 125]);
  const get = (headers = {}) => ({ headers });
  const post = (token = INGEST_TOKEN, body = invalidBytes, headers = {}) => ({
    method: "POST", body,
    headers: { ...bearer(token), "Content-Type": "application/json", ...headers },
  });

  async function check(label, path, request, status, code, opts = {}) {
    await t.test(label, async () => {
      const before = [reads, writes];
      const res = await (opts.dispatch || worker.fetch)(new Request(target + path, request), opts.env || defaultEnv);
      assert.equal(res.status, status);
      assert.match(res.headers.get("Cache-Control") || "", /\bno-store\b/);
      assert.equal(res.headers.get("Access-Control-Allow-Origin"), null);
      const body = await res.text();
      for (const hidden of [READ_TOKEN, INGEST_TOKEN, "snapshots (", "writes forbidden"]) {
        assert.ok(!body.includes(hidden));
      }
      if (code) assert.equal(JSON.parse(body).error, code);
      else assert.equal(body, "");
      assert.deepEqual([reads - before[0], writes - before[1]], [opts.readDelta || 0, 0]);
    });
  }

  await check("health has no body", "/health", get(), 204);
  await check("anonymous cannot read", readPath, get(), 401, "UNAUTHORIZED");
  await check("query token is not a credential", readPath + "&token=" + READ_TOKEN, get(), 401, "UNAUTHORIZED");
  await check("unauthenticated conditional GET cannot read", readPath, get({ "If-None-Match": "*" }), 401, "UNAUTHORIZED");
  await check("anonymous cannot ingest", writePath, { method: "POST", body: invalidBytes }, 401, "UNAUTHORIZED");
  await check("read token cannot ingest", writePath, post(READ_TOKEN), 401, "UNAUTHORIZED");
  await check("ingest token cannot read", readPath, get(bearer(INGEST_TOKEN)), 401, "UNAUTHORIZED");
  await check("unknown token rejected", readPath, get(bearer(randomBytes(32).toString("base64url"))), 401, "UNAUTHORIZED");
  await check("duplicate Authorization rejected", readPath, get(new Headers([
    ["Authorization", "Bearer " + READ_TOKEN], ["Authorization", "Bearer " + INGEST_TOKEN],
  ])), 401, "UNAUTHORIZED");
  await check("missing required secret fails closed", readPath, get(readHeaders), 503, "AUTH_UNAVAILABLE",
    { env: { DB, READ_TOKEN } });
  await check("identical secrets fail closed", readPath, get(readHeaders), 503, "AUTH_UNAVAILABLE",
    { env: { DB, READ_TOKEN, INGEST_TOKEN: READ_TOKEN } });
  await check("trailing slash is no alternate route", "/v1/snapshot/", get(readHeaders), 404, "NOT_FOUND");
  await check("unexpected method is rejected", writePath, get(readHeaders), 405, "METHOD_NOT_ALLOWED");
  await check("preflight is not a read", readPath, { method: "OPTIONS" }, 405, "METHOD_NOT_ALLOWED");
  await check("duplicate read scope rejected", readPath + "&area=other", get(readHeaders), 400, "INVALID_SCOPE");
  await check("ingest query rejected", writePath + "?source=waimai", post(), 400, "UNEXPECTED_QUERY");
  await check("unsupported content type rejected", writePath, post(INGEST_TOKEN, invalidBytes,
    { "Content-Type": "text/plain" }), 415, "UNSUPPORTED_MEDIA_TYPE");
  await check("compression rejected", writePath, post(INGEST_TOKEN, invalidBytes,
    { "Content-Encoding": "gzip" }), 415, "UNSUPPORTED_MEDIA_TYPE");
  await check("bad content length rejected", writePath, post(INGEST_TOKEN, invalidBytes,
    { "Content-Length": "x" }), 400, "INVALID_CONTENT_LENGTH");
  await check("declared byte limit", writePath, post(INGEST_TOKEN, invalidBytes,
    { "Content-Length": String(128 * 1024 + 1) }), 413, "PAYLOAD_TOO_LARGE");
  await check("actual byte limit without declared length", writePath, post(INGEST_TOKEN,
    new Uint8Array(128 * 1024 + 1)), 413, "PAYLOAD_TOO_LARGE");
  await check("actual byte limit with underreported length", writePath, post(INGEST_TOKEN,
    new Uint8Array(128 * 1024 + 1), { "Content-Length": "1" }), 413, "PAYLOAD_TOO_LARGE");
  await check("invalid UTF-8 rejected", writePath, post(), 400, "MALFORMED_JSON");
  await check("invalid JSON rejected", writePath, post(INGEST_TOKEN, "{"), 400, "MALFORMED_JSON");
  await check("unrecognized keys rejected", writePath, post(INGEST_TOKEN, '{"unknown":null}'), 400, "INVALID_SNAPSHOT");
  await check("missing store binding stays private", readPath, get(readHeaders), 503, "STORE_UNAVAILABLE",
    { env: { READ_TOKEN, INGEST_TOKEN } });
  await check("authorized read on empty database", readPath, get(readHeaders), 404, "SNAPSHOT_NOT_FOUND",
    { readDelta: 1 });
  await check("wildcard conditional GET cannot manufacture a snapshot", readPath,
    get({ ...readHeaders, "If-None-Match": "*" }), 404, "SNAPSHOT_NOT_FOUND", { readDelta: 1 });
  await check("public route denies POST even with correct ingest token by default", writePath,
    post(), 404, "NOT_FOUND", { dispatch: publicFetch });
  await check("private binding does not expose authenticated reader", readPath,
    get(readHeaders), 404, "NOT_FOUND", { dispatch: privateIngestFetch });
  await check("private binding enforces the write token", writePath, post(READ_TOKEN),
    401, "UNAUTHORIZED", { dispatch: privateIngestFetch });
  await check("private ingest with correct token still rejects invalid UTF-8", writePath,
    post(), 400, "MALFORMED_JSON", { dispatch: privateIngestFetch });
  await check("public read route authorized on an empty database", readPath, get(readHeaders),
    404, "SNAPSHOT_NOT_FOUND", { dispatch: publicFetch, readDelta: 1 });
  assert.equal(db.prepare("SELECT count(*) AS n FROM snapshots").get().n, 0);
  assert.equal(reads, 3);
  assert.equal(writes, 0);
});
