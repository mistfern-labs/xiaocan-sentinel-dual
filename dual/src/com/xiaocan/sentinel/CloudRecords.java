package com.xiaocan.sentinel.dual;

import android.app.Activity;
import android.os.Bundle;
import android.content.*;
import android.widget.*;
import java.util.*;
import java.text.SimpleDateFormat;
import org.json.*;

public final class CloudRecords extends Activity {
    static String time(long value) {
        return value<=0?"—":new SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA).format(new Date(value));
    }
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        SharedPreferences config=CloudSync.prefs(this);
        ScrollView scroll=new ScrollView(this);
        LinearLayout box=new LinearLayout(this);box.setOrientation(1);
        int pad=StorePairs.dp(this,18);box.setPadding(pad,pad,pad,pad);
        scroll.addView(box);setContentView(scroll);
        StorePairs.text(box,"‹ 返回",16,0xff075b99,8,true).setOnClickListener(v->finish());
        String source=config.getString("source","");
        StorePairs.text(box,"云端记录 · "+CloudNotice.label(source)+" · "+config.getString("area",""),19,0xff103e65,18,true);
        long seq=getIntent().getLongExtra("seq",-1);
        boolean found=false;
        try {
            JSONObject journal=new JSONObject(config.getString("journal","{}"));
            JSONArray history=journal.optJSONArray("history");
            if(config.getBoolean("gap",false)) StorePairs.text(box,"离线记录曾超出保留期，历史不完整",14,0xff995000,10,false);
            JSONArray snapshots=journal.optJSONArray("snapshots");
            for(int i=0;snapshots!=null && i<snapshots.length();i++){
                JSONObject row=snapshots.getJSONObject(i);
                StorePairs.text(box,CloudNotice.label(row.getString("source"))+" 观测 "+time(row.getLong("observedAt"))
                        +" · "+(row.getLong("expiresAt")<=System.currentTimeMillis()?"已过期":"有效至 "+time(row.getLong("expiresAt"))),13,0xff365e80,8,false);
            }
            for(int i=history==null?-1:history.length()-1;i>=0;i--){
                JSONObject e=history.getJSONObject(i);
                if(seq>=0 && (seq!=e.getLong("seq") || !config.getString("instance","").equals(getIntent().getStringExtra("instance"))))continue;
                found=true;
                String name=e.isNull("name")?"历史活动":e.getString("name");
                StorePairs.text(box,name+("new".equals(e.getString("kind"))?" · 上架":" · 补货"),16,0xff103e65,18,true);
                StorePairs.text(box,"观测 "+time(e.getLong("observed"))+"   入库 "+time(e.getLong("committed"))
                        +"\n同步 "+time(e.getLong("received"))+"   提交通知 "+time(e.optLong("posted"))
                        +"\n历史记录，实际名额以平台为准",12,0xff365e80,6,false);
                if(seq>=0 && "pair".equals(source) && !e.isNull("name") && e.getLong("expires")>System.currentTimeMillis()){
                    StorePairs.text(box,"按完整店名查询本地双返 ›",15,0xff075b99,18,true).setOnClickListener(v->
                            startActivity(new Intent(this,PairActivity.class).putExtra("show_pairs",true)
                                .putExtra("pair_scope",config.getString("scope","")).putExtra("pair_key","shop:"+name)));
                }
            }
        } catch(Exception invalid) { StorePairs.text(box,"记录无法读取",14,0xff995000,12,false); }
        if(seq>=0 && found) StorePairs.text(box,"查看此区域全部记录 ›",14,0xff075b99,18,true)
                .setOnClickListener(v->startActivity(new Intent(this,CloudRecords.class)));
        if(!found)StorePairs.text(box,seq<0?"暂时没有变化记录":"记录已过期或已切换订阅",14,0xff365e80,18,false);
    }
}
