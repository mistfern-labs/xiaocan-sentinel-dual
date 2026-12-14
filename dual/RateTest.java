package com.xiaocan.sentinel.dual;
import java.util.HashSet;
import org.json.*;
public class RateTest {
 static void expect(boolean value){if(!value)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
   JSONObject shop=new JSONObject().put("source",5).put("name","Test").put("wm_poi_id","ABC");
   JSONArray list=new JSONArray();
   list.put(new JSONObject().put("ratio",3450).put("max_commission",1205).put("rebate_condition",99).put("inventory",5).put("plan_activity_type",1).put("poi_event_id","901"));
   list.put(new JSONObject().put("ratio",3900).put("inventory",0).put("plan_activity_type",2).put("poi_event_id","902"));
   shop.put("plan_activity_info_list",list);
   HashSet<Long> seen=new HashSet<>();seen.add(901L);
   JSONArray results=new JSONArray();
   Rates.expand(shop,seen,results);Rates.expand(shop,seen,results);
   expect(results.length()==2);
   JSONObject a=results.getJSONObject(0),b=results.getJSONObject(1);
   expect(a.getLong("promotion_id")<0 && a.getLong("promotion_id")!=b.getLong("promotion_id"));
   expect(Rates.label(a).equals("返34.5%") && a.getString("rate_cap").equals("最高¥12.05"));
   expect(a.getInt("rebate_condition")==99 && a.getInt("left_number")==5);
   expect(b.getInt("left_number")==0 && b.getString("rate_cap").equals("上限待确认"));
   list.put(new JSONObject().put("ratio",5000));
   Rates.expand(shop,seen,results);expect(results.length()==3 && results.getJSONObject(2).getInt("left_number")==-1);
   System.out.println("PASS rate, cap, quota, eligibility, duplicate pages and ID isolation");
 }
}
