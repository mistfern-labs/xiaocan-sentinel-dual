package com.xiaocan.sentinel.dual;

import java.util.*;
import org.json.JSONObject;
import com.xiaocan.sentinel.dual.AreaSearch.Point;
import com.xiaocan.sentinel.dual.CardAdapter.Card;

public class AreaSearchTest {
    static int checks;
    static void check(boolean test) {
        checks++;
        if(!test)throw new AssertionError("case "+checks);
    }
    static Card card(long key,boolean rate,Point shop,float meters) {
        Card c=new Card();
        c.key=key;c.name="示例门店";c.platform=1;c.percent=rate;c.shopPoint=shop;c.meters=meters;
        return c;
    }
    public static void main(String[] args)throws Exception {
        Point center=new Point(34.26,108.95,610100);
        int[] radii={0,1000,3000,5000,10000,1000000},sizes={1,1,5,9,19,19};
        for(int i=0;i<radii.length;i++) {
            AreaSearch s=new AreaSearch(center,radii[i]);
            check(s.points.size()==sizes[i]);
            for(Point p:s.points)check(center.distance(p)<=radii[i]);
        }
        AreaSearch s=new AreaSearch(center,3000);
        Point north=s.points.get(1);
        check(Math.abs(center.distance(north)-1800)<0.01);
        s.merge(center,Arrays.asList(card(1,false,north,100),card(2,false,null,3001)));
        s.merge(north,Arrays.asList(card(1,false,north,0),card(3,true,north.offset(25,1),25),
            card(4,true,north.offset(700,0),700),card(5,false,null,400),card(6,true,null,1500),
            card(7,true,null,Float.POSITIVE_INFINITY)));
        check(s.results.size()==4);
        check(s.results.get("x5").upper && Math.abs(s.results.get("x5").meters-2200)<1);
        check(!s.results.get("x1").upper && Math.abs(s.results.get("x1").meters-1800)<1);
        List<StorePairs.Group> pairs=StorePairs.find(new ArrayList<>(s.results.values()));
        check(pairs.size()==1 && pairs.get(0).rates.size()==1 && pairs.get(0).rates.get(0).key==3);
        check(Point.read(new JSONObject("{\"location\":{\"lat\":34.26,\"lng\":108.95}}")).distance(center)<1);
        check(Point.read(new JSONObject("{\"lat\":0,\"lng\":0}"))==null);
        AreaSearch test=new AreaSearch(center,5000);
        Card fixed=card(20,false,north,1800);
        Card rate=card(21,true,null,50);
        test.merge(center,Arrays.asList(fixed));
        test.merge(north,Arrays.asList(rate));
        check(StorePairs.find(Arrays.asList(rate,fixed)).size()==1);
        Card another=card(22,false,north.offset(200,0),2000);
        test.merge(center,Arrays.asList(another));
        check(StorePairs.find(Arrays.asList(rate,fixed,another)).isEmpty());
        check(StorePairs.find(Arrays.asList(card(23,true,null,30),card(24,false,null,1000))).size()==1);
        AreaSearch wide=new AreaSearch(center,1000000);
        Point city=new Point(34.75,113.62,410100);
        check(wide.addRegion(city) && wide.points.size()==24);
        check(!wide.addRegion(city) && !wide.addRegion(new Point(22.54,114.05,440300)));
        check(!s.addRegion(city));
        AreaSearch.Cache cache=new AreaSearch.Cache();
        cache.put("a","[]",100);
        check(cache.get("a",90099)!=null && cache.get("a",90100)==null);
        XcApi api=new XcApi();
        api.cancelled=()->true;
        try {api.beforePage();throw new AssertionError();}catch(InterruptedException expected){checks++;}
        System.out.println("AreaSearch checks passed: "+checks);
    }
}
