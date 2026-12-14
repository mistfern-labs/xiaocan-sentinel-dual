package com.xiaocan.sentinel.dual;

import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.widget.*;
import java.text.Normalizer;
import java.util.*;
import org.json.JSONObject;
import static com.xiaocan.sentinel.dual.CardAdapter.Card;

final class StorePairs {
    static String id(String raw) {
        if(raw==null)return "";
        String s=android.net.Uri.decode(raw.trim()).replace('/','_').replace('+','-').replace("=","");
        return s.isEmpty()||s.equals("null")||s.equals("0")||s.startsWith("-100")||s.equals("-1")?"":s;
    }
    static String name(String s){
        return Normalizer.normalize(s==null?"":s,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
            .replaceAll("[\\s\\p{Z}·•・]","").replace('【','(').replace('】',')');
    }
    static void identify(Card c, JSONObject store){
        JSONObject info=store.optJSONObject("store_info");
        JSONObject mt=info==null?null:info.optJSONObject("meituan_info");
        c.poi=id(c.percent?store.optString("wm_poi_id",""):mt==null?"":mt.optString("meituan_poi_id_str",""));
        c.localId=id(store.optString("id",""));
    }
    static class Group {
        final List<Card> fixed=new ArrayList<>(),rates=new ArrayList<>();
        boolean byId, differentIds;
        long bestNet;
        boolean requireStock, requireProfit, hideSoldOut, noReviewOnly;

        static boolean available(Card card) {
            return !card.notStarted && card.quota > 0;
        }

        static long net(Card fixed, Card rate) {
            if (fixed.threshold <= 0 || fixed.rebateVal < 0 || rate.bp <= 0 || rate.bp > 10000)
                return Long.MAX_VALUE;
            return (long) fixed.threshold - fixed.rebateVal
                    - Estimate.portion(fixed.threshold, rate.bp, rate.cap);
        }

        boolean accepts(Card fixed, Card rate) {
            if (noReviewOnly && (!fixed.noReview || !rate.noReview)) return false;
            if (hideSoldOut && (fixed.soldOut() || rate.soldOut())) return false;
            if (requireStock && (!available(fixed) || !available(rate))) return false;
            return !requireProfit || net(fixed, rate) < 0;
        }

        double bestScore;

        boolean select(boolean stock, boolean profit, boolean hideSoldOut, boolean noReviewOnly) {
            return select(stock, profit, hideSoldOut, noReviewOnly, 0);
        }

        boolean select(boolean stock, boolean profit, boolean hideSoldOut, boolean noReviewOnly, int mode) {
            bestScore = Double.POSITIVE_INFINITY;
            this.noReviewOnly = noReviewOnly;
            this.hideSoldOut = hideSoldOut;
            requireStock = stock;
            requireProfit = profit;
            bestNet = Long.MAX_VALUE;
            boolean found = false;
            for (Card offer : fixed) {
                for (Card rate : rates) {
                    if (!accepts(offer, rate)) continue;
                    found = true;
                    if (mode >= 5) bestScore = Math.min(bestScore,
                            CardAdapter.offerScore(mode == 5 ? rate : offer, mode));
                    bestNet = Math.min(bestNet, net(offer, rate));
                }
            }
            return found;
        }

        // Zero selects the card preview, where each fixed offer uses its own threshold.
        long eligibleNet(Card offer, Card rate, int amount) {
            if (!available(offer) || !available(rate) || !accepts(offer, rate)) return Long.MAX_VALUE;
            if (amount == 0) return net(offer, rate);
            if (amount < offer.threshold || rate.bp <= 0 || rate.bp > 10000 || offer.rebateVal < 0)
                return Long.MAX_VALUE;
            int rebate = offer.threshold > 0 ? offer.rebateVal : Math.min(amount, offer.rebateVal);
            return (long) amount - rebate - Estimate.portion(amount, rate.bp, rate.cap);
        }

        long bestAvailable(int amount) {
            long best = Long.MAX_VALUE;
            for (Card offer : fixed) {
                for (Card rate : rates) best = Math.min(best, eligibleNet(offer, rate, amount));
            }
            return best;
        }

        boolean bestAt(Card offer, Card rate, int amount, long best) {
            return best != Long.MAX_VALUE && eligibleNet(offer, rate, amount) == best;
        }

        Card first(){return fixed.get(0);}
        boolean matches(String query){
            if(query.isEmpty())return true;
            for(Card c:fixed)if(CardAdapter.norm(c.name).contains(query))return true;
            for(Card c:rates)if(CardAdapter.norm(c.name).contains(query))return true;
            return false;
        }
    }
    static List<Group> find(List<Card> cards) {
        Map<String,Group> exact=new LinkedHashMap<>(),names=new LinkedHashMap<>();
        for(Card c:cards){
            if(c.platform!=1)continue;
            if(!c.poi.isEmpty()){
                Group g=exact.computeIfAbsent(c.poi,k->new Group());
                (c.percent?g.rates:g.fixed).add(c);
            }
            String n=name(c.name);
            if(n.length()<2||n.equals("未知店铺")||n.contains("…")||n.endsWith("..."))continue;
            Group g=names.computeIfAbsent(n,k->new Group());
            (c.percent?g.rates:g.fixed).add(c);
        }
        Set<Card> used=new HashSet<>();
        List<Group> result=new ArrayList<>();
        for(Group g:exact.values()){
            if(g.rates.isEmpty()||g.fixed.isEmpty())continue;
            g.byId=true;result.add(g);used.addAll(g.fixed);used.addAll(g.rates);
        }
        for(Group g:names.values()){
            if(g.rates.isEmpty()||g.fixed.isEmpty()||!Collections.disjoint(g.fixed,used)||!Collections.disjoint(g.rates,used))continue;
            Set<String> fixedIds=new HashSet<>(),rateIds=new HashSet<>(),locals=new HashSet<>();
            for(Card c:g.fixed){if(!c.poi.isEmpty())fixedIds.add(c.poi);if(!c.localId.isEmpty())locals.add(c.localId);}
            for(Card c:g.rates)if(!c.poi.isEmpty())rateIds.add(c.poi);
            if(fixedIds.size()>1||rateIds.size()>1||locals.size()>1)continue;
            // The two feeds can use different opaque IDs for the same Meituan branch.
            // Preserve the entire branch name and require uniqueness within each feed.
            g.differentIds=!fixedIds.isEmpty()&&!rateIds.isEmpty()&&!fixedIds.equals(rateIds);
            result.add(g);
        }
        Map<Card,Integer> order=new HashMap<>();
        for(int i=0;i<cards.size();i++)order.put(cards.get(i),i);
        result.sort(Comparator.comparingInt(g->Math.min(order.get(g.first()),order.get(g.rates.get(0)))));
        return result;
    }
    static int dp(Context ctx,int x){return Math.round(ctx.getResources().getDisplayMetrics().density*x);}
    static TextView text(LinearLayout root,String value,int size,int color,int top,boolean bold){
        Context ctx=root.getContext();
        TextView t=new TextView(ctx);t.setText(value);t.setTextColor(color);t.setTextSize(size);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0,dp(ctx,top),0,0);
        root.addView(t);return t;
    }
    static View render(Context ctx,Group g,CardAdapter adapter){
        LinearLayout outer=new LinearLayout(ctx);
        outer.setPadding(0,0,0,dp(ctx,10));
        LinearLayout box=new LinearLayout(ctx);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(ctx,16),dp(ctx,14),dp(ctx,16),dp(ctx,15));
        box.setBackgroundResource(R.drawable.bg_card);
        outer.addView(box,new LinearLayout.LayoutParams(-1,-2));
        Card first=g.first();
        LinearLayout head=new LinearLayout(ctx);head.setGravity(16);box.addView(head,new LinearLayout.LayoutParams(-1,-2));
        ImageView logo=new ImageView(ctx);logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logo.setBackgroundResource(R.drawable.bg_logo);logo.setClipToOutline(true);
        head.addView(logo,dp(ctx,60),dp(ctx,60));
        String pic=first.icon;
        if(pic==null||pic.isEmpty())pic=g.rates.get(0).icon;
        ImageLoader.get(ctx).load(pic,logo);
        LinearLayout title=column(head,1);title.setPadding(dp(ctx,11),0,0,0);
        text(title,first.name,16,0xff123456,0,true);
        text(title,"美团  "+(first.distText==null?"":first.distText)+"  ·  "+(g.rates.get(0).wm?"跨平台同名，请核对分店":g.byId?"编号一致":g.differentIds?"编号不同，请核对分店":"请核对分店"),11,0xff50718c,4,false);
        TextView calc=text(head,"计算",14,0xffffffff,0,true);
        calc.setBackgroundResource(R.drawable.bg_rate);
        calc.setGravity(17);calc.setMinWidth(dp(ctx,58));calc.setMinHeight(dp(ctx,44));
        calc.setContentDescription("计算"+first.name+"的返现");
        Motion.press(calc);calc.setOnClickListener(v->calculator(ctx,g));
        LinearLayout actions = new LinearLayout(ctx);
        box.addView(actions);
        adapter.bindActions(actions, first, g);
        text(box,g.rates.get(0).wm?"小蚕实付返 + 歪麦比例返 · 叠加未确认":"假设同单可叠加，实际以活动规则为准",12,0xff436888,10,false);
        long best = g.bestAvailable(0);
        for(Card f:g.fixed){
            if (g.rates.stream().noneMatch(rate -> g.accepts(f, rate))) continue;
            text(box,f.threshold>0?"实付 ¥"+Estimate.money(f.threshold)+"   返 ¥"+Estimate.money(f.rebateVal):f.rebateText,16,0xff075b9e,14,true);
            text(box,detail(f),12,0xff56728b,3,false);
            for(Card r:g.rates){
                if (!g.accepts(f, r)) continue;
                LinearLayout row=new LinearLayout(ctx);row.setGravity(16);row.setBackgroundResource(R.drawable.offer_link);
                int pad=dp(ctx,11);row.setPadding(pad,pad,pad,pad);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(ctx,8);box.addView(row,lp);
                LinearLayout left=column(row,1),right=column(row,1);right.setGravity(5);
                text(left,(r.wm?"歪麦 ":"")+r.rebateText,15,0xff086cb4,0,true);
                text(left,r.extraText==null?"":r.extraText,12,0xff446889,2,false);
                if (g.bestAt(f, r, 0, best)) text(left,"预计最佳 · 按门槛",12,0xff075b9e,3,true);
                String outcome=Estimate.result(f.threshold,f.rebateVal,r.bp,r.cap);
                text(right,outcome,16,Estimate.color(f.threshold,f.rebateVal,r.bp,r.cap),0,true);
                if(f.threshold>0&&r.bp>0&&r.bp<=10000&&f.rebateVal>0){
                    long part=Estimate.portion(f.threshold,r.bp,r.cap);
                    text(right,Estimate.money(f.threshold)+" − "+Estimate.money(f.rebateVal)+" − "+Estimate.money(part),12,0xff486d90,3,false);
                }
                text(box,detail(r),12,0xff56728b,4,false);
            }
        }
        return outer;
    }
    static void calculator(Context ctx,Group group){
        int pad=dp(ctx,16);
        LinearLayout root=new LinearLayout(ctx);root.setOrientation(1);root.setPadding(pad,pad,pad,0);
        text(root,group.first().name,17,0xff123456,0,true);
        text(root,"订单实付金额（元）",13,0xff426788,12,false);
        EditText field=new EditText(ctx);field.setSingleLine(true);
        field.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789."));field.setShowSoftInputOnFocus(false);field.setTextSize(24);field.setTextColor(0xff075b9e);field.setHint("例如 20.50");
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        root.addView(field,new LinearLayout.LayoutParams(-1,-2));
        text(root,"每档单独试算，假设小蚕与歪麦可叠加。",12,0xff536c80,2,false);
        ScrollView scroll=new ScrollView(ctx);
        LinearLayout results=new LinearLayout(ctx);results.setOrientation(1);
        scroll.addView(results);root.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        field.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable value){
                results.removeAllViews();scroll.scrollTo(0,0);
                String input=value.toString().trim().replace(',','.');
                int amount=input.matches("[0-9]{1,7}([.][0-9]{0,2})?")?new java.math.BigDecimal(input).movePointRight(2).intValueExact():0;
                if(amount==0){text(results,"请输入正数，最多两位小数",13,0xff72604b,12,false);return;}
                long best = group.bestAvailable(amount);
                for(Card f:group.fixed){
                    if (group.noReviewOnly && !f.noReview) continue;
                    boolean below=amount<f.threshold;
                    int fixed=below?0:f.threshold>0?f.rebateVal:Math.min(amount,f.rebateVal);
                    String label=f.threshold>0?"满 ¥"+Estimate.money(f.threshold)+" 返 ¥"+Estimate.money(f.rebateVal):"最高返 ¥"+Estimate.money(f.rebateVal)+"（按上限估算）";
                    text(results,label,14,0xff123456,13,true);
                    if(below)text(results,"还差 ¥"+Estimate.money(f.threshold-amount)+" 达标，仅计算比例返",12,0xff995000,3,false);
                    for(Card r:group.rates){
                        if (group.noReviewOnly && !r.noReview) continue;
                        LinearLayout panel=new LinearLayout(ctx);panel.setOrientation(1);panel.setBackgroundResource(R.drawable.offer_link);
                        panel.setPadding(pad,10,pad,12);
                        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
                        lp.topMargin=dp(ctx,7);results.addView(panel,lp);
                        long part=Estimate.portion(amount,r.bp,r.cap);
                        String cap=r.cap>0?" · 封顶 ¥"+Estimate.money(r.cap):"";
                        String status = "";
                        if (f.notStarted || r.notStarted) status = " · 未开抢";
                        else if (f.soldOut() || r.soldOut()) status = " · 已抢光";
                        else if (f.quota < 0 || r.quota < 0) status = " · 余量未知";
                        if (group.bestAt(f, r, amount, best)) text(panel,"预计最佳档位",13,0xff075b9e,1,true);
                        text(panel,"歪麦 "+r.rebateText+cap+status,12,0xff436889,1,false);
                        text(panel,Estimate.result(amount,fixed,r.bp,r.cap),19,Estimate.color(amount,fixed,r.bp,r.cap),3,true);
                        text(panel,"实付 "+Estimate.money(amount)+" − 小蚕 "+Estimate.money(fixed)+" − 歪麦 "+Estimate.money(part),12,0xff36597b,3,false);
                    }
                }
            }
        });
        int min=Integer.MAX_VALUE;
        for(Card f:group.fixed)if(f.threshold>0)min=Math.min(min,f.threshold);
        field.setText(min==Integer.MAX_VALUE?"":Estimate.money(min));field.setSelectAllOnFocus(true);
        field.setCursorVisible(false);field.setFocusable(false);field.setClickable(true);
        boolean[] replaceNext={true};
        field.setOnClickListener(v->{replaceNext[0]=true;field.selectAll();});
        for(String[] keys:new String[][]{{"1","2","3","4"},{"5","6","7","8"},{"9","0",".","退格"}}){
            LinearLayout line=new LinearLayout(ctx);root.addView(line,new LinearLayout.LayoutParams(-1,-2));
            for(String key:keys){
                TextView button=new TextView(ctx);button.setText(key);button.setTextSize(key.length()>1?14:19);
                button.setGravity(17);boolean backspace = key.equals("退格");
                button.setBackgroundResource(backspace ? R.drawable.bg_rate : R.drawable.bg_search);
                button.setTextColor(backspace ? 0xffffffff : 0xff075b9e);
                LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,dp(ctx,43),1);params.setMargins(dp(ctx,3),dp(ctx,5),dp(ctx,3),0);
                line.addView(button,params);Motion.press(button);
                button.setOnClickListener(v->{
                    String val=field.getText().toString();
                    if(key.equals("退格"))val=val.isEmpty()?"":val.substring(0,val.length()-1);
                    else{
                        if(replaceNext[0])val="";
                        if(key.equals(".")&&val.isEmpty())val="0";
                        String next=val+key;
                        if(!next.matches("[0-9]{1,7}([.][0-9]{0,2})?"))return;
                        val=next;
                    }
                    replaceNext[0]=false;field.setText(val);
                });
                if(key.equals("退格"))button.setOnLongClickListener(v->{field.setText("");replaceNext[0]=true;return true;});
            }
        }
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(ctx).setView(root).setPositiveButton("完成",null).create();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }
    static LinearLayout column(LinearLayout parent,int weight){
        LinearLayout v=new LinearLayout(parent.getContext());v.setOrientation(1);
        parent.addView(v,new LinearLayout.LayoutParams(0,-2,weight));return v;
    }
    static String detail(Card c){
        String left=c.notStarted?"未开抢":MonitorData.quotaLabel(c.quota);
        String time=c.timeText==null?"":c.timeText.replace("比例返 · ","").replace("比例返","");
        return left+(c.noReview?"  ·  无需评价":"")+(time.isEmpty()?"":"  ·  "+time)+(!c.percent&&c.extraText!=null?"  ·  "+c.extraText:"");
    }
}
