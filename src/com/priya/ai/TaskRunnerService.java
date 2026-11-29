package com.priya.ai;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Foreground service for work that must survive without the live voice session:
 * scheduled task runs (headless Gemini agent) and long background jobs (faceless video).
 */
public class TaskRunnerService extends Service {

    static final String ACTION_SCHEDULE = "com.priya.ai.TASK_SCHEDULE";
    static final String ACTION_KEEPALIVE = "com.priya.ai.TASK_KEEPALIVE";
    static final String ACTION_RELEASE = "com.priya.ai.TASK_RELEASE";
    static final String ACTION_LEARN = "com.priya.ai.TASK_LEARN";
    private static final int NOTIF_ID = 2;

    private static final AtomicInteger ACTIVE_RUNS = new AtomicInteger();
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private PowerManager.WakeLock wake;

    static void runSchedule(Context c, String id) { runSchedule(c, id, false); }

    static void runSchedule(Context c, String id, boolean manual) { runSchedule(c, id, manual, manual ? "manual" : "alarm"); }

    /**
     * manual = "run now" from the owner: the schedule's own next time / status are left untouched.
     * v37-sched: when Android refuses the foreground service (Android 12+: background start, inexact alarm,
     * Android 15 dataSync limit) the run goes to ScheduleJobService instead of failing.
     */
    static void runSchedule(Context c, String id, boolean manual, String trigger) {
        Intent i = new Intent(c, TaskRunnerService.class).setAction(ACTION_SCHEDULE).putExtra("id", id)
                .putExtra("manual", manual).putExtra("trigger", trigger);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Throwable e) {
            if (ScheduleJobService.runSoon(c, id, manual, trigger)) return;
            JSONObject s = Scheduler.get(c, id);
            String task = s == null ? id : s.optString("task");
            PriyaJobs.notifyOwner(c, "⏰ Scheduled task nahi chal paaya", "\"" + GeminiRest.clip(task, 120)
                    + "\" — Android ne background start roka (" + e.getClass().getSimpleName() + "). Maya app kholo ya Schedules > 'Abhi chalao'.", id.hashCode());
            Scheduler.finished(c, id, "FAILED", "", "Android ne background start roka: " + e.getClass().getSimpleName(), trigger, manual);
        }
    }

    /** Daily "Roz AI tools seekho" run (alarm) or a manual "Abhi seekho" from Settings. */
    static void runLearning(Context c, boolean manual) {
        Intent i = new Intent(c, TaskRunnerService.class).setAction(ACTION_LEARN).putExtra("manual", manual);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Throwable e) {
            // v37-sched: background start refused -> run it from a job now (was: silently skipped until tomorrow)
            if (!ScheduleJobService.runSoon(c, ScheduleJobService.LEARN_ID, manual, "job")) {
                try { AiTools.armLearning(c.getApplicationContext()); } catch (Throwable ignored) { }
            }
        }
    }

    static void keepAlive(Context c, String what) {
        Intent i = new Intent(c, TaskRunnerService.class).setAction(ACTION_KEEPALIVE).putExtra("what", what);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Throwable ignored) { /* job still runs in-process */ }
    }

    static void releaseIfIdle(Context c) {
        if (ACTIVE_RUNS.get() > 0 || PriyaJobs.anyRunning()) return;
        try { c.startService(new Intent(c, TaskRunnerService.class).setAction(ACTION_RELEASE)); } catch (Throwable ignored) { }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private void foreground(String text) {
        PriyaJobs.ensureChannel(this);
        PendingIntent open = PendingIntent.getActivity(this, 3, new Intent(this, BrainActivity.class).putExtra("page", "schedules"),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, PriyaJobs.CHANNEL)
                .setContentTitle("Maya kaam kar rahi hai")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NOTIF_ID, n);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        try {
            foreground(ACTION_SCHEDULE.equals(action) ? "Scheduled task chal raha hai…"
                    : ACTION_LEARN.equals(action) ? "Maya naye AI tools seekh rahi hai…" : "Background kaam: " + (intent == null ? "" : intent.getStringExtra("what")));
        } catch (Throwable e) {
            // v37-sched: never drop a scheduled run silently — hand it to JobScheduler
            try {
                if (ACTION_SCHEDULE.equals(action)) ScheduleJobService.runSoon(this, intent.getStringExtra("id"),
                        intent.getBooleanExtra("manual", false), intent.getStringExtra("trigger"));
                else if (ACTION_LEARN.equals(action)) ScheduleJobService.runSoon(this, ScheduleJobService.LEARN_ID,
                        intent.getBooleanExtra("manual", false), "job");
            } catch (Throwable ignored) { }
            stopSelf();
            return START_NOT_STICKY;
        }
        if (wake == null) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "priya:tasks");
            wake.setReferenceCounted(false);
            wake.acquire(45 * 60 * 1000L);
        }
        if (ACTION_SCHEDULE.equals(action)) {
            final String id = intent.getStringExtra("id");
            final boolean manual = intent.getBooleanExtra("manual", false);
            final String trig = intent.getStringExtra("trigger");
            ACTIVE_RUNS.incrementAndGet();
            pool.execute(() -> {
                try {
                    ScheduleRun.execute(this, id, manual, trig == null ? (manual ? "manual" : "alarm") : trig);
                } catch (Throwable ignored) {
                } finally {
                    ACTIVE_RUNS.decrementAndGet();
                    maybeStop();
                }
            });
        } else if (ACTION_LEARN.equals(action)) {
            final boolean manual = intent.getBooleanExtra("manual", false);
            ACTIVE_RUNS.incrementAndGet();
            pool.execute(() -> {
                try {
                    ScheduleRun.learn(this, manual, "alarm");
                } catch (Throwable ignored) {
                } finally {
                    try { AiTools.armLearning(this); } catch (Throwable ignored) { }
                    ACTIVE_RUNS.decrementAndGet();
                    maybeStop();
                }
            });
        } else if (ACTION_RELEASE.equals(action)) {
            maybeStop();
        }
        return START_NOT_STICKY;
    }

    private void maybeStop() {
        if (ACTIVE_RUNS.get() > 0 || PriyaJobs.anyRunning()) return;
        if (wake != null && wake.isHeld()) wake.release();
        wake = null;
        stopForeground(true);
        stopSelf();
    }

    /**
     * v37-sched: Android 15 calls this when the dataSync type used up its 6 h / 24 h budget. The service must stop
     * within seconds or the app crashes; the run thread keeps going in-process and still logs + notifies its result.
     * (No @Override: compiled against API 33.)
     */
    public void onTimeout(int startId, int fgsType) {
        try {
            PriyaJobs.notifyOwner(this, "⏰ Android ne background time limit lagayi",
                    "Android 15 ki 6-ghante/din limit poori — chal raha kaam background mein khatam hoga, naye kaam kal se phir chalenge.", 0x5C0F);
        } catch (Throwable ignored) { }
        if (wake != null && wake.isHeld()) wake.release();
        wake = null;
        stopForeground(true);
        stopSelf();
    }

    public void onTimeout(int startId) { onTimeout(startId, 0); }

    @Override public void onDestroy() {
        if (wake != null && wake.isHeld()) wake.release();
        pool.shutdown();
        super.onDestroy();
    }
}
