package com.xiaocan.sentinel.dual;
public class WmTest{
 public static void main(String[]args){
  assert WmRule.ratio("meituan","3900")==3900;
  assert WmRule.ratio("ele","3900")==0;
  assert WmRule.ratio("meituan","")==0;
  assert WmRule.ratio("meituan","10001")==0;
  assert WmRule.ratio("meituan","-1")==0;
  assert WmRule.ratio("meituan","2100.0")==2100;
  assert WmRule.hundredths("15.60")==1560;
  assert WmRule.hundredths("null")==0;
  assert Estimate.result(2000,1500,WmRule.ratio("meituan","5000"),WmRule.hundredths("12")).equals("净赚 ¥5");
  System.out.println("9 passed");
 }
}
