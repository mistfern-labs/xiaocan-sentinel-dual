package com.xiaocan.sentinel.dual;

import android.app.*;
import android.widget.*;
import android.content.*;
import android.view.WindowManager;

final class RelayPanel {
    static void add(SettingsActivity host, LinearLayout box) {
        SharedPreferences preferences = DeviceRelay.prefs(host);
        box.addView(host.secTitle("双机接力 · 无需自建服务器"));
        TextView info = StorePairs.text(box, "", 14, 0xff075b99, 12, true);
        Runnable refresh = () -> info.setText(new String[]{"未开启", "备用机 · 发送", "主手机 · 接收"}[DeviceRelay.role(host)]
                + "   ›\n" + preferences.getString("status", "点此设置，配对后两端都要启动监控")
                + (preferences.getBoolean("gap", false) ? "\n可能有提醒缺失，请检查备用机队列" : ""));
        refresh.run();
        StorePairs.text(box,
                "备用机决定监控范围并保持联网、运行监控。主手机只接收提醒，联网后会补取，并在收到确认前由备用机定时重发。ntfy.sh 默认缓存约 12 小时。若备用机断网、队列超过 100 条、服务缓存超时或历史被截断，会显示可能缺失。", 
                12, 0xff506f88, 8, false);
        info.setOnClickListener(view -> {
            if (host.running) {
                host.toast("请先停止监控再更换接力设置");
                return;
            }
            LinearLayout panel = new LinearLayout(host);
            panel.setOrientation(1);
            int padding = StorePairs.dp(host, 18);
            panel.setPadding(padding, padding, padding, padding);
            StorePairs.text(panel,
                    "两台设备使用同一个随机配对码。加密提醒通过 ntfy.sh 公共中转传递。服务可看到网络地址、随机主题和访问时间，缓存和备份中保存的是加密内容。请只与自己的设备配对，不要分享配对码。",
                    13, 0xff365e80, 8, false);
            Spinner roles = new Spinner(host);
            roles.setAdapter(new ArrayAdapter<>(host, android.R.layout.simple_spinner_dropdown_item,
                    new String[]{"关闭接力，恢复本机监控", "备用机 · 发送加密提醒", "主手机 · 只接收提醒"}));
            roles.setSelection(DeviceRelay.role(host));
            panel.addView(roles);
            EditText key = new EditText(host);
            key.setSaveEnabled(false);
            key.setSingleLine();
            key.setHint("输入 22 位配对码");
            key.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
                    android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            key.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
            try {
                if (DeviceRelay.role(host) != 0) key.setText(DeviceRelay.code(preferences));
            } catch (Exception ignored) { }
            panel.addView(key);
            StorePairs.text(panel, "生成新配对码（两端需重新配对）", 14, 0xff075b99, 12, true)
                    .setOnClickListener(view2 -> {
                        roles.setSelection(1);
                        key.setText(RelayWire.generate());
                    });
            StorePairs.text(panel, "关闭或重新配对会清空待确认提醒。请勿与私有云同步同时开启。", 12,
                    0xff506f88, 8, false);
            ScrollView scroll = new ScrollView(host);
            scroll.addView(panel);
            AlertDialog dialog = new AlertDialog.Builder(host).setTitle("双机接力").setView(scroll)
                    .setNegativeButton("取消", null).setPositiveButton("保存设置", null).create();
            dialog.show();
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.getButton(-1).setOnClickListener(button -> {
                int mode = roles.getSelectedItemPosition();
                if (mode != 0 && CloudSync.enabled(CloudSync.prefs(host))) {
                    host.toast("请先关闭私有云同步");
                    return;
                }
                try {
                    DeviceRelay.configure(host, mode, key.getText().toString().trim());
                    refresh.run();
                    dialog.dismiss();
                    host.toast("已保存，请启动监控");
                } catch (Exception invalid) {
                    host.toast("请检查配对码或设备密钥支持");
                }
            });
        });
    }
}
