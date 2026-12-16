package com.xiaocan.sentinel.dual;

import android.app.*;
import android.content.*;
import android.widget.*;
import android.text.InputType;
import java.util.UUID;
import com.xiaocan.sentinel.cloud.SnapshotClient;

final class CloudPanel {
    static LinearLayout create(SettingsActivity host) {
        SharedPreferences p=CloudSync.prefs(host);
        LinearLayout box=new LinearLayout(host);box.setOrientation(1);
        RelayPanel.add(host,box);
        box.addView(host.secTitle("云端监视与本机通知"));
        Switch toggle=new Switch(host);toggle.setText("云同步");
        boolean relayActive=DeviceRelay.role(host)!=0;
        toggle.setChecked(p.getBoolean("enabled",true) && !relayActive);
        toggle.setEnabled(!relayActive);
        box.addView(toggle);
        TextView status=StorePairs.text(box,"",13,0xff365e80,8,false);
        Runnable refresh=()->status.setText(!toggle.isChecked()?"已关闭":!p.contains("secret")?
                "未配置授权服务，当前没有云端监视":CloudNotice.label(p.getString("source",""))+
                " · "+p.getString("area","")+" · "+p.getString("status","待同步")+
                "\n上次同步 "+CloudRecords.time(p.getLong("last",0))+
                "\nFCM "+p.getString("fcm","未配置")+
                (p.getBoolean("gap",false)?" · 历史存在缺口":"")+
                (p.getBoolean("jobError",false)?" · 后台调度不可用":""));
        refresh.run();
        SharedPreferences.OnSharedPreferenceChangeListener listener=(sp,k)->refresh.run();
        status.setTag(listener);
        status.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(android.view.View v){p.registerOnSharedPreferenceChangeListener(listener);refresh.run();}
            public void onViewDetachedFromWindow(android.view.View v){p.unregisterOnSharedPreferenceChangeListener(listener);}
        });
        toggle.setOnCheckedChangeListener((button,on)->{
            if(on && DeviceRelay.role(host)!=0){
                host.toast("请先关闭双机接力");
                toggle.setChecked(false);
                return;
            }
            synchronized(CloudSync.class){
                CloudSync.invalidate();
                p.edit().putBoolean("enabled",on).remove("journal").remove("last").remove("ready")
                        .remove("gap").remove("status").putString("instance",UUID.randomUUID().toString()).apply();
            }
            if(!on)CloudSync.messaging(host,false);
            CloudSync.resume(host);
            refresh.run();
        });
        StorePairs.text(box,"配置私有服务与区域  ›",14,0xff075b99,16,true).setOnClickListener(v->configure(host,p));
        StorePairs.text(box,"立即同步并检查权限  ›",14,0xff075b99,16,true).setOnClickListener(v->{
            if(!CloudSync.enabled(p)){host.toast("请先配置并开启云同步");return;}
            if(android.os.Build.VERSION.SDK_INT>=33 && host.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=0)
                host.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},73);
            CloudSync.resume(host);
            host.toast("已请求同步，请查看上次同步时间");
        });
        StorePairs.text(box,"云端变化记录  ›",14,0xff075b99,16,true).setOnClickListener(v->
                host.startActivity(new Intent(host,CloudRecords.class)));
        StorePairs.text(box,"云同步与双机接力不能同时使用。关闭或重新配置会清空本机云记录。双返沿用上架与补货开关，单源接管绑定地址该来源的上新和补货，保留本地开抢预告。",12,0xff506f88,12,false);
        return box;
    }

    static void configure(SettingsActivity host,SharedPreferences p) {
        LinearLayout box=new LinearLayout(host);box.setOrientation(1);
        int pad=StorePairs.dp(host,16);box.setPadding(pad,pad,pad,pad);
        EditText origin=new EditText(host),area=new EditText(host),token=new EditText(host);
        origin.setHint("https://私有服务域名");origin.setText(p.getString("origin",""));
        area.setHint("授权区域代码");area.setText(p.getString("area",""));
        token.setHint("只读令牌，重新配置时需重填");
        token.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setSaveEnabled(false);
        for(EditText field:new EditText[]{origin,area,token}){field.setSingleLine();box.addView(field);}
        Spinner sources=new Spinner(host);
        String[] values={"pair","xiaocan","waimai"};
        sources.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,
                new String[]{"美团双返","小蚕单源","歪麦单源"}));
        sources.setSelection(Math.max(0,java.util.Arrays.asList(values).indexOf(p.getString("source","pair"))));
        box.addView(sources);
        StorePairs.text(box,"将此区域绑定到当前收餐地址。只向自有 HTTPS 服务发送区域代码、来源和同步游标。",13,0xff365e80,10,false);
        ScrollView wrap=new ScrollView(host);wrap.addView(box);
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle("私有云订阅").setView(wrap)
                .setNegativeButton("取消",null).setPositiveButton("保存并重建基线",null).create();
        dialog.show();
        dialog.getButton(-1).setOnClickListener(v->{
            String value=token.getText().toString().trim();
            try {
                String url=new SnapshotClient(origin.getText().toString().trim(),()->value).origin();
                String region=SnapshotClient.checkedArea(area.getText().toString().trim());
                if(!value.matches("[A-Za-z0-9._~-]{32,128}"))throw new IllegalArgumentException();
                String encrypted=CloudSecret.transform(value,url,true);
                synchronized(CloudSync.class){
                    CloudSync.invalidate();
                    host.getSystemService(android.app.job.JobScheduler.class).cancel(CloudSync.JOB);
                    host.getSystemService(android.app.job.JobScheduler.class).cancel(CloudSync.JOB+1);
                    p.edit().clear().putBoolean("enabled",p.getBoolean("enabled",true))
                            .putString("origin",url).putString("area",region)
                            .putString("secret",encrypted).putString("source",values[sources.getSelectedItemPosition()])
                            .putString("scope",CloudSync.local(host).getString("place_scope","gps"))
                            .putString("instance",UUID.randomUUID().toString()).apply();
                }
                dialog.dismiss();
                CloudSync.resume(host);
            } catch(Exception invalid){host.toast("请检查 HTTPS 域名、区域代码、令牌及设备密钥支持");}
        });
    }
}
