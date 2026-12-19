package com.xiaocan.sentinel.dual;
import android.app.AlertDialog;
import android.widget.*;
import org.json.*;
import java.util.*;
final class WmFeed {
 final android.content.Context context;
 WmFeed(android.content.Context context){this.context=context;}
 String cityFor(double lat,double lng)throws Exception{
    java.util.concurrent.ArrayBlockingQueue<String> city=new java.util.concurrent.ArrayBlockingQueue<>(1);
    CityResolver.city(context,lat,lng,c->city.offer(c==null?"":c));
    String name=city.poll(4,java.util.concurrent.TimeUnit.SECONDS);
    if(name!=null&&!name.isEmpty())return name;
    return "";
 }
 void load(double lat,double lng,Set<Long> ids,JSONArray out)throws Exception{
  loadPages(lat,lng,ids,out,12,null);
 }
 void loadPages(double lat,double lng,Set<Long> ids,JSONArray out,int pages,XcApi owner)throws Exception{
  loadCity(cityFor(lat,lng),lat,lng,ids,out,pages,owner);
 }
 void loadCity(String city,double lat,double lng,Set<Long> ids,JSONArray out,int pages,XcApi owner)throws Exception{
  String keyword=owner==null?"":owner.keyword;
  Set<String> seen=new HashSet<>();
  Object cursor=JSONObject.NULL;
  for(int i=0;i<pages;i++){
   if(owner!=null)owner.beforePage();
   JSONObject data=WmTransport.page(city,lat,lng,cursor,keyword);
   JSONArray rows=data.getJSONArray("data");
   for(int j=0;j<rows.length();j++){
    JSONObject shop=rows.optJSONObject(j);
    if(shop==null)continue;
    JSONArray plans=shop.optJSONArray("overbearfoodList");
    if(plans==null)continue;
    for(int k=0;k<plans.length();k++){
     JSONObject sku=plans.optJSONObject(k);
     if(sku!=null)add(shop,sku,ids,out);
    }
   }
   if(owner!=null){
    owner.wmRead++;
    if(i==0 || i==3 || i==7)owner.emit(out);
   }
   if(rows.length()==0||!data.optBoolean("hasMore",true)||data.isNull("scrollPageData"))break;
   cursor=data.get("scrollPageData");
   if(!seen.add(cursor.toString()))break;
  }
 }
 static String val(JSONObject o,String k){return o.isNull(k)?"":o.optString(k,"").trim();}
 static void add(JSONObject o,JSONObject sku,Set<Long> ids,JSONArray out)throws Exception{
  int bp=WmRule.ratio(val(sku,"takeawayPlatform"),val(sku,"meituanRatio"));
  String name=o.opt("shopName") instanceof String ? o.optString("shopName") : "",uid=val(o,"id"),icon=val(o,"logoAddress");
  int type=o.optInt("shopPlatformType");
  boolean fixed=type==1||type==3;
  if(!"meituan".equals(val(sku,"takeawayPlatform"))||name.trim().isEmpty()||(!fixed&&(type!=2||bp==0)))return;
  JSONObject grade=sku.optJSONObject("maxGradeRebate");
  int threshold=0,rebate=0;
  if(fixed){
   if(grade==null)return;
   threshold=WmRule.hundredths(val(grade,"fullMoney"));
   rebate=WmRule.normalRebate(val(grade,"rebateMoney"),val(sku,"vipCompensationMoney"));
   if(threshold<=0||rebate<=0)return;
  }
  int quota = MonitorData.explicitQuota(sku);
  JSONArray plans = o.optJSONArray("overbearfoodList");
  if (quota < 0 && plans != null && plans.length() == 1) quota = MonitorData.explicitQuota(o);
  int cap=WmRule.hundredths(val(sku,"maxReturnMoney"));
  String time=val(sku,"releaseTimeQuantum");
  String rule=switch(val(sku,"mealType")){
   case "overbear_food_no_evaluate","return_money_food" -> "无需评价";
   case "overbear_food_evaluate","overbear_food_picture_evaluate" -> "需品鉴意见";
   case "overbear_food_star_picture" -> "需星级带图";
   case "overbear_food_star_word" -> "需星级文字";
   case "overbear_food_word_picture" -> "需文字带图";
   default -> "核对要求";
  };
  long id=fixed?Rates.stableId("wm-fixed:"+Arrays.asList(uid,name,val(sku,"id"),threshold,rebate,rule,time)):Rates.stableId("wm:"+Arrays.asList(uid,name,val(sku,"id"),bp,cap,rule,time));
  if(!ids.add(id))return;
  JSONObject st=new JSONObject().put("name",name).put("store_platform",1).put("icon",icon.startsWith("https://")?icon:"").put("wm_poi_id",uid.isEmpty()?"":"wm:"+uid);
  AreaSearch.Point point=AreaSearch.Point.read(o);
  if(point!=null)st.put("lat",point.lat).put("lng",point.lng);
  if(fixed){
   out.put(new JSONObject().put("promotion_id",id).put("store",st).put("store_platform",1).put("waimai",true)
    .put("order_money",threshold).put("user_rebate",rebate).put("left_number",quota)
    .put("rebate_condition","无需评价".equals(rule)?99:0).put("rate_distance",val(o,"distance"))
    .put("rate_note","歪麦 · "+rule+" "+time));
   return;
  }
  out.put(new JSONObject().put("promotion_id",id).put("store",st).put("store_platform",1).put("rate_card",true).put("waimai",true)
   .put("rebate_condition", "无需评价".equals(rule) ? 99 : 0)
   .put("rate_bp",bp).put("cap_fen",cap).put("rate_cap",cap>0?"最高¥"+Rates.display(cap):"上限待确认")
   .put("rate_distance",val(o,"distance")).put("left_number",quota)
   .put("rate_note","歪麦 · "+(rule.isEmpty()?"核对要求":rule)+" "+time));
 }
}
