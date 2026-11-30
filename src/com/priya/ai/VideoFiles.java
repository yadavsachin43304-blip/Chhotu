package com.priya.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * v37-video: pure helpers of the video pipeline (no android): project / image file names and their order, reading
 * Termux `find -printf '%T@\t%s\t%p\n'` output to spot newly downloaded images / exported videos, choosing the audio
 * from a hint, choosing the image app, and reading the flags a screen sub-agent writes at the end of its report.
 */
final class VideoFiles {

    private VideoFiles() {}

    static final String ROOT = "/sdcard/Maya/projects";

    // ================================================================== names

    /** Safe folder name: lowercase a-z 0-9 _, max 40 chars ("" → "video"). */
    static String slug(String s) {
        String t = s == null ? "" : s.toLowerCase(Locale.ROOT);
        int dot = t.lastIndexOf('.');
        if (dot > 0 && t.length() - dot <= 5) t = t.substring(0, dot);   // drop a file extension
        t = t.replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (t.length() > 40) t = t.substring(0, 40).replaceAll("_+$", "");
        return t.isEmpty() ? "video" : t;
    }

    static String projectDir(String name) { return ROOT + "/" + name; }

    /** scene_01.png … (1-based, zero padded to 2 digits, 3 when n >= 100). */
    static String imageName(int sceneNo, String ext) {
        String e = ext == null || ext.isEmpty() ? "png" : ext.toLowerCase(Locale.ROOT).replace(".", "");
        if (e.equals("jpeg")) e = "jpg";
        return String.format(Locale.ROOT, sceneNo >= 100 ? "scene_%03d.%s" : "scene_%02d.%s", sceneNo, e);
    }

    static String extOf(String path) {
        if (path == null) return "";
        String n = path.substring(path.lastIndexOf('/') + 1);
        int d = n.lastIndexOf('.');
        return d < 0 ? "" : n.substring(d + 1).toLowerCase(Locale.ROOT);
    }

    /** Scene number from "…/scene_07.jpg" (−1 when the name does not follow the pattern). */
    static int sceneNumber(String path) {
        if (path == null) return -1;
        String n = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        if (!n.matches("scene_\\d{2,3}\\.[a-z0-9]+")) return -1;
        try { return Integer.parseInt(n.substring(6, n.indexOf('.'))); } catch (Exception e) { return -1; }
    }

    /** Only scene_NN files, sorted by scene number (so import order = plan order). */
    static List<String> ordered(List<String> paths) {
        List<String> out = new ArrayList<>();
        for (String p : paths) if (sceneNumber(p) > 0) out.add(p);
        Collections.sort(out, (a, b) -> Integer.compare(sceneNumber(a), sceneNumber(b)));
        return out;
    }

    /**
     * Order to publish images into the gallery so a newest-first gallery grid (CapCut's picker) shows scene 1 first:
     * last scene gets the oldest timestamp. Returns the scene numbers in publish order (n … 1).
     */
    static int[] publishOrder(int n) {
        int[] o = new int[Math.max(0, n)];
        for (int i = 0; i < n; i++) o[i] = n - i;
        return o;
    }

    /** mtime (epoch seconds) for scene k of n so scene 1 is newest: base + (n - k) is the oldest-first sequence reversed. */
    static long mtimeFor(int sceneNo, int n, long baseSec) { return baseSec + (n - sceneNo); }

    // ================================================================== finding new files (Termux find output)

    static final class Found {
        double mtime;   // epoch seconds
        long size;
        String path;
    }

    static List<Found> parseFind(String stdout) {
        List<Found> out = new ArrayList<>();
        if (stdout == null) return out;
        for (String line : stdout.split("\n")) {
            String[] p = line.split("\t");
            if (p.length < 3) continue;
            try {
                Found f = new Found();
                f.mtime = Double.parseDouble(p[0].trim());
                f.size = Long.parseLong(p[1].trim());
                f.path = p[2].trim();
                if (!f.path.isEmpty()) out.add(f);
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static boolean junk(String path, String excludeDir) {
        String l = path.toLowerCase(Locale.ROOT);
        return l.contains("/screenshots/") || l.contains("/.thumbnails") || l.contains("/.trashed") || l.contains("/.pending")
                || l.contains("/cache/") || (excludeDir != null && !excludeDir.isEmpty() && path.startsWith(excludeDir));
    }

    static boolean isImage(String path) {
        String e = extOf(path);
        return e.equals("jpg") || e.equals("jpeg") || e.equals("png") || e.equals("webp") || e.equals("heic");
    }

    static boolean isVideo(String path) {
        String e = extOf(path);
        return e.equals("mp4") || e.equals("mov") || e.equals("m4v") || e.equals("3gp") || e.equals("webm");
    }

    /** New images since sinceSec (oldest first = the order the app made them), real size, no screenshots / own folders. */
    static List<Found> newImages(List<Found> all, double sinceSec, String excludeDir) {
        List<Found> out = new ArrayList<>();
        for (Found f : all) {
            if (f.mtime + 0.5 < sinceSec || f.size < 15 * 1024 || !isImage(f.path) || junk(f.path, excludeDir)) continue;
            boolean dup = false;
            for (Found o : out) if (o.size == f.size && Math.abs(o.mtime - f.mtime) < 2) { dup = true; break; }  // same file saved twice
            if (!dup) out.add(f);
        }
        Collections.sort(out, (a, b) -> Double.compare(a.mtime, b.mtime));
        return out;
    }

    /** Newest exported video since sinceSec (size >= 200 KB), or null. */
    static Found newestVideo(List<Found> all, double sinceSec, String excludeDir) {
        Found best = null;
        for (Found f : all) {
            if (f.mtime + 0.5 < sinceSec || f.size < 200 * 1024 || !isVideo(f.path) || junk(f.path, excludeDir)) continue;
            if (best == null || f.mtime > best.mtime) best = f;
        }
        return best;
    }

    // ================================================================== audio choice

    /**
     * Index of the audio that fits the hint: "", "latest", "last", "naya", "abhi wala" → 0 (newest);
     * otherwise the name with the most hint words (min 1 hit, a full-name hit wins); −1 when nothing matches.
     */
    static int matchAudio(List<String> names, String hint) {
        if (names == null || names.isEmpty()) return -1;
        String h = hint == null ? "" : hint.trim().toLowerCase(Locale.ROOT);
        if (h.isEmpty() || h.matches("(?i).*\\b(latest|recent|last|newest|naya|nayi|nai|aakhri|akhri|abhi wala|abhi wali)\\b.*")
                && !h.matches(".*\\.(mp3|m4a|wav|aac|ogg|opus|amr|flac)$")) return 0;
        String hn = h.replaceAll("[^a-z0-9\\u0900-\\u097f]+", " ").trim();
        String[] words = hn.split("\\s+");
        int best = -1, bestScore = 0;
        for (int i = 0; i < names.size(); i++) {
            String n = names.get(i) == null ? "" : names.get(i).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\u0900-\\u097f]+", " ").trim();
            int sc = 0;
            if (!hn.isEmpty() && n.contains(hn)) sc += 10;
            for (String w : words) if (w.length() >= 2 && !STOP.contains(w) && n.contains(w)) sc += w.length() >= 4 ? 2 : 1;
            if (sc > bestScore) { bestScore = sc; best = i; }
        }
        return best;
    }

    private static final java.util.Set<String> STOP = new java.util.HashSet<>(java.util.Arrays.asList(
            "audio", "file", "wala", "wali", "ka", "ki", "ke", "the", "mp3", "voice", "gallery", "se", "me", "mein", "ye", "lo", "le"));

    // ================================================================== image app choice

    static final String GEMINI_PKG = "com.google.android.apps.bard";
    static final String WHATSAPP_PKG = "com.whatsapp";
    static final String CHATGPT_PKG = "com.openai.chatgpt";
    /** Meta AI's official WhatsApp number (used with whatsapp_chat so press_send is limited to that chat). */
    static final String META_AI_NUMBER = "13135550002";

    /**
     * Sachin's order of preference: Gemini app, Meta AI in WhatsApp, else ChatGPT. preferred ("gemini", "meta",
     * "chatgpt") wins when that app is installed. Returns "gemini" | "meta" | "chatgpt" | "" (none → API fallback).
     */
    static String pickImageApp(boolean gemini, boolean whatsapp, boolean chatgpt, String preferred) {
        String p = preferred == null ? "" : preferred.toLowerCase(Locale.ROOT);
        if (p.contains("gemini") && gemini) return "gemini";
        if ((p.contains("meta") || p.contains("whatsapp")) && whatsapp) return "meta";
        if ((p.contains("chatgpt") || p.contains("gpt")) && chatgpt) return "chatgpt";
        if (gemini) return "gemini";
        if (whatsapp) return "meta";
        if (chatgpt) return "chatgpt";
        return "";
    }

    static String appLabel(String app) {
        switch (app) {
            case "gemini": return "Gemini app";
            case "meta": return "WhatsApp Meta AI";
            case "chatgpt": return "ChatGPT";
            default: return "Nano Banana API";
        }
    }

    // ================================================================== sub-agent report flags

    /** "EXPORTED: yes" / "CAPTIONS: haan" / "SAVED: 3" lines at the end of a sub-agent report → TRUE/FALSE, null = missing. */
    static Boolean flag(String report, String key) {
        if (report == null) return null;
        String[] lines = report.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String l = lines[i].trim().toLowerCase(Locale.ROOT).replace("*", "");
            String k = key.toLowerCase(Locale.ROOT) + ":";
            int at = l.indexOf(k);
            if (at < 0) continue;
            String v = l.substring(at + k.length()).trim();
            if (v.startsWith("yes") || v.startsWith("haan") || v.startsWith("true") || v.startsWith("ha ") || v.equals("ha")) return Boolean.TRUE;
            if (v.startsWith("no") || v.startsWith("nahi") || v.startsWith("false")) return Boolean.FALSE;
            if (v.matches("\\d+.*")) return !v.startsWith("0");
        }
        return null;
    }
    // ================================================================== owner answers (pure)

    /** "haan", "ha", "yes", "ok", "theek", "kar do", "chalao" → TRUE; "nahi", "na", "no", "mat", "ruko", "cancel" → FALSE; else null. */
    static Boolean yesNo(String answer) {
        if (answer == null) return null;
        String a = " " + answer.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\u0900-\u097f]+", " ") + " ";
        if (a.trim().isEmpty()) return null;
        if (a.matches(".* (nahi|nahin|nhi|no|nope|mat|ruko|rukho|cancel|stop|नहीं|मत|रुको) .*")) return Boolean.FALSE;
        if (a.matches(".* (haan|han|ha|haa|hanji|haanji|yes|yeah|yep|ok|okay|theek|thik|sahi|kar do|karo|chalao|chala do|bilkul|done|ho gaya|on|हाँ|हां|ठीक|करो) .*"))
            return Boolean.TRUE;
        if (a.matches(".* (na|ना) .*")) return Boolean.FALSE;
        return null;
    }

    /**
     * Owner's answer to "ye audio use karun?" with a numbered list of names: yes → current; a number 1..n → that
     * one (0-based); a name / words → best name match; "no" without a pick → −2 (ask again / stop); unclear → −1.
     */
    static int answerChoice(String answer, List<String> names, int current) {
        if (answer == null) return -1;
        String a = answer.trim().toLowerCase(Locale.ROOT);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?<![0-9])([0-9]{1,2})(?![0-9])").matcher(a);
        if (m.find()) {
            int k = Integer.parseInt(m.group(1));
            if (names != null && k >= 1 && k <= names.size()) return k - 1;
        }
        String[] ord = {"pehli", "pehla", "doosri", "dusri", "doosra", "dusra", "teesri", "tisri", "teesra", "chauthi", "chautha"};
        int[] val = {1, 1, 2, 2, 2, 2, 3, 3, 3, 4, 4};
        for (int i = 0; i < ord.length; i++) {
            if (a.matches(".*\\b" + ord[i] + "\\b.*") && names != null && val[i] <= names.size()) return val[i] - 1;
        }
        Boolean yn = yesNo(a);
        String rest = a.replaceAll("(?i)\\b(haan|han|ha|yes|ok|okay|nahi|na|no|wali|wala|use|karo|ye|yeh|vo|wo|file|audio)\\b", " ").trim();
        if (rest.length() >= 3 && names != null) {
            int k = matchAudio(names, rest);
            if (k >= 0 && !(k == 0 && rest.isEmpty())) {
                boolean real = false;
                String n = names.get(k).toLowerCase(Locale.ROOT);
                for (String w : rest.split("\\s+")) if (w.length() >= 3 && n.contains(w)) { real = true; break; }
                if (real) return k;
            }
        }
        if (Boolean.TRUE.equals(yn)) return current;
        if (Boolean.FALSE.equals(yn)) return -2;
        return -1;
    }
}
