import assert from "node:assert/strict";
import test from "node:test";
import worker, {checkedUrl, collect, limitBody, checkEnvelope} from "./index.mjs";

const noNetwork = () => { throw new Error("unexpected egress"); };
test("default config inert and HTTP surface closed", async () => {
  assert.deepEqual(await collect({}, noNetwork), [
    {source:"xiaocan",result:"disabled"}, {source:"waimai",result:"disabled"}]);
  assert.equal((await worker.fetch()).status, 404);
});
test("no authorization attestation: no egress", async () => {
  let egress = 0;
  const outcome = await collect({XIAOCAN_ENABLED:"true"}, () => { egress++; throw Error(); });
  assert.equal(egress, 0);
  assert.equal(outcome[0].code, "EXPORT_AUTHORIZATION_UNVERIFIED");
});
test("reject insecure, local, mismatched, or credential-in-URL origins", () => {
  for (const [u, o] of [
    ["http://a.example.org/x","http://a.example.org"],
    ["https://127.0.0.1/x","https://127.0.0.1"],
    ["https://a.example.org/x","https://b.example.org"],
    ["https://a.example.org/x?t=1","https://a.example.org"],
    ["https://u:p@a.example.org/x","https://a.example.org"],
    ["https://a.example.org:8443/x","https://a.example.org:8443"],
  ]) assert.throws(() => checkedUrl(u,o), /BAD_EXPORT_URL/);
});
test("oversize and invalid responses rejected (no activity fixtures)", async () => {
  await assert.rejects(limitBody(new Response(new Uint8Array(12)), 8), /TOO_LARGE/);
  assert.throws(() => checkEnvelope(new TextEncoder().encode("not-json"),"xiaocan","area"), /INVALID_JSON/);
  assert.throws(() => checkEnvelope(new TextEncoder().encode("{}"),"xiaocan","area"), /SCOPE_OR_COMPLETENESS/);
});

test("retry delay respects the provider's instruction", async () => {
  const { retryInstruction } = await import("./index.mjs");
  const now = Date.UTC(2026,0,1);
  assert.deepEqual(retryInstruction("1800",now), {until:now+1800000,paused:0});
  assert.deepEqual(retryInstruction(new Date(now+3600000).toUTCString(),now), {until:now+3600000,paused:0});
  assert.deepEqual(retryInstruction(null,now), {until:now+900000,paused:0});
  assert.deepEqual(retryInstruction("invalid",now), {until:now,paused:1});
  assert.deepEqual(retryInstruction("31536000",now), {until:now+31536000000,paused:1});
  assert.deepEqual(retryInstruction("00000000000000000001800",now), {until:now+1800000,paused:0});
  assert.deepEqual(retryInstruction("10000000000",now), {until:now+10000000000000,paused:1});
  assert.deepEqual(retryInstruction("Wednesday, 06-Nov-69 08:49:37 GMT",now), {until:now,paused:1});
});

const { DatabaseSync } = await import("node:sqlite");
const { readFileSync } = await import("node:fs");

function setup() {
  const db = new DatabaseSync(":memory:");
  db.exec(readFileSync(new URL("./migrations/0001_source_state.sql", import.meta.url), "utf8"));
  db.exec(readFileSync(new URL("./migrations/0002_attempts.sql", import.meta.url), "utf8"));
  let called = 0;
  const env = {
    XIAOCAN_ENABLED: "true",
    XIAOCAN_AUTHORIZATION_REF: "VERIFIED_BY_OPERATOR",
    XIAOCAN_AREA: "area",
    XIAOCAN_ALLOWED_ORIGIN: "https://source.example.org",
    XIAOCAN_EXPORT_URL: "https://source.example.org/export",
    XIAOCAN_MIN_INTERVAL_SECONDS: "300",
    XIAOCAN_EXPORT_TOKEN: "opaque-local-test-token-not-for-prod-1",
    INGEST_TOKEN: "opaque-local-test-token-not-for-prod-2",
    INGEST_WORKER: { fetch: () => { called++; throw new Error("no business payload expected"); } },
    SOURCE_STATE: { prepare: sql => ({ bind: (...values) => ({ run: () => ({
      success:true, meta:{changes:Number(db.prepare(sql).run(...values).changes)},
    }) }) }) },
  };
  return { db, env, called: () => called };
}

test("auth rejection pauses subsequent executions without any activity or downstream calls", async () => {
  const {db, env, called} = setup();
  try {
    const result = await collect(env, async () => new Response(null, {status:403}));
    assert.equal(result[0].code, "EXPORT_AUTH_REJECTED_PAUSED");
    assert.deepEqual({...db.prepare("SELECT paused, leased FROM collector_state").get()}, {paused:1,leased:0});
    assert.equal((await collect(env,noNetwork))[0].result, "not_due_or_paused");
    assert.equal(called(),0);
  } finally {db.close();}
});
test("429 cooldown is persisted; active lease blocks overlapping invocation", async () => {
  const {db, env, called} = setup();
  try {
    let allow;
    const waiting = new Promise(resolve => { allow = resolve; });
    const first = collect(env, async () => { await waiting; return new Response(null, {status:429,headers:{"Retry-After":"1800"}}); });
    try {
      assert.equal((await collect(env,noNetwork))[0].result, "not_due_or_paused");
    } finally { allow(); }
    assert.equal((await first)[0].code, "EXPORT_BACKOFF");
    const row = db.prepare("SELECT not_before_ms, paused, leased FROM collector_state").get();
    assert.ok(row.not_before_ms > Date.now() + 1700000);
    assert.equal(row.paused,0); assert.equal(row.leased,0); assert.equal(called(),0);
  } finally { db.close(); }
});

test("health or wrong-version response is never an ingest receipt",async()=>{
 for(const status of [204,201]){
  const {db,env}=setup();
  env.INGEST_WORKER.fetch=async()=>new Response(status===204?null:"{}",{status});
  const now=Date.now();
  const [result]=await collect(env,async()=>Response.json({area:"area",source:"xiaocan",
    complete:true,observedAt:now,expiresAt:now+60000,cards:[]}));
  assert.equal(result.result,"error");
  const state=db.prepare("select * from collector_state").get();
  assert.ok(state.attempted_ms>0);assert.equal(state.succeeded_ms,null);assert.equal(state.leased,0);
  db.close();
 }
});
