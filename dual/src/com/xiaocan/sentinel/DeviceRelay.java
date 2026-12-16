package com.xiaocan.sentinel.dual;

import android.app.*;
import android.content.*;
import org.json.*;
import java.io.IOException;
import java.util.*;
import java.text.SimpleDateFormat;

final class DeviceRelay {
    private static final int SENDER = 1;
    private static final int RECEIVER = 2;
    private static final int MAX_PENDING = 100;
    private static final int MAX_SEEN = 512;
    private static final int MAX_SENDER_POSTS_PER_DAY = 120;
    private static final int MAX_RECEIVER_POSTS_PER_DAY = 100;
    private static final long DAY = 24 * 60 * 60 * 1000L;
    private static final long RETRY_AFTER = 15 * 60 * 1000L;
    private static final long ACK_RETRY_AFTER = 6 * 60 * 60 * 1000L;

    static SharedPreferences prefs(Context context) { return context.getSharedPreferences("device_relay", 0); }
    static int role(Context context) { return prefs(context).getInt("role", 0); }

    static synchronized void configure(Context context, int mode, String code) throws Exception {
        SharedPreferences preferences = prefs(context);
        if (mode == 0) {
            if (!preferences.edit().clear().commit()) throw new IOException("could not clear relay settings");
            return;
        }
        if (mode != SENDER && mode != RECEIVER) throw new IllegalArgumentException("invalid relay role");
        new RelayWire(code);
        String encryptedCode = CloudSecret.transform(code, "relay" + mode, true);
        if (!preferences.edit().clear()
                .putString("code", encryptedCode)
                .putInt("role", mode)
                .putString("session", UUID.randomUUID().toString())
                .putLong("configured_at", System.currentTimeMillis())
                .commit())
            throw new IOException("could not save relay settings");
    }

    static String code(SharedPreferences preferences) throws Exception {
        return CloudSecret.transform(preferences.getString("code", ""),
                "relay" + preferences.getInt("role", 0), false);
    }

    static synchronized void record(PollService service, int id, String title, String detail) {
        if (role(service) != SENDER || (id == 1001 && !title.startsWith("🆕"))) return;
        SharedPreferences preferences = prefs(service);
        try {
            JSONArray queue = new JSONArray(preferences.getString("queue", "[]"));
            boolean willOverflow = queue.length() >= MAX_PENDING;
            boolean gap = preferences.getBoolean("gap", false) || willOverflow;
            RelayWire wire = new RelayWire(code(preferences));
            long now = System.currentTimeMillis();
            String packet = wire.seal(title, detail,
                    id == PollService.PAIR_PRIORITY_ID ? 1 : id == PollService.RESTOCK_PRIORITY_ID ? 2 : 0,
                    now, gap);
            String eventId = wire.open(packet, now).getString("id");
            queue.put(new JSONObject().put("id", eventId).put("packet", packet)
                    .put("event_at", now).put("sent_at", 0L));
            if (queue.length() > MAX_PENDING) queue.remove(0);
            SharedPreferences.Editor edit = preferences.edit().putString("queue", queue.toString());
            if (gap) edit.putBoolean("gap", true);
            if (!edit.commit()) throw new IOException("could not persist relay queue");
        } catch (Exception failure) {
            preferences.edit().putBoolean("gap", true)
                    .putString("status", "本地接力队列写入失败").commit();
        }
    }

    static String sync(PollService service) {
        SharedPreferences preferences = prefs(service);
        int mode = role(service);
        if (mode != SENDER && mode != RECEIVER) return "";
        String session = preferences.getString("session", "");
        String result;
        try {
            RelayWire wire = new RelayWire(code(preferences));
            if (mode == SENDER) pruneExpiredQueue(preferences, System.currentTimeMillis());
            ArrayList<JSONObject> messages = new ArrayList<>();
            String cursor = preferences.getString("relay_cursor", "");
            wire.exchange(null, cursor, messages::add);
            long now = System.currentTimeMillis();
            if (mode == RECEIVER) pruneSeen(preferences, now);
            if (mode == SENDER) {
                int acknowledged = removeAcknowledged(preferences, messages, session);
                int sent = sendPending(service, preferences, wire, session, now);
                saveCursor(preferences, messages, session);
                JSONArray queue = new JSONArray(preferences.getString("queue", "[]"));
                result = "待确认 " + queue.length() + " 条 · 本轮发送 " + sent + " 条" +
                        (acknowledged > 0 ? " · 已确认 " + acknowledged + " 条" : "") +
                        (preferences.getBoolean("rate_limited", false) ? " · 中转日发送额度暂满" : "");
            } else {
                long baseline = preferences.getLong("last_success", preferences.getLong("configured_at", now));
                if (baseline > 0 && now - baseline > RelayWire.CACHE_WINDOW)
                    preferences.edit().putBoolean("gap", true).commit();
                int delivered = 0;
                boolean quietBlocked = false;
                boolean rateLimited = false;
                for (JSONObject event : messages) {
                    if (!session.equals(preferences.getString("session", ""))) return "";
                    if ("gap".equals(event.optString("kind"))) {
                        preferences.edit().putBoolean("gap", true).commit();
                        continue;
                    }
                    if (!"event".equals(event.optString("kind"))) continue;
                    if (event.optBoolean("gap", false)) preferences.edit().putBoolean("gap", true).commit();
                    if (service.inQuietHours()) {
                        quietBlocked = true;
                        break;
                    }
                    String id = event.getString("id");
                    if (deliver(service, preferences, event)) delivered++;
                    long lastAck = ackTime(preferences, id);
                    if (lastAck == 0 || now - lastAck >= ACK_RETRY_AFTER) {
                        String acknowledgement = wire.sealAck(id, now);
                        if (!post(service, preferences, wire, acknowledgement, RECEIVER, now)) {
                            rateLimited = true;
                            break;
                        }
                        setAckTime(preferences, id, now);
                    }
                }
                if (!quietBlocked && !rateLimited) {
                    if (!preferences.edit().putLong("last_success", now).commit())
                        throw new IOException("could not save relay sync time");
                    saveCursor(preferences, messages, session);
                }
                result = quietBlocked ? "静默时段，联网后稍后补查" : rateLimited ? "中转日发送额度暂满，稍后重试" :
                        delivered > 0 ? "接力补到 " + delivered + " 条" : "接力已检查";
            }
        } catch (Exception failure) {
            if (failure instanceof RelayWire.HistoryGapException)
                preferences.edit().putBoolean("gap", true).commit();
            result = "接力未完成，下轮重试";
        }
        synchronized (DeviceRelay.class) {
            if (session.equals(preferences.getString("session", "")))
                preferences.edit().putString("status", result + " · " + time(System.currentTimeMillis())).apply();
        }
        return result;
    }

    private static void saveCursor(SharedPreferences preferences, List<JSONObject> messages,
                                   String session) throws Exception {
        String cursor = preferences.getString("relay_cursor", "");
        for (JSONObject message : messages) {
            String serverId = message.optString("_server_id", "");
            if (!serverId.isEmpty()) cursor = serverId;
        }
        if (!cursor.equals(preferences.getString("relay_cursor", "")) &&
                session.equals(preferences.getString("session", "")) &&
                !preferences.edit().putString("relay_cursor", cursor).commit())
            throw new IOException("could not save relay history cursor");
    }

    private static int removeAcknowledged(SharedPreferences preferences, List<JSONObject> messages,
                                           String session) throws Exception {
        synchronized (DeviceRelay.class) {
            if (!session.equals(preferences.getString("session", ""))) return 0;
            JSONArray queue = new JSONArray(preferences.getString("queue", "[]"));
            int removed = 0;
            for (JSONObject message : messages) {
                if (!"ack".equals(message.optString("kind"))) continue;
                String reference = message.getString("ref");
                for (int index = queue.length() - 1; index >= 0; index--) {
                    if (reference.equals(queue.getJSONObject(index).optString("id"))) {
                        queue.remove(index);
                        removed++;
                    }
                }
            }
            if (removed > 0 && !preferences.edit().putString("queue", queue.toString()).commit())
                throw new IOException("could not persist relay acknowledgements");
            return removed;
        }
    }

    private static int sendPending(PollService service, SharedPreferences preferences, RelayWire wire,
                                   String session, long now) throws Exception {
        int sent = 0;
        while (sent < 4 && service.running && session.equals(preferences.getString("session", ""))) {
            JSONObject pending = nextDue(preferences, now);
            if (pending == null) break;
            String id = pending.getString("id");
            if (!post(service, preferences, wire, pending.getString("packet"), SENDER, now)) break;
            synchronized (DeviceRelay.class) {
                if (!session.equals(preferences.getString("session", ""))) return sent;
                JSONArray queue = new JSONArray(preferences.getString("queue", "[]"));
                boolean updated = false;
                for (int index = 0; index < queue.length(); index++) {
                    JSONObject item = queue.getJSONObject(index);
                    if (id.equals(item.optString("id"))) {
                        item.put("sent_at", now);
                        updated = true;
                        break;
                    }
                }
                if (updated && !preferences.edit().putString("queue", queue.toString()).commit())
                    throw new IOException("could not update relay retry time");
            }
            sent++;
        }
        return sent;
    }

    private static void pruneExpiredQueue(SharedPreferences preferences, long now) throws Exception {
        JSONArray queue = new JSONArray(preferences.getString("queue", "[]"));
        boolean changed = false;
        for (int index = queue.length() - 1; index >= 0; index--) {
            JSONObject item = queue.getJSONObject(index);
            long eventAt = item.optLong("event_at", 0L);
            if (eventAt > 0 && now - eventAt > RelayWire.CACHE_WINDOW) {
                queue.remove(index);
                changed = true;
            }
        }
        if (changed && !preferences.edit().putString("queue", queue.toString())
                .putBoolean("gap", true).commit())
            throw new IOException("could not save expired relay queue state");
    }

    private static boolean post(PollService service, SharedPreferences preferences, RelayWire wire,
                                String packet, int role, long now) throws Exception {
        JSONArray times = new JSONArray(preferences.getString("post_times", "[]"));
        for (int index = times.length() - 1; index >= 0; index--)
            if (now - times.optLong(index, 0L) > DAY) times.remove(index);
        int limit = role == SENDER ? MAX_SENDER_POSTS_PER_DAY : MAX_RECEIVER_POSTS_PER_DAY;
        if (times.length() >= limit) {
            if (!preferences.edit().putString("post_times", times.toString()).putBoolean("rate_limited", true).commit())
                throw new IOException("could not save relay rate limit state");
            return false;
        }
        times.put(now);
        if (!preferences.edit().putString("post_times", times.toString()).commit())
            throw new IOException("could not reserve relay send slot");
        wire.exchange(packet, null);
        preferences.edit().putBoolean("rate_limited", false).apply();
        return true;
    }

    private static JSONObject nextDue(SharedPreferences preferences, long now) throws Exception {
        JSONArray queue = new JSONArray(preferences.getString("queue", "[]"));
        for (int index = 0; index < queue.length(); index++) {
            JSONObject item = queue.getJSONObject(index);
            long sentAt = item.optLong("sent_at", 0L);
            long eventAt = item.optLong("event_at", 0L);
            if (eventAt > 0 && now - eventAt > RelayWire.CACHE_WINDOW) continue;
            if (sentAt == 0 || now - sentAt >= RETRY_AFTER) return new JSONObject(item.toString());
        }
        return null;
    }

    static String time(long timestamp) {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(timestamp));
    }

    private static boolean deliver(PollService service, SharedPreferences preferences, JSONObject event) throws Exception {
        String id = event.getString("id");
        if (isNotified(preferences, id)) return false;
        int priority = event.getInt("priority");
        String channel = priority == 1 ? PollService.CH_PAIR_PRIORITY :
                priority == 2 ? PollService.CH_RESTOCK_PRIORITY : PollService.CH_ALERT;
        NotificationManager manager = service.getSystemService(NotificationManager.class);
        if (priority != 0) PollService.createPairChannel(manager);
        NotificationChannel notificationChannel = manager.getNotificationChannel(channel);
        if (!manager.areNotificationsEnabled() || notificationChannel == null ||
                notificationChannel.getImportance() == NotificationManager.IMPORTANCE_NONE)
            throw new IOException("relay notifications are disabled");
        long timestamp = event.getLong("at");
        String title = "接力 · " + event.getString("title");
        String text = time(timestamp) + " 观察到 · " + event.getString("detail") + " · 请核对当前名额";
        Notification notification = new Notification.Builder(service, channel)
                .setSmallIcon(R.drawable.ic_app)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setWhen(timestamp)
                .setContentIntent(PendingIntent.getActivity(service, 0,
                        new Intent(service, HomeActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .build();
        if (!rememberPending(preferences, id, timestamp)) throw new IOException("could not persist relay deduplication");
        manager.notify("relay." + id, 1841, notification);
        if (!markNotified(preferences, id)) throw new IOException("could not finish relay deduplication");
        MonitorData.push(service.getSharedPreferences(service.getPackageName(), 0),
                time(timestamp) + " · " + title + "\n" + text);
        return true;
    }

    private static void pruneSeen(SharedPreferences preferences, long now) throws Exception {
        JSONArray seen = new JSONArray(preferences.getString("seen", "[]"));
        boolean changed = RelaySeen.prune(seen, now, RelayWire.CACHE_WINDOW);
        if (changed && !preferences.edit().putString("seen", seen.toString()).commit())
            throw new IOException("could not compact relay deduplication");
    }

    private static boolean isNotified(SharedPreferences preferences, String id) throws Exception {
        return RelaySeen.notified(new JSONArray(preferences.getString("seen", "[]")), id);
    }

    private static boolean rememberPending(SharedPreferences preferences, String id, long at) throws Exception {
        JSONArray seen = new JSONArray(preferences.getString("seen", "[]"));
        int oldLength = seen.length();
        boolean alreadyKnown = RelaySeen.index(seen, id) >= 0;
        if (!RelaySeen.rememberPending(seen, id, at, MAX_SEEN)) return false;
        SharedPreferences.Editor edit = preferences.edit().putString("seen", seen.toString());
        if (!alreadyKnown && oldLength >= MAX_SEEN) edit.putBoolean("gap", true);
        return edit.commit();
    }

    private static boolean markNotified(SharedPreferences preferences, String id) throws Exception {
        JSONArray seen = new JSONArray(preferences.getString("seen", "[]"));
        return RelaySeen.markNotified(seen, id) && preferences.edit().putString("seen", seen.toString()).commit();
    }

    private static long ackTime(SharedPreferences preferences, String id) throws Exception {
        JSONArray seen = new JSONArray(preferences.getString("seen", "[]"));
        for (int index = 0; index < seen.length(); index++) {
            JSONObject item = seen.getJSONObject(index);
            if (id.equals(item.optString("id"))) return item.optLong("ack_at", 0L);
        }
        return 0;
    }

    private static void setAckTime(SharedPreferences preferences, String id, long now) throws Exception {
        JSONArray seen = new JSONArray(preferences.getString("seen", "[]"));
        for (int index = 0; index < seen.length(); index++) {
            JSONObject item = seen.getJSONObject(index);
            if (id.equals(item.optString("id"))) {
                item.put("ack_at", now);
                if (!preferences.edit().putString("seen", seen.toString()).commit())
                    throw new IOException("could not persist relay acknowledgement");
                return;
            }
        }
    }
}
