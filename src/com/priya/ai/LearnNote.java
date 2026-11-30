package com.priya.ai;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * v37-agent "don't know → learn": how-to steps Maya found on the internet, saved as a normal skill file in the
 * SkillStore folder (filesDir/skills/learned-<slug>.skill, same 3-part format: name / description / instructions),
 * so use_skill, the Skills screen and the next plan all see it. Pure Java (no Android) → tests/AgentLoopCheck.java.
 * Never deletes: a newer learning for the same topic goes on top and the older text is kept below (capped).
 */
final class LearnNote {

    static final String PREFIX = "learned-";
    static final int MAX_BODY = 6000;

    private LearnNote() {}

    static String slug(String topic) {
        String s = topic == null ? "" : topic.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\u0900-\\u097F]+", "-").replaceAll("^-+|-+$", "");
        if (s.length() > 48) s = s.substring(0, 48).replaceAll("-+$", "");
        return s.isEmpty() ? "note" : s;
    }

    static File fileFor(File dir, String topic) { return new File(dir, PREFIX + slug(topic) + ".skill"); }

    /** Saves (or tops up) the learning; returns the file, or null when there was nothing useful to save. */
    static synchronized File save(File dir, String topic, String steps, List<String> sources, long nowMs) {
        if (dir == null || topic == null || topic.trim().isEmpty() || steps == null || steps.trim().length() < 20) return null;
        if (!dir.exists() && !dir.mkdirs()) return null;
        File f = fileFor(dir, topic);
        String date = new SimpleDateFormat("d MMM yyyy", Locale.ROOT).format(new Date(nowMs));
        StringBuilder body = new StringBuilder();
        body.append("Internet se seekha (").append(date).append("). Pehle inhe try karo, screen se verify karo; app badal gaya ho to dobara research.\n");
        body.append(steps.trim()).append('\n');
        if (sources != null && !sources.isEmpty()) {
            body.append("Sources:");
            int n = 0;
            for (String s : sources) { if (n++ >= 3) break; body.append("\n- ").append(s.trim()); }
            body.append('\n');
        }
        String old = f.exists() ? instructions(read(f)) : "";
        if (!old.isEmpty()) body.append("\nPehle ka seekha:\n").append(old);
        String b = body.toString();
        if (b.length() > MAX_BODY) b = b.substring(0, MAX_BODY) + "\n…";
        String name = "Seekha: " + TaskPlan.clip(topic.trim(), 60);
        String desc = "Maya ne khud internet se seekha — " + TaskPlan.clip(topic.trim().replace('\n', ' '), 100);
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write((name + "\n" + desc + "\n" + b.trim() + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
        return f;
    }

    /** Best saved learning for a query (token overlap), or "" when none fits. */
    static String find(File dir, String query) {
        File[] fs = dir == null ? null : dir.listFiles((d, n) -> n.startsWith(PREFIX) && n.endsWith(".skill"));
        if (fs == null || query == null) return "";
        Set<String> q = tokens(query);
        if (q.isEmpty()) return "";
        String best = "";
        int bestScore = 0;
        for (File f : fs) {
            String txt = read(f);
            int nl = txt.indexOf('\n');
            Set<String> t = tokens((nl > 0 ? txt.substring(0, nl) : txt) + " " + f.getName().replace('-', ' '));
            int score = 0;
            for (String w : q) if (t.contains(w)) score++;
            if (score > bestScore) { bestScore = score; best = instructions(txt); }
        }
        return bestScore >= Math.min(2, q.size()) ? best : "";
    }

    private static final Set<String> STOP = new HashSet<>(java.util.Arrays.asList(
            "the", "a", "an", "to", "in", "on", "of", "and", "how", "kaise", "karna", "karo", "kare", "par", "mein", "me", "se",
            "ko", "ka", "ki", "ke", "app", "android", "phone", "step", "steps", "by", "with", "for", "seekha", "learned", "skill"));

    static Set<String> tokens(String s) {
        Set<String> out = new HashSet<>();
        for (String w : (s == null ? "" : s.toLowerCase(Locale.ROOT)).split("[^a-z0-9\\u0900-\\u097F]+")) {
            if (w.length() >= 3 && !STOP.contains(w)) out.add(w);
        }
        return out;
    }

    private static String instructions(String fileText) {
        String[] p = fileText.split("\n", 3);
        return p.length > 2 ? p[2].trim() : "";
    }

    static String read(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 64 * 1024)];
            int n = 0, r;
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
            return new String(b, 0, n, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** Pulls "SOURCES:\n- url" lines out of a GeminiRest.research answer. */
    static java.util.List<String> sources(String research) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (research == null) return out;
        int k = research.indexOf("SOURCES:");
        if (k < 0) return out;
        for (String l : research.substring(k + 8).split("\n")) {
            String t = l.trim();
            if (t.startsWith("- ")) t = t.substring(2).trim();
            if (t.startsWith("http")) out.add(t);
        }
        return out;
    }
}
