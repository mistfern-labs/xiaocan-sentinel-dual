package com.xiaocan.sentinel.dual;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;
import com.xiaocan.sentinel.dual.CardAdapter.Card;

/** Keep the last definite state per branch across incomplete observations. */
final class PairAlerts {
    final JSONObject snapshot;
    final boolean baseline;
    final List<String> added = new ArrayList<>();
    final List<String> restocked = new ArrayList<>();

    PairAlerts(String saved, String region) throws JSONException {
        JSONObject previous;
        try {
            previous = new JSONObject(saved);
        } catch (JSONException invalid) {
            previous = new JSONObject();
        }
        baseline = !region.equals(previous.optString("region"));
        snapshot = baseline ? new JSONObject().put("region", region) : previous;
    }

    static String priorityTitle(List<String> stores) {
        return "双返上架 · " + stores.get(0) + (stores.size() > 1 ? " 等 " + stores.size() + " 家" : "");
    }

    void observe(StorePairs.Group group) throws JSONException {
        Card first = group.first();
        String key = String.valueOf(Rates.stableId(StorePairs.name(first.name) + "|"
                + first.poi + "|" + first.localId + "|" + group.rates.get(0).poi));
        String previous = snapshot.optString(key, "");
        boolean ready = group.fixed.stream().anyMatch(StorePairs.Group::available)
                && group.rates.stream().anyMatch(StorePairs.Group::available);
        if (ready) {
            if (!baseline) {
                if ("empty".equals(previous)) restocked.add(first.name);
                else if (previous.isEmpty() || "waiting".equals(previous)) added.add(first.name);
            }
            snapshot.put(key, "ready");
        } else if (group.fixed.stream().allMatch(Card::soldOut)
                || group.rates.stream().allMatch(Card::soldOut)) {
            snapshot.put(key, "empty");
        } else if (previous.isEmpty()) {
            snapshot.put(key, "waiting");
        }
    }
}
