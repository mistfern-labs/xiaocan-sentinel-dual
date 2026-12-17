package com.xiaocan.sentinel.dual;
import android.app.*;
import android.widget.*;
import android.view.*;
import android.content.SharedPreferences;
import org.json.*;
import java.util.*;

final class PlacePicker {
 final HomeActivity h;
 final SharedPreferences p;
 final LinearLayout content,results;
 final TextView status;
 final EditText input;
 final AlertDialog dialog;
 int sequence;
 int dp(int n){return StorePairs.dp(h,n);}
 LinearLayout column(){LinearLayout v=new LinearLayout(h);v.setOrientation(LinearLayout.VERTICAL);return v;}
 final java.util.function.Consumer<JSONObject> region;
 PlacePicker(HomeActivity activity){this(activity,null);}
 PlacePicker(HomeActivity activity,java.util.function.Consumer<JSONObject> region){
  this.region=region;
  h=activity;p=h.p;
  content=column();content.setPadding(dp(18),dp(12),dp(18),0);
  StorePairs.text(content,region==null?"选择收餐地址":"追加城市或商圈",20,0xff163E60,3,true);
  StorePairs.text(content,region==null?"后台默认跟随首页，可在设置中单独选择监控地址。":"以原地址为中心，追加 1000 公里内的区域。不会改变收餐地址。",12,0xff526D84,6,false);
  LinearLayout bar=new LinearLayout(h);bar.setGravity(Gravity.CENTER_VERTICAL);content.addView(bar);
  input=new EditText(h);input.setSingleLine();input.setHint("城市 + 小区、学校或商圈");input.setTextSize(14);
  input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
  bar.addView(input,new LinearLayout.LayoutParams(0,dp(52),1));
  TextView go=StorePairs.text(bar," 搜索 ",15,0xff0874BC,0,true);go.setGravity(Gravity.CENTER);go.setMinHeight(dp(46));
  go.setOnClickListener(v->search());
  input.setOnEditorActionListener((v,id,e)->{search();return true;});
  TextView auto=StorePairs.text(content,"◎  使用手机定位",15,0xff0874BC,0,true);
  if(region!=null)auto.setVisibility(View.GONE);
  auto.setGravity(Gravity.CENTER_VERTICAL);auto.setMinHeight(dp(46));
  status=StorePairs.text(content,"",13,0xff537391,4,false);
  auto.setOnClickListener(v->{
   if(h.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)!=0){
    h.requestPermissions(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION,android.Manifest.permission.ACCESS_FINE_LOCATION},1);
    status.setText("授权后再点「使用手机定位」");return;
   }
   dialogClose();h.useGps();
  });

  ScrollView scroll=new ScrollView(h);results=column();scroll.addView(results);
  content.addView(scroll,new LinearLayout.LayoutParams(-1,Math.min(dp(310),h.getResources().getDisplayMetrics().heightPixels/3)));
  dialog=new AlertDialog.Builder(h).setView(content).setNegativeButton("取消",null).create();
  recent();
 }
 void dialogClose(){dialog.dismiss();}
 JSONArray history(){try{return new JSONArray(p.getString("places","[]"));}catch(Exception e){return new JSONArray();}}
 void recent(){
  sequence++;JSONArray a=history();
  results.removeAllViews();status.setText(a.length()==0?"输入地点并搜索":"最近使用"+(region==null?" · 长按可移除记录":""));
  display(a,true);
 }
 void display(JSONArray a,boolean recent){
  for(int i=0;i<a.length();i++){
   JSONObject place=a.optJSONObject(i);if(place==null)continue;
   String title=place.optString("title"),detail=place.optString("address");
   LinearLayout row=column();row.setPadding(0,dp(9),0,dp(9));
   StorePairs.text(row,title,15,0xff163354,0,true);
   StorePairs.text(row,detail,12,0xff527795,2,false);
   row.setOnClickListener(v->choose(place));
   if(recent && region==null){int index=i;row.setOnLongClickListener(v->{if (p.getStringSet("watch_ids", Collections.emptySet()).contains(place.optString("id"))) {
       Toast.makeText(h,"请先在设置中取消监控该地址",Toast.LENGTH_SHORT).show();
       return true;
   }
   JSONArray saved=history();saved.remove(index);p.edit().putString("places",saved.toString()).apply();recent();return true;});}
   results.addView(row);View line=new View(h);line.setBackgroundColor(0xffeeeeee);results.addView(line,new LinearLayout.LayoutParams(-1,1));
  }
 }
 void choose(JSONObject place){
  if(region!=null){dialog.dismiss();region.accept(place);return;}
  JSONArray next=new JSONArray().put(place),old=history();
  Set<String> monitored = p.getStringSet("watch_ids", Collections.emptySet());
  for(int i=0;i<old.length();i++){
   JSONObject o=old.optJSONObject(i);
   if(o!=null&&!o.optString("id").equals(place.optString("id"))
       && (next.length()<8 || monitored.contains(o.optString("id")))) next.put(o);
  }
  p.edit().putString("places",next.toString()).apply();
  dialog.dismiss();h.pin(place);
 }
 static JSONArray lookup(XcApi api,String keyword)throws Exception{
  JSONObject q=new JSONObject().put("keyword",keyword).put("region","").put("page_size",15).put("page",1).put("app_id",16).put("silk_id",0);
  JSONObject r=new JSONObject(api.call("SilkwormLbs","SilkwormLbsService.Suggestion",q.toString()));
  if(r.getJSONObject("status").optInt("code",-1)!=0)throw new Exception();
  JSONArray rows=r.optJSONArray("result");if(rows==null)rows=new JSONArray(r.optString("result","[]"));
  JSONArray valid=new JSONArray();
  for(int i=0;i<rows.length();i++){
   JSONObject o=rows.optJSONObject(i);if(o==null)continue;
   JSONObject loc=o.optJSONObject("location");if(loc==null)continue;
   double lat=loc.optDouble("lat"),lng=loc.optDouble("lng");
   String title=o.optString("title","").trim();
   if(!(lat>0&&lat<=90&&lng>0&&lng<=180)||title.isEmpty())continue;
   int city=o.optInt("adcode",0)/100*100;
   valid.put(new JSONObject().put("title",title).put("address",o.optString("address","")).put("lat",lat).put("lng",lng)
    .put("city",city).put("id",lat+","+lng));
  }
  return valid;
 }
 void search(){
  String word=input.getText().toString().trim();if(word.isEmpty()){recent();return;}
  ((android.view.inputmethod.InputMethodManager)h.getSystemService("input_method")).hideSoftInputFromWindow(input.getWindowToken(),0);
  int req=++sequence;results.removeAllViews();status.setText("正在搜索…");
  new Thread(()->{
   try{
    JSONArray a=lookup(h.buildApi(),word);
    h.main.post(()->{if(req!=sequence||!dialog.isShowing())return;
     status.setText(a.length()==0?"没有结果，请加上城市名再试":region==null?"点选地址后立即刷新":"点选后追加该区域");display(a,false);});
   }catch(Exception e){h.main.post(()->{if(req==sequence&&dialog.isShowing())status.setText("搜索失败，请检查网络后重试");});}
  }).start();
 }
}
