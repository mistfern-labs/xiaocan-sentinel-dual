package com.xiaocan.sentinel.dual;

import android.app.*;
import android.content.*;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.*;

final class CloudNotice {
    static String label(String source){
        return "pair".equals(source)?"双返候选":"xiaocan".equals(source)?"小蚕":"歪麦";
    }
    static boolean quiet(SharedPreferences p,long time) {
        return p.getBoolean("quiet_enabled",true) && PollService.quietAt(
                p.getString("quiet_start","02:00"),p.getString("quiet_end","07:30"),
                new SimpleDateFormat("HH:mm",Locale.ROOT).format(new Date(time)));
    }
    static void post(Context c,String source,JSONObject e) throws Exception {
        SharedPreferences p=CloudSync.local(c), config=CloudSync.prefs(c);
        boolean pair="pair".equals(source), restock="restock".equals(e.getString("kind"));
        boolean priority=pair && p.getBoolean(restock?"pair_restock_priority":"pair_priority",false);
        if(pair && !priority && !p.getBoolean(restock?"pair_restock":"pair_new",false))return;
        if(quiet(p,System.currentTimeMillis()) || quiet(p,e.getLong("observed")))return;
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        if(!nm.areNotificationsEnabled()) return;
        String channel="cloud_changes";
        if(priority) {
            PollService.createPairChannel(nm);
            channel=restock?PollService.CH_RESTOCK_PRIORITY:PollService.CH_PAIR_PRIORITY;
        } else nm.createNotificationChannel(new NotificationChannel(channel,"云端变化",NotificationManager.IMPORTANCE_DEFAULT));
        if(nm.getNotificationChannel(channel).getImportance()==NotificationManager.IMPORTANCE_NONE)return;
        String tag="cloud."+config.getString("instance","")+"."+e.getLong("seq");
        String title=label(source)+(restock?"补货":"上架")+" · "+e.getString("name");
        String text=config.getString("area","")+" · "+CloudRecords.time(e.getLong("observed"))+" 观测，当前状态请核对";
        Intent open=new Intent(c,CloudRecords.class).setAction(tag)
                .putExtra("seq",e.getLong("seq")).putExtra("instance",config.getString("instance",""));
        Notification n=new Notification.Builder(c,channel).setSmallIcon(R.drawable.ic_app)
                .setContentTitle(title).setContentText(text).setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(c,0,open,PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true).build();
        nm.notify(tag,1840,n);
        e.put("posted",System.currentTimeMillis());
        MonitorData.push(p,CloudRecords.time(System.currentTimeMillis())+" · 云端 "+title);
    }
}
