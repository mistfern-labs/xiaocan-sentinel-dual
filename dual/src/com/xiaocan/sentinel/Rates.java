package com.xiaocan.sentinel.dual;
import org.json.*;
import java.util.Set;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

final class Rates {
    static String display(int raw) {
        return BigDecimal.valueOf(raw,2).stripTrailingZeros().toPlainString();
    }
    static String label(JSONObject item) {
        int bp=item.optInt("rate_bp");
        return bp>0 && bp<=10000 ? "返"+display(bp)+"%" : "比例待确认";
    }
    static long stableId(String s) {
        long hash=0xcbf29ce484222325L;
        for(byte b:s.getBytes(StandardCharsets.UTF_8))hash=(hash^(b&255))*1099511628211L;
        return hash|Long.MIN_VALUE;
    }
    // Never infer a coordinate from an ambiguous shop name.
    static void resolveLocations(java.util.List<CardAdapter.Card> cards) {
        java.util.Map<String,CardAdapter.Card> known=new java.util.HashMap<>();
        java.util.Set<String> ambiguous=new java.util.HashSet<>();
        for(CardAdapter.Card c:cards){
            if(c.percent || c.platform!=1 || c.poi.isEmpty() || c.shopPoint==null)continue;
            CardAdapter.Card prev=known.put(c.poi,c);
            if(prev!=null && prev.shopPoint.distance(c.shopPoint)>180)ambiguous.add(c.poi);
        }
        for(CardAdapter.Card c:cards){
            if(!c.xcRate || c.shopPoint!=null || ambiguous.contains(c.poi))continue;
            CardAdapter.Card other=known.get(c.poi);
            if(other!=null && c.name.equals(other.name)){
                c.shopPoint=other.shopPoint;
                if(!Float.isFinite(c.meters)){
                    c.meters=other.meters;
                    c.distText=other.distText;
                }
            }
        }
    }
    static void expand(JSONObject shop,Set<Long> seen,JSONArray out)throws JSONException{
        JSONArray plans=shop.optJSONArray("plan_activity_info_list");
        if(plans==null)return;
        String name=shop.optString("name","");
        if(name.trim().isEmpty())return;
        String merchant=shop.optString("wm_poi_id","");
        if(merchant.isEmpty()||merchant.equals("0"))merchant=name;
        for(int i=0;i<plans.length();i++){
            JSONObject plan=plans.optJSONObject(i);
            if(plan==null)continue;
            int bp=plan.optInt("user_ratio",plan.optInt("ratio",0));
            if(bp<=0 || bp>10000)continue;
            int cap=plan.optInt("user_max_commission",plan.optInt("max_commission",0));
            int condition=plan.optInt("rebate_condition",-1);
            int type=plan.optInt("plan_activity_type",0);
            String event=plan.optString("poi_event_id","");
            if(event.isEmpty()||event.equals("0")||event.equals("null"))event="fallback:"+type+":"+bp+":"+cap+":"+i;
            long id=stableId("mt:"+merchant+":"+event);
            if(!seen.add(id))continue;
            JSONObject store=new JSONObject().put("wm_poi_id",shop.optString("wm_poi_id","")).put("name",name).put("icon",shop.optString("picture","")).put("store_platform",1);
            AreaSearch.Point location=AreaSearch.Point.read(shop);
            if(location!=null)store.put("lat",location.lat).put("lng",location.lng);
            JSONObject it=new JSONObject().put("promotion_id",id).put("rate_card",true).put("store",store)
                .put("store_platform",1).put("rate_bp",bp).put("cap_fen",cap)
                .put("rate_cap",cap>0?"最高¥"+display(cap):"上限待确认")
                .put("rate_note",condition==2?"小蚕 · 图文评价":condition==99?"小蚕 · 无需评价":"小蚕 · 核对要求")
                .put("rate_distance",shop.optString("delivery_distance",""))
                .put("left_number",MonitorData.explicitQuota(plan))
                .put("rebate_condition",condition);
            out.put(it);
        }
    }
}
