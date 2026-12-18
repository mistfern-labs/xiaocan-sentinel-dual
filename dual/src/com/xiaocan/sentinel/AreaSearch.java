package com.xiaocan.sentinel.dual;

import java.util.*;
import org.json.*;
import static com.xiaocan.sentinel.dual.CardAdapter.Card;

/** A single foreground search. Coordinates and responses stay in memory. */
final class AreaSearch {
    static final double EARTH = 6371008.8;
    static final class Point {
        final double lat, lng;
        final int city;
        Point(double a, double b, int c) { lat=a; lng=b; city=c; }
        boolean valid() {
            return Math.abs(lat)<=90 && Math.abs(lng)<=180 && (lat!=0 || lng!=0);
        }
        double distance(Point other) {
            double a=Math.sin(Math.toRadians(other.lat-lat)/2);
            double b=Math.sin(Math.toRadians(other.lng-lng)/2);
            double h=a*a+Math.cos(Math.toRadians(lat))*Math.cos(Math.toRadians(other.lat))*b*b;
            return 2*EARTH*Math.asin(Math.sqrt(Math.min(1,h)));
        }
        Point offset(double meters, double bearing) {
            double angle=meters/EARTH, phi=Math.toRadians(lat);
            double p=Math.asin(Math.sin(phi)*Math.cos(angle)+Math.cos(phi)*Math.sin(angle)*Math.cos(bearing));
            double l=Math.atan2(Math.sin(bearing)*Math.sin(angle)*Math.cos(phi),
                                Math.cos(angle)-Math.sin(phi)*Math.sin(p));
            return new Point(Math.toDegrees(p),(lng+Math.toDegrees(l)+540)%360-180,city);
        }
        static Point read(JSONObject obj) {
            if (obj==null) return null;
            JSONObject loc=obj.optJSONObject("location");
            if (loc!=null) {
                Point p=fields(loc,"lat","lng","lon");
                if(p!=null)return p;
            }
            Point p=fields(obj,"lat","lng","lon");
            if(p==null)p=fields(obj,"latitude","longitude","longitude");
            if(p==null)p=fields(obj,"shopLatitude","shopLongitude","shopLongitude");
            if(p==null)p=fields(obj,"shopLat","shopLng","shopLon");
            return p;
        }
        static Point fields(JSONObject obj,String a,String b,String alias) {
            Point p=new Point(obj.optDouble(a),obj.optDouble(b,obj.optDouble(alias)),0);
            return p.valid()?p:null;
        }
    }

    final Point center;
    final int limit;
    final LinkedHashMap<String,Card> results=new LinkedHashMap<>();
    final List<Point> points=new ArrayList<>();
    int done, failures, hits;
    AreaSearch(Point origin,int meters) {
        center=origin; limit=meters;
        points.add(origin);
        if(meters==3000) ring(1800,4,0);
        if(meters==5000) ring(3200,8,0);
        if(meters==10000 || meters==1000000) {
            ring(3200,6,0);
            ring(7400,12,Math.PI/12);
        }
    }
    void ring(int meters,int n,double phase) {
        for(int i=0;i<n;i++) points.add(center.offset(meters,phase+2*Math.PI*i/n));
    }
    boolean addRegion(Point p) {
        if(limit!=1000000 || !p.valid() || p.city<=0 || center.distance(p)>limit) return false;
        for(Point old:points) if(old.distance(p)<100) return false;
        points.add(p);
        for(int i=0;i<4;i++) {
            Point q=p.offset(2200,Math.PI*i/2);
            if(center.distance(q)<=limit)points.add(q);
        }
        return true;
    }

    // No shop coordinates: the triangle inequality gives an upper bound,
    // never use the distance from a satellite as the distance from the user.
    void merge(Point source, List<Card> cards) {
        double shift=center.distance(source);
        Rates.resolveLocations(cards);
        for(Card c:cards) {
            double meters;
            boolean upper=false;
            if(c.shopPoint!=null) meters=center.distance(c.shopPoint);
            else {
                if(!Float.isFinite(c.meters)||c.meters<0)continue;
                meters=shift+c.meters;
                upper=shift>0;
            }
            if(meters>limit+0.001)continue;
            meters=Math.min(meters,limit);
            String key=(c.xcRate?"r":c.percent?"w":"x")+c.key;
            Card old=results.get(key);
            if(old!=null && (old.shopPoint!=null ||
                (c.shopPoint==null && (!old.upper || old.meters<=meters)))) continue;
            c.sourcePoint=source;
            c.sourceMeters=c.meters;
            c.upper=upper;
            c.meters=(float)meters;
            c.distText=(upper?"估计≤":"")+(meters<1000 ? (int)Math.ceil(meters)+"m":
                String.format(Locale.ROOT,"%.1fkm",Math.ceil(meters/100)/10));
            results.put(key,c);
        }
    }

    static boolean compatible(Card a,Card b) {
        if(a.sourcePoint==null || b.sourcePoint==null) return true;
        if(a.sourcePoint.city!=b.sourcePoint.city)return false;
        if(a.shopPoint!=null && b.shopPoint!=null)
            return a.shopPoint.distance(b.shopPoint)<=180;
        if(a.shopPoint!=null || b.shopPoint!=null){
            Card located=a.shopPoint!=null?a:b;
            Card other=located==a?b:a;
            // Compare the reported radius to this shop relative to the SAME query point.
            return Math.abs(located.shopPoint.distance(other.sourcePoint)-other.sourceMeters)<=180;
        }
        return a.sourcePoint==b.sourcePoint && Math.abs(a.sourceMeters-b.sourceMeters)<=180;
    }

    static final class Cache {
        final Map<String,Entry> entries=new LinkedHashMap<>();
        int bytes;
        static final class Entry {
            final String data;
            final long time;
            Entry(String d,long t){data=d;time=t;}
        }
        synchronized String get(String key,long now) {
            Entry e=entries.get(key);
            return e!=null && now>=e.time && now-e.time<90000 ? e.data:null;
        }
        synchronized void put(String key,String data,long now) {
            int size=data.length()*2;
            if(size>1000000)return;
            Entry old=entries.remove(key);
            if(old!=null)bytes-=old.data.length()*2;
            while(entries.size()>=24 || bytes+size>6000000)
                bytes-=entries.remove(entries.keySet().iterator().next()).data.length()*2;
            entries.put(key,new Entry(data,now));
            bytes+=size;
        }
    }
}
