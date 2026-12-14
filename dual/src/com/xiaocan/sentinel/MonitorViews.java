package com.xiaocan.sentinel.dual;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.*;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;
import com.xiaocan.sentinel.dual.CardAdapter.Card;

final class MonitorViews {
    static LinearLayout settings(SettingsActivity host, SharedPreferences prefs) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(host.secTitle("地址与提醒"));
        TextView places = StorePairs.text(box, "", 15, 0xff0874bc, 12, true);
        Runnable refresh = () -> {
            int count = MonitorData.selected(prefs).size();
            places.setText(count == 0 ? "监控地址 · 跟随首页  ›" : "独立监控 · " + count + " 个地址  ›");
        };
        refresh.run();
        places.setOnClickListener(v -> {
            JSONArray saved = MonitorData.array(prefs.getString("places", "[]"));
            if (saved.length() == 0) {
                Toast.makeText(host, "请先在首页搜索并选择收餐地址", Toast.LENGTH_LONG).show();
                return;
            }
            Set<String> chosen = new HashSet<>(prefs.getStringSet("watch_ids", Collections.emptySet()));
            String[] labels = new String[saved.length()];
            boolean[] checked = new boolean[saved.length()];
            for (int i = 0; i < labels.length; i++) {
                JSONObject place = saved.optJSONObject(i);
                labels[i] = place.optString("title") + " · " + place.optString("address");
                checked[i] = chosen.contains(place.optString("id"));
            }
            new AlertDialog.Builder(host).setTitle("每轮巡检一个地址，空选跟随首页")
                    .setMultiChoiceItems(labels, checked, (d, i, on) -> {
                        checked[i] = on;
                        int count = 0;
                        for (boolean selected : checked) if (selected) count++;
                        if (count > 8) {
                            checked[i] = false;
                            ((AlertDialog) d).getListView().setItemChecked(i, false);
                            Toast.makeText(host, "最多监控 8 个地址", Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setPositiveButton("保存", (d, which) -> {
                        chosen.clear();
                        for (int i = 0; i < checked.length; i++)
                            if (checked[i]) chosen.add(saved.optJSONObject(i).optString("id"));
                        prefs.edit().putStringSet("watch_ids", chosen).apply();
                        refresh.run();
                    }).setNegativeButton("取消", null).show();
        });
        StorePairs.text(box, "金额差提醒 · 有货时实付门槛减固定返现 ≤ 设定值（元）", 13, 0xff446482, 14, false);
        LinearLayout row = new LinearLayout(host);
        box.addView(row);
        EditText amount = new EditText(host);
        amount.setHint("留空关闭，0 表示零差额及以下");
        amount.setTextSize(13);
        amount.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        int limit = prefs.getInt("gap_limit", -1);
        if (limit >= 0) amount.setText(Estimate.money(limit));
        row.addView(amount, new LinearLayout.LayoutParams(0, -2, 1));
        TextView save = StorePairs.text(row, "保存", 15, 0xff0874bc, 0, true);
        save.setMinWidth(StorePairs.dp(host, 48));
        save.setOnClickListener(v -> {
            try {
                int value = MonitorData.limit(amount.getText().toString().trim());
                prefs.edit().putInt("gap_limit", value).apply();
                Toast.makeText(host, value < 0 ? "金额差提醒已关闭" : "金额差提醒已保存", Toast.LENGTH_SHORT).show();
            } catch (IllegalArgumentException error) {
                amount.setError("请输入非负金额，最多两位小数");
            }
        });
        TextView history = StorePairs.text(box, "推送历史 · 最近 100 条  ›", 15, 0xff0874bc, 12, true);
        history.setOnClickListener(v -> {
            JSONArray log = MonitorData.array(prefs.getString("push_history", "[]"));
            String[] entries = new String[log.length()];
            for (int i = 0; i < log.length(); i++) entries[i] = log.optString(log.length() - 1 - i);
            AlertDialog.Builder dialog = new AlertDialog.Builder(host).setTitle("推送历史");
            if (entries.length == 0) dialog.setMessage("暂无推送记录");
            else dialog.setItems(entries, null);
            dialog.setPositiveButton("关闭", null).show();
        });
        return box;
    }

    static void chart(Context ctx, String scope, Card card, StorePairs.Group group) {
        SharedPreferences prefs = ctx.getSharedPreferences(ctx.getPackageName(), Context.MODE_PRIVATE);
        JSONArray samples = MonitorData.array(prefs.getString("samples_" + MonitorData.key(scope), "[]"));
        List<Card> offers = new ArrayList<>();
        if (group == null) offers.add(card);
        else {
            offers.addAll(group.fixed);
            offers.addAll(group.rates);
        }
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        int padding = StorePairs.dp(ctx, 16);
        body.setPadding(padding, 0, padding, padding);
        for (Card offer : offers) {
            StorePairs.text(body, (offer.wm ? "歪麦 " : "小蚕 ") + offer.rebateText, 14, 0xff075b9e, 12, true);
            List<Integer> values = new ArrayList<>();
            List<Long> times = new ArrayList<>();
            for (int i = 0; i < samples.length(); i++) {
                JSONObject sample = samples.optJSONObject(i);
                if (sample == null || sample.optJSONObject("values") == null) continue;
                int count = sample.optJSONObject("values").optInt(String.valueOf(offer.key), -1);
                if (count < 0) continue;
                values.add(count);
                times.add(sample.optLong("time"));
            }
            if (values.isEmpty()) {
                StorePairs.text(body, "还没有明确的名额记录", 13, 0xff526d84, 6, false);
                continue;
            }
            int last = values.size() - 1;
            SimpleDateFormat format = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
            String start = format.format(new Date(times.get(0)));
            String end = format.format(new Date(times.get(last)));
            StorePairs.text(body, start + " 至 " + end + " · " + values.size() + " 次", 12, 0xff446482, 5, false);
            int max = Collections.max(values);
            StorePairs.text(body, "最近 " + values.get(last) + " 份    最少 " + Collections.min(values)
                    + " 份    最多 " + max + " 份", 13, 0xff446482, 5, false);
            if (last == 0) continue;
            View plot = new View(ctx) {
                final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(Canvas canvas) {
                    float unit = getResources().getDisplayMetrics().density;
                    float left = 38 * unit, bottom = getHeight() - 14 * unit;
                    float width = getWidth() - left - 6 * unit;
                    long span = Math.max(1, times.get(last) - times.get(0));
                    pen.setTextSize(11 * unit);
                    pen.setStrokeWidth(2 * unit);
                    pen.setColor(0xff526d84);
                    canvas.drawText("0", 0, bottom, pen);
                    if (max > 0) canvas.drawText(String.valueOf(max), 0, 15 * unit, pen);
                    pen.setColor(0xffd6e9f8);
                    canvas.drawLine(left, bottom, left + width, bottom, pen);
                    pen.setColor(0xff0874bc);
                    float prevX = 0, prevY = 0;
                    for (int i = 0; i <= last; i++) {
                        float x = left + width * (times.get(i) - times.get(0)) / span;
                        float y = bottom - (bottom - 12 * unit) * values.get(i) / Math.max(1, max);
                        if (i > 0) canvas.drawLine(prevX, prevY, x, y, pen);
                        canvas.drawCircle(x, y, 3 * unit, pen);
                        prevX = x;
                        prevY = y;
                    }
                }
            };
            body.addView(plot, -1, StorePairs.dp(ctx, 128));
        }
        ScrollView scroll = new ScrollView(ctx);
        scroll.addView(body);
        new AlertDialog.Builder(ctx).setTitle(card.name + " · 库存走势").setView(scroll)
                .setPositiveButton("关闭", null).show();
    }
}
