package com.priya.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v37-video: the edit plan of a faceless video (pure Java, no android, so tests/VideoPipelineCheck.java runs on a
 * plain JVM). Holds what Maya understood from the audio (transcript with timestamps, topic, mood, hook, sections),
 * the research notes, and the scenes (start/end, visual idea, image prompt, caption, transition, sfx).
 * {@link #normalize} makes the scenes cover 0..duration exactly with no gaps or overlaps.
 */
final class VideoPlan {

    static final double EPS = 0.05;
    static final double MIN_SCENE = 1.2, MAX_SCENE = 10.0;
    static final String[] TRANSITIONS = {"cut", "fade", "zoom", "slide", "whoosh", "flash", "glitch"};

    static final class Line {
        double start, end;
        String text = "";
        Line() {}
        Line(double s, double e, String t) { start = s; end = e; text = t == null ? "" : t; }
    }

    static final class Scene {
        double start, end;
        String visual = "", imagePrompt = "", caption = "", transition = "cut", sfx = "";
        /** Image file chosen for this scene (absolute path), filled while producing raw material. */
        String image = "";
        /** Where the image came from: app name or "api". */
        String imageSource = "";
        double dur() { return end - start; }
    }

    String title = "", topic = "", mood = "", hook = "", language = "", niche = "", aspect = "9:16";
    String music = "", captionStyle = "", research = "";
    final List<String> sections = new ArrayList<>();
    final List<Line> transcript = new ArrayList<>();
    final List<Scene> scenes = new ArrayList<>();

    // ================================================================== parsing

    /** First {...} block of a model reply (code fences / prose around it are ignored). */
    static String jsonBlock(String raw) {
        if (raw == null) return null;
        int a = raw.indexOf('{'), b = raw.lastIndexOf('}');
        if (a < 0 || b <= a) return null;
        return raw.substring(a, b + 1);
    }

    /** "12.5", "12.5s", "00:12.5", "1:02", "01:02:03.4" → seconds; NaN when unreadable. */
    static double time(Object v) {
        if (v == null) return Double.NaN;
        if (v instanceof Number) return ((Number) v).doubleValue();
        String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT).replace(',', '.');
        if (s.endsWith("sec")) s = s.substring(0, s.length() - 3).trim();
        else if (s.endsWith("s")) s = s.substring(0, s.length() - 1).trim();
        if (s.isEmpty()) return Double.NaN;
        try {
            if (s.contains(":")) {
                String[] p = s.split(":");
                double t = 0;
                for (String x : p) t = t * 60 + Double.parseDouble(x.trim());
                return t;
            }
            return Double.parseDouble(s);
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    private static String s(Map<String, Object> m, String... keys) {
        for (String k : keys) {
            Object v = m.get(k);
            if (v != null && !(v instanceof Map) && !(v instanceof List) && !String.valueOf(v).trim().isEmpty()) return String.valueOf(v).trim();
        }
        return "";
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> objs(Map<String, Object> m, String... keys) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String k : keys) {
            Object v = m.get(k);
            if (v instanceof List) {
                for (Object o : (List<Object>) v) if (o instanceof Map) out.add((Map<String, Object>) o);
                if (!out.isEmpty()) return out;
            }
        }
        return out;
    }

    /** Reads the audio-understanding JSON (title, topic, mood, hook, language, niche, sections, transcript). Throws if not JSON. */
    static VideoPlan parseUnderstanding(String raw) {
        String js = jsonBlock(raw);
        if (js == null) throw new IllegalArgumentException("reply mein JSON nahi mila");
        Map<String, Object> m = MiniJson.parseObject(js);
        VideoPlan p = new VideoPlan();
        p.readMeta(m);
        for (Map<String, Object> t : objs(m, "transcript", "segments", "lines")) {
            Line l = new Line(time(t.get("start")), time(t.get("end")), s(t, "text", "line", "words"));
            if (!Double.isNaN(l.start) && !l.text.isEmpty()) p.transcript.add(l);
        }
        Collections.sort(p.transcript, (x, y) -> Double.compare(x.start, y.start));
        for (int i = 0; i < p.transcript.size(); i++) {          // missing end = next start
            Line l = p.transcript.get(i);
            if (Double.isNaN(l.end) || l.end <= l.start) {
                l.end = i + 1 < p.transcript.size() ? p.transcript.get(i + 1).start : l.start + 3;
            }
        }
        return p;
    }

    private void readMeta(Map<String, Object> m) {
        title = s(m, "title");
        topic = s(m, "topic", "summary");
        mood = s(m, "mood", "tone");
        hook = s(m, "hook", "hook_line");
        language = s(m, "language", "lang");
        niche = s(m, "niche", "category");
        String a = s(m, "aspect", "aspect_ratio");
        if (!a.isEmpty()) aspect = a;
        music = s(m, "music", "music_idea", "music_sfx");
        captionStyle = s(m, "caption_style", "captions");
        Object sec = m.get("sections");
        if (sec instanceof List) {
            for (Object o : (List<?>) sec) {
                if (o instanceof Map) {
                    @SuppressWarnings("unchecked") Map<String, Object> x = (Map<String, Object>) o;
                    String name = s(x, "name", "title", "section");
                    double st = time(x.get("start"));
                    if (!name.isEmpty()) sections.add(Double.isNaN(st) ? name : fmt(st) + " " + name);
                } else if (o != null && !String.valueOf(o).trim().isEmpty()) {
                    sections.add(String.valueOf(o).trim());
                }
            }
        }
    }

    /** Reads the edit-plan JSON from the model into this plan's scenes (meta fields only overwrite when present). */
    void readScenes(String raw) {
        String js = jsonBlock(raw);
        if (js == null) throw new IllegalArgumentException("plan reply mein JSON nahi mila");
        Map<String, Object> m = MiniJson.parseObject(js);
        VideoPlan tmp = new VideoPlan();
        tmp.readMeta(m);
        if (!tmp.title.isEmpty()) title = tmp.title;
        if (!tmp.hook.isEmpty()) hook = tmp.hook;
        if (!tmp.music.isEmpty()) music = tmp.music;
        if (!tmp.captionStyle.isEmpty()) captionStyle = tmp.captionStyle;
        if (!tmp.mood.isEmpty() && mood.isEmpty()) mood = tmp.mood;
        scenes.clear();
        for (Map<String, Object> x : objs(m, "scenes", "shots", "plan")) {
            Scene sc = new Scene();
            sc.start = time(x.get("start"));
            sc.end = time(x.get("end"));
            sc.visual = s(x, "visual", "visual_idea", "idea", "description");
            sc.imagePrompt = s(x, "image_prompt", "prompt", "imagePrompt");
            sc.caption = s(x, "caption", "caption_text", "text", "on_screen_text");
            sc.transition = transition(s(x, "transition", "transition_in"));
            sc.sfx = s(x, "sfx", "music_sfx", "sound", "music");
            if (sc.imagePrompt.isEmpty()) sc.imagePrompt = sc.visual;
            if (Double.isNaN(sc.start) && Double.isNaN(sc.end)) continue;
            scenes.add(sc);
        }
        if (scenes.isEmpty()) throw new IllegalArgumentException("plan mein koi scene nahi");
    }

    static String transition(String t) {
        String l = t == null ? "" : t.trim().toLowerCase(Locale.ROOT);
        for (String k : TRANSITIONS) if (l.contains(k)) return k;
        if (l.contains("dissolve") || l.contains("cross")) return "fade";
        if (l.contains("punch") || l.contains("push")) return "zoom";
        return "cut";
    }

    // ================================================================== timing

    /**
     * Makes the scenes cover [0, dur] exactly: sorted, clamped, contiguous (a gap or overlap is split at its middle),
     * scenes shorter than MIN_SCENE merged into a neighbour, scenes longer than MAX_SCENE split. Returns what was fixed.
     */
    List<String> normalize(double dur) {
        List<String> fixes = new ArrayList<>();
        if (dur <= 0) { fixes.add("duration 0"); return fixes; }
        // 1. fill missing times
        for (int i = 0; i < scenes.size(); i++) {
            Scene sc = scenes.get(i);
            if (Double.isNaN(sc.start)) sc.start = i == 0 ? 0 : scenes.get(i - 1).end;
            if (Double.isNaN(sc.end) || sc.end <= sc.start) sc.end = sc.start + Math.max(MIN_SCENE, 4);
        }
        Collections.sort(scenes, (a, b) -> Double.compare(a.start, b.start));
        // 2. drop scenes completely outside the audio
        for (int i = scenes.size() - 1; i >= 0 && scenes.size() > 1; i--) {
            if (scenes.get(i).start >= dur - EPS) { scenes.remove(i); fixes.add("audio ke baad wala scene hataya (plan se)"); }
        }
        if (scenes.isEmpty()) return fixes;
        // 3. boundaries: b[0]=0, b[n]=dur, b[i] = middle of (prev end, this start)
        int n = scenes.size();
        double[] b = new double[n + 1];
        b[0] = 0;
        b[n] = dur;
        for (int i = 1; i < n; i++) {
            double pe = scenes.get(i - 1).end, cs = scenes.get(i).start;
            double cut = Math.abs(pe - cs) <= EPS ? cs : (pe + cs) / 2;
            if (Math.abs(pe - cs) > EPS) fixes.add(String.format(Locale.ROOT, "scene %d/%d ke beech %s %.2fs theek kiya",
                    i, i + 1, cs > pe ? "gap" : "overlap", Math.abs(pe - cs)));
            b[i] = Math.max(b[i - 1], Math.min(dur, cut));
        }
        if (Math.abs(scenes.get(0).start) > EPS) fixes.add("pehla scene 0 se shuru kiya");
        if (Math.abs(scenes.get(n - 1).end - dur) > EPS) fixes.add(String.format(Locale.ROOT, "aakhri scene audio ke end (%.2fs) tak kiya", dur));
        for (int i = 0; i < n; i++) { scenes.get(i).start = b[i]; scenes.get(i).end = b[i + 1]; }
        // 4. merge too-short scenes
        for (int i = 0; i < scenes.size() && scenes.size() > 1; ) {
            Scene sc = scenes.get(i);
            if (sc.dur() >= MIN_SCENE - EPS) { i++; continue; }
            boolean intoPrev = i > 0 && (i == scenes.size() - 1 || scenes.get(i - 1).dur() <= scenes.get(i + 1).dur());
            if (intoPrev) {
                Scene p = scenes.get(i - 1);
                p.end = sc.end;
                p.caption = join(p.caption, sc.caption);
                scenes.remove(i);
            } else {
                Scene nx = scenes.get(i + 1);
                nx.start = sc.start;
                nx.caption = join(sc.caption, nx.caption);
                if (nx.transition.equals("cut")) nx.transition = sc.transition;
                scenes.remove(i);
            }
            fixes.add("bahut chhota scene saath wale mein milaya");
        }
        // 5. split too-long scenes
        for (int i = 0; i < scenes.size(); i++) {
            Scene sc = scenes.get(i);
            if (sc.dur() <= MAX_SCENE + EPS) continue;
            int parts = (int) Math.ceil(sc.dur() / MAX_SCENE);
            List<String> caps = splitWords(sc.caption, parts);
            double st = sc.start, len = sc.dur() / parts, end = sc.end;
            scenes.remove(i);
            for (int k = 0; k < parts; k++) {
                Scene x = new Scene();
                x.start = st + k * len;
                x.end = k == parts - 1 ? end : st + (k + 1) * len;
                x.visual = sc.visual;
                x.imagePrompt = k == 0 ? sc.imagePrompt : sc.imagePrompt + " (different angle, shot " + (k + 1) + ")";
                x.caption = caps.get(k);
                x.transition = k == 0 ? sc.transition : "cut";
                x.sfx = k == 0 ? sc.sfx : "";
                scenes.add(i + k, x);
            }
            i += parts - 1;
            fixes.add("lamba scene " + parts + " hisson mein toda");
        }
        // 6. text defaults
        for (Scene sc : scenes) {
            if (sc.imagePrompt.isEmpty()) sc.imagePrompt = !sc.visual.isEmpty() ? sc.visual
                    : (topic.isEmpty() ? "atmospheric cinematic scene" : topic) + ", " + (sc.caption.isEmpty() ? "mood shot" : sc.caption);
            if (sc.visual.isEmpty()) sc.visual = sc.imagePrompt;
            if (sc.caption.isEmpty()) sc.caption = spokenBetween(sc.start, sc.end);
            sc.transition = transition(sc.transition);
        }
        return fixes;
    }

    /** Problems left in the plan (empty list = valid): coverage, gaps/overlaps, scene lengths, prompts. */
    List<String> validate(double dur) {
        List<String> p = new ArrayList<>();
        if (scenes.isEmpty()) { p.add("koi scene nahi"); return p; }
        if (Math.abs(scenes.get(0).start) > EPS) p.add("pehla scene 0 se shuru nahi hota");
        if (Math.abs(scenes.get(scenes.size() - 1).end - dur) > EPS) p.add("aakhri scene audio ke end par khatam nahi hota");
        for (int i = 0; i < scenes.size(); i++) {
            Scene sc = scenes.get(i);
            if (sc.dur() <= 0) p.add("scene " + (i + 1) + " ki length 0 ya ulti");
            else if (sc.dur() < MIN_SCENE - EPS && scenes.size() > 1) p.add("scene " + (i + 1) + " bahut chhota");
            if (sc.dur() > MAX_SCENE + EPS) p.add("scene " + (i + 1) + " bahut lamba");
            if (i > 0) {
                double d = sc.start - scenes.get(i - 1).end;
                if (d > EPS) p.add("scene " + i + " aur " + (i + 1) + " ke beech gap");
                if (d < -EPS) p.add("scene " + i + " aur " + (i + 1) + " overlap");
            }
            if (sc.imagePrompt.trim().isEmpty()) p.add("scene " + (i + 1) + " ka image prompt khaali");
        }
        return p;
    }

    /** Scenes made from the transcript (about 5 s each) when the model's plan is unusable; even split when no transcript. */
    void fallbackScenes(double dur, String style) {
        scenes.clear();
        String base = (topic.isEmpty() ? "atmospheric scene" : topic) + (style == null || style.isEmpty() ? "" : ", " + style);
        if (!transcript.isEmpty()) {
            Scene cur = null;
            for (Line l : transcript) {
                if (l.start >= dur) break;
                if (cur == null || cur.dur() >= 4.5) {
                    cur = new Scene();
                    cur.start = l.start;
                    cur.end = Math.min(dur, l.end);
                    cur.caption = l.text;
                    cur.imagePrompt = base + ", visualising: " + l.text;
                    scenes.add(cur);
                } else {
                    cur.end = Math.min(dur, l.end);
                    cur.caption = join(cur.caption, l.text);
                }
            }
        }
        if (scenes.isEmpty()) {
            int n = (int) Math.max(1, Math.min(40, Math.round(dur / 5.0)));
            for (int i = 0; i < n; i++) {
                Scene sc = new Scene();
                sc.start = dur * i / n;
                sc.end = dur * (i + 1) / n;
                sc.imagePrompt = base + ", scene " + (i + 1) + " of " + n;
                scenes.add(sc);
            }
        }
        if (!scenes.isEmpty()) scenes.get(0).transition = "fade";
        normalize(dur);
    }

    /** Audio length to use for a requested length: the end of the last transcript line that fits (else the target). */
    static double cutPoint(List<Line> transcript, double dur, double target) {
        if (target <= 0 || target >= dur - EPS) return dur;
        double best = 0;
        for (Line l : transcript) if (l.end <= target + 0.5 && l.end > best) best = l.end;
        if (best < target * 0.6) best = target;
        return Math.min(dur, best);
    }

    /** "30s", "45 sec", "1 min", "1:30", "90", "short" (60), "full"/"" (0 = whole audio) → seconds. */
    static double parseLength(String s) {
        if (s == null) return 0;
        String l = s.trim().toLowerCase(Locale.ROOT);
        if (l.isEmpty() || l.contains("full") || l.contains("poora") || l.contains("pura") || l.contains("whole")) return 0;
        if (l.contains("short") || l.contains("reel") || l.contains("chhota")) return 60;
        try {
            if (l.matches(".*\\d+\\s*(min|minute|minut|मिनट).*")) {
                String num = l.replaceAll("^[^0-9.]*([0-9.]+).*$", "$1");
                return Double.parseDouble(num) * 60;
            }
            double t = time(l.replaceAll("[^0-9:.]", ""));
            return Double.isNaN(t) ? 0 : t;
        } catch (Exception e) {
            return 0;
        }
    }

    /** Words spoken inside [a, b) according to the transcript. */
    String spokenBetween(double a, double b) {
        StringBuilder sb = new StringBuilder();
        for (Line l : transcript) {
            double mid = (l.start + l.end) / 2;
            if (mid >= a && mid < b) { if (sb.length() > 0) sb.append(' '); sb.append(l.text); }
        }
        return sb.toString().trim();
    }

    double total() { return scenes.isEmpty() ? 0 : scenes.get(scenes.size() - 1).end; }

    // ================================================================== captions

    /** Caption cues: each scene's caption cut into phrases of max 5 words, timed by word count inside the scene. */
    List<Line> captionCues() {
        List<Line> out = new ArrayList<>();
        for (Scene sc : scenes) {
            String[] w = sc.caption.trim().isEmpty() ? new String[0] : sc.caption.trim().split("\\s+");
            if (w.length == 0) continue;
            int per = w.length <= 5 ? w.length : (w.length <= 8 ? (w.length + 1) / 2 : 4);
            int chunks = (w.length + per - 1) / per;
            double len = sc.dur() / chunks;
            for (int k = 0; k < chunks; k++) {
                StringBuilder t = new StringBuilder();
                for (int j = k * per; j < Math.min(w.length, (k + 1) * per); j++) { if (t.length() > 0) t.append(' '); t.append(w[j]); }
                out.add(new Line(sc.start + k * len, k == chunks - 1 ? sc.end : sc.start + (k + 1) * len, t.toString()));
            }
        }
        return out;
    }

    static String srtTime(double t) {
        long ms = Math.round(Math.max(0, t) * 1000);
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", ms / 3600000, (ms / 60000) % 60, (ms / 1000) % 60, ms % 1000);
    }

    static String assTime(double t) {
        long cs = Math.round(Math.max(0, t) * 100);
        return String.format(Locale.ROOT, "%d:%02d:%02d.%02d", cs / 360000, (cs / 6000) % 60, (cs / 100) % 60, cs % 100);
    }

    String srt() {
        StringBuilder sb = new StringBuilder();
        int i = 1;
        for (Line l : captionCues()) {
            sb.append(i++).append('\n').append(srtTime(l.start)).append(" --> ").append(srtTime(l.end)).append('\n')
                    .append(l.text).append("\n\n");
        }
        return sb.toString();
    }

    static boolean devanagari(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (c >= 0x0900 && c <= 0x097F) return true; }
        return false;
    }

    /** ASS subtitles for burning in: bold white text, dark outline, lower third, Devanagari font when needed. */
    String ass(int w, int h) {
        StringBuilder all = new StringBuilder();
        for (Scene sc : scenes) all.append(sc.caption);
        String font = devanagari(all.toString()) ? "Noto Sans Devanagari" : "Roboto";
        int size = Math.round(Math.min(w, h) * 0.075f);
        int marginV = Math.round(h * 0.22f);
        StringBuilder sb = new StringBuilder();
        sb.append("[Script Info]\nScriptType: v4.00+\nPlayResX: ").append(w).append("\nPlayResY: ").append(h).append("\nWrapStyle: 0\n\n");
        sb.append("[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n");
        sb.append("Style: Cap,").append(font).append(',').append(size)
                .append(",&H00FFFFFF,&H0000FFFF,&H00000000,&H64000000,-1,0,0,0,100,100,0,0,1,")
                .append(Math.max(3, size / 12)).append(",2,2,60,60,").append(marginV).append(",1\n\n");
        sb.append("[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n");
        for (Line l : captionCues()) {
            String t = l.text.replace("\\", "").replace("{", "(").replace("}", ")").replace("\n", " ");
            sb.append("Dialogue: 0,").append(assTime(l.start)).append(',').append(assTime(l.end)).append(",Cap,,0,0,0,,")
                    .append("{\\fad(80,60)}").append(t).append('\n');
        }
        return sb.toString();
    }

    // ================================================================== output

    String toMarkdown() {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title.isEmpty() ? "Faceless video plan" : title).append("\n\n");
        sb.append(String.format(Locale.ROOT, "- Length: %.1f sec, %d scenes, aspect %s\n", total(), scenes.size(), aspect));
        if (!topic.isEmpty()) sb.append("- Topic: ").append(topic).append('\n');
        if (!niche.isEmpty()) sb.append("- Niche: ").append(niche).append('\n');
        if (!mood.isEmpty()) sb.append("- Mood: ").append(mood).append('\n');
        if (!language.isEmpty()) sb.append("- Language: ").append(language).append('\n');
        if (!hook.isEmpty()) sb.append("- Hook: ").append(hook).append('\n');
        if (!captionStyle.isEmpty()) sb.append("- Captions: ").append(captionStyle).append('\n');
        if (!music.isEmpty()) sb.append("- Music/SFX: ").append(music).append('\n');
        if (!sections.isEmpty()) {
            sb.append("\n## Sections\n");
            for (String s : sections) sb.append("- ").append(s).append('\n');
        }
        if (!research.isEmpty()) sb.append("\n## Research notes\n").append(research.trim()).append('\n');
        sb.append("\n## Scenes\n\n| # | Time | Caption | Visual | Transition | SFX |\n|---|---|---|---|---|---|\n");
        for (int i = 0; i < scenes.size(); i++) {
            Scene sc = scenes.get(i);
            sb.append("| ").append(i + 1).append(" | ").append(fmt(sc.start)).append("–").append(fmt(sc.end)).append(" | ")
                    .append(cell(sc.caption)).append(" | ").append(cell(sc.visual)).append(" | ").append(sc.transition)
                    .append(" | ").append(cell(sc.sfx)).append(" |\n");
        }
        sb.append("\n## Image prompts\n");
        for (int i = 0; i < scenes.size(); i++) {
            Scene sc = scenes.get(i);
            sb.append(i + 1).append(". ").append(sc.imagePrompt);
            if (!sc.image.isEmpty()) sb.append("  → ").append(sc.image).append(sc.imageSource.isEmpty() ? "" : " (" + sc.imageSource + ")");
            sb.append('\n');
        }
        if (!transcript.isEmpty()) {
            sb.append("\n## Transcript\n");
            for (Line l : transcript) sb.append("- [").append(fmt(l.start)).append("] ").append(l.text).append('\n');
        }
        return sb.toString();
    }

    String toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("topic", topic);
        m.put("niche", niche);
        m.put("mood", mood);
        m.put("language", language);
        m.put("hook", hook);
        m.put("aspect", aspect);
        m.put("music", music);
        m.put("caption_style", captionStyle);
        m.put("duration", round3(total()));
        List<Object> sc = new ArrayList<>();
        for (Scene s : scenes) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("start", round3(s.start));
            x.put("end", round3(s.end));
            x.put("visual", s.visual);
            x.put("image_prompt", s.imagePrompt);
            x.put("caption", s.caption);
            x.put("transition", s.transition);
            x.put("sfx", s.sfx);
            x.put("image", s.image);
            sc.add(x);
        }
        m.put("scenes", sc);
        return MiniJson.pretty(m);
    }

    /** One spoken summary line of the plan (Hinglish). */
    String summaryLine() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "Plan ready: %d scenes, %.0f sec", scenes.size(), total()));
        if (!hook.isEmpty()) sb.append(", hook: '").append(clip(hook, 60)).append("'");
        if (!captionStyle.isEmpty()) sb.append(", captions ").append(clip(captionStyle, 40));
        return sb.toString();
    }

    // ================================================================== small helpers

    static String fmt(double t) {
        if (Double.isNaN(t)) return "?";
        long ms = Math.round(t * 1000);
        return String.format(Locale.ROOT, "%d:%02d.%d", ms / 60000, (ms / 1000) % 60, (ms % 1000) / 100);
    }

    private static double round3(double v) { return Math.round(v * 1000) / 1000.0; }

    private static String cell(String s) { return s == null ? "" : s.replace("|", "/").replace("\n", " "); }

    static String clip(String s, int n) { return s == null ? "" : (s.length() <= n ? s : s.substring(0, n - 1) + "…"); }

    private static String join(String a, String b) {
        a = a == null ? "" : a.trim();
        b = b == null ? "" : b.trim();
        return a.isEmpty() ? b : b.isEmpty() ? a : a + " " + b;
    }

    private static List<String> splitWords(String text, int parts) {
        List<String> out = new ArrayList<>();
        String[] w = text == null || text.trim().isEmpty() ? new String[0] : text.trim().split("\\s+");
        for (int k = 0; k < parts; k++) {
            int a = w.length * k / parts, b = w.length * (k + 1) / parts;
            StringBuilder sb = new StringBuilder();
            for (int j = a; j < b; j++) { if (sb.length() > 0) sb.append(' '); sb.append(w[j]); }
            out.add(sb.toString());
        }
        return out;
    }
}
