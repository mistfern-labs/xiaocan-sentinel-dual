package com.xiaocan.sentinel.dual;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 后台巡检服务: 周期性拉取首页 Feed -> 差分新活动/补货 -> 本地通知
 * 安全设计: 只读接口; 人性化间隔+抖动; 夜间静默; 连续失败退避熔断
 */
public class PollService extends Service {

    static final String CH_PAIR_PRIORITY = "xc_pair_priority";
    static final String CH_RESTOCK_PRIORITY = "xc_pair_restock_priority";
    static final int RESTOCK_PRIORITY_ID = 1105;
    static final int PAIR_PRIORITY_ID = 1104;
    public static final String CH_ALERT = "xc_alert";
    public static final String CH_SERVICE = "xc_service";
    public static final String CH_SYS = "xc_sys";
    public static final String TARGET_APP = "com.realtech.xiaocan";
    public static final String PREF_RUNNING = "xc_running";

    final Handler handler = new Handler(Looper.getMainLooper());
    final ExecutorService pool = Executors.newSingleThreadExecutor();
    String filePrefix = "";
    String locationTitle = "";
    String activeScope = "gps";
    final Map<String, Integer> failures = new HashMap<>();
    final Map<String, Long> retryAt = new HashMap<>();

    static String prefix(SharedPreferences prefs, String scope) {
        String legacy = prefs.getString("legacy_scope", prefs.getString("poll_scope", "gps"));
        return scope.equals(legacy) ? "" : MonitorData.key(scope) + "_";
    }

    void loadLocation(SharedPreferences prefs, String scope) {
        filePrefix = prefix(prefs, scope);
        items.clear();
        archive.clear();
        hadPriorState = false;
        loadState();
        loadArchive();
    }
    volatile boolean running = false;
    int consecutiveFails = 0;
    long lastPollTs = 0;
    String lastStatus = "";
    long nextOpenReminderAt = 0;

    // 活动状态表 (持久化 files/state.json, H5 首页也读它标 NEW)
    final HashMap<Long, ItemState> items = new HashMap<>();
    final java.util.LinkedHashSet<Long> archive = new java.util.LinkedHashSet<>(); // 已见归档: 防止清理后再出现被重复推上新
    boolean stateLoaded = false;
    boolean hadPriorState = false;

    static class ItemState {
        String store;
        int rebate;      // 分
        int orderMoney;  // 分
        int quota;
        long fs;         // first seen (秒)
        long ls;         // last seen (秒): 活动短暂离开列表不立即删除, 防止重复推送
        boolean notifiedNew;
        boolean notifiedRestock;
        long startTs;            // 开抢时间（Unix 秒）
        boolean notifiedOpen;    // 已发提前/准点开抢提醒
        boolean awaitingOpen;    // 曾确认未开抢，开抢后需补发一次
    }

    static final String ACTION_POLL = "POLL";
    android.app.PendingIntent pollPi;

    /** 进程休眠时由系统闹钟唤醒；有精确闹钟权限则按时巡检，无权限时降级为系统合批。 */
    void scheduleNext(long delayMs) {
        android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(this, PollService.class).setAction(ACTION_POLL);
        // getForegroundService: 进程被划掉后, 闹钟也能从后台合法拉起前台服务 (getService 在 Android 8+ 后台会被拒)
        pollPi = android.app.PendingIntent.getForegroundService(this, 1, i,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        long triggerAt = System.currentTimeMillis() + Math.max(1000L, delayMs);
        if (android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerAt, pollPi);
        } else {
            // 用户在系统设置中关闭“闹钟和提醒”时仍可工作，避免静默停摆。
            am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerAt, pollPi);
        }
    }

    void cancelAlarm() {
        if (pollPi != null) {
            android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
            if (am != null) am.cancel(pollPi);
        }
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "STOP".equals(intent.getAction())) {
            stopPolling();
            stopSelf();
            return START_NOT_STICKY;
        }
        // 冷启动时先建通知渠道，再满足 getForegroundService 的 5 秒前台契约。
        createChannels();
        startForeground(1, buildServiceNotification(lastStatus.isEmpty() ? "初始化..." : lastStatus));
        if (running && intent != null && ACTION_POLL.equals(intent.getAction())) {
            // 闹钟唤醒: 拿短时 WakeLock 做完巡检立刻释放, CPU 其余时间休眠
            pool.execute(() -> {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                android.os.PowerManager.WakeLock wl = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "xc:poll");
                try {
                    wl.acquire(90_000);
                    doPoll();
                } finally {
                    try { wl.release(); } catch (Exception ignore) { }
                }
            });
            return START_STICKY;
        }
        if (!running) startPolling();
        else if (intent != null && "QUIET_CHANGED".equals(intent.getAction())) scheduleNext(1500);
        return START_STICKY;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // 小米等 ROM 划掉最近任务会杀进程并撤销旧闹钟；在回调内立即重排并拉活。
        if (getSharedPreferences(getPackageName(), MODE_PRIVATE).getBoolean(PREF_RUNNING, false)) {
            running = true;
            scheduleNext(1000);
            try {
                startForegroundService(new Intent(this, PollService.class));
            } catch (Exception e) {
                appendLog("任务移除后拉活受限, 已由系统闹钟接管");
            }
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        // 非用户主动停止时保留一次系统级恢复点；STOP 会先把 running 置 false。
        if (running && getSharedPreferences(getPackageName(), MODE_PRIVATE)
                .getBoolean(PREF_RUNNING, false)) {
            scheduleNext(1500);
        }
        running=false;
        closeObserver();
        pool.shutdownNow();
        super.onDestroy();
    }

    private volatile LocalReconnect observer;
    // Accessed only on the serial polling executor.
    boolean missedPoll;
    boolean offline() {
        LocalReconnect current=observer;
        return current!=null && current.offline();
    }
    void networkReady() {
        if (!running || !missedPoll || offline()) return;
        missedPoll=false;
        scheduleNext(1500);
    }
    void waitForNetwork() {
        if (!running) return;
        missedPoll=true;
        lastStatus="已离线 · 联网后自动补查";
        updateServiceNotification();
        scheduleNext(minutesMs(3));
    }
    void closeObserver() {
        LocalReconnect current=observer;
        observer=null;
        if(current!=null)current.close();
    }

    void startPolling() {
        running = true;
        observer=LocalReconnect.watch(this,()->{
            try { pool.execute(this::networkReady); }
            catch(java.util.concurrent.RejectedExecutionException stopped) { /* destroyed */ }
        });
        getSharedPreferences(getPackageName(), MODE_PRIVATE).edit().putBoolean(PREF_RUNNING, true).apply();
        createChannels();

        startForeground(1, buildServiceNotification("初始化..."));
        scheduleNext(1500);
    }

    void stopPolling() {
        running = false;
        closeObserver();
        cancelAlarm();
        getSharedPreferences(getPackageName(), MODE_PRIVATE).edit().putBoolean(PREF_RUNNING, false).apply();
    }

    XcApi buildApi() {
        SharedPreferences p = getSharedPreferences(getPackageName(), MODE_PRIVATE);
        XcApi a = new XcApi();
        a.wm=new WmFeed(getApplicationContext());
        a.token = p.getString("token", "");
        a.uid = parseLong(p.getString("uid", "0"));
        a.silkId = parseLong(p.getString("silk_id", "0"));
        a.cityCode = (int) parseLong(p.getString("city_code", "110100"));
        a.sessionId = p.getString("session_id", "");
        return a;
    }

    static String reminderKey(String scope) {
        return "open_due_" + MonitorData.key(scope);
    }

    static int earliestTarget(SharedPreferences prefs, List<JSONObject> targets, long deadline) {
        int best = -1;
        for (int i = 0; i < targets.size(); i++) {
            long due = prefs.getLong(reminderKey(targets.get(i).optString("id")), 0);
            if (due > 0 && due <= deadline) {
                best = i;
                deadline = due;
            }
        }
        return best;
    }

    void doPoll() {
        if (!running) return;
        nextOpenReminderAt = 0;
        SharedPreferences p = getSharedPreferences(getPackageName(), MODE_PRIVATE);
        String scope = p.getString("place_scope", "gps");
        locationTitle = p.getString("pin", "当前定位");
        int city = parseInt(p.getString("city_code", "110100"), 110100);
        double lat = parseD(p.getString("lat", "39.904200"), 39.904200);
        double lng = parseD(p.getString("lng", "116.407400"), 116.407400);
        if (inQuietHours()) {
            // 静默时段: 不发请求也不唤醒, 直接把下一次闹钟排到静默结束后
            lastStatus = "静默时段";
            updateServiceNotification();
            scheduleNext(msUntilQuietEnd());
            appendLog("静默时段, 跳过本次巡检");
            return;
        }
        if (offline()) {
            waitForNetwork();
            return;
        }
        missedPoll=false;
        if (DeviceRelay.role(this)==2) {
            lastStatus=DeviceRelay.sync(this);
            if (running) {
                updateServiceNotification();
                scheduleNext(minutesMs(Math.max(1,parseInt(p.getString("interval_min","3"),3))));
            }
            return;
        }
        if (!p.contains("legacy_scope"))
            p.edit().putString("legacy_scope", p.getString("poll_scope", "gps")).apply();
        List<JSONObject> targets = MonitorData.selected(p);
        if (!targets.isEmpty()) {
            int index = earliestTarget(p, targets, System.currentTimeMillis());
            if (index < 0) {
                index = Math.floorMod(p.getInt("watch_next", 0), targets.size());
                p.edit().putInt("watch_next", (index + 1) % targets.size()).apply();
            }
            JSONObject target = targets.get(index);
            scope = target.optString("id");
            locationTitle = target.optString("title", "监控地址");
            lat = target.optDouble("lat");
            lng = target.optDouble("lng");
            city = target.optInt("city");
        }
        activeScope = scope;
        consecutiveFails = failures.getOrDefault(scope, 0);
        int interval = parseInt(p.getString("interval_min", "3"), 3);
        if (retryAt.getOrDefault(scope, 0L) > System.currentTimeMillis()) {
            scheduleForTargets(p, targets, minutesMs(interval), retryAt.get(scope));
            return;
        }
        try {
            XcApi api = buildApi();
            api.cityCode = city;
            JSONArray list = api.fetchFeedAll(lat, lng);
            if (!running) return;
            if (!stillSelected(p, scope) || inQuietHours()) {
                scheduleNext(minutesMs(interval));
                return;
            }
            loadLocation(p, scope);
            MonitorData.record(p, scope, list, System.currentTimeMillis());
            handleSuccess(list);
            if (running && !inQuietHours()) {
                try {
                    if (api.warning.isEmpty()) checkPairs(p, scope, list);
                    checkGap(p, scope, list);
                } catch (Exception error) {
                    appendLog("双返或金额差提醒处理失败");
                }
            }
            consecutiveFails = 0;
            lastPollTs = System.currentTimeMillis();
        } catch (XcApi.ApiException e) {
            handleFailure("HTTP " + e.code);
        } catch (Exception e) {
            if (e instanceof java.io.IOException && offline()) {
                waitForNetwork();
                return;
            }
            handleFailure(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        if (!running) return;
        if (DeviceRelay.role(this)==1) lastStatus+=" · "+DeviceRelay.sync(this);
        if (!running) return;
        failures.put(scope, consecutiveFails);
        lastStatus = locationTitle + " · " + lastStatus;
        updateServiceNotification();
        int baseMin = parseInt(p.getString("interval_min", "3"), 3);
        long delay;
        if (consecutiveFails > 0) {
            long backoff = minutesMs(baseMin) * (1L << Math.min(consecutiveFails, 5));
            delay = Math.min(backoff, minutesMs(60));
            retryAt.put(scope, System.currentTimeMillis() + delay);
            if (targets.size() > 1) delay = minutesMs(baseMin);
        } else {
            delay = (long) (minutesMs(baseMin) * (0.75 + Math.random() * 0.5));
        }
        long due = consecutiveFails > 0 ? retryAt.get(scope) : nextOpenReminderAt;
        scheduleForTargets(p, targets, delay, due);
    }

    void scheduleForTargets(SharedPreferences p, List<JSONObject> targets, long delay, long due) {
        p.edit().putLong(reminderKey(activeScope), due).apply();
        if (!targets.isEmpty()) {
            int earliest = earliestTarget(p, targets, Long.MAX_VALUE);
            if (earliest >= 0) due = p.getLong(reminderKey(targets.get(earliest).optString("id")), 0);
        }
        if (due > 0) delay = Math.min(delay, Math.max(1000L, due - System.currentTimeMillis()));
        scheduleNext(delay);
    }

    /** 距静默结束还有多少毫秒 (至少 60s, 避免边界抖动) */
    long msUntilQuietEnd() {
        try {
            SharedPreferences p = getSharedPreferences(getPackageName(), MODE_PRIVATE);
            SimpleDateFormat sdf = new SimpleDateFormat("HH:mm", Locale.ROOT);
            Date now = sdf.parse(sdf.format(new Date()));
            Date end = sdf.parse(p.getString("quiet_end", "07:30"));
            long diff = end.getTime() - now.getTime();
            if (diff < 60_000L) diff += 24 * 3600_000L; // 跨午夜
            return Math.max(diff, 60_000L);
        } catch (Exception e) { return minutesMs(5); }
    }

    static boolean nearby(JSONObject item) {
        double meters = item.optDouble("distance", -1);
        if (meters < 0) return CardAdapter.distanceMeters(item.optString("rate_distance")) <= 3500;
        return meters <= 3500;
    }

    static boolean savedStore(Set<String> keys, JSONObject item, JSONObject store) {
        if (keys.isEmpty()) return false;
        CardAdapter.Card card = new CardAdapter.Card();
        card.platform = store.optInt("store_platform", item.optInt("store_platform"));
        card.name = store.optString("name", "");
        card.percent = item.optBoolean("rate_card");
        card.wm = card.percent && item.optBoolean("waimai");
        StorePairs.identify(card, store);
        return (!card.name.trim().isEmpty() || !card.poi.isEmpty() || !card.localId.isEmpty())
                && keys.contains(CardAdapter.storeKey(card));
    }

    void handleSuccess(JSONArray list) {
        try {
            ensureStateLoaded();
            boolean baseline = !hadPriorState;
            SharedPreferences p = getSharedPreferences(getPackageName(), MODE_PRIVATE);
            boolean cloudFixed = CloudSync.owns(this,activeScope,"xiaocan");
            boolean cloudRate = CloudSync.owns(this,activeScope,"waimai");
            boolean chkAll = p.getBoolean("switch_all", true);
            boolean chkKeyword = p.getBoolean("switch_keyword", true);
            boolean localOnly = p.getBoolean("alert_nearby", false);
            Set<String> saved = p.getBoolean("alert_saved", false)
                    ? getSharedPreferences("favorite_stores", MODE_PRIVATE)
                            .getStringSet("stores", java.util.Collections.emptySet())
                    : java.util.Collections.emptySet();
            String[] keywords = getKeywords();
            int minRebate = parseInt(p.getString("min_rebate_fen", "0"), 0);
            int openLeadMin = Math.max(0, Math.min(60, parseInt(p.getString("open_lead_min", "5"), 5)));
            java.util.Set<String> plats = getPlatforms();
            long nowSec = System.currentTimeMillis() / 1000;
            nextOpenReminderAt = 0;

            HashMap<Long, Boolean> seen = new HashMap<>();
            java.util.LinkedHashMap<Long, JSONObject> upcomingCache = new java.util.LinkedHashMap<>();
            List<String[]> batchNew = new ArrayList<>(); // {store, chip, quota, startText, upcoming}
            int newCount = 0;
            for (int i = 0; i < list.length(); i++) {
                JSONObject it = list.getJSONObject(i);
                long pid = it.optLong("promotion_id", 0);
                if (pid == 0) continue;
                seen.put(pid, true);
                ItemState st = items.get(pid);
                boolean archived = archive.contains(pid);
                boolean isNew = (st == null);
                if (isNew) {
                    st = new ItemState();
                    st.fs = nowSec;
                    st.ls = nowSec;
                    items.put(pid, st);
                    if (!archived) newCount++;
                    if (archived || baseline) st.notifiedNew = true;
                }
                JSONObject store = it.optJSONObject("store") != null ? it.optJSONObject("store") : new JSONObject();
                String storeName = store.optString("name", "");
                int rebate = it.optInt("user_rebate", 0);
                int orderMoney = it.optInt("order_money", 0);
                int quota = MonitorData.quota(it);
                int platform = store.optInt("store_platform", it.optInt("store_platform", 0));
                long startTs = startTimestampSeconds(it);
                boolean upcoming = startTs > nowSec;
                String startText = startTimeText(it, startTs);
                if (st.startTs != startTs) {
                    st.notifiedOpen = false;
                    st.awaitingOpen = false;
                }
                st.startTs = startTs;
                if (upcoming) upcomingCache.put(pid, it);
                st.ls = nowSec;
                if (baseline) {
                    st.notifiedNew = true;
                    st.notifiedOpen = true; // 首次建基线不补发历史活动的开抢提醒
                }

                boolean platOk = plats.isEmpty() || plats.contains(String.valueOf(platform));
                boolean rebateOk = minRebate <= 0 || (it.optBoolean("rate_card")?it.optInt("cap_fen"):rebate) >= minRebate;
                boolean inRange = !localOnly || nearby(it);
                boolean allEligible = inRange && chkAll && platOk && rebateOk;
                boolean favoriteHit = inRange && savedStore(saved, it, store);
                boolean targeted = favoriteHit || (inRange && chkKeyword && keywords.length > 0 && hitKeyword(storeName, keywords));
                String reason = favoriteHit ? "收藏门店" : "关键词";
                String chip = it.optBoolean("rate_card")?(it.optBoolean("waimai")?"歪麦 ":"小蚕 ")+Rates.label(it)+" "+it.optString("rate_cap"):chipText(orderMoney, rebate);

                // 活动上线提醒：未开抢也通知，但标题和正文都明确标注，不再伪装成可抢。
                boolean cloudEvent = it.optBoolean("waimai") ? cloudRate : !it.optBoolean("rate_card") && cloudFixed;
                if (!cloudEvent && !baseline && isNew && !st.notifiedNew) {
                    if (allEligible) {
                        st.notifiedNew = true;
                        // 上线时已经进入提前提醒窗口，则这条“未开抢”本身就是开抢预告，不重复再推。
                        if (upcoming && nowSec >= startTs - openLeadMin * 60L) st.notifiedOpen = true;
                        batchNew.add(new String[]{storeName, chip, String.valueOf(quota), startText, String.valueOf(upcoming)});
                    } else if (targeted) {
                        st.notifiedNew = true;
                        if (upcoming) {
                            notifyAlert("🕒 " + reason + "上新未开抢 · " + chip, storeName, quota, startText + " 开抢");
                            if (nowSec >= startTs - openLeadMin * 60L) st.notifiedOpen = true;
                        } else if (quota > 0) {
                            notifyAlert("🎯 " + reason + "上新 · " + chip, storeName, quota);
                        }
                    }
                }
                // 未开抢阶段的名额变化不误报“补货”。
                if (!cloudEvent && !baseline && !isNew && targeted && !upcoming
                        && st.quota == 0 && quota > 0 && !st.notifiedRestock) {
                    st.notifiedRestock = true;
                    notifyAlert("🎯 " + reason + "补货 · " + chip, storeName, quota);
                }

                // 只对“曾确认未开抢”的活动响一次；避免每日刷新把已开抢活动重复当成开抢。
                if (!baseline && !st.notifiedOpen && startTs > 0
                        && (allEligible || targeted)) {
                    long remindAt = startTs - openLeadMin * 60L;
                    if (upcoming && nowSec < remindAt) {
                        st.awaitingOpen = true;
                        long remindMs = remindAt * 1000L;
                        if (nextOpenReminderAt == 0 || remindMs < nextOpenReminderAt) nextOpenReminderAt = remindMs;
                    } else if (upcoming) {
                        st.awaitingOpen = true;
                        notifyAlert("⏰ 即将开抢 · " + chip, storeName, quota, startText + " 开抢");
                        st.notifiedOpen = true;
                        st.awaitingOpen = false;
                    } else if (st.awaitingOpen) {
                        notifyAlert("🔔 开抢啦 · " + chip, storeName, quota, startText + " 已开始");
                        st.notifiedOpen = true;
                        st.awaitingOpen = false;
                    }
                }
                st.store = storeName;
                st.rebate = rebate;
                st.orderMoney = orderMoney;
                if (upcoming) st.quota = MonitorData.UNKNOWN;
                else if (quota >= 0 || isNew) st.quota = quota;
                if (quota == 0) st.notifiedRestock = false;
            }

            if (!batchNew.isEmpty()) {
                if (batchNew.size() <= 3) {
                    for (String[] b : batchNew) {
                        boolean upcoming = Boolean.parseBoolean(b[4]);
                        String title = (upcoming ? "🕒 上新未开抢 · " : "🆕 上新 · ") + b[1];
                        notifyAlert(title, b[0], Integer.parseInt(b[2]), upcoming ? b[3] + " 开抢" : "");
                    }
                } else {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < batchNew.size(); i++) {
                        String[] b = batchNew.get(i);
                        sb.append(b[0]).append(" ").append(b[1]);
                        if (Boolean.parseBoolean(b[4])) sb.append("（未开抢 ").append(b[3]).append("）");
                        sb.append("\n");
                    }
                    sb.append("… 共 ").append(batchNew.size()).append(" 个新活动");
                    notifySystem("🆕 发现 " + batchNew.size() + " 个新活动", sb.toString().trim());
                }
            }

            Iterator<Long> it = items.keySet().iterator();
            int pruned = 0;
            while (it.hasNext()) {
                Long k = it.next();
                ItemState st = items.get(k);
                if (!seen.containsKey(k) && nowSec - st.ls > 48 * 3600) {
                    it.remove();
                    pruned++;
                    archive.add(k);
                }
            }
            while (archive.size() > 8000) {
                Iterator<Long> ai = archive.iterator();
                if (ai.hasNext()) { ai.next(); ai.remove(); } else break;
            }
            saveArchive();
            saveUpcoming(upcomingCache.values());

            hadPriorState = true;
            saveState();
            lastStatus = "在售 " + list.length() + " · 新增 " + newCount + (pruned > 0 ? " · 清理 " + pruned : "");
            appendLog("巡检 在售 " + list.length() + " · 新增 " + newCount + (baseline ? " (首巡基线, 不推送)" : ""));
        } catch (Exception e) {
            throw new IllegalStateException("活动解析失败", e);
        }
    }

    static long startTimestampSeconds(JSONObject it) {
        long ts = it.optLong("start_timestamp", 0);
        if (ts > 10_000_000_000L) ts /= 1000L; // 兼容毫秒时间戳
        String hour = it.optString("start_time_hour", "").trim();
        try {
            // 官方详情页以 start_time_hour 判断时分；日期仍取绝对时间戳，正确处理跨天活动。
            if (!hour.matches("\\d{1,2}:\\d{2}")) return ts > 0 ? ts : 0;
            String date;
            if (ts > 0) {
                date = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(ts * 1000L));
            } else {
                date = it.optString("start_date", "").trim();
                if (date.length() > 10) date = date.substring(0, 10);
                if (date.isEmpty()) date = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
            }
            Date d = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).parse(date + " " + hour);
            return d == null ? (ts > 0 ? ts : 0) : d.getTime() / 1000L;
        } catch (Exception e) {
            return ts > 0 ? ts : 0;
        }
    }

    static String startTimeText(JSONObject it, long startTs) {
        String hour = it.optString("start_time_hour", "").trim();
        if (!hour.isEmpty()) return hour;
        return startTs > 0 ? new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(new Date(startTs * 1000L)) : "时间待定";
    }

    static boolean isNotStarted(JSONObject it) {
        long startTs = startTimestampSeconds(it);
        return startTs > System.currentTimeMillis() / 1000;
    }

    java.util.Set<String> getPlatforms() {
        java.util.Set<String> s = new java.util.HashSet<>();
        for (String k : getSharedPreferences(getPackageName(), MODE_PRIVATE).getString("platforms", "").split(",")) {
            k = k.trim();
            if (!k.isEmpty()) s.add(k);
        }
        return s;
    }

    // 巡检日志: 最近 100 条, 设置页可视化
    File logFile() { return new File(getFilesDir(), "poll_log.txt"); }

    File archiveFile() { return new File(getFilesDir(), filePrefix + "archive.json"); }

    void loadArchive() {
        try {
            java.io.FileInputStream fi = new java.io.FileInputStream(archiveFile());
            byte[] all = new byte[(int) archiveFile().length()];
            int n = fi.read(all);
            fi.close();
            org.json.JSONArray a = new org.json.JSONArray(new String(all, 0, Math.max(n, 0), "UTF-8"));
            for (int i = 0; i < a.length(); i++) archive.add(a.optLong(i));
        } catch (Exception ignore) { }
    }

    void saveArchive() {
        try {
            org.json.JSONArray a = new org.json.JSONArray();
            for (Long id : archive) a.put(id);
            java.io.FileOutputStream fo = new java.io.FileOutputStream(archiveFile());
            fo.write(a.toString().getBytes("UTF-8"));
            fo.close();
        } catch (Exception ignore) { }
    }

    File upcomingFile() { return new File(getFilesDir(), filePrefix + "upcoming.json"); }

    void saveUpcoming(java.util.Collection<JSONObject> values) {
        try {
            JSONArray a = new JSONArray();
            int n = 0;
            for (JSONObject it : values) {
                if (n++ >= 200) break;
                a.put(it);
            }
            File tmp = new File(upcomingFile().getAbsolutePath() + ".tmp");
            FileOutputStream fo = new FileOutputStream(tmp);
            fo.write(a.toString().getBytes("UTF-8"));
            fo.close();
            if (!tmp.renameTo(upcomingFile())) {
                upcomingFile().delete();
                if (!tmp.renameTo(upcomingFile())) {
                    FileOutputStream direct = new FileOutputStream(upcomingFile());
                    direct.write(a.toString().getBytes("UTF-8"));
                    direct.close();
                }
            }
        } catch (Exception ignore) { }
    }

    static void mergeUpcoming(JSONArray feed, File filesDir, String prefix) {
        try {
            Set<Long> ids = new HashSet<>();
            for (int i = 0; i < feed.length(); i++) {
                ids.add(feed.getJSONObject(i).optLong("promotion_id", 0));
            }
            JSONArray cached = readUpcoming(filesDir, prefix);
            for (int i = 0; i < cached.length(); i++) {
                JSONObject it = cached.getJSONObject(i);
                long pid = it.optLong("promotion_id", 0);
                if (pid != 0 && !ids.contains(pid)) {
                    ids.add(pid);
                    feed.put(it);
                }
            }
        } catch (Exception ignore) { }
    }

    static JSONArray readUpcoming(File filesDir, String prefix) {
        try {
            File f = new File(filesDir, prefix + "upcoming.json");
            if (!f.exists()) return new JSONArray();
            FileInputStream fi = new FileInputStream(f);
            byte[] all = new byte[(int) f.length()];
            int n = fi.read(all);
            fi.close();
            JSONArray src = new JSONArray(new String(all, 0, Math.max(n, 0), "UTF-8"));
            JSONArray out = new JSONArray();
            for (int i = 0; i < src.length(); i++) {
                JSONObject it = src.optJSONObject(i);
                if (it != null && isNotStarted(it)) out.put(it);
            }
            return out;
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    void appendLog(String line) {
        try {
            java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.ROOT);
            String line2 = sdf.format(new Date()) + "  " + line + "\n";
            java.io.FileOutputStream fo = new java.io.FileOutputStream(logFile(), true);
            fo.write(line2.getBytes("UTF-8"));
            fo.close();
            // 裁剪到最近 100 行
            java.io.FileInputStream fi = new java.io.FileInputStream(logFile());
            byte[] all = new byte[(int) logFile().length()];
            int n = fi.read(all);
            fi.close();
            String[] lines = new String(all, 0, Math.max(n, 0), "UTF-8").split("\n");
            if (lines.length > 100) {
                java.io.FileOutputStream fo2 = new java.io.FileOutputStream(logFile());
                StringBuilder sb = new StringBuilder();
                for (int i = lines.length - 100; i < lines.length; i++) sb.append(lines[i]).append('\n');
                fo2.write(sb.toString().getBytes("UTF-8"));
                fo2.close();
            }
        } catch (Exception ignore) { }
    }

    public static String readLogStatic(java.io.File filesDir, int maxLines) {
        try {
            java.io.FileInputStream fi = new java.io.FileInputStream(new java.io.File(filesDir, "poll_log.txt"));
            byte[] all = new byte[(int) new java.io.File(filesDir, "poll_log.txt").length()];
            int n = fi.read(all);
            fi.close();
            String[] lines = new String(all, 0, Math.max(n, 0), "UTF-8").split("\n");
            StringBuilder sb = new StringBuilder();
            for (int i = lines.length - 1; i >= 0 && i >= lines.length - maxLines; i--) sb.append(lines[i]).append('\n');
            return sb.toString();
        } catch (Exception e) { return "暂无巡检记录, 启动监控后这里会显示每次巡检结果"; }
    }

    String readLog(int maxLines) {
        try {
            java.io.FileInputStream fi = new java.io.FileInputStream(logFile());
            byte[] all = new byte[(int) logFile().length()];
            int n = fi.read(all);
            fi.close();
            String[] lines = new String(all, 0, Math.max(n, 0), "UTF-8").split("\n");
            StringBuilder sb = new StringBuilder();
            for (int i = lines.length - 1; i >= 0 && i >= lines.length - maxLines; i--) sb.append(lines[i]).append('\n');
            return sb.toString();
        } catch (Exception e) { return "暂无巡检记录"; }
    }

    static String chipText(int orderMoney, int rebate) {
        String ry = fmtYuan(rebate);
        return orderMoney > 0 ? "满" + fmtYuan(orderMoney) + "返" + ry : "最高返" + ry;
    }

    static String fmtYuan(int fen) {
        return Estimate.money(fen);
    }

    void handleFailure(String why) {
        consecutiveFails++;
        lastStatus = "失败x" + consecutiveFails + " (" + why + ")";
        appendLog("失败 " + why);
        if (consecutiveFails == 10) {
            // 不再自动停止服务 (v1.2 熔断会让监听静默死掉): 通知用户后放慢节奏继续尝试, 网络恢复自动回归
            notifySystem("⚠ 监控连续失败, 已放慢巡检", "原因: " + why + "\n会继续每 60 分钟尝试, 恢复后自动回到正常频率");
        }
    }

    /** 模糊匹配: 去掉括号/中点/空格等符号后比较, 「茶百道(石排店)」也能命中关键词「茶百道」 */
    static String norm(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\u4e00-\\u9fa5a-z0-9]", "");
    }

    boolean hitKeyword(String storeName, String[] keywords) {
        String n = norm(storeName);
        for (String k : keywords) if (!k.isEmpty() && n.contains(norm(k))) return true;
        return false;
    }

    String[] getKeywords() {
        String raw = getSharedPreferences(getPackageName(), MODE_PRIVATE).getString("keywords", "");
        String[] arr = raw.split("[,，\\s]+");
        for (int i = 0; i < arr.length; i++) arr[i] = arr[i].trim().toLowerCase(Locale.ROOT);
        return arr;
    }

    static String normalizeTime(String value) {
        String text = value.trim();
        if (!text.matches("([01]?[0-9]|2[0-3]):[0-5][0-9]")) return "";
        return text.length() == 4 ? "0" + text : text;
    }

    static boolean quietAt(String start, String end, String now) {
        start = normalizeTime(start);
        end = normalizeTime(end);
        if (start.isEmpty() || end.isEmpty()) return false;
        boolean afterStart = now.compareTo(start) >= 0;
        boolean beforeEnd = now.compareTo(end) < 0;
        return start.compareTo(end) < 0 ? afterStart && beforeEnd : afterStart || beforeEnd;
    }

    boolean inQuietHours() {
        SharedPreferences p = getSharedPreferences(getPackageName(), MODE_PRIVATE);
        if (!p.getBoolean("quiet_enabled", true)) return false;
        return quietAt(p.getString("quiet_start", "02:00"), p.getString("quiet_end", "07:30"),
                new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date()));
    }

    // ---------- 持久化 ----------
    File stateFile() { return new File(getFilesDir(), filePrefix + "state.json"); }

    void loadState() {
        try {
            if (!stateFile().exists()) { stateLoaded = true; return; }
            FileInputStream fin = new FileInputStream(stateFile());
            byte[] buf = new byte[(int) stateFile().length()];
            int n = fin.read(buf);
            fin.close();
            JSONObject o = new JSONObject(new String(buf, 0, Math.max(n, 0), "UTF-8"));
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                JSONObject v = o.getJSONObject(k);
                ItemState st = new ItemState();
                st.store = v.optString("store", "");
                st.rebate = v.optInt("rebate", 0);
                st.orderMoney = v.optInt("om", 0);
                st.quota = v.optInt("quota", MonitorData.UNKNOWN);
                st.fs = v.optLong("fs", 0);
                st.ls = v.optLong("ls", v.optLong("fs", 0));
                if (st.ls == 0) st.ls = System.currentTimeMillis() / 1000;
                st.notifiedNew = v.optBoolean("nn", false);
                st.notifiedRestock = v.optBoolean("nr", false);
                st.startTs = v.optLong("st", 0);
                st.notifiedOpen = v.optBoolean("no", false);
                st.awaitingOpen = v.optBoolean("ao", false);
                items.put(Long.parseLong(k), st);
            }
            // 只有成功解析且确实有历史, 才视为「有基线」; 文件损坏/为空 -> 回退首巡静默
            hadPriorState = !items.isEmpty();
        } catch (Exception ignore) {
            items.clear();
            hadPriorState = false;
        }
        stateLoaded = true;
    }

    void ensureStateLoaded() { if (!stateLoaded) loadState(); }

    void saveState() {
        // 原子写: 先写临时文件再改名, 进程被杀也不会留半个坏 JSON
        try {
            java.io.File tmp = new java.io.File(stateFile().getAbsolutePath() + ".tmp");
            writeStateTo(tmp);
            if (!tmp.renameTo(stateFile())) {
                stateFile().delete();
                writeStateTo(stateFile());
            }
            return;
        } catch (Exception ignore) { }
        writeStateTo(stateFile());
    }

    void writeStateTo(java.io.File f) {
        try {
            JSONObject o = new JSONObject();
            for (Map.Entry<Long, ItemState> e : items.entrySet()) {
                ItemState st = e.getValue();
                JSONObject v = new JSONObject();
                v.put("store", st.store);
                v.put("rebate", st.rebate);
                v.put("om", st.orderMoney);
                v.put("quota", st.quota);
                v.put("fs", st.fs);
                v.put("ls", st.ls);
                v.put("nn", st.notifiedNew);
                v.put("nr", st.notifiedRestock);
                v.put("st", st.startTs);
                v.put("no", st.notifiedOpen);
                v.put("ao", st.awaitingOpen);
                o.put(String.valueOf(e.getKey()), v);
            }
            FileOutputStream fo = new FileOutputStream(f);
            fo.write(o.toString().getBytes("UTF-8"));
            fo.close();
        } catch (Exception ignore) { }
    }

    // ---------- 通知 ----------
    static void createPairChannel(NotificationManager manager) {
        NotificationChannel channel = new NotificationChannel(CH_PAIR_PRIORITY,
                "双返上架重点提醒", NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("新增小蚕和歪麦双方有名额的候选门店");
        channel.setVibrationPattern(new long[]{0, 260, 160, 420});
        channel.enableVibration(true);
        manager.createNotificationChannel(channel);
        NotificationChannel restock = new NotificationChannel(CH_RESTOCK_PRIORITY,
                "双返补货重点提醒", NotificationManager.IMPORTANCE_HIGH);
        restock.setDescription("双返候选门店从售罄恢复到双方有名额");
        restock.setVibrationPattern(new long[]{0, 180, 120, 180, 120, 350});
        restock.enableVibration(true);
        manager.createNotificationChannel(restock);
    }

    void createChannels() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createPairChannel(nm);
        nm.createNotificationChannel(new NotificationChannel(CH_ALERT, "活动提醒", NotificationManager.IMPORTANCE_HIGH));
        nm.createNotificationChannel(new NotificationChannel(CH_SERVICE, "监控服务", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CH_SYS, "系统提醒", NotificationManager.IMPORTANCE_DEFAULT));
    }

    void notifyAlert(String title, String storeName, int quota) {
        notifyAlert(title, storeName, quota, "");
    }

    void notifyAlert(String title, String storeName, int quota, String extra) {
        String text = storeName + (extra == null || extra.isEmpty() ? "" : " · " + extra)
                + (extra != null && extra.endsWith(" 开抢") ? "" : " · " + MonitorData.quotaLabel(quota));
        Notification.Builder b = new Notification.Builder(this, CH_ALERT)
                .setSmallIcon(R.drawable.ic_app)
                .setContentTitle(locationTitle + " · " + title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true);
        Intent launch = getPackageManager().getLaunchIntentForPackage(TARGET_APP);
        if (launch != null) b.setContentIntent(PendingIntent.getActivity(this, (int) System.currentTimeMillis(), launch, PendingIntent.FLAG_IMMUTABLE));
        publish(++alertId, b.build(), title, text);
    }

    boolean stillSelected(SharedPreferences p, String scope) {
        List<JSONObject> places = MonitorData.selected(p);
        if (places.isEmpty()) return scope.equals(p.getString("place_scope", "gps"));
        for (JSONObject place : places) if (scope.equals(place.optString("id"))) return true;
        return false;
    }

    void checkGap(SharedPreferences prefs, String scope, JSONArray list) throws Exception {
        int limit = prefs.getInt("gap_limit", -1);
        if (limit < 0) return;
        String field = "gap_" + MonitorData.key(scope);
        String day = new SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new Date());
        JSONObject seen = new JSONObject(prefs.getString(field, "{}"));
        if (!day.equals(seen.optString("day"))) seen = new JSONObject().put("day", day);
        List<String> hits = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.getJSONObject(i);
            if (!MonitorData.matchesGap(item, limit, isNotStarted(item))) continue;
            String id = item.optString("promotion_id");
            JSONObject store = item.optJSONObject("store");
            if (store == null || id.isEmpty() || seen.has(id)) continue;
            int gap = item.optInt("order_money") - item.optInt("user_rebate");
            hits.add(store.optString("name") + " ¥" + Estimate.money(gap));
            seen.put(id, true);
        }
        if (hits.isEmpty() || !running || !stillSelected(prefs, scope) || inQuietHours()) return;
        String text = String.join("、", hits);
        notifySummary(1103, "金额差达标 · " + hits.size() + " 个活动", text, false);
        prefs.edit().putString(field, seen.toString()).apply();
    }

    void checkPairs(SharedPreferences prefs, String scope, JSONArray list) throws Exception {
        boolean priority = prefs.getBoolean("pair_priority", false);
        boolean fresh = priority || prefs.getBoolean("pair_new", false);
        boolean urgentRestock = prefs.getBoolean("pair_restock_priority", false);
        boolean restock = urgentRestock || prefs.getBoolean("pair_restock", false);
        if (!fresh && !restock) return;
        List<CardAdapter.Card> cards = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.getJSONObject(i);
            JSONObject store = item.optJSONObject("store");
            if (store == null || store.optInt("store_platform", item.optInt("store_platform")) != 1) continue;
            CardAdapter.Card card = new CardAdapter.Card();
            card.platform = 1;
            card.name = store.opt("name") instanceof String ? store.optString("name") : "未知店铺";
            card.percent = item.optBoolean("rate_card");
            if (card.percent && !item.optBoolean("waimai")) continue;
            card.notStarted = isNotStarted(item);
            card.quota = MonitorData.quota(item);
            StorePairs.identify(card, store);
            cards.add(card);
        }
        String day = new SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new Date());
        String region = "exact-v1:" + day + ":" + Rates.stableId(scope);
        String field = filePrefix + "pair_snapshot";
        if (prefs.contains("pair_epoch")) region += ":" + prefs.getLong("pair_epoch", 0);
        PairAlerts changes = new PairAlerts(prefs.getString(field, ""), region);
        for (StorePairs.Group group : StorePairs.find(cards)) changes.observe(group);
        if (!running || !stillSelected(prefs, scope)) return;
        prefs.edit().putString(field, changes.snapshot.toString()).apply();
        if (CloudSync.owns(this, scope, "pair")) return;
        if (fresh) for (PairAlerts.Target target : changes.added)
            notifyPair(priority ? PAIR_PRIORITY_ID : 1101, "双返上架", target, scope);
        if (restock) for (PairAlerts.Target target : changes.restocked)
            notifyPair(urgentRestock ? RESTOCK_PRIORITY_ID : 1102, "双返补货", target, scope);
    }

    static String pairChannel(int id) {
        if (id == RESTOCK_PRIORITY_ID) return CH_RESTOCK_PRIORITY;
        return id == PAIR_PRIORITY_ID ? CH_PAIR_PRIORITY : CH_ALERT;
    }

    static String pairRoute(String scope, String key, int id) {
        return "pair." + MonitorData.key(scope) + "." + MonitorData.key(key) + "." + id;
    }

    void notifyPair(int id, String event, PairAlerts.Target target, String scope) {
        String route = pairRoute(scope, target.key, id);
        Intent open = new Intent(this, PairActivity.class).setAction(route)
                .putExtra("show_pairs", true).putExtra("pair_scope", scope).putExtra("pair_key", target.key);
        String title = event + " · " + target.name;
        String detail = "双方有名额，点击查看该店。请核对分店与叠加资格";
        Notification notification = new Notification.Builder(this, pairChannel(id))
                .setSmallIcon(R.drawable.ic_app)
                .setContentTitle(title).setSubText(locationTitle)
                .setContentText(detail).setStyle(new Notification.BigTextStyle().bigText(detail))
                .setContentIntent(PendingIntent.getActivity(this, id, open, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true).build();
        publish(route, id, notification, title, detail);
    }

    void notifySummary(int id, String title, String detail, boolean pairs) {
        Intent open = new Intent(this, HomeActivity.class).putExtra("show_pairs", pairs);
        Notification notification = new Notification.Builder(this, CH_ALERT)
                .setSmallIcon(R.drawable.ic_app)
                .setContentTitle(locationTitle + " · " + title)
                .setContentText(detail)
                .setStyle(new Notification.BigTextStyle().bigText(detail))
                .setContentIntent(PendingIntent.getActivity(this, id, open, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true).build();
        publish(id, notification, title, detail);
    }

    void notifySystem(String title, String text) {
        Notification.Builder b = new Notification.Builder(this, CH_SYS)
                .setSmallIcon(R.drawable.ic_app)
                .setContentTitle(locationTitle + " · " + title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true);
        publish(1001, b.build(), title, text);
    }

    int alertId = 2000;

    void publish(int id, Notification notification, String title, String text) {
        publish(MonitorData.key(activeScope), id, notification, title, text);
    }

    void publish(String tag, int id, Notification notification, String title, String text) {
        if (!running) return;
        DeviceRelay.record(this,id,title,text);
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(notification.getChannelId());
        if (!manager.areNotificationsEnabled() || (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE)) return;
        manager.notify(tag, id, notification);
        String time = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(new Date());
        MonitorData.push(getSharedPreferences(getPackageName(), MODE_PRIVATE),
                time + " · " + locationTitle + "\n" + title + "\n" + text);
    }

    void updateServiceNotification() {
        Notification n = buildServiceNotification(lastStatus);
        startForeground(1, n);                          // 官方更新方式
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(1, n); // MIUI 兜底
    }

    Notification buildServiceNotification(String status) {
        Intent open = new Intent(this, HomeActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH_SERVICE)
                .setSmallIcon(R.drawable.ic_app)
                .setContentTitle("小蚕哨兵监控中")
                .setContentText((lastPollTs == 0 ? "未巡检" : new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(lastPollTs))) + " · " + status)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    static long parseLong(String s) { try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; } }
    static int parseInt(String s, int d) { try { return Integer.parseInt(s.trim()); } catch (Exception e) { return d; } }
    static double parseD(String s, double d) { try { return Double.parseDouble(s.trim()); } catch (Exception e) { return d; } }
    static long minutesMs(int m) { return m * 60_000L; }
}

