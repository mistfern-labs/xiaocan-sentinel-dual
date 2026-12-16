package com.xiaocan.sentinel.dual;

import org.json.JSONArray;
import org.json.JSONObject;

final class RelaySeen {
    private RelaySeen() { }

    static int index(JSONArray entries, String id) throws Exception {
        for (int index = 0; index < entries.length(); index++)
            if (id.equals(entries.getJSONObject(index).optString("id"))) return index;
        return -1;
    }

    static boolean notified(JSONArray entries, String id) throws Exception {
        int index = index(entries, id);
        return index >= 0 && entries.getJSONObject(index).optBoolean("notified", true);
    }

    static boolean rememberPending(JSONArray entries, String id, long at, int limit) throws Exception {
        if (index(entries, id) < 0)
            entries.put(new JSONObject().put("id", id).put("at", at)
                    .put("ack_at", 0L).put("notified", false));
        while (entries.length() > limit) entries.remove(0);
        return index(entries, id) >= 0;
    }

    static boolean markNotified(JSONArray entries, String id) throws Exception {
        int index = index(entries, id);
        if (index < 0) return false;
        entries.getJSONObject(index).put("notified", true);
        return true;
    }

    static boolean prune(JSONArray entries, long now, long ttl) {
        boolean changed = false;
        for (int index = entries.length() - 1; index >= 0; index--) {
            JSONObject item = entries.optJSONObject(index);
            if (item == null || now - item.optLong("at", 0L) > ttl) {
                entries.remove(index);
                changed = true;
            }
        }
        return changed;
    }
}
