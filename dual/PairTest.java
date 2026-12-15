package com.xiaocan.sentinel.dual;

import java.util.Arrays;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;
import com.xiaocan.sentinel.dual.CardAdapter.Card;

public class PairTest {
    static PairAlerts poll(PairAlerts previous, String region, StorePairs.Group group) throws Exception {
        PairAlerts next = new PairAlerts(previous.snapshot.toString(), region);
        next.observe(group);
        return next;
    }

    public static void main(String[] args) throws Exception {
        Card fixed = MatchCheck.card("示例南店", 1, false, "fixed");
        Card high = MatchCheck.card("示例南店", 1, true, "rate");
        Card low = MatchCheck.card("示例南店", 1, true, "rate");
        fixed.threshold = 2000;
        fixed.rebateVal = 1200;
        fixed.quota = high.quota = low.quota = 1;
        high.bp = 5000;
        high.cap = 1000;
        low.bp = 3000;
        low.cap = 2400;
        StorePairs.Group group = StorePairs.find(Arrays.asList(fixed, high, low)).get(0);
        assert group.bestAvailable(0) == -200;
        assert group.bestAvailable(4000) == 1600;
        assert group.bestAt(fixed, low, 4000, group.bestAvailable(4000));
        assert group.bestAvailable(1999) == Long.MAX_VALUE;
        high.noReview = true;
        assert !group.select(false, false, false, true);
        fixed.noReview = true;
        assert group.select(false, false, false, true);
        assert group.bestAvailable(4000) == 1800;
        assert !group.accepts(fixed, low);
        high.quota = 0;
        assert group.bestAvailable(0) == Long.MAX_VALUE;
        high.quota = 1;

        PairAlerts initial = new PairAlerts("", "A");
        initial.observe(group);
        assert initial.added.isEmpty() && initial.restocked.isEmpty();
        PairAlerts empty = new PairAlerts("", "A");
        PairAlerts state = poll(empty, "A", group);
        assert state.added.size() == 1;
        state = poll(state, "A", group);
        assert state.added.isEmpty() && state.restocked.isEmpty();
        high.quota = 0;
        state = poll(state, "A", group);
        high.quota = 1;
        state = poll(state, "A", group);
        assert state.restocked.isEmpty();
        fixed.quota = -1;
        state = poll(state, "A", group);
        fixed.quota = 1;
        state = poll(state, "A", group);
        assert state.restocked.isEmpty();
        fixed.quota = 0;
        state = poll(state, "A", group);
        fixed.quota = 1;
        fixed.notStarted = true;
        state = poll(state, "A", group);
        assert state.restocked.isEmpty();
        fixed.notStarted = false;
        state = poll(state, "A", group);
        assert state.restocked.size() == 1 && state.added.isEmpty();
        assert poll(state, "A", group).restocked.isEmpty();
        assert poll(state, "B", group).added.isEmpty();

        String key = PairAlerts.key(group);
        assert PairAlerts.focus(Arrays.asList(fixed, high, low), key).size() == 3;
        assert PairAlerts.focus(Arrays.asList(fixed, high), "expired").isEmpty();
        assert PairAlerts.indexOf(Arrays.asList(group, group), key) == -1;
        assert !PollService.pairRoute("A", key, 1105).equals(PollService.pairRoute("B", key, 1105));
        assert !PollService.pairRoute("A", key, 1105).equals(PollService.pairRoute("A", key, 1104));
        assert PollService.pairChannel(1105).equals(PollService.CH_RESTOCK_PRIORITY);
        assert PollService.pairChannel(1102).equals(PollService.CH_ALERT);
        Card other = MatchCheck.card("示例南店", 1, false, "different");
        assert PairAlerts.focus(Arrays.asList(other, high), key).size() == 2;
        other.name += " ";
        assert PairAlerts.focus(Arrays.asList(other, high), key).isEmpty();
        JSONObject shop = new JSONObject().put("shopName", "示例南店");
        JSONObject sku = new JSONObject().put("takeawayPlatform", "meituan").put("meituanRatio", "3000");
        for (String type : new String[]{"overbear_food_no_evaluate", "return_money_food", "overbear_food_star_word", ""}) {
            JSONArray result = new JSONArray();
            WmFeed.add(shop, sku.put("mealType", type), new HashSet<>(), result);
            boolean free = result.getJSONObject(0).getInt("rebate_condition") == 99;
            assert free == (type.equals("overbear_food_no_evaluate") || type.equals("return_money_food"));
        }
        System.out.println("PASS best tier, review eligibility, new pairs and restock transitions");
    }
}
