package com.priya.ai;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.PersistableBundle;

/**
 * v37-sched: platform JobScheduler (no WorkManager) as the scheduler's safety net.
 *
 * 1) Backup per schedule: a persisted job a few minutes after every armed alarm. If the alarm already ran the
 *    occurrence, Scheduler.claim() says "not due" and the job does nothing. If the alarm was lost (OEM killer,
 *    exact permission off, force-stop + reboot) the job runs it.
 * 2) Run-soon fallback: when Android refuses to start the foreground service (Android 12+ forbids it from an
 *    inexact alarm / from the background), the run is handed to a job that executes it inline (max ~10 min).
 *
 * Jobs are deferred in Doze until the next maintenance window — that is why exact alarms stay the primary path.
 */
public class ScheduleJobService extends JobService {

    static final String LEARN_ID = "LEARN";
    private static final int BACKUP_BASE = 0x5C000000, SOON_BASE = 0x5D000000;
    static final long BACKUP_AFTER_MS = 3 * 60 * 1000L;

    private static int jobId(int base, String id) { return base | (id.hashCode() & 0x00FFFFFF); }

    private static JobScheduler js(Context c) {
        try { return (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE); } catch (Throwable t) { return null; }
    }

    /** Backup run for the occurrence planned at {@code at}. */
    static void armBackup(Context c, String id, long at) {
        JobScheduler j = js(c);
        if (j == null || id == null || id.isEmpty()) return;
        long delay = Math.max(0, at + BACKUP_AFTER_MS - System.currentTimeMillis());
        PersistableBundle b = new PersistableBundle();
        b.putString("id", id);
        b.putString("mode", "backup");
        b.putLong("at", at);
        try {
            j.schedule(new JobInfo.Builder(jobId(BACKUP_BASE, id), new ComponentName(c, ScheduleJobService.class))
                    .setMinimumLatency(delay)
                    .setOverrideDeadline(delay + 15 * 60 * 1000L)
                    .setPersisted(true)
                    .setExtras(b)
                    .build());
        } catch (Throwable ignored) { /* job limit / missing boot permission: alarms still work */ }
    }

    static void cancelBackup(Context c, String id) {
        JobScheduler j = js(c);
        if (j != null && id != null) try { j.cancel(jobId(BACKUP_BASE, id)); } catch (Throwable ignored) { }
    }

    /** Runs a schedule (or LEARN) as soon as the system lets us. Returns false when even the job was refused. */
    static boolean runSoon(Context c, String id, boolean manual, String trigger) {
        JobScheduler j = js(c);
        if (j == null) return false;
        PersistableBundle b = new PersistableBundle();
        b.putString("id", id);
        b.putString("mode", "soon");
        b.putInt("manual", manual ? 1 : 0);
        b.putString("trigger", trigger == null ? "" : trigger);
        try {
            return j.schedule(new JobInfo.Builder(jobId(SOON_BASE, id), new ComponentName(c, ScheduleJobService.class))
                    .setMinimumLatency(0)
                    .setOverrideDeadline(60 * 1000L)
                    .setExtras(b)
                    .build()) == JobScheduler.RESULT_SUCCESS;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override public boolean onStartJob(final JobParameters p) {
        final PersistableBundle b = p.getExtras();
        final String id = b.getString("id", "");
        final String mode = b.getString("mode", "");
        final boolean manual = b.getInt("manual", 0) == 1;
        final String trig = b.getString("trigger", "");
        final Context app = getApplicationContext();
        new Thread(() -> {
            try {
                if (LEARN_ID.equals(id)) {
                    long at = b.getLong("at", 0);
                    boolean due = "soon".equals(mode) || (Prefs.aiLearn(app) && Prefs.aiLearnLast(app) < at - 3600000L
                            && System.currentTimeMillis() >= at);
                    if (due) ScheduleRun.learn(app, manual, "soon".equals(mode) ? "job" : "backup");
                } else if ("backup".equals(mode)) {
                    // try the foreground service first (allowed when battery optimisation is off); else run here
                    ScheduleRun.execute(app, id, false, "backup");
                } else {
                    ScheduleRun.execute(app, id, manual, trig.isEmpty() ? "job" : trig);
                }
            } catch (Throwable ignored) {
            } finally {
                try { jobFinished(p, false); } catch (Throwable ignored) { }
            }
        }, "sched-job").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters p) {
        // the run thread keeps going while the process lives; its result is still logged + notified
        return false;
    }
}
