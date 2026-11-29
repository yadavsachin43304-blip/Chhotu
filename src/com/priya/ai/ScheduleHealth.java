package com.priya.ai;

import android.app.ActivityManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * v37-sched: scheduler self-check (what stops schedules on this phone, each with a one-tap fix),
 * re-arm on app open, and the "unseen results" hand-off to the live Maya session.
 */
final class ScheduleHealth {

    private ScheduleHealth() {}

    static final class Issue {
        final String key, title, detail;
        final Intent fix;          // settings screen to open (null when perm != null)
        final String perm;         // runtime permission to request from the activity
        final boolean critical;    // schedules will not fire / results invisible without it
        Issue(String key, String title, String detail, Intent fix, String perm, boolean critical) {
            this.key = key; this.title = title; this.detail = detail; this.fix = fix; this.perm = perm; this.critical = critical;
        }
    }

    private static Uri pkg(Context c) { return Uri.parse("package:" + c.getPackageName()); }

    static boolean batteryExempt(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Throwable t) { return true; }
    }

    static boolean notificationsOk(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) return false;
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) return false;
            NotificationChannel ch = nm.getNotificationChannel(PriyaJobs.CHANNEL);
            return ch == null || ch.getImportance() != NotificationManager.IMPORTANCE_NONE;
        } catch (Throwable t) { return true; }
    }

    static boolean backgroundRestricted(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            return Build.VERSION.SDK_INT >= 28 && am != null && am.isBackgroundRestricted();
        } catch (Throwable t) { return false; }
    }

    /** Android 14+: full-screen intents may be off for non-alarm apps (reflection: compiled against API 33). */
    static boolean fullScreenOk(Context c) {
        if (Build.VERSION.SDK_INT < 34) return true;
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            return (Boolean) NotificationManager.class.getMethod("canUseFullScreenIntent").invoke(nm);
        } catch (Throwable t) { return true; }
    }

    static boolean anyPhoneSchedule(Context c) {
        JSONArray a = Scheduler.load(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject s = a.optJSONObject(i);
            if (s != null && "active".equals(s.optString("status")) && ScheduleRun.needsScreen(c, s)) return true;
        }
        return false;
    }

    static List<Issue> check(Context c) {
        List<Issue> out = new ArrayList<>();
        if (!Scheduler.exactAllowed(c)) {
            Intent i = Build.VERSION.SDK_INT >= 31 ? new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg(c)) : null;
            out.add(new Issue("exact", "Alarms & reminders: OFF",
                    "Iske bina schedule time par nahi chalta (Android 12+ inexact alarm se kaam shuru nahi karne deta).", i, null, true));
        }
        if (!notificationsOk(c)) {
            boolean runtime = Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED;
            out.add(new Issue("notif", "Notifications: OFF", "Schedule ka result aapko dikh nahi payega.",
                    runtime ? null : new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName()),
                    runtime ? "android.permission.POST_NOTIFICATIONS" : null, true));
        }
        if (backgroundRestricted(c)) {
            out.add(new Issue("restricted", "Battery: 'Restricted' mode",
                    "Android Maya ko background mein bilkul nahi chalne deta. App info > Battery > 'Unrestricted' chuno.",
                    new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(c)), null, true));
        }
        if (!batteryExempt(c)) {
            out.add(new Issue("battery", "Battery optimization: ON",
                    "Phone sone par (Doze) kaam ruk sakta hai. 'Allow' dabao taaki Maya time par kaam kare.",
                    new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg(c)), null, false));
        }
        if (GeminiRest.key(c).trim().isEmpty()) {
            out.add(new Issue("key", "Gemini API key nahi hai", "Bina key ke koi schedule nahi chal sakta.",
                    new Intent(c, PanelActivity.class).putExtra("page", "api"), null, true));
        }
        if (anyPhoneSchedule(c)) {
            if (PriyaAccessibilityService.get() == null) {
                out.add(new Issue("a11y", "Accessibility: OFF", "Phone wale scheduled kaam (apps kholna, tap, type) nahi ho payenge.",
                        new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), null, false));
            }
            if (!Settings.canDrawOverlays(c)) {
                out.add(new Issue("overlay", "Display over other apps: OFF", "Phone lock ho to Maya unlock ka popup nahi dikha payegi.",
                        new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg(c)), null, false));
            }
            if (!fullScreenOk(c)) {
                out.add(new Issue("fullscreen", "Full-screen alerts: OFF", "Lock screen par 'unlock karo' wala alert nahi aayega.",
                        new Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT", pkg(c)), null, false));
            }
        }
        return out;
    }

    /** One line for the voice tool reply (empty when all good). */
    static String shortWarning(Context c, JSONObject s) {
        StringBuilder b = new StringBuilder();
        for (Issue i : check(c)) {
            if (!i.critical && !(ScheduleRun.needsScreen(c, s) && ("a11y".equals(i.key) || "overlay".equals(i.key)))) continue;
            b.append(b.length() == 0 ? "" : "; ").append(i.title);
        }
        return b.length() == 0 ? "" : "Is phone par ye band hai: " + b + " — Sachin Menu > Schedules mein upar 'Fix' dabaye, warna kaam time par nahi chalega.";
    }

    /** App opened (MainActivity / Schedules screen): alarms are gone after a force-stop, so arm everything again. */
    static void onAppOpen(Context c) {
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try { Scheduler.rearmAll(app); } catch (Throwable ignored) { }
            try { AiTools.armLearning(app); } catch (Throwable ignored) { }
        }, "sched-rearm").start();
    }

    // ------------------------------------------------------------------ results Maya speaks

    /** Live session open: tell Maya the results Sachin has not seen yet (she says them in 1-2 lines each). */
    static void deliverUnseen(Context c) {
        PriyaJobs.LiveSink l = PriyaJobs.live;
        if (l == null) return;
        ScheduleLog log = new ScheduleLog(c.getFilesDir());
        List<ScheduleLog.Unseen> u = log.unspoken();
        if (u.isEmpty()) return;
        StringBuilder b = new StringBuilder("[SYSTEM NOTE, user ne nahi bola] Scheduled kaam ke results jo Sachin ne abhi tak nahi dekhe:\n");
        List<String> ids = new ArrayList<>();
        int n = 0;
        for (ScheduleLog.Unseen x : u) {
            if (n++ >= 5) break;
            ids.add(x.id);
            b.append("- \"").append(GeminiRest.clip(x.title, 80)).append("\" (").append(ScheduleMath.fmt(x.run.at)).append("): ")
                    .append(x.run.status).append(" — ").append(GeminiRest.clip(x.run.error.isEmpty() ? x.run.result : x.run.error, 300)).append('\n');
        }
        b.append("Mauka milte hi (Sachin ki baat ke beech nahi) chhota sa batao: kya hua aur fail hua to kyun. Agar fail hua to fix bhi ek line mein.");
        try {
            PriyaJobs.Pacer.finalNote("sched-results", b.toString());
            log.markSpoken(ids);
        } catch (Throwable ignored) { }
    }

    /** From the live session's setup: wait a moment so Maya's greeting goes first. */
    static void deliverUnseenLater(Context c) {
        final Context app = c.getApplicationContext();
        new Handler(Looper.getMainLooper()).postDelayed(() -> new Thread(() -> {
            try { deliverUnseen(app); } catch (Throwable ignored) { }
        }).start(), 6000);
    }
}
