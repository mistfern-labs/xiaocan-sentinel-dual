package com.xiaocan.sentinel.dual;
import java.math.BigDecimal;

final class WmRule {
 static int hundredths(String text){
  try {return Math.max(0,new BigDecimal(text).movePointRight(2).intValueExact());}
  catch(RuntimeException e){return 0;}
 }
 static int ratio(String platform,String raw){
  if(!"meituan".equals(platform))return 0;
  try{int n=new BigDecimal(raw).intValueExact();return n>0&&n<=10000?n:0;}
  catch(RuntimeException e){return 0;}
 }
}
