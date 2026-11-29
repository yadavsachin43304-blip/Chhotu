package com.priya.ai;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v37-sched: per-schedule run log shown on the Schedules screen (last run time, result, error) plus the
 * "unseen results" inbox that Maya speaks the next time her live session opens.
 *
 * Pure Java (java.io + MiniJson) so tests/SchedulerCheck.java can test it on a plain JVM.
 * File: files/schedule_log.json. The full history stays in the append-only files/schedule_runs.jsonl
 * (Scheduler.logRun); this file keeps the newest {@link #KEEP} runs per schedule for the screen.
 */
final class ScheduleLog {

    static final int KEEP = 20;
    private static final Object LOCK = new Object();

    static final class Run {
        long at;              // when the run ended (or was recorded)
        String trigger = "";  // alarm | catchup | backup | manual | alarm-test | missed
        String status = "";   // DONE | FAILED | MISSED | SKIPPED
        String result = "";   // what Sachin should read
        String error = "";    // short reason when FAILED / MISSED
        long lateMs;          // how late it ran vs. the planned time

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", at); m.put("trigger", trigger); m.put("status", status);
            m.put("result", result); m.put("error", error); m.put("late_ms", lateMs);
            return m;
        }

        static Run of(Map<String, Object> m) {
            Run r = new Run();
            r.at = MiniJson.lng(m, "at", 0);
            r.trigger = MiniJson.str(m, "trigger", "");
            r.status = MiniJson.str(m, "status", "");
            r.result = MiniJson.str(m, "result", "");
            r.error = MiniJson.str(m, "error", "");
            r.lateMs = MiniJson.lng(m, "late_ms", 0);
            return r;
        }

        boolean ok() { return "DONE".equals(status); }
    }

    /** One unseen result for Maya to speak. */
    static final class Unseen {
        final String id, title; final Run run;
        Unseen(String id, String title, Run run) { this.id = id; this.title = title; this.run = run; }
    }

    private final File file;

    ScheduleLog(File dir) { file = new File(dir, "schedule_log.json"); }

    private Map<String, Object> read() {
        try (InputStream in = new FileInputStream(file)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            Map<String, Object> m = MiniJson.parseObject(new String(bo.toByteArray(), StandardCharsets.UTF_8));
            return m == null ? new LinkedHashMap<String, Object>() : m;
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private void write(Map<String, Object> m) {
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(MiniJson.write(m).getBytes(StandardCharsets.UTF_8));
            o.getFD().sync();
        } catch (Exception e) {
            return;
        }
        if (!tmp.renameTo(file)) {
            try (FileOutputStream o = new FileOutputStream(file)) {
                o.write(MiniJson.write(m).getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) { }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> entry(Map<String, Object> all, String id) {
        Object e = all.get(id);
        if (e instanceof Map) return (Map<String, Object>) e;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runs", new ArrayList<Object>());
        all.put(id, m);
        return m;
    }

    /** Records a run; it stays "unseen" until the owner opens the Schedules screen or Maya speaks it. */
    void record(String id, String title, Run r) {
        synchronized (LOCK) {
            Map<String, Object> all = read();
            Map<String, Object> e = entry(all, id);
            List<Object> runs = MiniJson.list(e, "runs");
            if (runs == null) { runs = new ArrayList<>(); }
            else runs = new ArrayList<>(runs);
            runs.add(r.toMap());
            while (runs.size() > KEEP) runs.remove(0);
            e.put("runs", runs);
            e.put("title", title == null ? "" : title);
            e.put("seen", false);
            e.put("spoken", false);
            write(all);
        }
    }

    /** Newest first. */
    List<Run> runs(String id, int n) {
        List<Run> out = new ArrayList<>();
        synchronized (LOCK) {
            Map<String, Object> all = read();
            Object e = all.get(id);
            if (!(e instanceof Map)) return out;
            @SuppressWarnings("unchecked") List<Object> runs = MiniJson.list((Map<String, Object>) e, "runs");
            if (runs == null) return out;
            for (int i = runs.size() - 1; i >= 0 && out.size() < n; i--) {
                Object o = runs.get(i);
                if (o instanceof Map) { @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o; out.add(Run.of(m)); }
            }
        }
        return out;
    }

    Run last(String id) {
        List<Run> r = runs(id, 1);
        return r.isEmpty() ? null : r.get(0);
    }

    /** Results the owner has neither opened nor heard, oldest first. */
    List<Unseen> unspoken() {
        List<Unseen> out = new ArrayList<>();
        synchronized (LOCK) {
            Map<String, Object> all = read();
            for (Map.Entry<String, Object> en : all.entrySet()) {
                if (!(en.getValue() instanceof Map)) continue;
                @SuppressWarnings("unchecked") Map<String, Object> e = (Map<String, Object>) en.getValue();
                if (MiniJson.bool(e, "seen", true) || MiniJson.bool(e, "spoken", true)) continue;
                List<Object> runs = MiniJson.list(e, "runs");
                if (runs == null || runs.isEmpty() || !(runs.get(runs.size() - 1) instanceof Map)) continue;
                @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) runs.get(runs.size() - 1);
                out.add(new Unseen(en.getKey(), MiniJson.str(e, "title", ""), Run.of(m)));
            }
        }
        out.sort((a, b) -> Long.compare(a.run.at, b.run.at));
        return out;
    }

    private void mark(List<String> ids, String key) {
        synchronized (LOCK) {
            Map<String, Object> all = read();
            boolean changed = false;
            for (Map.Entry<String, Object> en : all.entrySet()) {
                if (!(en.getValue() instanceof Map)) continue;
                if (ids != null && !ids.contains(en.getKey())) continue;
                @SuppressWarnings("unchecked") Map<String, Object> e = (Map<String, Object>) en.getValue();
                if (!MiniJson.bool(e, key, false)) { e.put(key, true); changed = true; }
            }
            if (changed) write(all);
        }
    }

    /** Owner opened the Schedules screen: everything is seen. */
    void markAllSeen() { mark(null, "seen"); }

    /** Maya told the owner these results in the live session. */
    void markSpoken(List<String> ids) { if (ids != null && !ids.isEmpty()) mark(ids, "spoken"); }
}
