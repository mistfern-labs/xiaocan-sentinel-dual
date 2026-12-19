package com.xiaocan.sentinel.dual;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.ClipboardManager;
import android.content.ClipData;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 店铺卡片适配器: ViewHolder 复用 + 预烘焙圆角图, 滚动零额外开销 */
public class CardAdapter extends BaseAdapter {
    static class Card {
        long key;
        String name, icon,poi="",localId="";
        int platform;
        String distText;
        float meters = Float.POSITIVE_INFINITY;
        AreaSearch.Point shopPoint, sourcePoint;
        boolean upper;
        float sourceMeters;

        boolean soldOut() {
            return !notStarted && quota == 0;
        }
        boolean isNew, percent, wm, xcRate; int bp,threshold,cap;
        int acts;
        String rebateText, timeText, extraText;
        boolean noReview, notStarted;
        int quota, rebateVal;
    }

    final Context ctx;
    final LayoutInflater inf;
    final List<Card> all = new ArrayList<>();
    final List<Card> shown = new ArrayList<>();
    List<StorePairs.Group> groups=new ArrayList<>(),visible=new ArrayList<>();
    int kind=0; String query = "";

    boolean favoritesOnly, stockOnly, profitOnly, sortNet;
    boolean hideSoldOut, noReviewOnly;
    String scope = "gps";
    int platformFilter, maxMeters;
    final int[] counts = new int[4];

    static float distanceMeters(String value) {
        if (value == null) return Float.POSITIVE_INFINITY;
        String text = value.trim().toLowerCase(java.util.Locale.ROOT).replace(" ", "");
        boolean km = text.endsWith("km") || text.endsWith("公里") || text.endsWith("千米");
        String number = text.replaceFirst("(km|公里|千米|m|米)$", "");
        if (!number.matches("[0-9]+([.][0-9]+)?")) return Float.POSITIVE_INFINITY;
        return Float.parseFloat(number) * (km ? 1000 : 1);
    }

    boolean withinRange(float meters) {
        return maxMeters == 0 || meters <= maxMeters;
    }

    boolean matchesPlatform(int platform) {
        return platformFilter == 0 || platformFilter == (platform == 4 ? 2 : platform);
    }

    final SharedPreferences preferences;
    final Set<String> favorites;
    final Runnable onFiltered;

    public CardAdapter(Context c, Runnable onFiltered) {
        ctx = c;
        inf = LayoutInflater.from(c);
        preferences = c.getSharedPreferences("favorite_stores", Context.MODE_PRIVATE);
        favorites = new HashSet<>(preferences.getStringSet("stores", java.util.Collections.emptySet()));
        this.onFiltered = onFiltered;
    }

    static String storeKey(Card card) {
        String identity = "name:" + StorePairs.name(card.name);
        if (!card.poi.isEmpty()) identity = "poi:" + card.poi;
        else if (!card.localId.isEmpty()) identity = "id:" + card.localId;
        return card.platform + ":" + (card.xcRate?"xc-rate":card.wm&&!card.percent?"wm-fixed":String.valueOf(card.wm)) + ":" + identity;
    }

    boolean favorite(StorePairs.Group group) {
        for (Card card : group.fixed) if (favorites.contains(storeKey(card))) return true;
        for (Card card : group.rates) if (favorites.contains(storeKey(card))) return true;
        return false;
    }

    void bindActions(LinearLayout actions, Card card, StorePairs.Group group) {
        actions.removeAllViews();
        String key = storeKey(card);
        boolean saved = group == null ? favorites.contains(key) : favorite(group);
        TextView copy = StorePairs.text(actions, "复制", 13, 0xff0874bc, 0, true);
        copy.setContentDescription("复制店名 " + card.name);
        copy.setOnClickListener(v -> {
            ClipboardManager clipboard = ctx.getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("店名", card.name));
            if (android.os.Build.VERSION.SDK_INT < 33)
                Toast.makeText(ctx, "店名已复制", Toast.LENGTH_SHORT).show();
        });
        TextView star = StorePairs.text(actions, saved ? "★ 已收藏" : "☆ 收藏", 13, 0xff0874bc, 0, true);
        star.setContentDescription((saved ? "取消收藏 " : "收藏 ") + card.name);
        star.setOnClickListener(v -> {
            if (saved) {
                favorites.remove(key);
                if (group != null) {
                    for (Card item : group.fixed) favorites.remove(storeKey(item));
                    for (Card item : group.rates) favorites.remove(storeKey(item));
                }
            } else {
                favorites.add(key);
            }
            preferences.edit().putStringSet("stores", new HashSet<>(favorites)).apply();
            applyFilter();
        });
        TextView chart = StorePairs.text(actions, "库存走势", 13, 0xff0874bc, 0, true);
        chart.setOnClickListener(v -> MonitorViews.chart(ctx, scope, card, group));
        TextView check=StorePairs.text(actions,"复查",13,0xff0874bc,0,true);
        check.setContentDescription("复查比例返 "+card.name);
        check.setOnClickListener(v->((HomeActivity)ctx).rateHistory.check(card.name,card));
        for (TextView button : new TextView[]{copy, star, chart, check}) {
            button.setGravity(android.view.Gravity.CENTER);
            button.setMinHeight(StorePairs.dp(ctx, 42));
            button.setMinWidth(0);
            button.setSingleLine(true);
            button.setLayoutParams(new LinearLayout.LayoutParams(0,-2,button==chart?1.4f:1f));
        }
    }

    static String norm(String s) {
        return s == null ? "" : s.toLowerCase().replaceAll("[^\\u4e00-\\u9fa5a-z0-9]", "");
    }

    public void setData(List<Card> cards) {
        all.clear();
        all.addAll(cards);groups=StorePairs.find(cards);
        applyFilter();
    }

    final List<String> include = new ArrayList<>(), exclude = new ArrayList<>();

    boolean matchesSearch(String name, StorePairs.Group group) {
        String normalized = group == null ? norm(name) : "";
        for (String word : exclude)
            if (group == null ? normalized.contains(word) : group.matches(word)) return false;
        for (String word : include)
            if (group == null ? normalized.contains(word) : group.matches(word)) return true;
        return include.isEmpty();
    }

    public void setQuery(String q) {
        include.clear();
        exclude.clear();
        query = q == null ? "" : q.trim();
        for (String part : query.split("[,，、|｜]")) {
            String token = part.trim();
            boolean negative = token.startsWith("!") || token.startsWith("！");
            String word = norm(negative ? token.substring(1) : token);
            if (!word.isEmpty()) (negative ? exclude : include).add(word);
        }
        if (include.isEmpty() && exclude.isEmpty()) query = "";
        applyFilter();
    }

    int offerSort;

    // Smaller scores sort first. Unknown thresholds and invalid rates stay last.
    static double offerScore(Card card, int mode) {
        if (mode == 5 && card.percent)
            return card.bp > 0 && card.bp <= 10000 ? -card.bp / 10000.0 : Double.POSITIVE_INFINITY;
        if (card.percent || card.threshold <= 0 || card.rebateVal < 0)
            return Double.POSITIVE_INFINITY;
        return mode == 5 ? -(double) card.rebateVal / card.threshold
                : (double) card.threshold - card.rebateVal;
    }

    void applyFilter() {
        shown.clear();
        visible.clear();
        java.util.Arrays.fill(counts, 0);
        for (Card card : all) {
            if (!matchesPlatform(card.platform) || !withinRange(card.meters)) continue;
            if (noReviewOnly && !card.noReview) continue;
            if (stockOnly && !StorePairs.Group.available(card)) continue;
            if (hideSoldOut && card.soldOut()) continue;
            if (favoritesOnly && !favorites.contains(storeKey(card))) continue;
            if (!query.isEmpty() && !matchesSearch(card.name, null)) continue;
            int type = card.percent ? 2 : 1;
            counts[0]++;
            counts[type]++;
            if (kind == 0 || kind == type) shown.add(card);
        }
        if (matchesPlatform(1)) {
            for (StorePairs.Group group : groups) {
                if (!matchesSearch(null, group) || (favoritesOnly && !favorite(group))) continue;
                float meters = group.first().meters;
                if (!Float.isFinite(meters)) meters = group.rates.get(0).meters;
                if (!withinRange(meters)) continue;
                if (group.select(stockOnly, profitOnly, hideSoldOut, noReviewOnly, offerSort)) visible.add(group);
            }
        }
        counts[3] = visible.size();
        if (kind == 3) {
            if (sortNet) visible.sort(java.util.Comparator.comparingLong(group -> group.bestNet));
            else if (offerSort >= 5) visible.sort(java.util.Comparator.comparingDouble(group -> group.bestScore));
            for (StorePairs.Group group : visible) shown.add(group.first());
        } else if (offerSort >= 5) {
            shown.sort(java.util.Comparator.comparingDouble(card -> offerScore(card, offerSort)));
        }
        notifyDataSetChanged();
        onFiltered.run();
    }

    @Override public int getViewTypeCount(){return 2;}
    @Override public int getItemViewType(int i){return kind==3?1:0;}
    @Override public int getCount() { return shown.size(); }
    @Override public Object getItem(int i) { return shown.get(i); }
    @Override public long getItemId(int i) { return shown.get(i).key; }

    static class VH {
        LinearLayout actions;
        ImageView ivIcon;
        TextView tvNew, tvName, tvDist, tvPlatform, tvCount, tvRebate, tvNoReview, tvExtra, tvTime, tvQuota;
    }

    @Override
    public View getView(int i, View cv, ViewGroup parent) {
        if(kind==3){
            View pair=StorePairs.render(ctx,visible.get(i), this);
            pair.setOnClickListener(t->openXiaocan());
            return pair;
        }
        View v = cv;
        VH h;
        if (v == null) {
            v = inf.inflate(R.layout.item_card, parent, false);
            h = new VH();
            h.ivIcon = v.findViewById(R.id.ivIcon);
            h.tvNew = v.findViewById(R.id.tvNew);
            h.tvName = v.findViewById(R.id.tvName);
            h.tvDist = v.findViewById(R.id.tvDist);
            h.tvPlatform = v.findViewById(R.id.tvPlatform);
            h.tvCount = v.findViewById(R.id.tvCount);
            h.tvRebate = v.findViewById(R.id.tvRebate);
            h.tvNoReview = v.findViewById(R.id.tvNoReview);
            h.tvExtra = v.findViewById(R.id.tvExtra);
            h.tvTime = v.findViewById(R.id.tvTime);
            h.tvQuota = v.findViewById(R.id.tvQuota);
            h.ivIcon.setClipToOutline(true);
            h.actions = new LinearLayout(ctx);
            ((LinearLayout) h.tvName.getParent().getParent()).addView(h.actions);
            v.setTag(h);
        } else {
            h = (VH) v.getTag();
        }

        Card card = shown.get(i);
        ImageLoader.get(ctx).load(card.icon, h.ivIcon);
        h.tvName.setText(card.name);
        bindActions(h.actions, card, null);
        h.tvDist.setText(card.distText);

        String[] names = {"", "美团", "淘宝闪购", "京东", "淘宝闪购"};
        h.tvPlatform.setText(card.platform >= 1 && card.platform < names.length ? names[card.platform] : "小蚕");
        boolean tb = card.platform == 2 || card.platform == 4;
        h.tvPlatform.setTextColor(tb ? 0xFFFF5000 : 0xFF1478BE);
        h.tvPlatform.setBackgroundResource(tb ? R.drawable.bg_chip_rebate : R.drawable.bg_chip_orange);
        if (tb) h.tvPlatform.setTextColor(0xFFFFFFFF);
        h.tvCount.setVisibility(card.acts > 1 ? View.VISIBLE : View.GONE);
        h.tvCount.setText(card.acts + " 个活动");

        h.tvNew.setVisibility(card.isNew ? View.VISIBLE : View.GONE);

        h.tvRebate.setText(card.percent?RateHistory.source(card)+" "+card.rebateText:(card.wm?"歪麦 ":"")+card.rebateText);
        h.tvRebate.setBackgroundResource(card.percent?R.drawable.bg_rate:R.drawable.bg_chip_rebate);
        h.tvNoReview.setVisibility(card.noReview ? View.VISIBLE : View.GONE);
        if (card.extraText != null && !card.extraText.isEmpty()) {
            h.tvExtra.setText(card.extraText);
            h.tvExtra.setVisibility(View.VISIBLE);
        } else {
            h.tvExtra.setVisibility(View.GONE);
        }
        h.tvTime.setText(card.timeText);

        h.tvQuota.setText(card.notStarted ? "未开抢" : MonitorData.quotaLabel(card.quota));
        h.tvQuota.setTextColor(card.notStarted ? 0xFF1478BE : (card.quota > 0 ? (card.quota <= 3 ? 0xFFFF3B30 : 0xFF0871C4) : 0xFFBBBBBB));

        v.setOnClickListener(v1 -> {
            if(card.wm)android.widget.Toast.makeText(ctx,"请在歪麦霸王餐中搜索 "+card.name,android.widget.Toast.LENGTH_LONG).show();
            else openXiaocan();
        });
        return v;
    }

    void openXiaocan() {
        android.content.Intent li = ctx.getPackageManager().getLaunchIntentForPackage(PollService.TARGET_APP);
        if (li != null) ctx.startActivity(li);
    }
}
