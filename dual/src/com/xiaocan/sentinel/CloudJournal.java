package com.xiaocan.sentinel.dual;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;

/** A page, its durable outbox and the read cursor are saved as one value. */
final class CloudJournal {
    final JSONObject state;
    CloudJournal(String raw) throws JSONException { state = new JSONObject(raw); }
    long cursor() { return state.optLong("cursor", -1); }

    interface Save { void persist(String data) throws Exception; }
    interface Publish { void post(JSONObject event) throws Exception; }

    void drain(long now,Save save,Publish publish) throws Exception {
        JSONArray history=state.optJSONArray("history");
        if(history==null)return;
        boolean changed=false;
        for(int i=0;i<history.length();i++) {
            JSONObject e=history.getJSONObject(i);
            if(!e.optBoolean("pending"))continue;
            // Persist a reservation before notifying. Repeated wakes cannot ring twice.
            e.put("pending",false);
            changed=true;
            if(Math.min(e.getLong("expires"),state.getLong("expiry"))>now) {
                save.persist(state.toString());
                publish.post(e);
            }
        }
        if(changed)save.persist(state.toString());
    }

    boolean accept(JSONObject page, String area, String source, long now) throws JSONException {
        if (!area.equals(page.getString("area")) || !source.equals(page.getString("source")))
            throw new JSONException("scope");
        JSONArray snapshots = page.getJSONArray("snapshots");
        boolean pair = source.equals("pair");
        if (snapshots.length() != (pair ? 2 : 1)) throw new JSONException("sources");
        long expiry = Long.MAX_VALUE;
        for (int i = 0; i < snapshots.length(); i++) {
            JSONObject snapshot = snapshots.getJSONObject(i);
            String expected = pair ? (i == 0 ? "waimai" : "xiaocan") : source;
            if (!expected.equals(snapshot.getString("source"))) throw new JSONException("source");
            expiry = Math.min(expiry, snapshot.getLong("expiresAt"));
        }
        long previous = cursor(), next = page.getLong("cursor"), head = page.getLong("head");
        JSONArray events = page.getJSONArray("events");
        boolean more = page.getBoolean("more");
        if (next < 0 || next > head || more != (next < head) || events.length() > 50)
            throw new JSONException("cursor");
        if (previous < 0) {
            if (next != head || events.length() != 0 || expiry <= now) throw new JSONException("baseline");
            state.put("baseline", page.getJSONArray("baseline")).put("history", new JSONArray());
        } else {
            JSONArray history = state.getJSONArray("history");
            long last = previous;
            for (int i = 0; i < events.length(); i++) {
                JSONObject e = events.getJSONObject(i);
                long seq = e.getLong("seq");
                String kind = e.getString("kind");
                if (seq <= last || seq > next || (!kind.equals("new") && !kind.equals("restock"))
                        || e.getString("item").isEmpty() || e.getLong("expires") <= e.getLong("observed"))
                    throw new JSONException("event");
                last = seq;
                e.put("received", now).put("pending", e.getInt("live")==1
                        && expiry>now && e.getLong("expires")>now && !e.isNull("name"));
                history.put(e);
            }
            if (last != next || (more && last == previous)) throw new JSONException("page");
            while (history.length() > 200) history.remove(0);
        }
        state.put("snapshots",snapshots).put("expiry",expiry).put("cursor",next).put("synced",now);
        return more;
    }
}
