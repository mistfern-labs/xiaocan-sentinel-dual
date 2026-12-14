package com.xiaocan.sentinel.dual;
public class EstimateTest {
 public static void main(String[] args) {
  check(Estimate.result(2000,1500,5000,1000),"净赚 ¥5");
  check(Estimate.result(2000,1500,5000,300),"净花 ¥2");
  check(Estimate.result(2000,1500,5000,500),"刚好抵消");
  check(Estimate.result(0,1500,5000,500),"暂无法试算");
  check(Estimate.result(2000,1400,2100,1400),"净花 ¥1.8");
  check(Estimate.result(2000,1400,1800,1200),"净花 ¥2.4");
  check(Estimate.result(2000,1500,5000,0),"未计封顶 · 净赚 ¥5");
 }
 static void check(String a,String b){if(!a.equals(b))throw new AssertionError(a);System.out.println("PASS "+a);}
}
