package com.xiaocan.sentinel.dual;
import java.util.*;
import org.json.*;
import static com.xiaocan.sentinel.dual.CardAdapter.Card;
public class MatchCheck {
 static Card card(String name,int platform,boolean rate,String id){
  Card c=new Card();c.name=name;c.platform=platform;c.percent=rate;c.poi=StorePairs.id(id);return c;
 }
 static void check(boolean result){if(!result)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
  Card x=card("米饭（东店）",1,false,""),y=card("米饭(东店)",1,true,"abc");
  check(StorePairs.find(Arrays.asList(x,y)).isEmpty());
  check(StorePairs.find(Arrays.asList(x,card("米饭（西店）",1,true,"abc"))).isEmpty());
  check(StorePairs.find(Arrays.asList(y,card(x.name,2,false,"abc"))).isEmpty());
  check(StorePairs.find(Arrays.asList(y,card(x.name,4,false,"abc"))).isEmpty());
  check(StorePairs.find(Arrays.asList(y,card(x.name,3,false,"abc"))).isEmpty());
  check(StorePairs.find(Arrays.asList(y,card(y.name,1,false,"def"))).size()==1);
  String branch="示例餐厅（南门店）";
  Card fixed=card(branch,1,false,"feed-X"), high=card(branch,1,true,"rate-Y"),low=card(branch,1,true,"rate-Y");
  fixed.rebateVal=1400;high.bp=2100;low.bp=1800;
  List<Card> sample=Arrays.asList(high,low,card(branch,2,false,"rate-Y"),fixed);
  List<StorePairs.Group> pairs=StorePairs.find(sample);
  check(pairs.size()==1);
  check(pairs.get(0).fixed.equals(Collections.singletonList(fixed)) && pairs.get(0).rates.equals(Arrays.asList(high,low)));
  check(StorePairs.find(Arrays.asList(fixed,card(branch.replace("南门","北门"),1,true,"rate-Y"))).isEmpty());
  check(StorePairs.find(Arrays.asList(fixed,high,card(branch,1,true,"rate-Z"))).get(0).rates.size()==2);
  check(StorePairs.find(Arrays.asList(fixed,high,card(branch,1,false,"feed-Z"))).get(0).fixed.size()==2);
  check(StorePairs.find(Arrays.asList(card("未知店铺",1,false,"a"),card("未知店铺",1,true,"b"))).isEmpty());
  check(StorePairs.find(Arrays.asList(y,x,card(x.name,1,true,"def"))).get(0).rates.size()==1);
  check(StorePairs.find(Arrays.asList(x,x)).isEmpty());
  check(StorePairs.find(Arrays.asList(y,card("米饭东店",1,false,"abc%3D"))).isEmpty());
  List<StorePairs.Group> gs=StorePairs.find(Arrays.asList(card(y.name,1,false,"z"),y,card(y.name,1,true,"abc"),card("麦",1,false,"a")));
  check(gs.size()==1&&gs.get(0).rates.size()==2&&gs.get(0).fixed.size()==1);
  for(String variant:Arrays.asList("A店 "," A店","a店","Ａ店","A·店","A 店","A店（南）")){
   check(StorePairs.find(Arrays.asList(card("A店",1,false,"same"),card(variant,1,true,"same"))).isEmpty());
  }
  check(StorePairs.find(Arrays.asList(card("麦",1,false,""),card("麦",1,true,""))).size()==1);
  System.out.println("PASS exact name matching, punctuation, spacing, case and conflicting IDs");
 }
}
