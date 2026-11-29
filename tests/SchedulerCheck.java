package com.priya.ai;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/**
 * v37-sched: plain-JVM checks for ScheduleMath (IST next-fire, re-arm planning) and ScheduleLog (run log).
 * Not part of the APK (build.sh compiles only src/).
 * Run:  javac -encoding UTF-8 -d /tmp/sc src/com/priya/ai/MiniJson.java src/com/priya/ai/ScheduleMath.java \
 *           src/com/priya/ai/ScheduleLog.java tests/SchedulerCheck.java
 *       java -cp /tmp/sc com.priya.ai.SchedulerCheck
 */
public class SchedulerCheck {
    static int fails = 0;
    static final long MIN = 60_000L, HOUR = 3_600_000L;

    static void ok(String what, boolean cond, Object got) {
        System.out.println((cond ? "PASS " : "FAIL ") + what + (got == null ? "" : " -> " + got));
        if (!cond) fails++;
    }

    /** y-m-d h:m in IST. */
    static long ist(int y, int mo, int d, int h, int m) {
        Calendar c = Calendar.getInstance(ScheduleMath.IST);
        c.clear();
        c.set(y, mo - 1, d, h, m, 0);
        return c.getTimeInMillis();
    }

    static void at(String what, long got, long want) {
        ok(what, got == want, ScheduleMath.fmt(got) + (got == want ? "" : "  (want " + ScheduleMath.fmt(want) + ")"));
    }

    static ScheduleMath.Spec spec(String rep, int h, int m) { return new ScheduleMath.Spec(rep, h, m, -1, -1, 4); }

    public static void main(String[] x) throws Exception {
        // the phone's own zone must not matter: everything is IST
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));

        // ---------------------------------------------------------------- calendar sanity
        ok("2026-11-29 is Sunday (IST)", ScheduleMath.cal(ist(2026, 11, 29, 12, 0)).get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY, null);
        ok("IST offset +5:30", ScheduleMath.IST.getOffset(ist(2026, 11, 29, 0, 0)) == 330 * MIN, null);

        // ---------------------------------------------------------------- normRepeat
        ok("repeat roz -> daily", "daily".equals(ScheduleMath.normRepeat("roz")), null);
        ok("repeat weekdays kept", "weekdays".equals(ScheduleMath.normRepeat("weekdays")), null);
        ok("repeat Mon-Fri -> weekdays", "weekdays".equals(ScheduleMath.normRepeat("Mon-Fri")), null);
        ok("repeat hourly kept", "hourly".equals(ScheduleMath.normRepeat("hourly")), null);
        ok("repeat every_hours -> hourly", "hourly".equals(ScheduleMath.normRepeat("every_hours")), null);
        ok("repeat har hafte -> weekly", "weekly".equals(ScheduleMath.normRepeat("har hafte")), null);
        ok("repeat junk -> once", "once".equals(ScheduleMath.normRepeat("kabhi kabhi")), null);
        ok("repeat null -> once", "once".equals(ScheduleMath.normRepeat(null)), null);

        // ---------------------------------------------------------------- weekdays (English + Hindi)
        String[][] wd = {
                {"monday", "2"}, {"Mon", "2"}, {"somvar", "2"}, {"Somwar", "2"},
                {"tuesday", "3"}, {"mangalvar", "3"}, {"wednesday", "4"}, {"budhvar", "4"},
                {"thursday", "5"}, {"guruvar", "5"}, {"veervar", "5"}, {"brihaspativar", "5"},
                {"friday", "6"}, {"shukravar", "6"}, {"saturday", "7"}, {"shanivar", "7"},
                {"sunday", "1"}, {"ravivar", "1"}, {"itvaar", "1"},
                {"t", "-1"}, {"", "-1"}, {"xyz", "-1"}, {null, "-1"}};
        for (String[] w : wd) {
            int got = ScheduleMath.parseWeekday(w[0]);
            ok("weekday '" + w[0] + "'", got == Integer.parseInt(w[1]), got);
        }

        // ---------------------------------------------------------------- nextFire: once
        long sun8 = ist(2026, 11, 29, 8, 0), sun10 = ist(2026, 11, 29, 10, 0);
        at("once 09:00 at 08:00 -> today", ScheduleMath.nextFire(spec("once", 9, 0), sun8), ist(2026, 11, 29, 9, 0));
        at("once 09:00 at 10:00 (past) -> tomorrow", ScheduleMath.nextFire(spec("once", 9, 0), sun10), ist(2026, 11, 30, 9, 0));
        at("once 09:00 at exactly 09:00 -> tomorrow", ScheduleMath.nextFire(spec("once", 9, 0), ist(2026, 11, 29, 9, 0)), ist(2026, 11, 30, 9, 0));
        long dec5 = ScheduleMath.parseDateIst("2026-12-05");
        at("parseDateIst = IST midnight", dec5, ist(2026, 12, 5, 0, 0));
        at("once dated 2026-12-05 21:30", ScheduleMath.nextFire(new ScheduleMath.Spec("once", 21, 30, dec5, -1, 4), sun10), ist(2026, 12, 5, 21, 30));
        long nov28 = ScheduleMath.parseDateIst("2026-11-28");
        ok("once dated yesterday -> -1", ScheduleMath.nextFire(new ScheduleMath.Spec("once", 21, 30, nov28, -1, 4), sun10) == -1, null);
        long nov29 = ScheduleMath.parseDateIst("2026-11-29");
        ok("once dated today, time passed -> -1", ScheduleMath.nextFire(new ScheduleMath.Spec("once", 9, 0, nov29, -1, 4), sun10) == -1, null);
        boolean threw = false;
        try { ScheduleMath.parseDateIst("2026-13-40"); } catch (IllegalArgumentException e) { threw = true; }
        ok("bad date rejected", threw, null);
        // late-night IST vs UTC date boundary: 00:30 IST is still the previous day in UTC/New York
        at("once 00:30 at 23:00 IST -> next IST day", ScheduleMath.nextFire(spec("once", 0, 30), ist(2026, 11, 29, 23, 0)), ist(2026, 11, 30, 0, 30));

        // ---------------------------------------------------------------- daily
        at("daily 09:00 at 08:59", ScheduleMath.nextFire(spec("daily", 9, 0), ist(2026, 11, 29, 8, 59)), ist(2026, 11, 29, 9, 0));
        at("daily 09:00 at 10:00 -> tomorrow", ScheduleMath.nextFire(spec("daily", 9, 0), sun10), ist(2026, 11, 30, 9, 0));
        at("daily 09:00 at 09:00:03 (inside EARLY) -> tomorrow", ScheduleMath.nextFire(spec("daily", 9, 0), ist(2026, 11, 29, 9, 0) + 3000), ist(2026, 11, 30, 9, 0));
        at("daily across month end", ScheduleMath.nextFire(spec("daily", 7, 15), ist(2026, 11, 30, 22, 0)), ist(2026, 12, 1, 7, 15));

        // ---------------------------------------------------------------- weekly
        at("weekly monday from Sun 10:00", ScheduleMath.nextFire(new ScheduleMath.Spec("weekly", 9, 0, -1, Calendar.MONDAY, 4), sun10), ist(2026, 11, 30, 9, 0));
        at("weekly sunday 09:00 from Sun 10:00 -> next Sunday", ScheduleMath.nextFire(new ScheduleMath.Spec("weekly", 9, 0, -1, Calendar.SUNDAY, 4), sun10), ist(2026, 12, 6, 9, 0));
        at("weekly sunday 11:00 from Sun 10:00 -> today", ScheduleMath.nextFire(new ScheduleMath.Spec("weekly", 11, 0, -1, Calendar.SUNDAY, 4), sun10), ist(2026, 11, 29, 11, 0));
        at("weekly shukravar (Hindi) 18:00", ScheduleMath.nextFire(new ScheduleMath.Spec("weekly", 18, 0, -1, ScheduleMath.parseWeekday("shukravar"), 4), sun10), ist(2026, 12, 4, 18, 0));

        // ---------------------------------------------------------------- weekdays
        at("weekdays from Fri 10:00 -> Mon", ScheduleMath.nextFire(spec("weekdays", 9, 0), ist(2026, 11, 27, 10, 0)), ist(2026, 11, 30, 9, 0));
        at("weekdays from Sat -> Mon", ScheduleMath.nextFire(spec("weekdays", 9, 0), ist(2026, 11, 28, 6, 0)), ist(2026, 11, 30, 9, 0));
        at("weekdays from Sun 10:00 -> Mon", ScheduleMath.nextFire(spec("weekdays", 9, 0), sun10), ist(2026, 11, 30, 9, 0));
        at("weekdays Mon 08:00 -> same day", ScheduleMath.nextFire(spec("weekdays", 9, 0), ist(2026, 11, 30, 8, 0)), ist(2026, 11, 30, 9, 0));
        at("weekdays Tue 10:00 -> Wed", ScheduleMath.nextFire(spec("weekdays", 9, 0), ist(2026, 12, 1, 10, 0)), ist(2026, 12, 2, 9, 0));

        // ---------------------------------------------------------------- hourly
        ScheduleMath.Spec h3 = new ScheduleMath.Spec("hourly", 9, 0, -1, -1, 3);
        at("every 3h from 09:00, at 10:00 -> 12:00", ScheduleMath.nextFire(h3, sun10), ist(2026, 11, 29, 12, 0));
        at("every 3h, at 12:00 exactly -> 15:00", ScheduleMath.nextFire(h3, ist(2026, 11, 29, 12, 0)), ist(2026, 11, 29, 15, 0));
        at("every 3h, at 08:00 -> 09:00", ScheduleMath.nextFire(h3, sun8), ist(2026, 11, 29, 9, 0));
        at("every 3h, at 05:00 -> 06:00 (grid)", ScheduleMath.nextFire(h3, ist(2026, 11, 29, 5, 0)), ist(2026, 11, 29, 6, 0));
        at("every 3h, at 23:00 -> 00:00 next day", ScheduleMath.nextFire(h3, ist(2026, 11, 29, 23, 0)), ist(2026, 11, 30, 0, 0));
        at("every_h 0 clamped to 1h", ScheduleMath.nextFire(new ScheduleMath.Spec("hourly", 9, 0, -1, -1, 0), ist(2026, 11, 29, 10, 20)), ist(2026, 11, 29, 11, 0));
        at("every_h 99 clamped to 24h", ScheduleMath.nextFire(new ScheduleMath.Spec("hourly", 9, 0, -1, -1, 99), sun10), ist(2026, 11, 30, 9, 0));

        // ---------------------------------------------------------------- afterRun (no replay of missed slots)
        ScheduleMath.Spec d9 = spec("daily", 9, 0);
        at("daily afterRun at 09:00:30", ScheduleMath.afterRun(d9, ist(2026, 11, 29, 9, 0) + 30_000), ist(2026, 11, 30, 9, 0));
        at("daily afterRun after a catch-up at 11:00", ScheduleMath.afterRun(d9, ist(2026, 11, 29, 11, 0)), ist(2026, 11, 30, 9, 0));
        at("daily afterRun when alarm fired 1 min early", ScheduleMath.afterRun(d9, ist(2026, 11, 29, 8, 59)), ist(2026, 11, 30, 9, 0));
        ok("once afterRun -> -1", ScheduleMath.afterRun(spec("once", 9, 0), sun10) == -1, null);
        at("weekdays afterRun Fri -> Mon", ScheduleMath.afterRun(spec("weekdays", 9, 0), ist(2026, 11, 27, 9, 0)), ist(2026, 11, 30, 9, 0));

        // ---------------------------------------------------------------- isDue
        long nine = ist(2026, 11, 29, 9, 0);
        ok("isDue 1 min early", ScheduleMath.isDue(nine, nine - MIN), null);
        ok("not due 5 min early", !ScheduleMath.isDue(nine, nine - 5 * MIN), null);
        ok("isDue late", ScheduleMath.isDue(nine, nine + HOUR), null);
        ok("not due when next=-1", !ScheduleMath.isDue(-1, nine), null);

        // ---------------------------------------------------------------- plan (re-arm)
        ScheduleMath.Decision dd;
        dd = ScheduleMath.plan(d9, "paused", nine, sun10, 0, 0);
        ok("plan paused -> none", dd.kind == ScheduleMath.NONE, dd);
        dd = ScheduleMath.plan(d9, "active", -1, sun10, 0, 0);
        ok("plan no next -> arm next fire", dd.kind == ScheduleMath.ARM && dd.at == ist(2026, 11, 30, 9, 0) && dd.next == dd.at, dd);
        dd = ScheduleMath.plan(d9, "active", ist(2026, 11, 30, 9, 0), sun10, 0, 0);
        ok("plan future next -> arm at next", dd.kind == ScheduleMath.ARM && dd.at == ist(2026, 11, 30, 9, 0), dd);
        dd = ScheduleMath.plan(d9, "active", nine, nine + 30_000, 0, 0);
        ok("plan 30s late -> catch-up in 15s, next kept", dd.kind == ScheduleMath.CATCHUP && dd.at == nine + 30_000 + ScheduleMath.CATCHUP_DELAY_MS && dd.next == nine, dd);
        dd = ScheduleMath.plan(d9, "active", nine, nine + 2 * HOUR, 0, 0);
        ok("plan 2h late (daily) -> catch-up once", dd.kind == ScheduleMath.CATCHUP && dd.next == nine && dd.lateMs == 2 * HOUR
                && dd.at == nine + 2 * HOUR + ScheduleMath.CATCHUP_DELAY_MS, dd);
        dd = ScheduleMath.plan(d9, "active", nine, nine + 8 * HOUR, 0, 0);
        ok("plan 8h late (daily) -> skip_missed, next = tomorrow", dd.kind == ScheduleMath.SKIP_MISSED && dd.next == ist(2026, 11, 30, 9, 0) && dd.at == dd.next, dd);
        dd = ScheduleMath.plan(d9, "active", nine, nine + 3 * 24 * HOUR, 0, 0);
        ok("plan 3 days late -> one skip, no replay", dd.kind == ScheduleMath.SKIP_MISSED && dd.next == ist(2026, 12, 3, 9, 0), dd);
        dd = ScheduleMath.plan(spec("once", 9, 0), "active", nine, nine + 3 * HOUR, 0, 0);
        ok("plan once 3h late -> catch-up", dd.kind == ScheduleMath.CATCHUP && dd.next == nine, dd);
        dd = ScheduleMath.plan(spec("once", 9, 0), "active", nine, nine + 8 * HOUR, 0, 0);
        ok("plan once 8h late -> mark_missed", dd.kind == ScheduleMath.MARK_MISSED && dd.next == -1 && dd.lateMs == 8 * HOUR, dd);
        ScheduleMath.Spec h2 = new ScheduleMath.Spec("hourly", 9, 0, -1, -1, 2);
        dd = ScheduleMath.plan(h2, "active", nine, nine + 50 * MIN, 0, 0);
        ok("plan hourly(2h) 50 min late -> catch-up (grace 1h)", dd.kind == ScheduleMath.CATCHUP, dd);
        dd = ScheduleMath.plan(h2, "active", nine, nine + 90 * MIN, 0, 0);
        ok("plan hourly(2h) 90 min late -> skip to 11:00", dd.kind == ScheduleMath.SKIP_MISSED && dd.next == ist(2026, 11, 29, 11, 0), dd);
        dd = ScheduleMath.plan(d9, "active", nine, nine + 10 * MIN, nine, nine + MIN);
        ok("plan claimed run in progress -> running", dd.kind == ScheduleMath.RUNNING, dd);
        dd = ScheduleMath.plan(d9, "active", nine, nine + 2 * HOUR, nine, nine);
        ok("plan stale claim (>1h) -> catch-up", dd.kind == ScheduleMath.CATCHUP, dd);
        dd = ScheduleMath.plan(d9, "active", nine, nine + 10 * MIN, nine - 24 * HOUR, nine - 24 * HOUR);
        ok("plan claim for an older occurrence ignored", dd.kind == ScheduleMath.CATCHUP, dd);

        // ---------------------------------------------------------------- when / explainError
        ok("when weekdays", "Mon-Fri 09:00".equals(ScheduleMath.when(spec("weekdays", 9, 0))), ScheduleMath.when(spec("weekdays", 9, 0)));
        ok("when hourly", ScheduleMath.when(h3).startsWith("har 3 ghante"), ScheduleMath.when(h3));
        ok("when weekly", "har friday 18:00".equals(ScheduleMath.when(new ScheduleMath.Spec("weekly", 18, 0, -1, Calendar.FRIDAY, 4))), null);
        ok("fmt IST", "Sun 29 Nov, 09:00".equals(ScheduleMath.fmt(nine)), ScheduleMath.fmt(nine));
        ok("error 429 explained", ScheduleMath.explainError(429, "ApiError", "quota").contains("429"), null);
        ok("error 403 explained", ScheduleMath.explainError(403, "ApiError", "denied").contains("API key"), null);
        ok("error DNS explained", ScheduleMath.explainError(0, "UnknownHostException", "Unable to resolve host").startsWith("Internet nahi"), null);
        ok("error timeout explained", ScheduleMath.explainError(0, "SocketTimeoutException", "x").contains("timeout"), null);

        // ---------------------------------------------------------------- ScheduleLog
        File dir = Files.createTempDirectory("schedlog").toFile();
        ScheduleLog log = new ScheduleLog(dir);
        ok("empty log: no runs", log.runs("S1", 5).isEmpty() && log.last("S1") == null, null);
        ok("empty log: nothing unseen", log.unspoken().isEmpty(), null);
        for (int i = 1; i <= 25; i++) {
            ScheduleLog.Run r = new ScheduleLog.Run();
            r.at = 1000L * i; r.trigger = "alarm"; r.status = i % 5 == 0 ? "FAILED" : "DONE";
            r.result = "run " + i + " नमस्ते \"q\""; r.error = i % 5 == 0 ? "Internet nahi tha" : ""; r.lateMs = i;
            log.record("S1", "Roz report", r);
        }
        ScheduleLog fresh = new ScheduleLog(dir); // persistence: a new instance reads the file
        List<ScheduleLog.Run> all = fresh.runs("S1", 100);
        ok("log capped at 20", all.size() == ScheduleLog.KEEP && ScheduleLog.KEEP == 20, all.size());
        ok("newest first", all.get(0).at == 25_000L && all.get(19).at == 6_000L, all.get(0).at + ".." + all.get(19).at);
        ok("fields persisted (unicode, error, late)", all.get(0).result.equals("run 25 नमस्ते \"q\"") && all.get(0).error.equals("Internet nahi tha")
                && all.get(0).lateMs == 25 && "FAILED".equals(all.get(0).status) && "alarm".equals(all.get(0).trigger), all.get(0).result);
        ok("runs(id,5) gives 5", fresh.runs("S1", 5).size() == 5, null);
        ok("last()", fresh.last("S1").at == 25_000L, null);
        ok("other schedule empty", fresh.runs("S2", 5).isEmpty(), null);

        List<ScheduleLog.Unseen> un = fresh.unspoken();
        ok("unseen after record", un.size() == 1 && "S1".equals(un.get(0).id) && "Roz report".equals(un.get(0).title) && un.get(0).run.at == 25_000L, un.size());
        ScheduleLog.Run r2 = new ScheduleLog.Run();
        r2.at = 500L; r2.status = "MISSED"; r2.trigger = "missed"; r2.error = "phone band tha";
        fresh.record("S2", "Weekly", r2);
        un = fresh.unspoken();
        ok("two unseen, oldest first", un.size() == 2 && "S2".equals(un.get(0).id), un.size());
        List<String> spoken = new ArrayList<>();
        spoken.add("S1");
        fresh.markSpoken(spoken);
        un = new ScheduleLog(dir).unspoken();
        ok("spoken S1 no longer unseen", un.size() == 1 && "S2".equals(un.get(0).id), un.size());
        ScheduleLog.Run r3 = new ScheduleLog.Run();
        r3.at = 30_000L; r3.status = "DONE"; r3.trigger = "alarm"; r3.result = "naya";
        fresh.record("S1", "Roz report", r3);
        ok("new run makes S1 unseen again", new ScheduleLog(dir).unspoken().size() == 2, null);
        ok("cap still 20 after more runs", new ScheduleLog(dir).runs("S1", 100).size() == 20, null);
        new ScheduleLog(dir).markAllSeen();
        ok("markAllSeen -> nothing to speak", new ScheduleLog(dir).unspoken().isEmpty(), null);
        ok("markAllSeen keeps runs", new ScheduleLog(dir).runs("S1", 100).size() == 20, null);
        fresh.markSpoken(null);
        fresh.markSpoken(new ArrayList<String>());
        ok("markSpoken(null/empty) no crash", true, null);

        // corrupt file -> empty log, and the next record still works
        try (FileOutputStream o = new FileOutputStream(new File(dir, "schedule_log.json"))) { o.write("{not json".getBytes("UTF-8")); }
        ScheduleLog bad = new ScheduleLog(dir);
        ok("corrupt file -> empty", bad.runs("S1", 5).isEmpty(), null);
        bad.record("S9", "x", r3);
        ok("record after corrupt file", new ScheduleLog(dir).runs("S9", 5).size() == 1, null);
        ok("no .tmp left behind", !new File(dir, "schedule_log.json.tmp").exists(), null);

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        if (fails > 0) System.exit(1);
    }
}
