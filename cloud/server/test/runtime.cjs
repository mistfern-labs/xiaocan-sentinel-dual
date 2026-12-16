// Local only. No outbound requests. Load Miniflare and Wrangler from the development installation.
const {Miniflare,Response,convertV4MiniflareOptions}=require('miniflare');
const {unstable_splitSqlQuery}=require('wrangler');
const {readFileSync}=require('node:fs');
const {randomBytes,generateKeyPairSync}=require('node:crypto');
const assert=require('node:assert/strict');
const root=require('node:path').resolve(__dirname,'..');
const secret=()=>randomBytes(32).toString('hex');

exports.start=async function(){
 const read=secret(),write=secret();
 const {privateKey}=generateKeyPairSync('rsa',{modulusLength:2048});
 const messages=[];
 const mf=new Miniflare(await (convertV4MiniflareOptions??(v=>v))({
  host:'127.0.0.1',workers:[{name:'receiver',modulesRoot:root,modules:[{
   type:'ESModule',path:root+'/harness.mjs',contents:`
    import receiver from './cloudflare.mjs';
    export default {async fetch(request,env){
      const tasks=[];
      const response=await receiver.fetch(request,env,{waitUntil:p=>tasks.push(p)});
      await Promise.all(tasks);
      return response;
    }};`
  },...['cloudflare','events','worker','fcm'].map(n=>({type:'ESModule',path:root+'/'+n+'.mjs'}))],
  compatibilityDate:'2025-09-01',d1Databases:['DB'],
  bindings:{READ_TOKEN:read,INGEST_TOKEN:write,ENABLE_HTTP_INGEST:'true',FCM_ENABLED:'true',
   FCM_SERVICE_ACCOUNT:JSON.stringify({project_id:'local-replay',client_email:'test@example.org',
     private_key:privateKey.export({type:'pkcs8',format:'pem'})})},
  outboundService:async req=>{
   if(req.url==='https://oauth2.googleapis.com/token')return Response.json({access_token:'local-only'});
   assert.equal(req.url,'https://fcm.googleapis.com/v1/projects/local-replay/messages:send');
   const {message}=await req.json();
   assert.deepEqual(message.data,{sync:'1'});
   assert.equal(message.notification,undefined);
   messages.push(message);
   return Response.json({name:'local'});
  }
 }]}));
 try {
  const db=await mf.getD1Database('DB');
  for(const name of ['0001_snapshots','0002_events']){
   const sql=readFileSync(root+'/migrations/'+name+'.sql','utf8');
   await db.batch(unstable_splitSqlQuery(sql).map(s=>db.prepare(s)));
  }
  const now=Date.now();
  const send=async(cards,offset,source,area,expiresAt)=>{
   const head=()=>db.prepare('SELECT coalesce(max(seq),0) AS n FROM events').first('n');
   const previous=await head(), sent=messages.length;
   const r=await mf.dispatchFetch('https://local.invalid/v1/snapshots',{method:'POST',
    headers:{Authorization:'Bearer '+write,'Content-Type':'application/json'},
    body:JSON.stringify({source,area,observedAt:now+offset,expiresAt,complete:true,cards})});

   await r.arrayBuffer();
   assert.equal(messages.length-sent,(await head())>previous?1:0,'one hint per changed batch');
   return r;
  };
  const page=async(after,source,area)=>{
   const r=await mf.dispatchFetch('https://local.invalid/v1/events?area='+area+'&source='+source+
    (after===null?'':'&after='+after),{headers:{Authorization:'Bearer '+read}});
   assert.equal(r.status,200);
   return r.json();
  };
  return {send,page,now,messages,close:()=>mf.dispose()};
 } catch(e){await mf.dispose();throw e}
};
