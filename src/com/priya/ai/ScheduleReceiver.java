package com.priya.ai;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Fires scheduled tasks and re-arms all alarms after boot / app update / exact-alarm permission change /
 * time or time-zone change.
 *
 * v37-sched: the receiver is exported (system broadcasts), so a run it starts must be a real due occurrence
 * (Scheduler.claim checks the planned time) and an alarm-test run must carry the app's private token.
 */
public class ScheduleReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String a = i == null ? "" : String.valueOf(i.getAction());
        if (Scheduler.ACTION_RUN.equals(a)) {
            String id = i.getStringExtra("id");
            if (id == null) return;
            boolean test = i.getBooleanExtra("test", false) && Scheduler.token(c).equals(i.getStringExtra("tok"));
            TaskRunnerService.runSchedule(c, id, test, test ? "alarm-test" : "alarm");
            return;
        }
        if (AiTools.ACTION_LEARN.equals(a)) {
            // ignore stray triggers: at most one learning run per ~12 h
            if (System.currentTimeMillis() - Prefs.aiLearnLast(c) > 12L * 3600 * 1000) TaskRunnerService.runLearning(c, false);
            else try { AiTools.armLearning(c.getApplicationContext()); } catch (Throwable ignored) { }
            return;
        }
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            try { SelfUpdate.onPackageReplaced(c.getApplicationContext()); } catch (Throwable ignored) { }
        }
        // BOOT_COMPLETED, QUICKBOOT_POWERON, MY_PACKAGE_REPLACED, SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        // TIME_SET, TIMEZONE_CHANGED
        final PendingResult pr = goAsync();
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try { Scheduler.rearmAll(app); } catch (Throwable ignored) { }
            try { AiTools.armLearning(app); } catch (Throwable ignored) { }
            try { pr.finish(); } catch (Throwable ignored) { }
        }, "sched-rearm").start();
    }
}
