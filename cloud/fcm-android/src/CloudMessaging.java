package com.xiaocan.sentinel.dual;

import android.content.Context;
import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

public final class CloudMessaging extends FirebaseMessagingService {
    private static Boolean requested;
    public static synchronized void configure(Context context,boolean on) {
        if(FirebaseApp.getApps(context).isEmpty()){
            CloudSync.prefs(context).edit().putString("fcm","缺少 Firebase 项目配置").apply();
            return;
        }
        if(requested!=null && requested==on)return;
        requested=on;
        FirebaseMessaging messaging=FirebaseMessaging.getInstance();
        messaging.setAutoInitEnabled(on);
        (on?messaging.subscribeToTopic("sentinel_sync"):messaging.unsubscribeFromTopic("sentinel_sync"))
            .addOnCompleteListener(task->{
                synchronized(CloudMessaging.class){
                    if(requested==null || requested!=on)return;
                    if(!task.isSuccessful())requested=null;
                    CloudSync.prefs(context).edit().putString("fcm",task.isSuccessful()?
                        (on?"已订阅唤醒":"已关闭"):"订阅变更失败").apply();
                }
            });
    }
    @Override public void onMessageReceived(RemoteMessage message) {
        if ("1".equals(message.getData().get("sync"))) requestCatchUp();
    }
    @Override public void onDeletedMessages() {
        // FCM carries no events. Read all retained changes after the durable cursor.
        requestCatchUp();
    }
    private void requestCatchUp() {
        if (CloudSync.enabled(CloudSync.prefs(this))) CloudSync.enqueueWake(this);
    }
}
