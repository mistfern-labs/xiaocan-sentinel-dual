package com.xiaocan.sentinel.dual;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 主页: 附近活动浏览 (纯原生渲染, 滚动由系统接管) */
public class HomeActivity extends Activity {

    Motion motion;
    ListView lv;
    TextView tvLoc, tvStatus, tvEmpty, tvSort;
    EditText etSearch;
    LinearLayout recentSearchItems;
    HorizontalScrollView recentSearches;
    CardAdapter adapter;
    List<CardAdapter.Card> lastCards = new ArrayList<>();
    String[] sortNames = {"默认顺序", "按距离", "按返利", "按名额", "未开抢优先", "返现比例 ↓", "固定返金额差 ↑"};
    SharedPreferences p;
    final Handler main = new Handler(Looper.getMainLooper());
    final ExecutorService pool = Executors.newSingleThreadExecutor();
    volatile boolean fetching = false;
    final ExecutorService verifyPool=Executors.newSingleThreadExecutor();
    RateHistory rateHistory;
    boolean partialList;
    int sortMode() { try { return Integer.parseInt(p.getString("sort_mode", "0")); } catch (Exception e) { return 0; } }

    TextView filterButton(String label) {
        LinearLayout bar = findViewById(R.id.filterBar);
        TextView button = StorePairs.text(bar, label, 13, 0xff075b99, 0, true);
        button.setGravity(android.view.Gravity.CENTER);
        button.setPadding(dp(9), 0, dp(9), 0);
        button.setMinHeight(dp(44));
        button.setBackgroundResource(R.drawable.bg_search);
        return button;
    }

    TextView addFilter(String label, java.util.function.Consumer<Boolean> change) {
        TextView button = filterButton(label);
        button.setOnClickListener(v -> {
            boolean enabled = !button.isSelected();
            button.setSelected(enabled);
            button.setBackgroundResource(enabled ? R.drawable.bg_rate : R.drawable.bg_search);
            button.setTextColor(enabled ? 0xffffffff : 0xff075b99);
            change.accept(enabled);
            adapter.applyFilter();
            lv.setSelection(0);
        });
        return button;
    }

    String lastRefresh = "尚未刷新";

    void addChoice(String[] labels, int initial, String title, java.util.function.IntConsumer change) {
        LinearLayout bar = findViewById(R.id.filterBar);
        TextView button = StorePairs.text(bar, labels[initial] + " ▾", 13, 0xff075b99, 0, true);
        button.setGravity(android.view.Gravity.CENTER);
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setMinHeight(dp(44));
        button.setBackgroundResource(R.drawable.bg_search);
        button.setTag(initial);
        if (initial != 0) {
            button.setBackgroundResource(R.drawable.bg_rate);
            button.setTextColor(0xffffffff);
        }
        button.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle(title).setSingleChoiceItems(labels, (int) button.getTag(), (dialog, index) -> {
                    button.setTag(index);
                    button.setText(labels[index] + " ▾");
                    button.setBackgroundResource(index == 0 ? R.drawable.bg_search : R.drawable.bg_rate);
                    button.setTextColor(index == 0 ? 0xff075b99 : 0xffffffff);
                    change.accept(index);
                    adapter.applyFilter();
                    lv.setSelection(0);
                    dialog.dismiss();
                }).setNegativeButton("取消", null).show());
    }

    void highlight(){
        int[] selectors={R.id.allTypes,R.id.fixedOnly,R.id.percentOnly,R.id.pairsOnly};
        String[] labels={"全部","实付返","比例返","美团双返试算"};
        int[] nums = adapter.counts;
        TextView summary = findViewById(R.id.resultSummary);
        String count = adapter.getCount() + (adapter.kind == 3 ? " 家候选门店" : " 个活动");
        summary.setText((fetching && area==null ? "刷新中…" : count) + "  ·  " + lastRefresh);

        for(int i=0;i<selectors.length;i++){
            TextView t=findViewById(selectors[i]);
            t.setText(i==3?labels[i]+"   ·   "+nums[i]+" 家"+(adapter.kind==3?"    已筛选":"    ›"):labels[i]+"  "+nums[i]);
            if(i<3){
                t.setSelected(adapter.kind==i);
                ((JellyRow)t.getParent()).select(adapter.kind);
                continue;
            }
            t.setTextColor(adapter.kind==i?0xffffffff:i==3?0xff075B99:0xff446482);
            t.setBackgroundResource(adapter.kind==i?R.drawable.bg_rate:i==3?R.drawable.offer_link:0);
        }
    }
    void showResult(){
        highlight();
        if(fetching && area==null && !partialList)return;
        boolean empty=adapter.getCount()==0;
        tvSort.setText(adapter.kind == 3 && adapter.sortNet ? "净花升序 ▾" : sortNames[sortMode()] + " ▾");
        tvEmpty.setText(adapter.platformFilter > 1 && adapter.kind == 3 ? "双返仅支持美团，请切换平台" :
            adapter.stockOnly || adapter.noReviewOnly || adapter.hideSoldOut || adapter.maxMeters > 0 || adapter.platformFilter > 0 ? "没有符合条件的结果，试试放宽筛选" :
            adapter.favoritesOnly ? "当前结果中没有收藏门店，点 ☆ 可收藏" :
            adapter.kind == 3 && adapter.profitOnly ? "没有符合条件的组合，试试取消筛选" :
            !adapter.query.isEmpty()?"未找到符合条件的店铺，试试清空搜索":
            adapter.kind==3?"当前列表暂无同时提供两种返现的美团门店\n点击右上角刷新，或稍后再试":"暂无符合条件的活动");
        if(fetching && empty)tvEmpty.setText("正在查询活动…");
        tvEmpty.setVisibility(empty?View.VISIBLE:View.GONE);
        lv.setVisibility(empty?View.GONE:View.VISIBLE);
    }
    void applySort() {
        int m = sortMode();
        adapter.offerSort = m;
        List<CardAdapter.Card> ordered = new ArrayList<>(lastCards);
        if (m == 1) {
            ordered.sort((a, b) -> Float.compare(a.meters, b.meters));
        } else if (m == 2) {
            ordered.sort((a, b) -> a.percent!=b.percent?Boolean.compare(a.percent,b.percent):Integer.compare(b.percent?b.bp:b.rebateVal,a.percent?a.bp:a.rebateVal));
        } else if (m == 3) {
            ordered.sort((a, b) -> Integer.compare(b.quota, a.quota));
        } else if (m == 4) {
            ordered.sort((a, b) -> Boolean.compare(b.notStarted, a.notStarted));
        }
        adapter.setData(ordered);if(area==null && !fetching)motion.reveal();
    }


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        p = getSharedPreferences(getPackageName(), MODE_PRIVATE);
        // 权限申请统一由首启引导页 / 设置页权限检查负责, 主页不再弹窗
        setContentView(R.layout.activity_home);
        lv = findViewById(R.id.listView);
        motion=new Motion(lv);
        lv.setOnTouchListener((v,e)->{if(e.getActionMasked()==0)motion.stop();return false;});
        for(int id:new int[]{R.id.btnSettings,R.id.tvSort,R.id.tvLoc,R.id.btnRefresh,R.id.allTypes,R.id.fixedOnly,R.id.percentOnly,R.id.pairsOnly})Motion.press(findViewById(id));
        tvLoc = findViewById(R.id.tvLoc);
        tvLoc.setOnClickListener(v->new PlacePicker(this).dialog.show());
        tvStatus = findViewById(R.id.tvStatus);
        tvEmpty = findViewById(R.id.tvEmpty);
        etSearch = findViewById(R.id.etSearch);
        etSearch.setOnFocusChangeListener((v,focus)->{
            View bar=(View)v.getParent();
            bar.animate().scaleX(focus?1.018f:1f).scaleY(focus?1.04f:1f).translationZ(focus?5:0).setDuration(180).start();
            updateRecentSearches();
        });
        adapter = new CardAdapter(this, this::showResult);
        int[] ranges = {0, 1000, 3000, 5000, 10000, 1000000};
        int saved = this instanceof PairActivity ? 0 : p.getInt("searchRangeMeters", 0);
        int selected = Math.max(0, java.util.Arrays.binarySearch(ranges, saved));
        adapter.maxMeters = ranges[selected];
        if(!(this instanceof PairActivity))addChoice(new String[]{"默认（距离不限）", "1 km 内", "3 km 内", "5 km 内", "10 km 内", "1000 km 内"},
                selected, "搜索范围 · 3 km 起多点补搜，1000 km 可追加城市", index -> {
                    if(adapter.maxMeters==ranges[index])return;
                    adapter.maxMeters = ranges[index];
                    if (index == 0) p.edit().remove("searchRangeMeters").apply();
                    else p.edit().putInt("searchRangeMeters", adapter.maxMeters).apply();
                    cancelSearch();
                    lastCards=new ArrayList<>();
                    adapter.setData(lastCards);
                    locateAndFetch();
                });
        rateHistory=new RateHistory(this);
        TextView recover=filterButton("找回比例返");
        recover.setOnClickListener(v->rateHistory.open());
        addAreaControls();
        TextView savedSearch = filterButton("常用搜索 ▾");
        savedSearch.setOnClickListener(v -> showSavedSearches());
        addFilter("只看免评价", enabled -> adapter.noReviewOnly = enabled);
        TextView stock = addFilter("只看可抢", enabled -> adapter.stockOnly = enabled);
        addFilter("隐藏已抢光", enabled -> adapter.hideSoldOut = enabled);
        addChoice(new String[]{"全部平台", "美团", "淘宝闪购", "京东"}, 0, "活动平台", index -> adapter.platformFilter = index);
        addFilter("只看收藏", enabled -> adapter.favoritesOnly = enabled);
        TextView profit = addFilter("只看预计净赚", enabled -> adapter.profitOnly = enabled);
        TextView net = addFilter("净花 ↑", enabled -> adapter.sortNet = enabled);
        View[] pairFilters = {profit, net};
        for (View filter : pairFilters) filter.setVisibility(View.GONE);
        tvSort = findViewById(R.id.tvSort);
        tvSort.setText(sortNames[sortMode()] + " ▾");
        tvSort.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("选择排序方式")
                .setSingleChoiceItems(sortNames, sortMode(), (dialog, which) -> {
                    p.edit().putString("sort_mode", String.valueOf(which)).apply();
                    tvSort.setText(sortNames[which] + " ▾");
                    adapter.sortNet = false;
                    net.setSelected(false);
                    net.setBackgroundResource(R.drawable.bg_search);
                    net.setTextColor(0xff075b99);
                    applySort();
                    dialog.dismiss();
                })
                .setNegativeButton("取消", null)
                .show());
        lv.setAdapter(adapter);
        int[] selectors={R.id.allTypes,R.id.fixedOnly,R.id.percentOnly,R.id.pairsOnly};
        for(int i=0;i<selectors.length;i++){
            final int k=i;
            findViewById(selectors[i]).setOnClickListener(v->{
                if(adapter.kind==k){lv.smoothScrollToPosition(0);return;} adapter.kind=k;
                stock.setText(k == 3 ? "双方有货" : "只看可抢");
                for (View filter : pairFilters) filter.setVisibility(k == 3 ? View.VISIBLE : View.GONE);
                adapter.applyFilter();
                lv.setSelection(0);motion.reveal();
            });
        }
        highlight();
        lv.setEmptyView(tvEmpty);
        if (getIntent().getBooleanExtra("show_pairs", false)) {
            findViewById(R.id.pairsOnly).performClick();
        }

        findViewById(R.id.btnRefresh).setOnClickListener(v -> {
            if(fetching && area!=null)stopArea();
            else if(!fetching){areaCache=new AreaSearch.Cache();locateAndFetch();}
        });
        findViewById(R.id.btnSettings).setOnClickListener(v ->
                {
                    startActivity(new Intent(this, SettingsActivity.class).putExtra("origin", Motion.origin(v)));
                    overridePendingTransition(0, 0);
                });

        if (!p.getBoolean("onboarded", false)) {
            startActivity(new Intent(this, OnboardingActivity.class));
        }
        findViewById(R.id.btnClear).setOnClickListener(v -> {
            etSearch.setText("");
        });
        recentSearchItems = findViewById(R.id.recentSearchItems);
        recentSearches = findViewById(R.id.recentSearches);
        etSearch.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER
                    && event.getAction() == android.view.KeyEvent.ACTION_UP)) {
                saveRecentSearch(etSearch.getText().toString());
                etSearch.clearFocus();
                ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                        .hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
                return true;
            }
            return false;
        });
        etSearch.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) {
                adapter.setQuery(s.toString());
                findViewById(R.id.btnClear).setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                updateRecentSearches();
            }
        });

        if (!p.contains("uid")) {
            p.edit()
             .putString("uid", "0")
             .putString("silk_id", "0")
             .putString("city_code", "110100")
             .putString("lat", "39.904200")
             .putString("lng", "116.407400")
             .putString("session_id", "")
             .putString("interval_min", "3")
             .putString("quiet_start", "02:00")
             .putString("quiet_end", "07:30")
             .putBoolean("switch_all", true)
             .putBoolean("switch_keyword", true)
             .apply();
        }
    }

    void showSavedSearches() {
        List<String> saved = searchValues("saved_searches");
        String current = adapter.query;
        List<String> options = new ArrayList<>();
        if (!current.isEmpty() && !saved.contains(current)) options.add("＋ 保存当前搜索");
        int offset = options.size();
        options.addAll(saved);
        android.app.AlertDialog.Builder dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("常用搜索 · 例：咖啡，奶茶，!机场")
                .setNegativeButton("关闭", null);
        if (options.isEmpty()) {
            dialog.setMessage("先在首页输入店名，再来这里保存。逗号分隔多个店名，词前加 ! 排除。");
        } else {
            dialog.setItems(options.toArray(new String[0]), (dlg, index) -> {
                if (index < offset) {
                    saved.add(0, current);
                    saveShortcuts(saved);
                    showSavedSearches();
                } else {
                    String value = saved.get(index - offset);
                    etSearch.setText(value);
                    etSearch.setSelection(value.length());
                    etSearch.clearFocus();
                    lv.setSelection(0);
                }
            });
        }
        if (!saved.isEmpty()) dialog.setNeutralButton("移除常用", (dlg, which) ->
                new android.app.AlertDialog.Builder(this).setTitle("选择要移除的搜索")
                        .setItems(saved.toArray(new String[0]), (list, index) -> {
                            saved.remove(index);
                            saveShortcuts(saved);
                            showSavedSearches();
                        }).setNegativeButton("取消", null).show());
        dialog.show();
    }

    void saveShortcuts(List<String> saved) {
        p.edit().putString("saved_searches", new JSONArray(saved).toString()).apply();
    }

    List<String> recentSearchValues() {
        return searchValues("recent_searches");
    }

    List<String> searchValues(String key) {
        LinkedHashSet<String> searches = new LinkedHashSet<>();
        try {
            JSONArray saved = new JSONArray(p.getString(key, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                String value = saved.optString(i, "").trim();
                if (!value.isEmpty()) searches.add(value);
            }
        } catch (Exception ignored) { }
        return new ArrayList<>(searches);
    }

    void saveRecentSearch(String query) {
        String value = query == null ? "" : query.trim();
        if (value.isEmpty()) return;
        List<String> searches = recentSearchValues();
        searches.remove(value);
        searches.add(0, value);
        if (searches.size() > 6) searches = new ArrayList<>(searches.subList(0, 6));
        p.edit().putString("recent_searches", new JSONArray(searches).toString()).apply();
        updateRecentSearches();
    }

    void updateRecentSearches() {
        if (recentSearchItems == null || recentSearches == null || etSearch == null) return;
        recentSearchItems.removeAllViews();
        if (etSearch.length() > 0) {
            recentSearches.setVisibility(View.GONE);
            return;
        }
        List<String> searches = recentSearchValues();
        recentSearches.setVisibility(searches.isEmpty() ? View.GONE : View.VISIBLE);
        TextView label = new TextView(this);
        label.setText("最近搜索 · 长按删除");
        label.setTextColor(0xff637e97);
        label.setTextSize(11);
        label.setGravity(android.view.Gravity.CENTER_VERTICAL);
        label.setPadding(0, 0, dp(8), 0);
        recentSearchItems.addView(label);
        for (String search : searches) {
            TextView chip = new TextView(this);
            chip.setText(search);
            chip.setTextColor(0xff446482);
            chip.setTextSize(12);
            chip.setSingleLine(true);
            chip.setBackgroundResource(R.drawable.bg_search);
            chip.setPadding(dp(10), dp(5), dp(10), dp(5));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            params.rightMargin = dp(6);
            recentSearchItems.addView(chip, params);
            chip.setOnLongClickListener(v -> {
                List<String> remaining = recentSearchValues();
                remaining.remove(search);
                p.edit().putString("recent_searches", new JSONArray(remaining).toString()).apply();
                updateRecentSearches();
                return true;
            });
            chip.setOnClickListener(v -> {
                etSearch.setText(search);
                etSearch.setSelection(etSearch.length());
                saveRecentSearch(search);
            });
        }
        TextView clear = new TextView(this);
        clear.setText("清除");
        clear.setTextColor(0xff637e97);
        clear.setTextSize(11);
        clear.setGravity(android.view.Gravity.CENTER_VERTICAL);
        clear.setPadding(dp(4), dp(5), dp(2), dp(5));
        recentSearchItems.addView(clear);
        clear.setOnClickListener(v -> {
            p.edit().remove("recent_searches").apply();
            updateRecentSearches();
        });
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean running = p.getBoolean(PollService.PREF_RUNNING, false);
        if (running) {
            // 自愈: 标记为运行中但服务可能已被系统/安装更新杀掉, 打开 App 必定拉活
            Intent keep = new Intent(this, PollService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(keep); else startService(keep);
        }
        tvStatus.setText(running ? "监听中" : "已停止");
        tvStatus.setBackgroundResource(running ? R.drawable.bg_chip_green : R.drawable.bg_search);
        tvStatus.setTextColor(running ? 0xFF086392 : 0xFF536D82);
        tvSort.setText(sortNames[sortMode()] + " ▾");
        updateRecentSearches();
        if (!lastCards.isEmpty()) showResult();
        if (!stopped && area==null && !fetching && lastCards.isEmpty()) locateAndFetch();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (req == 1) {
            boolean ok = false;
            for (int r : results) if (r == PackageManager.PERMISSION_GRANTED) ok = true;
            locateAndFetch();
        }
    }

    AreaSearch area;
    AreaSearch.Cache areaCache=new AreaSearch.Cache();
    TextView nextArea, addRegion, refresh;
    CharSequence refreshLabel;
    boolean stopped;
    void addAreaControls(){
        refresh=findViewById(R.id.btnRefresh);
        refreshLabel=refresh.getText();
        nextArea=findViewById(R.id.nextArea);
        addRegion=findViewById(R.id.addRegion);
        nextArea.setOnClickListener(v->{
            if(area!=null && !fetching)runArea(area);
        });
        addRegion.setOnClickListener(v->{
            AreaSearch current=area;
            if(current==null || fetching)return;
            new PlacePicker(this,place->{
                if(area!=current || fetching)return;
                AreaSearch.Point p=new AreaSearch.Point(place.optDouble("lat"),place.optDouble("lng"),place.optInt("city"));
                int old=current.points.size();
                if(!current.addRegion(p)){
                    Toast.makeText(this,"请选择 1000 公里内未搜索过、城市信息完整的地点",Toast.LENGTH_LONG).show();
                    return;
                }
                // Prioritize the selected district over remaining nearby points.
                java.util.Collections.rotate(current.points.subList(current.done,current.points.size()),current.points.size()-old);
                runArea(current);
            }).dialog.show();
        });
    }
    void controls(){
        boolean idle=area!=null && !fetching;
        nextArea.setVisibility(idle && area.done<area.points.size()?View.VISIBLE:View.GONE);
        addRegion.setVisibility(idle && area.done>0 && area.limit==1000000?View.VISIBLE:View.GONE);
        refresh.setText(area!=null && fetching?"停止":refreshLabel);
    }
    void cancelSearch(){
        generation++;
        area=null;
        stopped=false;
        fetching=false;
        controls();
    }
    void stopArea(){
        generation++;
        stopped=true;
        fetching=false;
        rateHistory.remember(lastCards);
        lastRefresh="已停止 · "+area.done+"/"+area.points.size()+" 点";
        controls();
        showResult();
        if(lastCards.isEmpty())tvEmpty.setText("已停止，可继续搜索");
    }
    @Override protected void onDestroy(){
        generation++;
        if(rateHistory!=null)rateHistory.ticket++;
        verifyPool.shutdownNow();
        pool.shutdownNow();
        super.onDestroy();
    }
    void runArea(AreaSearch session){
        int request=++generation;
        int start=session.done;
        int end=Math.min(session.points.size(),start+(session.limit>=10000?7:9));
        List<AreaSearch.Point> batch=new ArrayList<>(session.points.subList(start,end));
        AreaSearch.Cache cache=areaCache;
        String scope=adapter.scope;
        String prefix=PollService.prefix(p,scope);
        XcApi api=buildApi();
        api.cancelled=()->generation!=request;
        // Deliver the center in slices while the remaining pages are loading.
        api.preview=rows->{
            if(request!=generation)return;
            try{
                List<CardAdapter.Card> chunk=buildCards(rows,prefix);
                main.post(()->{
                    if(request!=generation || area!=session || isDestroyed())return;
                    session.merge(session.center,chunk);
                    lastCards=new ArrayList<>(session.results.values());
                    lastRefresh="中心点 · 已找到 "+lastCards.size()+" 条";
                    applySort();
                });
            }catch(Exception ignored){ /* final result still follows */ }
        };
        stopped=false;
        fetching=true;
        controls();
        lastRefresh="搜索 "+(start+1)+"/"+session.points.size()+" 点";
        showResult();
        pool.execute(()->{
            for(int i=0;i<batch.size();i++){
                if(request!=generation)return;
                AreaSearch.Point pt=batch.get(i);
                int index=start+i;
                if(index!=0)api.preview=null;
                boolean failed=false,hit=false,limited=false;
                List<CardAdapter.Card> found=new ArrayList<>();
                try{
                    api.cityCode=pt.city;
                    api.fixedPages=index==0?40:2;
                    api.ratePages=index==0?12:4;
                    api.xcPages=index==0?10:2;
                    String key=api.uid+"/"+api.silkId+"/"+api.cityCode+"/"+pt.lat+"/"+pt.lng+"/"+api.fixedPages;
                    String data=index==0?null:cache.get(key,android.os.SystemClock.elapsedRealtime());
                    JSONArray items;
                    if(data!=null){
                        hit=true;
                        items=new JSONArray(data);
                    }else{
                        items=api.fetchFeedAll(pt.lat,pt.lng);
                        if(generation!=request)return;
                        failed=!api.warning.isEmpty();
                        if(index!=0 && !failed)cache.put(key,items.toString(),android.os.SystemClock.elapsedRealtime());
                    }
                    if(index==0){
                        MonitorData.record(p,scope,items,System.currentTimeMillis());
                        PollService.mergeUpcoming(items,getFilesDir(),prefix);
                    }
                    found=buildCards(items,prefix);
                }catch(InterruptedException cancelled){return;}
                catch(Exception e){
                    failed=true;
                    limited=e instanceof XcApi.ApiException && ((XcApi.ApiException)e).code==429;
                }
                if(request!=generation)return;
                final boolean incomplete=failed, cached=hit, pause=limited;
                final List<CardAdapter.Card> cards=found;
                main.post(()->{
                    if(request!=generation || area!=session || isDestroyed())return;
                    session.merge(pt,cards);
                    if(incomplete)session.failures++;
                    if(cached)session.hits++;
                    session.done=pause?index:index+1;
                    fetching=!pause && session.done<end;
                    stopped=pause;
                    lastRefresh=(pause?"请求受限，稍后继续":fetching?"搜索中":session.done<session.points.size()?"本批完成":"已搜")
                        +" "+session.done+"/"+session.points.size()+" 点"
                        +(session.failures>0?" · "+session.failures+" 点不完整":"")
                        +(session.hits>0?" · 缓存 "+session.hits:"");
                    lastCards=new ArrayList<>(session.results.values());
                    controls();
                    applySort();
                    if(!fetching)rateHistory.remember(lastCards);
                    if(!fetching && lastCards.isEmpty() && session.failures>0)
                        tvEmpty.setText("未获取到范围内活动，部分地点请求失败，请稍后刷新");
                });
                if(limited)return;
            }
        });
    }


    volatile int generation;
    void pin(JSONObject place){
        double lat=place.optDouble("lat"),lng=place.optDouble("lng");
        cancelSearch();
        SharedPreferences.Editor e=p.edit();
        if(!p.contains("pin"))e.putString("gps_city",p.getString("city_code","110100"));
        e.putString("pin",place.optString("title")).putString("lat",String.valueOf(lat))
          .putString("lng",String.valueOf(lng)).putString("place_scope",place.optString("id"))
          .putString("city_code",String.valueOf(place.optInt("city",0))).apply();
        resetResults();locateAndFetch();
    }

    void resetResults(){
        lastRefresh = "尚未刷新";
        fetching=false;lastCards=new ArrayList<>();adapter.setData(lastCards);etSearch.setText("");
    }
    void useGps(){
        cancelSearch();
        int ticket=++generation;
        fetching=false;
        tvLoc.setText("手机定位中…");
        LocHelper.fix(this,(lat,lng,src)->main.post(()->{
            if(isDestroyed()||ticket!=generation)return;
            if(lat==0||lng==0){
                Toast.makeText(this,"定位失败，保留原地址",Toast.LENGTH_SHORT).show();
                locateAndFetch();return;
            }
            p.edit().remove("pin").putString("place_scope","gps")
              .putString("city_code",p.getString("gps_city",p.getString("city_code","110100"))).apply();
            resetResults();applyGps(lat,lng,ticket);
        }));
    }
    void applyGps(double lat,double lng,int ticket){
        p.edit().putString("lat",String.valueOf(lat)).putString("lng",String.valueOf(lng)).apply();
        tvLoc.setText("⌖ 手机定位 · 切换地址 ▾");
        CityResolver.city(this,lat,lng,city->{
            if(ticket==generation&&!isDestroyed()&&city!=null&&!city.isEmpty())
                tvLoc.setText("⌖ "+city+" · 切换地址 ▾");
        });
        fetchWith(lat,lng);
    }
    void locateAndFetch(){
        if(fetching)return;
        int ticket=++generation;
        if(p.contains("pin")){
            tvLoc.setText("⌖ "+p.getString("pin","")+"  ▾");
            fetchWith(prefsLat(),prefsLng());return;
        }
        if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){
            tvLoc.setText("⌖ 默认位置 · 切换地址 ▾");fetchWith(prefsLat(),prefsLng());return;
        }
        tvLoc.setText("⌖ 定位中 · 选择地址 ▾");
        LocHelper.fix(this,(lat,lng,src)->main.post(()->{
            if(isDestroyed()||ticket!=generation)return;
            if(lat!=0&&lng!=0)applyGps(lat,lng,ticket);
            else{tvLoc.setText("⌖ 上次位置 · 切换地址 ▾");fetchWith(prefsLat(),prefsLng());}
        }));
    }

    void fetchWith(double lat, double lng) {
        fetchWith(lat, lng, p.getString("place_scope", "gps"), null);
    }

    void fetchWith(double lat, double lng, String scope, Integer city) {
        if (fetching) return;
        partialList=false;
        rateHistory.origin(scope,lat,lng,city==null?buildApi().cityCode:city);
        if(adapter.maxMeters>=3000 && !(this instanceof PairActivity)){
            area=new AreaSearch(new AreaSearch.Point(lat,lng,buildApi().cityCode),adapter.maxMeters);
            adapter.scope=scope;
            lastCards=new ArrayList<>();
            adapter.setData(lastCards);
            runArea(area);
            return;
        }
        final int request=generation;
        fetching = true;
        highlight();
        tvEmpty.setText("正在获取附近活动…");
        tvEmpty.setVisibility(View.VISIBLE);
        lv.setVisibility(View.GONE);
        pool.execute(() -> {
            try {
                if(request!=generation)return;
                XcApi api = buildApi();
                if (city != null) api.cityCode = city;
                api.obsolete=()->request!=generation;
                if(!(this instanceof PairActivity))api.preview=rows->{
                    if(request!=generation)return;
                    try{
                        List<CardAdapter.Card> preview=buildCards(rows,PollService.prefix(p,scope));
                        int w=api.wmRead,x=api.xcRead;
                        main.post(()->{
                            if(request!=generation || isDestroyed())return;
                            partialList=true;
                            adapter.scope=scope;
                            lastRefresh="歪麦 "+w+" 页 · 小蚕比例 "+x+" 页";
                            lastCards=preview;
                            applySort();
                        });
                    }catch(Exception ignored){}
                };
                JSONArray items = api.fetchFeedAll(lat, lng);
                if (request != generation) return;
                MonitorData.record(p, scope, items, System.currentTimeMillis());
                String prefix = PollService.prefix(p, scope);
                PollService.mergeUpcoming(items, getFilesDir(), prefix);
                List<CardAdapter.Card> cards = buildCards(items, prefix);
                main.post(() -> {
                    if(request!=generation||isDestroyed())return;
                    adapter.scope = scope;
                    lastCards = cardsForDisplay(cards);
                    partialList=false;
                    rateHistory.remember(lastCards);
                    String time = new SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(new Date());
                    lastRefresh = (api.warning.isEmpty() ? "" : "部分刷新 · ") + time
                        +" · 歪麦 "+api.wmRead+" 页 / 小蚕比例 "+api.xcRead+" 页";
                    fetching = false;
                    applySort();
                    if(!api.warning.isEmpty())Toast.makeText(this,api.warning,Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                main.post(() -> {
                    if(request!=generation||isDestroyed())return;
                    fetching = false;
                    if (!lastCards.isEmpty()) {
                        showResult();
                        Toast.makeText(this, "刷新失败，保留上次结果", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    highlight();
                    tvEmpty.setText("获取失败: " + e.getMessage() + "\n点⟳重试");
                    tvEmpty.setVisibility(View.VISIBLE);
                    lv.setVisibility(View.GONE);
                    Toast.makeText(this, "刷新失败", Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    List<CardAdapter.Card> cardsForDisplay(List<CardAdapter.Card> cards) {
        return cards;
    }

    List<CardAdapter.Card> buildCards(JSONArray items, String prefix) throws Exception {

        Set<Long> fresh = loadFreshIds(prefix);
        List<CardAdapter.Card> cards = new ArrayList<>();
        // 一条活动一张卡，不再把同店活动合并隐藏；列表与巡检使用同一份全量数据。
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);

            JSONObject st = it.optJSONObject("store") != null ? it.optJSONObject("store") : new JSONObject();

            CardAdapter.Card c = new CardAdapter.Card();
            c.key = it.optLong("promotion_id", it.optLong("same_group_id", i));
            c.name = st.opt("name") instanceof String ? st.optString("name") : "未知店铺";
            c.icon = st.optString("icon", "");
            if (c.icon.isEmpty()) c.icon = it.optString("icon", "");
            c.platform = st.optInt("store_platform", it.optInt("store_platform", 0));
            int dist = it.optInt("distance", -1);
            if (dist >= 0) c.meters = dist;
            c.distText = dist >= 0 ? (dist >= 1000 ? String.format("%.1fkm", dist / 1000.0) : dist + "m") : "";
            c.acts = 1;
            c.extraText = null;
            int om = it.optInt("order_money", 0);
            int rb = it.optInt("user_rebate", 0);
            // 官方语义: rebate_condition==99 -> 无需评价; order_money==0 -> 无实付要求
            c.noReview = it.optInt("rebate_condition", 0) == 99;
            c.wm=it.optBoolean("waimai");
            c.rebateVal = rb; c.threshold=om; c.cap=it.optInt("cap_fen");
            c.rebateText = PollService.chipText(om, rb);
            if (om == 0) c.extraText = "无实付要求";
            else {
                JSONObject pc = it.optJSONObject("promotion_condition");
                if (pc != null && pc.length() > 0) c.extraText = "券专享";
            }
            if(it.optBoolean("rate_card")){
                c.percent=true;c.wm=it.optBoolean("waimai");c.xcRate=!c.wm;
                c.bp=it.optInt("rate_bp");
                c.rebateText=Rates.label(it);
                c.extraText=it.optString("rate_cap");
            }
            if(c.percent||c.wm){
                c.distText=it.optString("rate_distance",c.distText);
                if(c.distText.trim().isEmpty())c.distText="距离未知";
                if (dist < 0) c.meters = CardAdapter.distanceMeters(c.distText);
            }
            c.shopPoint=AreaSearch.Point.read(st);
            if(c.shopPoint==null)c.shopPoint=AreaSearch.Point.read(st.optJSONObject("store_info"));
            if(c.shopPoint==null)c.shopPoint=AreaSearch.Point.read(it.optJSONObject("store_location"));
            StorePairs.identify(c,st);
            c.notStarted = PollService.isNotStarted(it);
            c.timeText = c.notStarted
                    ? "未开抢 · " + it.optString("start_time_hour", "时间待定") + " 开抢"
                    : (it.optString("start_time_hour", "00:00")) + "-" + (it.optString("end_time_hour", "23:59")) + " 可抢";
            if(c.percent||c.wm)c.timeText=it.optString("rate_note","以平台为准");
            c.quota = MonitorData.quota(it);
            c.isNew = fresh.contains(it.optLong("promotion_id", 0));
            cards.add(c);
        }
        Rates.resolveLocations(cards);
        return cards;
    }

    Set<Long> loadFreshIds(String prefix) {
        Set<Long> fresh = new HashSet<>();
        try {
            File f = new File(getFilesDir(), prefix + "state.json");
            if (!f.exists()) return fresh;
            FileInputStream fin = new FileInputStream(f);
            byte[] buf = new byte[(int) f.length()];
            int n = fin.read(buf);
            fin.close();
            JSONObject o = new JSONObject(new String(buf, 0, Math.max(n, 0), "UTF-8"));
            long now = System.currentTimeMillis() / 1000;
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                long fs = o.getJSONObject(k).optLong("fs", 0);
                if (fs > 0 && now - fs < 1800) fresh.add(Long.parseLong(k));
            }
        } catch (Exception ignore) { }
        return fresh;
    }

    double prefsLat() { try { return Double.parseDouble(p.getString("lat", "39.904200")); } catch (Exception e) { return 39.904200; } }
    double prefsLng() { try { return Double.parseDouble(p.getString("lng", "116.407400")); } catch (Exception e) { return 116.407400; } }

    XcApi buildApi() {
        XcApi a = new XcApi();
        a.wm=new WmFeed(getApplicationContext());
        a.token = p.getString("token", "");
        a.uid = parseL(p.getString("uid", "0"));
        a.silkId = parseL(p.getString("silk_id", "0"));
        a.cityCode = (int) parseL(p.getString("city_code", "110100"));
        a.sessionId = p.getString("session_id", "");
        return a;
    }

    static long parseL(String s) { try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; } }
}
