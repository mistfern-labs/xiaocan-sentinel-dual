package com.xiaocan.sentinel.dual;

import org.json.*;
import java.util.*;
import com.xiaocan.sentinel.dual.CardAdapter.Card;

public class SourceTest {
    static Card rate(boolean wm,long key){
        Card c=new Card();
        c.key=key;c.percent=true;c.wm=wm;c.xcRate=!wm;c.name="测试炸鸡（甲店）";
        c.platform=1;c.quota=5;c.bp=3500;c.rebateText="返35%";c.extraText="最高¥10";c.timeText="需核对";
        return c;
    }
    public static void main(String[] args)throws Exception{
        Card wm=rate(true,1),xc=rate(false,2);
        Card f=new Card();
        f.name=wm.name;f.threshold=2000;f.rebateVal=1500;f.quota=1;f.platform=1;
        StorePairs.Group group=StorePairs.find(Arrays.asList(f,wm,xc)).get(0);
        assert group.rates.size()==2;
        assert group.select(false,false,false,false);
        assert group.bestAvailable(2000)==-200;
        assert group.bestNet==-200;
        assert group.eligibleNet(f,xc,2000)==-200;
        assert StorePairs.Group.net(f,xc)==-200;
        assert group.select(false,true,false,false);
        assert group.accepts(f,xc);
        StorePairs.Group alt=StorePairs.find(Arrays.asList(f,xc)).get(0);
        assert alt.select(false,true,false,false);
        assert alt.select(true,false,false,false);
        assert alt.select(false,false,false,false);
        xc.bp=4500;
        assert group.bestAvailable(2000)==-400;
        assert group.bestAvailable(1999)==Long.MAX_VALUE;
        xc.cap=600;
        assert group.bestAvailable(2000)==-200;
        wm.quota=0;
        assert group.bestAvailable(2000)==-100;
        xc.quota=0;
        assert !alt.select(true,false,false,false);
        assert group.bestAvailable(2000)==Long.MAX_VALUE;
        wm.quota=xc.quota=5;xc.bp=3500;xc.cap=0;
        assert WmRule.normalRebate("16.50","1.50")==1500;
        assert WmRule.normalRebate("16.50","")==1650;
        assert WmRule.normalRebate("16.50","-1")==0;
        f.wm=true;f.poi="wm:1";xc.poi="2";
        assert StorePairs.find(Arrays.asList(f,xc)).get(0).bestAvailable(2000)==-200;
        assert StorePairs.find(Arrays.asList(f,wm)).get(0).bestAvailable(2000)==-200;
        f.wm=false;
        f.poi="a";xc.poi="b";
        assert StorePairs.find(Arrays.asList(f,xc)).isEmpty();
        JSONArray old=RateHistory.update(new JSONArray(),"A",Arrays.asList(f,wm,xc),1000);
        assert old.length()==2;
        JSONArray now=RateHistory.update(old,"A",Arrays.asList(f,xc),2000);
        assert now.length()==2;
        assert RateHistory.missing(now,"A",Arrays.asList(xc),2001).size()==1;
        assert RateHistory.missing(now,"B",Arrays.asList(xc),2001).isEmpty();
        assert RateHistory.missing(now,"A",Arrays.asList(wm,xc),2001).isEmpty();
        assert RateHistory.missing(now,"A",Arrays.asList(xc),1000+RateHistory.DAY).isEmpty();
        JSONObject plan=new JSONObject().put("user_ratio",2940).put("media_ratio",7000)
            .put("user_max_commission",1400).put("inventory",25).put("poi_event_id","999");
        JSONObject shop=new JSONObject().put("wm_poi_id","123").put("name",xc.name)
            .put("plan_activity_info_list",new JSONArray().put(plan));
        JSONArray items=new JSONArray();Set<Long> ids=new HashSet<>();
        Rates.expand(shop,ids,items); Rates.expand(shop,ids,items);
        assert items.length()==1 && items.getJSONObject(0).getInt("rate_bp")==2940;
        assert items.getJSONObject(0).getInt("cap_fen")==1400;
        assert MonitorData.quota(items.getJSONObject(0))==25;
        assert items.getJSONObject(0).getLong("promotion_id")!=Rates.stableId("wm:123:999");
        System.out.println("PASS source attribution, no double counting, ambiguity, history and expiry");
    }
}
