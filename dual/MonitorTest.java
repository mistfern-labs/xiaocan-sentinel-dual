package com.xiaocan.sentinel.dual;

import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;

public class MonitorTest {
    public static void main(String[] args) throws Exception {
        JSONObject item = new JSONObject().put("order_money", 2000).put("user_rebate", 1500);
        assert MonitorData.quota(item) == -1;
        assert !MonitorData.matchesGap(item, 500, false);
        item.put("left_number", JSONObject.NULL).put("inventory", " 4 ");
        assert MonitorData.quota(item) == 4;
        assert MonitorData.matchesGap(item, MonitorData.limit("5.00"), false);
        assert !MonitorData.matchesGap(item, MonitorData.limit("4.99"), false);
        assert !MonitorData.matchesGap(item, MonitorData.limit(""), false);
        assert !MonitorData.matchesGap(item, 500, true);
        item.put("left_number", 0);
        assert MonitorData.quota(item) == 0;
        assert !MonitorData.matchesGap(item, 500, false);
        item.put("left_number", 2).put("rate_card", true);
        assert !MonitorData.matchesGap(item, 500, false);
        item.put("rate_card", false).put("user_rebate", 2000);
        assert MonitorData.matchesGap(item, MonitorData.limit("0"), false);
        assert MonitorData.quota(new JSONObject().put("inventory", -1)) == -1;
        assert MonitorData.quota(new JSONObject().put("leftNumber", "3.5")) == -1;
        assert MonitorData.quota(new JSONObject().put("store_platform", 1)
                .put("eleme_left_number", 9).put("meituan_left_number", 3)) == 3;

        JSONObject feed = new JSONObject().put("source", 1).put("promotion_id", 123)
                .put("store_platform", 1).put("platform_promotion_status", 1).put("user_rebate", 500);
        assert MonitorData.quota(feed) == 0;
        feed.put("start_timestamp", System.currentTimeMillis() / 1000 + 3600);
        assert MonitorData.quota(feed) == MonitorData.UNKNOWN;
        feed.remove("start_timestamp");
        assert MonitorData.quota(feed.put("inventory", 6)) == 6;
        feed.remove("inventory");
        CardAdapter.Card card = new CardAdapter.Card();
        card.quota = MonitorData.quota(feed);
        assert card.soldOut();
        CardAdapter.Card rate = new CardAdapter.Card();
        rate.quota = 1;
        StorePairs.Group group = new StorePairs.Group();
        group.fixed.add(card);
        group.rates.add(rate);
        assert !group.select(false, false, true, false);
        assert group.select(false, false, false, false);
        assert !group.select(true, false, true, false);
        PairAlerts first = new PairAlerts("", "test");
        first.observe(group);
        card.quota = 3;
        PairAlerts next = new PairAlerts(first.snapshot.toString(), "test");
        next.observe(group);
        assert next.restocked.size() == 1;
        card.quota = 0;
        card.notStarted = true;
        assert group.select(false, false, true, false);
        card.notStarted = false;
        card.quota = 1;
        assert group.select(true, false, true, false);
        rate.quota = MonitorData.UNKNOWN;
        assert group.select(false, false, true, false);
        rate.quota = 0;
        assert !group.select(false, false, true, false);
        assert MonitorData.quota(feed.put("left_number", 0)) == 0;
        assert MonitorData.quota(feed.put("left_number", 7)) == 7;
        assert MonitorData.quota(feed.put("left_number", JSONObject.NULL)) == MonitorData.UNKNOWN;
        feed.remove("left_number");
        assert MonitorData.quota(feed.put("rate_card", true)) == MonitorData.UNKNOWN;
        JSONObject sku = new JSONObject().put("takeawayPlatform", "meituan").put("meituanRatio", "3000");
        JSONArray plans = new JSONArray().put(sku);
        JSONObject shop = new JSONObject().put("shopName", "示例餐厅").put("surplusNumber", 4)
                .put("overbearfoodList", plans);
        JSONArray result = new JSONArray();
        WmFeed.add(shop, sku, new HashSet<>(), result);
        assert result.getJSONObject(0).getInt("left_number") == 4;
        plans.put(new JSONObject());
        WmFeed.add(shop, sku, new HashSet<>(), result);
        assert result.getJSONObject(1).getInt("left_number") == -1;
        WmFeed.add(shop, sku.put("surplusNumber", 0), new HashSet<>(), result);
        assert result.getJSONObject(2).getInt("left_number") == 0;
        JSONObject offer = new JSONObject();
        assert !PollService.nearby(offer);
        assert PollService.nearby(offer.put("rate_distance", "3.5公里"));
        assert !PollService.nearby(offer.put("distance", 3501));
        assert PollService.nearby(offer.put("distance", 3500));
        JSONObject branch = new JSONObject().put("name", "样例").put("store_platform", 1).put("id", 71);
        HashSet<String> saved = new HashSet<>();
        saved.add("1:false:id:71");
        assert PollService.savedStore(saved, offer, branch);
        assert !PollService.savedStore(saved, offer, branch.put("id", 72));
        assert !PollService.savedStore(saved, offer, branch.put("id", 71).put("store_platform", 2));
        assert PollService.chipText(1999, 1234).equals("满19.99返12.34");
        assert PollService.quietAt("23:00", "7:30", "23:00");
        assert PollService.quietAt("23:00", "7:30", "00:15");
        assert !PollService.quietAt("23:00", "7:30", "07:30");
        assert !PollService.quietAt("23:00", "7:30", "22:59");
        System.out.println("PASS quota fallbacks, zero and unknown counts, gap limits, single vs multiple plans");
    }
}
