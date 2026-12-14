package com.xiaocan.sentinel.dual;
import java.math.BigDecimal;
final class Estimate {
 static String money(long fen){return BigDecimal.valueOf(fen,2).stripTrailingZeros().toPlainString();}
 static long portion(int spend,int bp,int cap){long v=(long)spend*bp/10000;return cap>0?Math.min(v,cap):v;}
 static int color(int spend,int fixed,int bp,int cap){
  long net=(long)spend-fixed-portion(spend,bp,cap);
  return spend<=0||bp<=0||net==0?0xff586b7b:net<0?0xff00764c:0xffc62828;
 }
 static String result(int spend,int fixed,int bp,int cap){
  if(spend<=0||fixed<0||bp<=0||bp>10000)return "暂无法试算";
  long net=spend-fixed-portion(spend,bp,cap);
  return (cap<=0?"未计封顶 · ":"")+(net<0?"净赚 ¥"+money(-net):net==0?"刚好抵消":"净花 ¥"+money(net));
 }
}
