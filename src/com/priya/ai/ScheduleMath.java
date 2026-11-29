package com.priya.ai;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * v37-sched: pure timing logic for the scheduler (no Android imports, tested by tests/SchedulerCheck.java).
 *
 * All wall-clock times are Asia/Kolkata (IST, UTC+5:30, no DST) so "9 baje" means 9 baje India time even when the
 * phone's zone setting is wrong or changes; the daily AI-tools learning alarm uses the same zone.
 */
final class ScheduleMath {

    static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");
    static final String[] DAYS = {"sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday"};

    /** A time this close in the future counts as "now" (not the next occurrence). */
    static final long EARLY_MS = 5000;
    /** An alarm may fire up to this much before the planned time and still be treated as due. */
    static final long DUE_EARLY_MS = 2 * 60 * 1000L;
    /** A planned time more than this in the past was missed (alarm lost / phone off / app killed). */
    static final long MISSED_AFTER_MS = 60 * 1000L;
    /** A claimed run older than this without finishing is considered dead (process killed). */
    static final long RUN_STALE_MS = 60 * 60 * 1000L;
    /** Catch-up window: a missed run is still done (once) when it is at most this late. */
    static final long MAX_GRACE_MS = 6 * 3600 * 1000L;
    /** Catch-up runs start this long after the re-arm (via an exact alarm, which may start the foreground service). */
    static final long CATCHUP_DELAY_MS = 15 * 1000L;

    private ScheduleMath() {}

    /** The fields of a schedule that decide when it runs. */
    static final class Spec {
        String repeat = "once";
        int hour, minute;
        long dateMs = -1;   // for once: any instant on the wanted IST day (-1 = next occurrence of hour:minute)
        int dow = -1;       // Calendar.SUNDAY..SATURDAY for weekly
        int everyH = 4;     // for hourly

        Spec() {}
        Spec(String repeat, int hour, int minute, long dateMs, int dow, int everyH) {
            this.repeat = normRepeat(repeat); this.hour = hour; this.minute = minute;
            this.dateMs = dateMs; this.dow = dow; this.everyH = everyH;
        }
    }

    static Calendar cal(long t) {
        Calendar c = Calendar.getInstance(IST, Locale.ROOT);
        c.setTimeInMillis(t);
        return c;
    }

    /** once | daily | weekly | weekdays | hourly (Hinglish / English synonyms accepted; unknown = once). */
    static String normRepeat(String r) {
        String s = r == null ? "" : r.toLowerCase(Locale.ROOT).trim();
        switch (s) {
            case "daily": case "roz": case "rozana": case "everyday": case "every day": case "har din": return "daily";
            case "weekly": case "har hafte": case "every week": return "weekly";
            case "weekdays": case "weekday": case "mon-fri": case "working days": return "weekdays";
            case "hourly": case "every_hours": case "har ghante": return "hourly";
            default: return "once";
        }
    }

    /** Weekday name (English or Hindi, 2+ letters) -> Calendar.SUNDAY..SATURDAY, or -1. */
    static int parseWeekday(String w) {
        String s = w == null ? "" : w.toLowerCase(Locale.ROOT).trim();
        if (s.isEmpty()) return -1;
        if (s.startsWith("som")) return Calendar.MONDAY;
        if (s.startsWith("mang")) return Calendar.TUESDAY;
        if (s.startsWith("budh")) return Calendar.WEDNESDAY;
        if (s.startsWith("guru") || s.startsWith("veer") || s.startsWith("brihas")) return Calendar.THURSDAY;
        if (s.startsWith("shuk")) return Calendar.FRIDAY;
        if (s.startsWith("shan")) return Calendar.SATURDAY;
        if (s.startsWith("rav") || s.startsWith("itv")) return Calendar.SUNDAY;
        if (s.length() < 2) return -1;
        String p = s.length() >= 3 ? s.substring(0, 3) : s;
        int found = -1;
        for (int i = 0; i < DAYS.length; i++) {
            if (DAYS[i].startsWith(p)) {
                if (found >= 0) return -1; // ambiguous ("t", "s")
                found = i + 1;
            }
        }
        return found;
    }

    /** "YYYY-MM-DD" -> midnight of that day in IST. Throws IllegalArgumentException. */
    static long parseDateIst(String d) {
        try {
            String[] p = d.trim().split("-");
            int y = Integer.parseInt(p[0]), mo = Integer.parseInt(p[1]), da = Integer.parseInt(p[2]);
            if (mo < 1 || mo > 12 || da < 1 || da > 31) throw new IllegalArgumentException("bad");
            Calendar c = Calendar.getInstance(IST, Locale.ROOT);
            c.clear();
            c.setLenient(false);
            c.set(y, mo - 1, da, 0, 0, 0);
            return c.getTimeInMillis();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Date YYYY-MM-DD mein do.");
        }
    }

    private static long stepMs(Spec s) { return Math.max(1, Math.min(24, s.everyH)) * 3600000L; }

    /** Next planned run strictly after now (+EARLY_MS); -1 when a once-task's time has passed. */
    static long nextFire(Spec s, long now) {
        int h = s.hour, m = s.minute;
        String rep = normRepeat(s.repeat);
        Calendar c;
        if (rep.equals("once")) {
            c = cal(s.dateMs > 0 ? s.dateMs : now);
            c.set(Calendar.HOUR_OF_DAY, h); c.set(Calendar.MINUTE, m);
            c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
            if (s.dateMs <= 0 && c.getTimeInMillis() <= now + EARLY_MS) c.add(Calendar.DAY_OF_YEAR, 1);
            return c.getTimeInMillis() > now + EARLY_MS ? c.getTimeInMillis() : -1;
        }
        c = cal(now);
        c.set(Calendar.HOUR_OF_DAY, h); c.set(Calendar.MINUTE, m);
        c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        if (rep.equals("hourly")) {
            // every N hours, anchored at HH:MM of today (IST)
            long step = stepMs(s), t = c.getTimeInMillis();
            if (t > now + EARLY_MS) { while (t - step > now + EARLY_MS) t -= step; }
            else { while (t <= now + EARLY_MS) t += step; }
            return t;
        }
        for (int guard = 0; guard < 16; guard++) {
            int d = c.get(Calendar.DAY_OF_WEEK);
            boolean dayOk = rep.equals("weekly") ? d == (s.dow >= 1 && s.dow <= 7 ? s.dow : Calendar.MONDAY)
                    : !rep.equals("weekdays") || (d != Calendar.SATURDAY && d != Calendar.SUNDAY);
            if (dayOk && c.getTimeInMillis() > now + EARLY_MS) return c.getTimeInMillis();
            c.add(Calendar.DAY_OF_YEAR, 1);
        }
        return -1; // unreachable
    }

    /** How late a missed run may still be caught up (once). */
    static long graceMs(Spec s) {
        if ("hourly".equals(normRepeat(s.repeat))) return Math.min(MAX_GRACE_MS, stepMs(s) / 2);
        return MAX_GRACE_MS;
    }

    /** Is a run planned for {@code next} due at {@code now}? */
    static boolean isDue(long next, long now) { return next > 0 && now >= next - DUE_EARLY_MS; }

    // ------------------------------------------------------------------ re-arm planning

    static final int NONE = 0, ARM = 1, CATCHUP = 2, SKIP_MISSED = 3, MARK_MISSED = 4, RUNNING = 5;
    static final String[] KIND = {"none", "arm", "catchup", "skip_missed", "mark_missed", "running"};

    /** What re-arm does with one schedule. {@code at}: alarm time; {@code next}: value to store as the planned run. */
    static final class Decision {
        final int kind; final long at, next, lateMs;
        Decision(int kind, long at, long next, long lateMs) { this.kind = kind; this.at = at; this.next = next; this.lateMs = lateMs; }
        @Override public String toString() { return KIND[kind] + "@" + at + " next=" + next + " late=" + lateMs; }
    }

    /**
     * Re-arm decision after boot / app update / app open / force-stop / exact-permission change.
     * A missed run is caught up ONCE when it is at most graceMs late (the stored next stays, so the run is "due");
     * the run's finish computes the following occurrence from the current time, so further missed slots are never
     * replayed. Older misses are skipped (recurring) or marked missed (once) and reported to the owner.
     */
    static Decision plan(Spec s, String status, long next, long now, long runningFor, long runningAt) {
        if (!"active".equals(status)) return new Decision(NONE, -1, next, 0);
        if (runningFor > 0 && runningFor == next && now - runningAt < RUN_STALE_MS) return new Decision(RUNNING, -1, next, 0);
        boolean once = "once".equals(normRepeat(s.repeat));
        if (next <= 0) {
            long n = nextFire(s, now);
            return n > 0 ? new Decision(ARM, n, n, 0) : new Decision(MARK_MISSED, -1, -1, 0);
        }
        if (next >= now - MISSED_AFTER_MS) {
            long at = Math.max(next, now + (next <= now ? CATCHUP_DELAY_MS : 0));
            return new Decision(next <= now ? CATCHUP : ARM, at, next, Math.max(0, now - next));
        }
        long late = now - next;
        if (late <= graceMs(s)) return new Decision(CATCHUP, now + CATCHUP_DELAY_MS, next, late);
        if (once) return new Decision(MARK_MISSED, -1, -1, late);
        long n = nextFire(s, now);
        return new Decision(SKIP_MISSED, n, n, late);
    }

    /** Next planned run after a finished run (fired at {@code now}); -1 for once. */
    static long afterRun(Spec s, long now) {
        if ("once".equals(normRepeat(s.repeat))) return -1;
        return nextFire(s, now + MISSED_AFTER_MS);
    }

    static String hm(int h, int m) { return String.format(Locale.ROOT, "%02d:%02d", h, m); }

    /** "roz 09:00" / "Mon-Fri 09:00" / ... (Hinglish). */
    static String when(Spec s) {
        String rep = normRepeat(s.repeat), t = hm(s.hour, s.minute);
        switch (rep) {
            case "daily": return "roz " + t;
            case "weekdays": return "Mon-Fri " + t;
            case "hourly": return "har " + Math.max(1, Math.min(24, s.everyH)) + " ghante (" + t + " se)";
            case "weekly": return "har " + DAYS[Math.max(0, Math.min(6, (s.dow < 1 ? 2 : s.dow) - 1))] + " " + t;
            default: return "ek baar " + t;
        }
    }

    /** "Sat 28 Nov, 09:00" in IST. */
    static String fmt(long t) {
        if (t <= 0) return "—";
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("EEE d MMM, HH:mm", Locale.ENGLISH);
        f.setTimeZone(IST);
        return f.format(new java.util.Date(t));
    }

    // ------------------------------------------------------------------ errors in Sachin's words

    /**
     * Short Hinglish reason for a failed run. httpCode = Gemini API status (0 = not an API error),
     * cls = exception class simple name, msg = its message.
     */
    static String explainError(int httpCode, String cls, String msg) {
        String m = (msg == null ? "" : msg).toLowerCase(Locale.ROOT), k = cls == null ? "" : cls;
        if (httpCode == 400 && (m.contains("api key") || m.contains("api_key"))) return "Gemini API key galat hai — Menu > API (Gemini) mein sahi key daalo.";
        if (httpCode == 401 || httpCode == 403) return "Gemini API key ne mana kiya (" + httpCode + ") — key galat/expire ya API band hai. Menu > API (Gemini) dekho.";
        if (httpCode == 429) return "Gemini ki limit/quota khatam (429) — thodi der baad chalega, ya billing wali key lagao.";
        if (httpCode == 404) return "Gemini model nahi mila (404) — Menu > API (Gemini) mein model badlo.";
        if (httpCode >= 500) return "Gemini server down tha (" + httpCode + ") — agle run mein dobara koshish hogi.";
        if (k.contains("UnknownHost") || k.contains("ConnectException") || k.contains("NoRouteToHost") || m.contains("unable to resolve host"))
            return "Internet nahi tha (DNS/connection fail) — data/WiFi on rakho.";
        if (k.contains("SocketTimeout") || m.contains("timeout") || m.contains("timed out")) return "Internet bahut slow tha (timeout).";
        if (k.contains("SSL")) return "Secure connection fail (SSL) — phone ka date/time sahi hai?";
        if (httpCode > 0) return "Gemini error " + httpCode + ": " + clip(msg, 160);
        return (k.isEmpty() ? "" : k + ": ") + clip(msg, 200);
    }

    static String clip(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }
}
