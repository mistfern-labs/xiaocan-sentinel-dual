package com.xiaocan.sentinel.dual;

import android.app.job.*;
import android.content.*;
import com.xiaocan.sentinel.cloud.SnapshotClient;
import java.io.IOException;
import java.util.concurrent.*;
import org.json.*;

final class CloudSync {
    static final int JOB = 8617;
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static long epoch;
    private static CloudWake wake=new CloudWake();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("private_cloud",0); }
    static SharedPreferences local(Context c) { return c.getSharedPreferences(c.getPackageName(),0); }
    static boolean enabled(SharedPreferences p) {
        return p.getBoolean("enabled",true) && p.contains("secret");
    }
    static boolean owns(Context c,String scope,String source) {
        SharedPreferences p=prefs(c);
        return enabled(p) && source.equals(p.getString("source",""))
                && scope.equals(p.getString("scope","")) && p.getBoolean("ready",false);
    }
    static synchronized void invalidate(){ epoch++; wake=new CloudWake(); }

    static synchronized void enqueueWake(Context c) {
        if (wake.markIfBusy()) return;
        try {
            JobScheduler jobs=c.getSystemService(JobScheduler.class);
            if (jobs.getPendingJob(JOB+1)!=null) return;
            if (jobs.schedule(
                new JobInfo.Builder(JOB+1,new ComponentName(c,CloudJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(0).build())
                    == JobScheduler.RESULT_SUCCESS) return;
        } catch(RuntimeException ignored) { /* fall through to the same serialized reader */ }
        submit(c,null);
    }

    static void resume(Context c) {
        try {
            JobScheduler jobs=c.getSystemService(JobScheduler.class);
            if (!enabled(prefs(c))) {
                jobs.cancel(JOB+1);
                if (jobs.getPendingJob(JOB)!=null) jobs.cancel(JOB);
                return;
            }
            if (jobs.getPendingJob(JOB)==null) {
                int result=jobs.schedule(new JobInfo.Builder(JOB,new ComponentName(c,CloudJob.class))
                        .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPeriodic(15*60*1000L).build());
                prefs(c).edit().putBoolean("jobError",result!=JobScheduler.RESULT_SUCCESS).apply();
            }
        } catch (RuntimeException unavailable) {
            prefs(c).edit().putBoolean("jobError",true).apply();
        }
        messaging(c, true);
        submit(c,null);
    }
    static void messaging(Context c, boolean on) {
        try {
            Class.forName("com.xiaocan.sentinel.dual.CloudMessaging")
                    .getMethod("configure",Context.class,boolean.class).invoke(null,c.getApplicationContext(),on);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            prefs(c).edit().putString("fcm","未配置").apply();
        }
    }
    static synchronized void submit(Context context,Runnable done) {
        Context c=context.getApplicationContext();
        long ticket=epoch;
        CloudWake batch=wake;
        if (!enabled(prefs(c)) || !batch.request()) {
            if (done!=null) worker.execute(done);
            return;
        }
        worker.execute(()->{
            try {
                boolean repeat;
                do {
                    runOnce(c,ticket);
                    synchronized(CloudSync.class) {
                        repeat=ticket==epoch && batch.finish();
                    }
                } while(repeat);
            } finally {
                if (done!=null) done.run();
            }
        });
    }

    private static void runOnce(Context c,long ticket) {
            try { sync(c,ticket); }
            catch(Exception error) {
                synchronized(CloudSync.class) {
                    if (ticket==epoch) {
                        String reason="网络或数据异常，保留上次进度";
                        if (error instanceof IOException) {
                            String message=error.getMessage();
                            if ("HTTP 401".equals(message)) reason="只读令牌无效";
                            if ("HTTP 404".equals(message)) reason="等待完整观测";
                            if ("HTTP 410".equals(message)) reason="观测已过期，等待更新";
                        }
                        prefs(c).edit().putString("status",reason).apply();
                    }
                }
            }
    }

    private static void sync(Context c,long ticket) throws Exception {
        SharedPreferences p=prefs(c);
        String area=p.getString("area",""),source=p.getString("source","");
        String origin=p.getString("origin","");
        String token=CloudSecret.transform(p.getString("secret",""),origin,false);
        SnapshotClient client=new SnapshotClient(origin,()->token);
        CloudJournal journal=new CloudJournal(p.getString("journal","{}"));
        synchronized(CloudSync.class){
            if (ticket!=epoch || !enabled(p)) return;
            deliver(c,journal,source);
        }
        for (int pages=0;pages<20;pages++) {
            synchronized(CloudSync.class){ if(ticket!=epoch || !enabled(p)) return; }
            String result;
            try { result=client.events(area,source,journal.cursor()); }
            catch(IOException error) {
                if (!"CURSOR_GONE".equals(error.getMessage()) || journal.cursor()<0) throw error;
                synchronized(CloudSync.class){
                    if(ticket!=epoch) return;
                    p.edit().putBoolean("gap",true).apply();
                }
                journal=new CloudJournal("{}");
                continue;
            }
            boolean first=journal.cursor()<0;
            long now=System.currentTimeMillis();
            boolean more=journal.accept(new JSONObject(result),area,source,now);
            synchronized(CloudSync.class){
                if(ticket!=epoch || !enabled(p)) return;
                boolean stale=journal.state.getLong("expiry")<=now;
                String status=stale?"历史已同步，当前观测过期":first?"首次同步静默":more?"正在补齐历史":"已同步";
                if (!p.edit().putString("journal",journal.state.toString()).putString("status",status)
                        .putLong("last",now).putBoolean("ready",true).commit()) throw new IOException();
                deliver(c,journal,source);
            }
            if(!more)return;
        }
    }

    private static void deliver(Context c,CloudJournal journal,String source) throws Exception {
        SharedPreferences p=prefs(c);
        journal.drain(System.currentTimeMillis(),data->{
            if(!p.edit().putString("journal",data).commit())throw new IOException();
        },e->CloudNotice.post(c,source,e));
    }
}
