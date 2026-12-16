import {test} from 'node:test';
import {randomBytes} from 'node:crypto';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {prune} from '../events.mjs';
import {privateIngestFetch} from '../worker.mjs';
import {setup,item} from './fixture.mjs';

test('persistent transitions, offline pagination, stable replay and scoped retention',async()=>{
 const {send,page,db,env}=setup();
 assert.equal((await send([item("first",true)],0)).status,201);
 assert.equal((await page()).cursor,0);
 const cards=Array.from({length:61},(_,i)=>item("n"+i,true));
 await send(cards,1);
 const first=await page(0);
 assert.equal(first.events.length,50); assert.equal(first.more,true);
 assert.deepEqual(await page(0),first);
 assert.equal((await page(first.cursor)).events.length,11);
 assert.equal((await send(cards,1)).status,200);
 assert.equal((await send([],0)).status,409);
 await send(cards.reverse(),2);
 assert.equal((await page()).cursor,61);
 await send([],1,'xiaocan','b');
 await prune(env.DB,Date.now()+100);
 assert.equal((await page(0)).error,"CURSOR_GONE");
 assert.equal((await page(0,'xiaocan','b')).events.length,0);
 assert.equal((await page()).cursor,61);
 db.close();
});
test('exact names, fresh platform evidence, unknowns and repeated restock',async()=>{
 const {send,page,db}=setup();
 await send([item("x",true,"A")],0);
 await send([item("w",true,"a")],0,"waimai");
 assert.equal((await page(null,"pair")).baseline.length,0);
 await send([item("w",true,"A")],1,"waimai");
 assert.equal((await page(0,'pair')).events.length,0);
 await send([item("x",false,"A")],2);
 await send([item("x",undefined,"A")],3);
 await send([item("x",true,"A")],4);
 await send([],5);await send([item("x",true,"A")],6);
 const events=(await page(0,"pair")).events;
 assert.equal(events.length,1);assert.equal(events[0].kind,"restock");
 await send([item("x",false,"A")],7);
 assert.equal((await page(0,"pair")).events[0].live,0);
 await send([item("x",true,"A")],8);
 assert.deepEqual((await page(0,"pair")).events.map(x=>x.live),[0,1]);
 db.close();
});
test('a failed event insert rolls back the snapshot',async()=>{
 const {db,send,page}=setup();
 await send([],0);
 db.exec("CREATE TRIGGER reject_event BEFORE INSERT ON events BEGIN SELECT raise(ABORT,'test'); END;");
 assert.equal((await send([item('x',true)],1)).status,503);
 assert.deepEqual((await page()).baseline,[]);
 db.close();
});

test('collector verifies canonical receipt through private binding',async()=>{
 const {runSource}=await import('../../collector/index.mjs');
 const {db,env,page}=setup();
 for (const file of ["0001_source_state","0002_attempts"])
  db.exec(readFileSync(new URL("../../collector/migrations/"+file+".sql",import.meta.url),"utf8"));
 const run=await runSource({...env,SOURCE_STATE:{prepare:sql=>({bind:(...values)=>({run:()=>({
   success:true,meta:db.prepare(sql).run(...values)
 })})})}, INGEST_WORKER:{fetch:r=>privateIngestFetch(r,env)},
 XIAOCAN_ENABLED:"true",XIAOCAN_AUTHORIZATION_REF:"VERIFIED_BY_OPERATOR",XIAOCAN_AREA:"a",
 XIAOCAN_ALLOWED_ORIGIN:"https://data.example.org",XIAOCAN_EXPORT_URL:"https://data.example.org/export",
 XIAOCAN_MIN_INTERVAL_SECONDS:"300",XIAOCAN_EXPORT_TOKEN:randomBytes(32).toString("hex")},
 "xiaocan","XIAOCAN",async()=>Response.json({area:"a",source:"xiaocan",complete:true,
 observedAt:Date.now(),expiresAt:Date.now()+60000,cards:[item("a",true)]}));
 assert.equal(run.result,"accepted");assert.equal((await page()).cursor,0);
 assert.ok(db.prepare("select succeeded_ms from collector_state").get().succeeded_ms);
 db.close();
});
test("FCM carries only a wake hint, disabled by default",async()=>{
 const {wake}=await import("../fcm.mjs");
 await wake({},()=>assert.fail());
 const {generateKeyPairSync}=await import("node:crypto");
 const {privateKey}=generateKeyPairSync("rsa",{modulusLength:2048});
 let calls=0;
 await wake({FCM_ENABLED:"true",FCM_SERVICE_ACCOUNT:JSON.stringify({
  project_id:"sentinel-test",client_email:"test@example.org",
  private_key:privateKey.export({type:"pkcs8",format:"pem"})})},async(url,options)=>{
   assert.equal(options.redirect,'manual');
   if(++calls===1)return Response.json({access_token:"test"});
   const {message}=JSON.parse(options.body);
   assert.deepEqual(message.data,{sync:"1"});assert.equal(message.notification,undefined);
   return Response.json({});
 });
 assert.equal(calls,2);
});

test('one wake for concurrent single and pair restock despite repeated ingest',async()=>{
 const {send,page,db,now}=setup();
 let hints=0;
 const ctx={waitUntil(){hints++;}};
 const push=(active,t)=>send([item("x",active,"Cafe")],t,"xiaocan","a",now+60000,ctx);
 await push(false,0);
 await send([item("w",true,"Cafe")],1,"waimai");
 const start=await page(null,"pair");
 assert.equal(hints,0);
 for(let i=0;i<10;i++)assert.equal((await push(true,2)).status,i===0?201:200);
 await push(true,3);
 assert.equal(hints,1);
 const p=await page(start.cursor,"pair");
 assert.equal(p.events.length,1);
 assert.equal(p.events[0].kind,"restock");
 assert.equal((await page(p.cursor,"pair")).events.length,0);
 db.close();
});
