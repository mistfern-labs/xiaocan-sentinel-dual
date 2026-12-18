"""Build-only adapter for the pinned lyrric/xiaochan public listing client."""
import base64, hashlib,json,sys,urllib.request
from pathlib import Path
raw=Path(sys.argv[1]).read_bytes() if len(sys.argv)>1 else base64.b64decode(json.load(urllib.request.urlopen('https://api.github.com/repos/lyrric/xiaochan/git/blobs/f3a87c7b621b4227be3510abba19cc422ba6eea4',timeout=25))['content'])
if hashlib.sha256(raw).hexdigest()!='9caa024a53168b3e6408eef1cc751ab7a63aab46bbfb3b5f8cf44ba161cef2bd':raise ValueError('Unexpected upstream revision')
lines=raw.decode().splitlines()
def use(a,b):
 return '\n'.join(x for x in lines[a:b+1] if not x.strip().startswith(('log.','//')))+'\n'
s="""package com.xiaocan.sentinel.dual;
import org.json.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;
import java.security.*;
import java.security.spec.*;
import okhttp3.*;
final class WmTransport {
 static final OkHttpClient client=new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).callTimeout(12,java.util.concurrent.TimeUnit.SECONDS).build();
 static Response post(String url,String body,Map<String,String> headers)throws Exception{
  Request.Builder b=new Request.Builder().url(url).post(RequestBody.create(body,MediaType.parse("application/json; charset=utf-8")));
  for(Map.Entry<String,String> entry:headers.entrySet())b.header(entry.getKey(),entry.getValue());
  return client.newCall(b.build()).execute();
 }
 static synchronized JSONObject page(String city,double lat,double lng,Object cursor)throws Exception{
  return page(city,lat,lng,cursor,"");
 }
 static synchronized JSONObject page(String city,double lat,double lng,Object cursor,String keyword)throws Exception{
  try{return getShopList("",city,Double.toString(lng),Double.toString(lat),cursor,keyword);}
  catch(Exception e){publicKey=privateKey=null;throw new java.io.IOException("Listing unavailable");}
 }
"""+use(50,65)+use(83,95)+"""
 try(Response response=post(CONFIG_URL,requestBody,headers)){
 if(!response.isSuccessful())throw new java.io.IOException();
 String resBody=response.body().string();
"""+use(110,122)+"""
 }}
"""+use(158,159)+"""
 if(publicKey==null||privateKey==null)fetchKeys("",city);
"""+use(164,175)+"}\n"+use(187,208)+use(216,217)+"""
 try(Response response=post(SHOP_LIST_URL,encryptedBody,headers)){
 if(!response.isSuccessful())throw new java.io.IOException();
 String raw=response.body().string(), k=response.header("encrypt-key");
 JSONObject root=new JSONObject(k==null||k.isEmpty()?raw:decryptRes(raw,k));
 if(root.optInt("code")!=200)throw new java.io.IOException();
 return root.getJSONObject("data");
 }}
"""+use(251,255)+use(262,274)+use(277,278)+use(283,295)+use(398,479)+"}\n"
s=s.replace('WmPageVO','JSONObject').replace('JSONObject.parseObject','new JSONObject').replace('getIntValue','getInt').replace('BusinessException','IllegalStateException').replace('toJSONString()','toString()').replace('URLUtil.encode','android.net.Uri.encode').replace('new int[]{1, 2, 3}','new JSONArray().put(1).put(2).put(3)').replace('Math.random()', 'RNG.nextDouble()').replace('final class WmTransport {','final class WmTransport {\n static final SecureRandom RNG=new SecureRandom();')
for part in ['String token, String city) {','Object scrollPageData, String name) {','String encryptedBody, Map<String, String> headers) {']:s=s.replace(part,part[:-1]+'throws Exception {')
out=Path(__file__).resolve().parent.parent/'dualbuild/gen/WmTransport.java'
out.parent.mkdir(parents=True,exist_ok=True)
out.write_text(s,encoding='utf8')
