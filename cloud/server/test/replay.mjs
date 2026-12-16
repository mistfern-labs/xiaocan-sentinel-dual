// Read two local, minimized observations via stdin. Output is for CloudJournalTest only.
// An observed subset is not a complete feed. Test only IDs present in BOTH rounds.
import {readFileSync} from 'node:fs';
import {setup} from './fixture.mjs';
import assert from 'node:assert/strict';

const rounds=JSON.parse(readFileSync(0,'utf8').trim());
assert.equal(rounds.length,2);
const [a,b]=rounds;
assert(Number.isSafeInteger(a.at)&&Number.isSafeInteger(b.at)&&a.at<b.at&&b.at<=Date.now());
const index=round=> {
  const map=new Map();
  for(const {source,id,name,active} of round.rows) {
    assert(['xiaocan','waimai'].includes(source)&&typeof id==='string');
    const key=source+':'+id;
    assert(!map.has(key));
    map.set(key,{source,id,name,active});
  }
  return map;
};
const first=index(a), second=index(b);
const common=[...first.keys()].filter(k=>second.has(k)&&first.get(k).name===second.get(k).name);
assert(common.length>0);
let expected=0, wakes=0;
const runtime=process.argv.includes('--runtime')?await (await import('./runtime.cjs')).start():null;
try {
const groups=new Map();
for (const k of common) {
  const name=first.get(k).name;
  if(!groups.has(name))groups.set(name,[]);
  groups.get(name).push(k);
}
const batches=[[]];
for (const group of groups.values()) {
  assert(group.length<=250);
  if(batches.at(-1).length+group.length>250)batches.push([]);
  batches.at(-1).push(...group);
}
for(const keys of batches) {
  const {send,page,db,now}=runtime??setup();
  const area='a'+batches.indexOf(keys);
  const sources=['xiaocan','waimai'];
  const scopes=[...sources,'pair'];
  const context={waitUntil(){wakes++}};
  const count=()=>runtime?runtime.messages.length:wakes;
  async function ingest(map,at) {
    for(const source of sources) {
      const cards=keys.map(k=>map.get(k)).filter(r=>r.source===source)
        .map(({id,name,active})=>({id,name,active,platform:'meituan'}));
      const push=()=>send(cards,at-now,source,area,now+600000,context);
      assert.equal((await push()).status,201);
      const before=count();
      assert.equal((await push()).status,200);
      assert.equal(count(),before);
    }
  }
  await ingest(first,a.at);
  const baselines=await Promise.all(scopes.map(s=>page(null,s,area)));
  await ingest(second,b.at);
  for(const base of baselines) {
    assert(Array.isArray(base.baseline));
    const pages=[base];
    let p=base;
    do {
      p=await page(p.cursor,base.source,area);
      assert(Array.isArray(p.events));
      pages.push(p);
      expected+=p.events.filter(e=>e.live===1).length;
    } while(p.more);
    const retry=await page(p.cursor,base.source,area);
    assert.equal(retry.events.length,0);
    console.log(JSON.stringify([...pages,retry]));
  }
  db?.close();
}
const restocks=common.filter(k=>first.get(k).active===false&&second.get(k).active===true).length;
if(runtime){
  wakes=runtime.messages.length;
  if(expected>0)assert(wakes>0);
}
console.error(JSON.stringify({common:common.length,restocks,expected,wakes}));
} finally { await runtime?.close(); }
