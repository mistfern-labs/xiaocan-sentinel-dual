package com.xiaocan.sentinel.dual;

import org.json.*;

public class CloudJournalTest {
    static JSONObject page(int head,int cursor,JSONArray events) throws Exception {
        return new JSONObject().put("area","zone").put("source","pair").put("cursor",cursor)
                .put("head",head).put("more",head>cursor).put("events",events)
                .put("snapshots",new JSONArray()
                  .put(new JSONObject().put("source","waimai").put("expiresAt",8000))
                  .put(new JSONObject().put("source","xiaocan").put("expiresAt",8000)));
    }
    static JSONObject change(int seq,int live) throws Exception {
        return new JSONObject().put("seq",seq).put("live",live).put("observed",1000)
                .put("expires",5000).put("name","test").put("item","test").put("kind","restock");
    }
    public static void main(String[] args) throws Exception {
        CloudWake wake=new CloudWake();
        assert !wake.markIfBusy();
        assert wake.request();
        for(int i=0;i<100;i++)assert !wake.request();
        assert wake.finish();
        assert !wake.finish();
        assert wake.request() && wake.markIfBusy() && wake.finish() && !wake.finish();
        CloudJournal j=new CloudJournal("{}");
        if (args.length>0 && "--replay".equals(args[0])) {
            java.io.BufferedReader in=new java.io.BufferedReader(new java.io.InputStreamReader(System.in,"UTF-8"));
            int scopes=0, expected=0;
            int[] posts={0};
            for(String line;(line=in.readLine())!=null;){
                JSONArray pages=new JSONArray(line);
                String[] saved={"{}"};
                java.util.Set<Long> sent=new java.util.HashSet<>();
                String source=pages.getJSONObject(0).getString("source");
                for(int i=0;i<pages.length();i++){
                    JSONObject data=pages.getJSONObject(i);
                    CloudJournal client=new CloudJournal(saved[0]);
                    client.accept(data,pages.getJSONObject(0).getString("area"),source,System.currentTimeMillis());
                    JSONArray events=data.getJSONArray("events");
                    for(int n=0;n<events.length();n++)
                        if(events.getJSONObject(n).getInt("live")==1)expected++;
                    saved[0]=client.state.toString();
                    for(int restart=0;restart<3;restart++){
                        new CloudJournal(saved[0]).drain(System.currentTimeMillis(),v->saved[0]=v,e->{
                            if(!sent.add(e.getLong("seq")))throw new AssertionError("duplicate");
                            posts[0]++;
                        });
                    }
                    if(posts[0]!=expected)throw new AssertionError("missed event");
                }
                scopes++;
            }
            if(scopes==0)throw new AssertionError("empty replay");
            System.out.println("PASS scopes="+scopes+" posts="+posts[0]+" duplicates=0");
            return;
        }
        if (args.length>0 && "--stream".equals(args[0])) {
            java.io.BufferedReader input = new java.io.BufferedReader(new java.io.InputStreamReader(System.in,"UTF-8"));
            int[] submitted = {0};
            String[] disk = {"{}"};
            for(int i=0;i<3;i++){
                j=new CloudJournal(disk[0]);
                JSONObject page = new JSONObject(input.readLine());
                j.accept(page,"a","pair",System.currentTimeMillis());
                disk[0]=j.state.toString();
                j.drain(System.currentTimeMillis(),value->disk[0]=value,event->{
                    assert "restock".equals(event.getString("kind"));
                    submitted[0]++;
                });
                assert submitted[0]==(i==0?0:1);
            }
            assert j.state.getJSONArray("history").length()==1;
            System.out.println("PASS Worker SQLite -> Android journal: silent baseline, offline restock, restart, one dispatch");
            return;
        }
        assert !j.accept(page(5,5,new JSONArray()).put("baseline",new JSONArray()),"zone","pair",2000);
        assert j.cursor()==5 && j.state.getJSONArray("history").length()==0;
        JSONObject first=page(20,15,new JSONArray().put(change(9,0)).put(change(15,1)));
        assert j.accept(first,"zone","pair",2001);
        j=new CloudJournal(j.state.toString());
        JSONArray history=j.state.getJSONArray("history");
        assert !history.getJSONObject(0).getBoolean("pending");
        assert history.getJSONObject(1).getBoolean("pending");
        String[] disk={j.state.toString()};
        int[] count={0};
        j.drain(2002,value->disk[0]=value,event->count[0]++);
        j=new CloudJournal(disk[0]);
        j.drain(2003,value->disk[0]=value,event->count[0]++);
        assert count[0]==1;
        assert !j.accept(page(20,20,new JSONArray().put(change(20,1))),"zone","pair",6000);
        assert !j.accept(page(20,20,new JSONArray()),"zone","pair",6001);
        assert j.cursor()==20 && j.state.getJSONArray("history").length()==3;
        for(int i=0;i<3;i++)assert !j.state.getJSONArray("history").getJSONObject(i).getBoolean("pending");
        try {j.accept(first,"zone","pair",6002);throw new AssertionError();}catch(JSONException ok){}
        try {j.accept(page(20,20,new JSONArray()),"other","pair",6002);throw new AssertionError();}catch(JSONException ok){}
        System.out.println("PASS silent baseline, outbox reload, scoped cursor, stale events, no duplicate");
    }
}
