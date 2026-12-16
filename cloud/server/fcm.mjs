// Private Firebase project. Data-only hint; no locations, names, IDs or credentials in push data.
const encode = bytes => btoa(String.fromCharCode(...bytes)).replaceAll("+","-").replaceAll("/","_").replace(/=+$/,"");
const bytes = text => new TextEncoder().encode(text);
const part = value => encode(bytes(JSON.stringify(value)));
const oauth = "https://oauth2.googleapis.com/token";

export async function wake(env, send=fetch) {
  if (env.FCM_ENABLED !== "true") return;
  const {project_id,client_email,private_key} = JSON.parse(env.FCM_SERVICE_ACCOUNT);
  if (!/^[a-z][a-z0-9-]{4,28}[a-z0-9]$/.test(project_id)) throw Error("FCM_CONFIG");
  const now = Math.floor(Date.now()/1000);
  const body = part({alg:"RS256",typ:"JWT"})+"."+part({
    iss:client_email,scope:"https://www.googleapis.com/auth/firebase.messaging",
    aud:oauth,iat:now,exp:now+900
  });
  const der = Uint8Array.from(atob(private_key.replace(/-----[^-]+-----|\s/g,"")), c=>c.charCodeAt(0));
  const key = await crypto.subtle.importKey("pkcs8",der,{name:"RSASSA-PKCS1-v1_5",hash:"SHA-256"},false,["sign"]);
  const signed = encode(new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5",key,bytes(body))));
  const token = await send(oauth,{method:"POST",redirect:"manual",signal:AbortSignal.timeout(8000),
    body:new URLSearchParams({grant_type:"urn:ietf:params:oauth:grant-type:jwt-bearer",assertion:body+"."+signed})});
  if (!token.ok) throw Error("FCM_AUTH");
  const {access_token} = await token.json();
  if (!access_token) throw Error("FCM_TOKEN");
  const response = await send("https://fcm.googleapis.com/v1/projects/"+project_id+"/messages:send",{
    method:"POST",redirect:"manual",signal:AbortSignal.timeout(8000),
    headers:{"Content-Type":"application/json",Authorization:"Bearer "+access_token},
    body:JSON.stringify({message:{topic:"sentinel_sync",data:{sync:"1"},
      android:{priority:"NORMAL",ttl:"300s",collapse_key:"sentinel_sync"}}})
  });
  if (!response.ok) throw Error("FCM_SEND");
}
