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
        CloudJournal j=new CloudJournal("{}");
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
