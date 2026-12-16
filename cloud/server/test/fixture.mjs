

import {DatabaseSync} from 'node:sqlite';
import {readFileSync} from 'node:fs';
import {randomBytes} from 'node:crypto';
import {publicFetch,privateIngestFetch} from '../worker.mjs';


export function setup(){
 const db = new DatabaseSync(':memory:');
 for(const file of ['0001_snapshots','0002_events'])
  db.exec(readFileSync(new URL('../migrations/'+file+'.sql',import.meta.url),'utf8'));
 const env={READ_TOKEN:randomBytes(32).toString('hex'),INGEST_TOKEN:randomBytes(32).toString('hex'),
 DB:{prepare(sql){return {bind(...args){return ()=>{
   const params=Object.fromEntries(args.map((v,i)=>['?'+(i+1),v]));
   const st=db.prepare(sql);
   if(st.columns().length)return {success:true,results:st.all(params)};
   return {success:true,meta:st.run(params)};
 }}}},batch(ops){
  db.exec("BEGIN");try{const r=ops.map(op=>op());db.exec("COMMIT");return r}
  catch(e){db.exec("ROLLBACK");throw e}
 }}};
 const now=Date.now()-1000;
 const send=(cards,i,source="xiaocan",area="a",expiresAt=now+60000,ctx)=>privateIngestFetch(
  new Request('https://example.org/v1/snapshots',{method:"POST",
   headers:{Authorization:"Bearer "+env.INGEST_TOKEN,"Content-Type":"application/json"},
   body:JSON.stringify({area,source,observedAt:now+i,expiresAt,complete:true,cards})}),env,ctx);
 const page=async (after,source="xiaocan",area="a")=>{
  const r=await publicFetch(new Request('https://example.org/v1/events?area='+area+'&source='+source+
    (after==null?'':'&after='+after),{headers:{Authorization:"Bearer "+env.READ_TOKEN}}),env);
  return r.json();
 };
 return {db,env,send,page,now};
}
export const item=(id,active,name=id)=>({id,name,active,platform:'meituan'});
