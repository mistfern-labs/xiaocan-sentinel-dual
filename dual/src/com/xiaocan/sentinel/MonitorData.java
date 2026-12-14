package com.xiaocan.sentinel.dual;

import android.content.SharedPreferences;
import java.math.BigDecimal;
import java.util.*;
import org.json.*;

final class MonitorData {
    static final int UNKNOWN = -1;
    static final int OMITTED = -2;
    private static final String[] COUNT_FIELDS = {
        "left_number", "leftNumber", "surplusNumber", "surplus_number", "inventory"
    };

    static int quota(JSONObject item) {
        int explicit = explicitQuota(item);
        if (explicit >= 0) return explicit;
        // Only the fixed feed omits this scalar. An absent count is not a measured zero.
        if (item.optInt("source") != 1 || item.optLong("promotion_id") <= 0
                || item.optBoolean("waimai") || item.optBoolean("rate_card")
                || !item.has("user_rebate") || !item.has("store_platform")
                || !item.has("platform_promotion_status")) return UNKNOWN;
        for (String field : COUNT_FIELDS) if (item.has(field)) return UNKNOWN;
        if (item.has("meituan_left_number") || item.has("eleme_left_number")) return UNKNOWN;
        return OMITTED;
    }

    static String quotaLabel(int quota) {
        if (quota == OMITTED) return "暂无可抢名额";
        if (quota < 0) return "平台未提供名额";
        return quota == 0 ? "已抢光" : "还剩 " + quota + " 份";
    }

    static int explicitQuota(JSONObject item) {
        for (String field : COUNT_FIELDS) {
            int value = count(item, field);
            if (value >= 0) return value;
        }
        int platform = item.optInt("store_platform");
        JSONObject store = item.optJSONObject("store");
        if (store != null) platform = store.optInt("store_platform", platform);
        if (platform == 1) return count(item, "meituan_left_number");
        if (platform == 2 || platform == 4) return count(item, "eleme_left_number");
        return -1;
    }

    private static int count(JSONObject item, String field) {
        if (item.isNull(field)) return -1;
        try {
            int value = new BigDecimal(item.optString(field).trim()).intValueExact();
            return value >= 0 ? value : -1;
        } catch (NumberFormatException | ArithmeticException invalid) {
            return -1;
        }
    }

    static int limit(String input) {
        if (input.isEmpty()) return -1;
        if (!input.matches("[0-9]{1,7}([.][0-9]{1,2})?")) throw new IllegalArgumentException();
        return new BigDecimal(input).movePointRight(2).intValueExact();
    }

    static boolean matchesGap(JSONObject item, int limit, boolean upcoming) {
        int price = item.optInt("order_money");
        int rebate = item.optInt("user_rebate");
        return limit >= 0 && !upcoming && !item.optBoolean("rate_card") && quota(item) > 0
                && price > 0 && rebate > 0 && price - rebate <= limit;
    }

    static String key(String scope) {
        return Long.toHexString(Rates.stableId(scope));
    }

    static JSONArray array(String raw) {
        try { return new JSONArray(raw); }
        catch (JSONException invalid) { return new JSONArray(); }
    }

    static List<JSONObject> selected(SharedPreferences prefs) {
        JSONArray places = array(prefs.getString("places", "[]"));
        Set<String> ids = prefs.getStringSet("watch_ids", Collections.emptySet());
        Map<String, JSONObject> result = new TreeMap<>();
        for (int i = 0; i < places.length(); i++) {
            JSONObject place = places.optJSONObject(i);
            if (place == null) continue;
            String id = place.optString("id");
            if (!id.isEmpty() && ids.contains(id)) result.put(id, place);
        }
        return new ArrayList<>(result.values());
    }

    static synchronized void record(SharedPreferences prefs, String scope, JSONArray list, long now) {
        String field = "samples_" + key(scope);
        JSONArray samples = array(prefs.getString(field, "[]"));
        JSONObject counts = new JSONObject();
        try {
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null || !item.has("promotion_id")) continue;
                counts.put(String.valueOf(item.optLong("promotion_id")), quota(item));
            }
            if (counts.length() == 0) return;
            samples.put(new JSONObject().put("time", now).put("values", counts));
            while (samples.length() > 48) samples.remove(0);
            prefs.edit().putString(field, samples.toString()).apply();
        } catch (JSONException ignored) { }
    }

    static synchronized void push(SharedPreferences prefs, String message) {
        JSONArray history = array(prefs.getString("push_history", "[]"));
        history.put(message);
        while (history.length() > 100) history.remove(0);
        prefs.edit().putString("push_history", history.toString()).apply();
    }
}
