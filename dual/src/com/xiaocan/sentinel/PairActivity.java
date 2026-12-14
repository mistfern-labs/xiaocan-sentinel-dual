package com.xiaocan.sentinel.dual;

import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import com.xiaocan.sentinel.dual.CardAdapter.Card;

/** Private notification entry point. Never replace the user's default address. */
public class PairActivity extends HomeActivity {
    private String scope, target;
    private List<Card> fullList;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        scope = getIntent().getStringExtra("pair_scope");
        target = getIntent().getStringExtra("pair_key");
        TextView summary = findViewById(R.id.resultSummary);
        summary.setOnClickListener(v -> {
            if (fullList == null || fetching) return;
            target = null;
            lastCards = fullList;
            fullList = null;
            applySort();
            lv.setSelection(0);
        });
    }

    @Override void highlight() {
        super.highlight();
        if (fullList != null && !fetching) {
            TextView summary = findViewById(R.id.resultSummary);
            summary.setText("通知门店 · 查看全部 ›");
        }
    }

    @Override void locateAndFetch() {
        if (scope == null) {
            super.locateAndFetch();
            return;
        }
        if (fetching) return;
        generation++;
        JSONArray places = MonitorData.array(p.getString("places", "[]"));
        for (int i = 0; i < places.length(); i++) {
            JSONObject place = places.optJSONObject(i);
            if (place == null || !scope.equals(place.optString("id"))) continue;
            tvLoc.setText("⌖ " + place.optString("title", "监控地址") + "  ▾");
            fetchWith(place.optDouble("lat"), place.optDouble("lng"), scope, place.optInt("city"));
            return;
        }
        if (scope.equals(p.getString("place_scope", "gps"))) {
            tvLoc.setText("⌖ " + p.getString("pin", "上次定位") + "  ▾");
            fetchWith(prefsLat(), prefsLng(), scope, null);
            return;
        }
        Toast.makeText(this, "通知地址已失效，请重新选择地址", Toast.LENGTH_LONG).show();
        finish();
    }

    @Override List<Card> cardsForDisplay(List<Card> cards) {
        if (target == null) return cards;
        fullList = cards;
        List<Card> result = PairAlerts.focus(cards, target);
        if (result.isEmpty()) {
            Toast.makeText(this, "未找到通知中的双返门店，请刷新或查看全部", Toast.LENGTH_LONG).show();
        }
        return result;
    }

    private void clearTarget() {
        scope = null;
        target = null;
        fullList = null;
    }

    @Override void pin(JSONObject place) {
        clearTarget();
        super.pin(place);
    }

    @Override void useGps() {
        clearTarget();
        super.useGps();
    }
}
