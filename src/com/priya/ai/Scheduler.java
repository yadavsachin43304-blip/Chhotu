package com.priya.ai;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Scheduled tasks: stored in files/schedules.json, fired by exact alarms, re-armed after boot.
 * Each schedule keeps the owner's EXACT task text and the tool scopes the owner allowed at creation.
 * Run history: files/schedule_runs.jsonl (append-only, never deleted) + files/schedule_log.json (per schedule, for the screen).
 * v37-sched: IST timing (ScheduleMath), run claims (no double runs), catch-up once after a missed run,
 * JobScheduler backup (ScheduleJobService), alarm test, missed-run notifications.
 */
final class Scheduler {

    static final String ACTION_RUN = "com.priya.ai.RUN_SCHEDULE";
    static final String[] SCOPES = {"phone", "content", "messages", "coding"};
    static final String[] DAYS = ScheduleMath.DAYS;

    private Scheduler() {}

    // ------------------------------------------------------------------ storage

    private static File file(Context c) { return new File(c.getFilesDir(), "schedules.json"); }
    private static File runsFile(Context c) { return new File(c.getFilesDir(), "schedule_runs.jsonl"); }

    static synchronized JSONArray load(Context c) {
        try (FileInputStream in = new FileInputStream(file(c))) {
            return new JSONArray(new String(GeminiRest.readAll(in, 4L * 1024 * 1024), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static synchronized void store(Context c, JSONArray a) {
        try (FileOutputStream o = new FileOutputStream(file(c))) {
            o.write(a.toString(1).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    static synchronized JSONObject get(Context c, String id) {
        JSONArray a = load(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optString("id").equalsIgnoreCase(id.trim())) return o;
        }
        return null;
    }

    static synchronized void put(Context c, JSONObject s) {
        JSONArray a = load(c);
        boolean found = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optString("id").equals(s.optString("id"))) {
                try { a.put(i, s); } catch (Exception ignored) { }
                found = true;
                break;
            }
        }
        if (!found) a.put(s);
        store(c, a);
    }

    static synchronized void logRun(Context c, String id, String task, String status, String result) {
        try (FileOutputStream o = new FileOutputStream(runsFile(c), true)) {
            JSONObject r = new JSONObject().put("id", id).put("task", GeminiRest.clip(task, 120)).put("at", System.currentTimeMillis())
                    .put("status", status).put("result", GeminiRest.clip(result, 1500));
            o.write((r.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    static List<JSONObject> recentRuns(Context c, int n) {
        List<JSONObject> out = new ArrayList<>();
        try (FileInputStream in = new FileInputStream(runsFile(c))) {
            String[] lines = new String(GeminiRest.readAll(in, 8L * 1024 * 1024), StandardCharsets.UTF_8).split("\n");
            for (int i = lines.length - 1; i >= 0 && out.size() < n; i--) {
                try { out.add(new JSONObject(lines[i])); } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return out;
    }

    // ------------------------------------------------------------------ create

    /** Creates a schedule. Returns the stored object, or throws IllegalArgumentException with a human message. */
    static JSONObject create(Context c, String task, String repeat, int hour, int minute, String date, String weekday,
                             List<String> scopes, String recipients) {
        return create(c, task, repeat, hour, minute, date, weekday, 4, scopes, recipients);
    }

    static JSONObject create(Context c, String task, String repeat, int hour, int minute, String date, String weekday,
                             int everyHours, List<String> scopes, String recipients) {
        task = task == null ? "" : task.trim();
        if (task.isEmpty()) throw new IllegalArgumentException("Task ka text chahiye.");
        if (ActionExecutor.forbidden(task)) throw new IllegalArgumentException("BLOCKED: is task mein delete/remove/reset jaisa kaam hai — Maya ye schedule nahi karti.");
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) throw new IllegalArgumentException("Time galat hai (HH:MM 24h).");
        repeat = ScheduleMath.normRepeat(repeat); // v37-sched: weekdays + hourly too (were silently turned into "once")
        int dow = -1;
        if (repeat.equals("weekly")) {
            dow = ScheduleMath.parseWeekday(weekday);
            if (dow < 0) throw new IllegalArgumentException("Weekly ke liye din batao (monday..sunday).");
        }
        long dateMs = -1;
        if (repeat.equals("once") && date != null && !date.trim().isEmpty()) dateMs = ScheduleMath.parseDateIst(date);
        JSONArray sc = new JSONArray();
        if (scopes != null) for (String s : scopes) for (String ok : SCOPES) if (ok.equalsIgnoreCase(s.trim())) sc.put(ok);
        boolean msg = false;
        for (int i = 0; i < sc.length(); i++) if ("messages".equals(sc.optString(i))) msg = true;
        if (msg && (recipients == null || recipients.trim().isEmpty())) {
            throw new IllegalArgumentException("'messages' scope ke liye recipients (naam/number/email) batana zaroori hai — sirf unhi ko message jayega.");
        }
        try {
            JSONObject s = new JSONObject()
                    .put("id", "S" + Long.toString(System.currentTimeMillis() % 10000000L, 36).toUpperCase(Locale.ROOT))
                    .put("task", task).put("repeat", repeat).put("hour", hour).put("minute", minute)
                    .put("date", dateMs).put("dow", dow).put("every_h", Math.max(1, Math.min(24, everyHours))).put("scopes", sc)
                    .put("recipients", recipients == null ? "" : recipients.trim())
                    .put("status", "active").put("created", System.currentTimeMillis())
                    .put("lastRun", 0).put("lastResult", "");
            long next = nextTime(s, System.currentTimeMillis());
            if (next <= 0) throw new IllegalArgumentException("Ye time to nikal chuka hai. Aage ka time/date do.");
            s.put("next", next);
            put(c, s);
            arm(c, s);
            return s;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Schedule save nahi hua: " + e.getMessage());
        }
    }

    static String createFromTool(Context c, JSONObject a) {
        String time = a.optString("time", "").trim();
        int h, m;
        try {
            String[] p = time.split("[:.]");
            h = Integer.parseInt(p[0].trim());
            m = p.length > 1 ? Integer.parseInt(p[1].trim()) : 0;
        } catch (Exception e) {
            return "Time HH:MM (24h) mein do, jaise 09:00 ya 21:30.";
        }
        List<String> scopes = new ArrayList<>();
        JSONArray sa = a.optJSONArray("scopes");
        if (sa != null) for (int i = 0; i < sa.length(); i++) scopes.add(sa.optString(i));
        try {
            JSONObject s = create(c, a.optString("task", ""), a.optString("repeat", "once"), h, m, a.optString("date", ""),
                    a.optString("weekday", ""), a.optInt("every_hours", 4), scopes, a.optString("recipients", ""));
            String warn = ScheduleHealth.shortWarning(c, s);
            return "VERIFIED: schedule save ho gaya — " + describe(c, s) + (warn.isEmpty() ? "" : "\nNOTE: " + warn);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    /**
     * Creates or updates the schedule of an AI agent (AgentStore). The schedule only names the agent; at run time
     * TaskRunnerService hands it to AgentRunner, which reads the agent's current goal, tools and rules.
     * Returns the schedule id.
     */
    static synchronized String upsertAgentSchedule(Context c, AgentStore.Agent a) {
        try {
            JSONObject s = a.scheduleId.isEmpty() ? null : get(c, a.scheduleId);
            if (s == null) {
                s = new JSONObject().put("id", "S" + Long.toString(System.currentTimeMillis() % 10000000L, 36).toUpperCase(Locale.ROOT))
                        .put("created", System.currentTimeMillis()).put("lastRun", 0).put("lastResult", "");
            }
            String[] hm = a.time.split(":");
            int dow = ScheduleMath.parseWeekday(a.weekday);
            if (dow < 0) dow = Calendar.MONDAY;
            s.put("task", "AI Agent: " + a.name).put("agent_id", a.id).put("repeat", ScheduleMath.normRepeat(a.trigger))
                    .put("hour", Integer.parseInt(hm[0].trim())).put("minute", Integer.parseInt(hm[1].trim())).put("every_h", a.everyHours)
                    .put("date", -1).put("dow", dow).put("scopes", new JSONArray()).put("recipients", "")
                    .put("status", "active");
            s.remove("running_for");
            s.put("next", nextTime(s, System.currentTimeMillis()));
            put(c, s);
            arm(c, s);
            return s.optString("id");
        } catch (Exception e) {
            return a.scheduleId;
        }
    }

    // ------------------------------------------------------------------ timing (v37-sched: ScheduleMath, IST)

    static ScheduleMath.Spec spec(JSONObject s) {
        return new ScheduleMath.Spec(s.optString("repeat"), s.optInt("hour"), s.optInt("minute"),
                s.optLong("date", -1), s.optInt("dow", -1), s.optInt("every_h", 4));
    }

    static long nextTime(JSONObject s, long now) { return ScheduleMath.nextFire(spec(s), now); }

    static boolean exactAllowed(Context c) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        try { return am != null && am.canScheduleExactAlarms(); } catch (Throwable t) { return false; }
    }

    /** Secret for alarm-test intents (the receiver is exported for BOOT_COMPLETED). */
    static String token(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("sched", Context.MODE_PRIVATE);
        String t = p.getString("tok", "");
        if (t.isEmpty()) {
            t = Long.toString(new java.security.SecureRandom().nextLong() & Long.MAX_VALUE, 36);
            p.edit().putString("tok", t).apply();
        }
        return t;
    }

    private static PendingIntent pi(Context c, String id, boolean test) {
        Intent i = new Intent(c, ScheduleReceiver.class).setAction(ACTION_RUN).putExtra("id", id);
        if (test) i.putExtra("test", true).putExtra("tok", token(c));
        // test alarms get their own request code so they never replace the real one
        return PendingIntent.getBroadcast(c, test ? ~id.hashCode() : id.hashCode(), i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Arms one alarm (exact when allowed, else inexact) — returns true when it is exact. */
    static boolean armAt(Context c, PendingIntent p, long at) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return false;
        try {
            if (exactAllowed(c)) { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p); return true; }
        } catch (SecurityException ignored) { /* permission revoked between check and call */ }
        try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p); } catch (Throwable ignored) { }
        return false;
    }

    static void arm(Context c, JSONObject s) { arm(c, s, s.optLong("next", -1)); }

    /** Arms the alarm at {@code at} plus a JobScheduler backup a few minutes later (no-op if the alarm already ran it). */
    static void arm(Context c, JSONObject s, long at) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        String id = s.optString("id");
        PendingIntent p = pi(c, id, false);
        if (!"active".equals(s.optString("status")) || at <= 0) {
            am.cancel(p);
            ScheduleJobService.cancelBackup(c, id);
            return;
        }
        armAt(c, p, at);
        ScheduleJobService.armBackup(c, id, at);
    }

    /** Re-arm after boot / app update / app open / time-zone or exact-permission change. Missed runs: caught up once. */
    static void rearmAll(Context c) {
        JSONArray a = load(c);
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject s = a.optJSONObject(i);
            if (s == null || !"active".equals(s.optString("status"))) continue;
            ScheduleMath.Decision d = ScheduleMath.plan(spec(s), s.optString("status"), s.optLong("next", -1), now,
                    s.optLong("running_for", 0), s.optLong("running_at", 0));
            try {
                switch (d.kind) {
                    case ScheduleMath.ARM:
                    case ScheduleMath.CATCHUP:
                        if (d.next != s.optLong("next", -1)) { s.put("next", d.next); changed = true; }
                        if (d.kind == ScheduleMath.CATCHUP) { s.put("catchup_late", d.lateMs); changed = true; }
                        arm(c, s, d.at);
                        break;
                    case ScheduleMath.SKIP_MISSED:
                        missed(c, s, d.lateMs, false);
                        s.put("next", d.next);
                        changed = true;
                        arm(c, s, d.at);
                        break;
                    case ScheduleMath.MARK_MISSED:
                        missed(c, s, d.lateMs, true);
                        s.put("status", "missed").put("next", -1);
                        s.put("lastResult", "Time nikal gaya (phone band / app band tha) — run nahi hua.");
                        changed = true;
                        arm(c, s, -1);
                        break;
                    case ScheduleMath.RUNNING:
                        ScheduleJobService.armBackup(c, s.optString("id"), now + ScheduleMath.RUN_STALE_MS);
                        break;
                    default:
                        break;
                }
            } catch (Exception ignored) { }
        }
        if (changed) store(c, a);
    }

    private static void missed(Context c, JSONObject s, long lateMs, boolean once) {
        long hours = Math.max(1, lateMs / 3600000L);
        String why = "Planned time (" + ScheduleMath.fmt(s.optLong("next")) + ") ~" + hours + " ghante pehle nikal gaya — phone band tha"
                + " ya Android ne Maya ko rok diya. " + (once ? "Ek-baar wala task tha, isliye ab nahi chalega — Schedules mein 'Abhi chalao' dabao."
                : "Agla run time par hoga.");
        ScheduleLog.Run r = new ScheduleLog.Run();
        r.at = System.currentTimeMillis(); r.trigger = "missed"; r.status = "MISSED"; r.error = why; r.lateMs = lateMs;
        new ScheduleLog(c.getFilesDir()).record(s.optString("id"), s.optString("task"), r);
        logRun(c, s.optString("id"), s.optString("task"), "MISSED", why);
        PriyaJobs.notifyOwner(c, "⏰ Scheduled task chhoot gaya", "\"" + GeminiRest.clip(s.optString("task"), 100) + "\" — " + why,
                s.optString("id").hashCode());
    }

    /**
     * Claims a run so the alarm, the catch-up alarm and the backup job never run the same occurrence twice.
     * Returns the schedule, or null with the reason in why[0].
     */
    static synchronized JSONObject claim(Context c, String id, boolean manual, String[] why) {
        JSONObject s = get(c, id == null ? "" : id);
        if (s == null) { why[0] = "schedule nahi mila"; return null; }
        String st = s.optString("status");
        long now = System.currentTimeMillis(), next = s.optLong("next", -1);
        if (manual) {
            if ("cancelled".equals(st)) { why[0] = "cancelled hai"; return null; }
            return s;
        }
        if (!"active".equals(st)) { why[0] = "status " + st; return null; }
        if (!ScheduleMath.isDue(next, now)) { why[0] = "abhi due nahi (" + ScheduleMath.fmt(next) + ")"; return null; }
        if (s.optLong("running_for", 0) == next && now - s.optLong("running_at", 0) < ScheduleMath.RUN_STALE_MS) {
            why[0] = "ye run pehle se chal raha hai"; return null;
        }
        try { s.put("running_for", next).put("running_at", now); } catch (Exception ignored) { }
        put(c, s);
        return s;
    }

    /** Called when a run finishes: records the result and arms the next occurrence. */
    static void finished(Context c, String id, String status, String result, boolean manual) {
        finished(c, id, status, result, "", manual ? "manual" : "alarm", manual);
    }

    static synchronized void finished(Context c, String id, String status, String result, String error, String trigger, boolean manual) {
        JSONObject s = get(c, id);
        if (s == null) return;
        long now = System.currentTimeMillis();
        long late = manual ? 0 : Math.max(0, now - s.optLong("next", now));
        ScheduleLog.Run r = new ScheduleLog.Run();
        r.at = now; r.trigger = trigger; r.status = status; r.result = GeminiRest.clip(result, 1500);
        r.error = error == null ? "" : error; r.lateMs = late;
        new ScheduleLog(c.getFilesDir()).record(id, s.optString("task"), r);
        if (manual) {
            try { s.put("lastRun", now); s.put("lastResult", "(test run) " + GeminiRest.clip(result, 600)); } catch (Exception ignored) { }
            put(c, s);
            logRun(c, id, s.optString("task"), status + " (abhi chalaya)", result);
            return;
        }
        try {
            s.put("lastRun", now);
            s.put("lastResult", GeminiRest.clip(result, 600));
            s.remove("running_for");
            s.remove("running_at");
            s.remove("catchup_late");
            s.remove("net_retries");
            if (s.optString("repeat").equals("once")) {
                if ("active".equals(s.optString("status"))) s.put("status", "done");
                s.put("next", -1);
            } else if ("active".equals(s.optString("status"))) {
                s.put("next", ScheduleMath.afterRun(spec(s), now));
            }
        } catch (Exception ignored) { }
        put(c, s);
        arm(c, s);
        logRun(c, id, s.optString("task"), status, result);
    }

    // ------------------------------------------------------------------ controls

    static String setStatus(Context c, String id, String status) {
        JSONObject s = get(c, id);
        if (s == null) return "Is id ka schedule nahi mila. list_schedules dekho.";
        if (!status.equals("paused") && !status.equals("active") && !status.equals("cancelled")) return "Status paused/active/cancelled mein se do.";
        try {
            s.put("status", status);
            s.remove("running_for");
            if (status.equals("active")) {
                long n = nextTime(s, System.currentTimeMillis());
                if (n <= 0) return "Ye ek-baar wala task hai aur time nikal chuka hai — naya schedule banao.";
                s.put("next", n);
            }
        } catch (Exception ignored) { }
        put(c, s);
        arm(c, s);
        return "VERIFIED: " + s.optString("id") + " ab " + status + " hai. " + describe(c, s);
    }

    static String runNow(Context c, String id) {
        JSONObject s = get(c, id);
        if (s == null) return "Is id ka schedule nahi mila.";
        TaskRunnerService.runSchedule(c, s.optString("id"), true);
        return "JOB_STARTED: schedule " + s.optString("id") + " abhi chal raha hai (background). Result notification aur Schedules screen ke log mein aayega — abhi 'ho gaya' mat bolo.";
    }

    /** v37-sched: a real alarm in ~1 minute through the full alarm -> receiver -> service path (test of the pipeline). */
    static String testAlarm(Context c, String id) {
        JSONObject s = get(c, id);
        if (s == null) return "Is id ka schedule nahi mila.";
        boolean exact = armAt(c, pi(c, s.optString("id"), true), System.currentTimeMillis() + 60 * 1000L);
        return exact ? "Test alarm 1 minute mein bajega — phone lock karke dekho, result notification mein aayega."
                : "Test alarm laga, par exact alarm permission off hai — 1 se 10+ minute lag sakte hain. Upar 'Fix' dabao.";
    }

    static String describe(JSONObject s) { return describe(null, s); }

    static String describe(Context c, JSONObject s) {
        long next = s.optLong("next", -1);
        JSONArray sc = s.optJSONArray("scopes");
        StringBuilder scopes = new StringBuilder("research, likhna, notes");
        if (sc != null) for (int i = 0; i < sc.length(); i++) scopes.append(", ").append(sc.optString(i));
        String last = "";
        ScheduleLog.Run r = c == null ? null : new ScheduleLog(c.getFilesDir()).last(s.optString("id"));
        if (r != null) last = " | last: " + ScheduleMath.fmt(r.at) + " " + r.status + " — "
                + GeminiRest.clip(r.error.isEmpty() ? r.result : r.error, 140);
        else if (s.optLong("lastRun", 0) > 0) last = " | last: " + GeminiRest.clip(s.optString("lastResult"), 140);
        return s.optString("id") + " [" + s.optString("status") + "] \"" + GeminiRest.clip(s.optString("task"), 160) + "\" — "
                + ScheduleMath.when(spec(s)) + " IST"
                + (next > 0 ? " | agla run: " + ScheduleMath.fmt(next) : "")
                + " | allowed: " + scopes
                + (s.optString("recipients").isEmpty() ? "" : " | sirf inko message: " + s.optString("recipients"))
                + last;
    }

    static String describeAll(Context c) {
        JSONArray a = load(c);
        if (a.length() == 0) return "Koi scheduled task nahi hai.";
        StringBuilder sb = new StringBuilder("SCHEDULES:\n");
        for (int i = 0; i < a.length(); i++) {
            JSONObject s = a.optJSONObject(i);
            if (s != null && !"cancelled".equals(s.optString("status"))) sb.append("- ").append(describe(c, s)).append('\n');
        }
        return sb.toString();
    }
}
