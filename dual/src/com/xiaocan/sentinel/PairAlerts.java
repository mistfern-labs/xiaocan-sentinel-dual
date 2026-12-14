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
    static final class Target {
        final String key, name;
        Target(String key, String name) {
            this.key = key;
            this.name = name;
        }
    }
    final List<Target> added = new ArrayList<>();
    final List<Target> restocked = new ArrayList<>();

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

    static String key(StorePairs.Group group) {
        Card first = group.first();
        return String.valueOf(Rates.stableId(StorePairs.name(first.name) + "|"
                + first.poi + "|" + first.localId + "|" + group.rates.get(0).poi));
    }

    static int indexOf(List<StorePairs.Group> groups, String target) {
        int index = -1;
        for (int i = 0; i < groups.size(); i++) {
            if (!key(groups.get(i)).equals(target)) continue;
            if (index >= 0) return -1;
            index = i;
        }
        return index;
    }

    static List<Card> focus(List<Card> cards, String target) {
        List<StorePairs.Group> groups = StorePairs.find(cards);
        int index = indexOf(groups, target);
        List<Card> result = new ArrayList<>();
        if (index >= 0) {
            result.addAll(groups.get(index).fixed);
            result.addAll(groups.get(index).rates);
        }
        return result;
    }

    void observe(StorePairs.Group group) throws JSONException {
        Card first = group.first();
        String key = key(group);
        String previous = snapshot.optString(key, "");
        boolean ready = group.fixed.stream().anyMatch(StorePairs.Group::available)
                && group.rates.stream().anyMatch(StorePairs.Group::available);
        if (ready) {
            if (!baseline) {
                if ("empty".equals(previous)) restocked.add(new Target(key, first.name));
                else if (previous.isEmpty() || "waiting".equals(previous)) added.add(new Target(key, first.name));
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
