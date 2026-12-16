// Pipe into CloudJournalTest --stream. Test-only local DB. No remote access.
import {setup,item} from './fixture.mjs';
import assert from 'node:assert/strict';
const {send,page,db}=setup();
const read=async after => {
 const data=await page(after,"pair");
 console.log(JSON.stringify(data));
 return data.cursor;
};
await send([item('x',true,'Cafe')],0);
await send([item('w',true,'Cafe')],1,'waimai');
const baseline=await read(null);
await send([item('w',false,'Cafe')],2,'waimai');
await send([item('w',true,'Cafe')],3,'waimai');
assert.equal((await send([item('w',true,'Cafe')],3,'waimai')).status,200);
const latest=await read(baseline);
await read(latest);
db.close();
