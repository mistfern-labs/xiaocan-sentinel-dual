package com.xiaocan.sentinel.dual;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.widget.*;
import java.util.*;
import java.text.SimpleDateFormat;
import org.json.*;
import static com.xiaocan.sentinel.dual.CardAdapter.Card;

/** Local evidence only. Never feed old rows back into inventory, alerts or estimates. */
final class RateHistory {
    static final long DAY=86400000L;
    final HomeActivity home;
    final SharedPreferences local;
    String scope="";
    double lat,lng;
    int city;
    volatile int ticket;
    RateHistory(HomeActivity h){
        home=h;
        local=h.getSharedPreferences("recent_rate_rules",0);
    }
    void origin(String place,double a,double b,int code){
        lat=a;lng=b;city=code;
        scope=Long.toString(Rates.stableId(home.p.getString("uid","0")+"/"+place+"/"+code+
                "/"+Math.round(a*100)+"/"+Math.round(b*100)));
        ticket++;
    }
    static String source(Card c){return c.wm?"歪麦":"小蚕";}
    static String rule(Card c){
        return source(c)+" · "+c.rebateText+" · "+c.extraText+"\n"+c.timeText;
    }
    static String id(Card c){return source(c)+"/"+c.key;}
    static JSONArray update(JSONArray previous,String scope,List<Card> cards,long now)throws JSONException{
        Set<String> seen=new HashSet<>();
        JSONArray out=new JSONArray();
        for(Card c:cards){
            if(!c.percent || !seen.add(scope+":"+id(c)))continue;
            out.put(new JSONObject().put("s",scope).put("k",id(c)).put("n",c.name)
                    .put("rule",rule(c)).put("t",now));
            if(out.length()>=1000)break;
        }
        for(int i=0;i<previous.length() && out.length()<1600;i++){
            JSONObject o=previous.optJSONObject(i);
            if(o!=null && now-o.optLong("t")<DAY && seen.add(o.optString("s")+":"+o.optString("k")))out.put(o);
        }
        return out;
    }
    JSONArray read(){return MonitorData.array(local.getString("rates","[]"));}
    void remember(List<Card> cards){
        if(scope.isEmpty() || home instanceof PairActivity)return;
        try{
            JSONArray out=update(read(),scope,cards,System.currentTimeMillis());
            local.edit().putString("rates",out.toString()).apply();
        }catch(JSONException ignored){}
    }
    static List<JSONObject> missing(JSONArray history,String scope,List<Card> cards,long now){
        Set<String> active=new HashSet<>();
        for(Card c:cards)if(c.percent)active.add(id(c));
        List<JSONObject> result=new ArrayList<>();
        for(int i=0;i<history.length();i++){
            JSONObject row=history.optJSONObject(i);
            if(row!=null && scope.equals(row.optString("s")) && now-row.optLong("t")<DAY
                    && !active.contains(row.optString("k")))result.add(row);
        }
        return result;
    }
    void open(){
        LinearLayout box=new LinearLayout(home);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad=home.dp(18);
        box.setPadding(pad,0,pad,0);
        EditText input=new EditText(home);
        input.setHint("输入店名或关键词");
        input.setSingleLine(true);
        input.setText(home.etSearch.getText().toString().trim());
        box.addView(input);
        Button go=new Button(home);
        go.setText("重新查询两路比例返");
        box.addView(go);
        StorePairs.text(box,"近 24 小时 · 当前列表暂未查到\n历史规则不代表可抢。点一条记录重新查询。",13,0xff526d84,8,false);
        List<JSONObject> rows=missing(read(),scope,home.lastCards,System.currentTimeMillis());
        SimpleDateFormat clock=new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA);
        List<String> labels=new ArrayList<>();
        for(JSONObject o:rows)labels.add(o.optString("n")+"  ·  "+clock.format(new Date(o.optLong("t")))+"\n"+o.optString("rule"));
        if(labels.isEmpty())StorePairs.text(box,"暂无缺失记录",14,0xff526d84,12,false);
        ListView list=new ListView(home);
        list.setAdapter(new ArrayAdapter<>(home,android.R.layout.simple_list_item_1,labels));
        box.addView(list,new LinearLayout.LayoutParams(-1,home.dp(285)));
        AlertDialog dialog=new AlertDialog.Builder(home).setTitle("找回比例返").setView(box)
                .setNegativeButton("关闭",null).create();
        go.setOnClickListener(v->{
            String q=input.getText().toString().trim();
            if(q.isEmpty()){input.setError("请填写店名");return;}
            dialog.dismiss();check(q,null);
        });
        list.setOnItemClickListener((parent,v,index,row)->{
            dialog.dismiss();
            check(rows.get(index).optString("n"),new Card());
        });
        dialog.show();

    }
    void check(String name,Card card){
        if(scope.isEmpty()){Toast.makeText(home,"请等待地址定位完成",Toast.LENGTH_SHORT).show();return;}
        int request=++ticket;
        AreaSearch.Point pt=card==null?null:card.sourcePoint;
        double a=pt==null?lat:pt.lat,b=pt==null?lng:pt.lng;
        XcApi api=home.buildApi();
        api.cityCode=pt==null?city:pt.city;
        api.keyword=name;
        api.ratePages=4;
        api.xcPages=6;
        api.fixedPages=0;
        AlertDialog dialog=new AlertDialog.Builder(home).setTitle(name)
            .setMessage("正在核验歪麦和小蚕比例返…").setNegativeButton("关闭",null).create();
        dialog.setOnDismissListener(d->{if(ticket==request)ticket++;});
        dialog.show();
        api.obsolete=()->request!=ticket;
        home.verifyPool.execute(()->{
            try{
                JSONArray rows=api.fetchFeedAll(a,b);
                List<Card> cards=home.buildCards(rows,"");
                StringBuilder result=new StringBuilder();

                for(boolean wm:new boolean[]{true,false}){
                    result.append(wm?"歪麦比例返":"小蚕比例返").append("\n");
                    int count=0;
                    for(Card c:cards){
                        if(c.wm!=wm || !c.percent || !(card==null?c.name.contains(name):c.name.equals(name)))continue;
                        if(count++>=30)break;

                        result.append(c.name).append("\n").append(rule(c)).append(" · ")
                              .append(MonitorData.quotaLabel(c.quota)).append("\n\n");
                    }
                    if(count==0)result.append(api.warning.contains(wm?"歪麦比例返":"小蚕比例返")?
                        "查询未完成，请稍后重试\n\n":"本次暂未查到\n\n");
                }
                result.append(api.warning).append("本次复查不受列表筛选影响。请核对分店、订单资格和平台活动规则。");
                home.main.post(()->{
                    if(request!=ticket || home.isDestroyed() || !dialog.isShowing())return;
                    dialog.setMessage(result.toString());
                });
            }catch(Exception e){
                home.main.post(()->{if(request==ticket && dialog.isShowing())dialog.setMessage("复查失败，请稍后重试");});
            }
        });
    }
}
