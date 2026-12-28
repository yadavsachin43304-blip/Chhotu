package com.priya.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v37-agent: a written plan for one spoken order and its step state machine.
 * Pure Java (MiniJson, no Android / org.json) so it is checked on a plain JVM (tests/AgentLoopCheck.java).
 *
 * Plan JSON (what the planner model must return):
 * {"goal":"..","done_when":"..","summary":"one spoken Hinglish line",
 *  "steps":[{"title":"..","tool":"app / AI tool / maya tool","how":"..","check":"screen:Saved|Export  or  file:/sdcard/..  or ''",
 *            "learn":"how-to query when the app/tool is unknown, else ''","kind":"phone|code|research|content|other"}]}
 *
 * Step states: todo → running → done | failed (gave up) | skipped. A failed attempt goes back to todo with tries+1;
 * policy ({@link #fail}): retry another way → learn from the internet, then retry → re-plan (max {@link #MAX_REPLANS})
 * → give up with an honest report. Code steps get {@link #MAX_CODE_TRIES} attempts (write → run → read error → fix).
 */
final class TaskPlan {

    static final int MAX_STEPS = 12, MAX_TRIES = 3, MAX_CODE_TRIES = 5, MAX_REPLANS = 2;

    // fail() verdicts
    static final int RETRY = 1, LEARN_THEN_RETRY = 2, REPLAN = 3, GIVE_UP = 4, NEEDS_OWNER = 5;
    // step outcome
    static final int OUT_DONE = 0, OUT_FAIL = 1, OUT_UNSURE = 2, OUT_STEERED = 3, OUT_CANCELLED = 4, OUT_BLOCKED = 5;
    // steer kinds
    static final int S_PAUSE = 1, S_RESUME = 2, S_CANCEL = 3, S_SKIP = 4, S_FIRST = 5, S_REPLAN = 6;

    static final class Step {
        String title, tool, how, check, learn, kind;
        String status = "todo";      // todo | running | done | failed | skipped
        int tries;
        String note = "";            // last failure reason / proof
        String learned = "";         // how-to steps learned from the internet for this step
        boolean unsure;              // done without a hard check
        Step(String title, String tool, String how, String check, String learn, String kind) {
            this.title = clip(title, 140); this.tool = clip(tool, 60); this.how = clip(how, 600);
            this.check = clip(check, 200); this.learn = clip(learn, 200); this.kind = kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT);
        }
        boolean code() { return kind.equals("code"); }
        int maxTries() { return code() ? MAX_CODE_TRIES : MAX_TRIES; }
    }

    String goal = "", doneWhen = "", summary = "";
    final List<Step> steps = new ArrayList<>();
    int replans;
    volatile boolean paused, cancelled;

    // ------------------------------------------------------------------ parse / validate

    /** Parses the planner's reply (tolerates ```json fences and text around the object). Throws with a reason. */
    static TaskPlan parse(String reply) {
        if (reply == null) throw new IllegalArgumentException("khaali plan");
        String s = reply.trim().replaceAll("(?s)```(?:json)?", "");
        int a = s.indexOf('{'), b = s.lastIndexOf('}');
        if (a < 0 || b <= a) throw new IllegalArgumentException("plan JSON nahi mila");
        Map<String, Object> m = MiniJson.parseObject(s.substring(a, b + 1));
        TaskPlan p = new TaskPlan();
        p.goal = clip(MiniJson.str(m, "goal", ""), 200);
        p.doneWhen = clip(MiniJson.str(m, "done_when", ""), 240);
        p.summary = clip(MiniJson.str(m, "summary", ""), 200);
        for (Object o : MiniJson.list(m, "steps")) {
            if (p.steps.size() >= MAX_STEPS) break;
            if (o instanceof String) { if (!((String) o).trim().isEmpty()) p.steps.add(new Step((String) o, "", "", "", "", "")); continue; }
            if (!(o instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> st = (Map<String, Object>) o;
            String t = MiniJson.str(st, "title", MiniJson.str(st, "step", "")).trim();
            if (t.isEmpty()) continue;
            p.steps.add(new Step(t, MiniJson.str(st, "tool", ""), MiniJson.str(st, "how", ""), MiniJson.str(st, "check", ""),
                    MiniJson.str(st, "learn", ""), MiniJson.str(st, "kind", "")));
        }
        String err = p.validate();
        if (err != null) throw new IllegalArgumentException(err);
        return p;
    }

    /** null = OK. */
    String validate() {
        if (goal.trim().isEmpty()) return "plan mein goal nahi";
        if (steps.isEmpty()) return "plan mein koi step nahi";
        if (steps.size() > MAX_STEPS) return "bahut zyada steps";
        for (Step s : steps) if (s.title.trim().isEmpty()) return "khaali step";
        return null;
    }

    /** Planner unusable: one step = the whole order (still executed + verified). */
    static TaskPlan single(String task) {
        TaskPlan p = new TaskPlan();
        p.goal = clip(task, 200);
        p.summary = "Seedha kaam shuru kar rahi hoon";
        p.steps.add(new Step(clip(task, 140), "", task, "", "", ""));
        return p;
    }

    // ------------------------------------------------------------------ state machine

    synchronized int index(Step s) { return steps.indexOf(s); }

    synchronized Step current() {
        for (Step s : steps) if (s.status.equals("running")) return s;
        return null;
    }

    /** Marks the next todo step running and returns it; null when nothing is left (or cancelled). */
    synchronized Step next() {
        if (cancelled) return null;
        Step r = current();
        if (r != null) return r;
        for (Step s : steps) if (s.status.equals("todo")) { s.status = "running"; return s; }
        return null;
    }

    synchronized void done(Step s, String proof, boolean unsure) {
        s.status = "done";
        s.note = clip(proof, 200);
        s.unsure = unsure;
    }

    /** A failed attempt: decides what happens next. The step goes back to todo unless the verdict ends it. */
    synchronized int fail(Step s, String why) {
        s.tries++;
        s.note = clip(why, 300);
        if (needsOwner(why)) { s.status = "failed"; return NEEDS_OWNER; }
        if (s.tries < s.maxTries()) {
            s.status = "todo";
            int learnAt = s.code() ? 3 : 2;
            return (s.tries == learnAt && s.learned.isEmpty()) ? LEARN_THEN_RETRY : RETRY;
        }
        if (replans < MAX_REPLANS) { s.status = "failed"; return REPLAN; }
        s.status = "failed";
        return GIVE_UP;
    }

    /** Owner-only blockers (login, payment, captcha, safety/permission): retrying cannot fix them. */
    static boolean needsOwner(String why) {
        if (why == null) return false;
        String w = why.toLowerCase(Locale.ROOT);
        return w.contains("blocked") || w.contains("login") || w.contains("log in") || w.contains("sign in") || w.contains("password")
                || w.contains("captcha") || w.contains("payment") || w.contains("subscribe") || w.contains("paid plan") || w.contains("otp")
                || w.contains("permission") || w.contains("credits khatam") || w.contains("safety");
    }

    /** Replaces every not-done step with the revised plan's steps (done/skipped ones stay as history). */
    synchronized void applyReplan(TaskPlan revised) {
        replans++;
        List<Step> keep = new ArrayList<>();
        for (Step s : steps) if (s.status.equals("done") || s.status.equals("skipped")) keep.add(s);
        steps.clear();
        steps.addAll(keep);
        for (Step s : revised.steps) {
            if (steps.size() >= MAX_STEPS + keep.size()) break;
            s.status = "todo"; s.tries = 0;
            steps.add(s);
        }
        if (!revised.doneWhen.isEmpty()) doneWhen = revised.doneWhen;
        if (!revised.summary.isEmpty()) summary = revised.summary;
    }

    synchronized void cancel() {
        cancelled = true;
        paused = false;
    }

    /** True when nothing is left to do. */
    synchronized boolean finished() {
        for (Step s : steps) if (s.status.equals("todo") || s.status.equals("running")) return false;
        return true;
    }

    synchronized boolean allDone() {
        for (Step s : steps) if (!s.status.equals("done") && !s.status.equals("skipped")) return false;
        return !steps.isEmpty();
    }

    // ------------------------------------------------------------------ steering

    private static final Pattern P_CANCEL = Pattern.compile("(?iu)\\b(cancel|band karo|band kar do|kaam band|stop|chhodo sab|rehne do sab|बंद करो|कैंसल)\\b");
    private static final Pattern P_SKIP = Pattern.compile("(?iu)(step|kadam|ise|isko|ye wala|yeh wala|ये|इसे).{0,12}(chhodo|chhod do|skip|rehne do|mat karo|छोड़ो|छोड़ दो)|^skip|skip karo|skip kar do");
    private static final Pattern P_FIRST = Pattern.compile("(?iu)^(?:nahi,?\\s*|ruko,?\\s*)?pehle\\s+(.+?)(?:\\s+karo|\\s+kar do|\\s+kijiye)?(?:,?\\s*phir.*)?$|^पहले\\s+(.+?)(?:\\s+करो)?$");
    private static final Pattern P_RESUME = Pattern.compile("(?iu)^(?:chalo,?\\s+|haan,?\\s+)?(aage badho|aage chalo|continue|resume|chalu karo|phir se shuru|shuru karo|karte raho|jaari rakho|chalo ab karo|आगे बढ़ो|चालू करो)");
    private static final Pattern P_PAUSE = Pattern.compile("(?iu)^(?:maya\\s+)?(thoda ruko|ek minute ruko|ek min ruko|ruko|ruk jao|pause|hold|ek second|ek minute|रुको|रुक जाओ)(?:\\s+(?:maya|ji|zara|please|ek minute|thoda))*$");

    /** Classifies what the owner said about the running plan (Hinglish). */
    static int classifySteer(String said) {
        String s = said == null ? "" : said.trim().replaceAll("[।!?.]+$", "").trim();
        if (s.isEmpty()) return S_REPLAN;
        if (P_PAUSE.matcher(s).matches()) return S_PAUSE;
        if (P_RESUME.matcher(s).find()) return S_RESUME;
        if (P_SKIP.matcher(s).find()) return S_SKIP;
        if (P_FIRST.matcher(s).matches()) return S_FIRST;
        if (P_CANCEL.matcher(s).find() && s.split("\\s+").length <= 5) return S_CANCEL;
        return S_REPLAN;
    }

    /** "pehle X karo" → X. */
    static String firstWhat(String said) {
        Matcher m = P_FIRST.matcher(said == null ? "" : said.trim().replaceAll("[।!?.]+$", "").trim());
        if (!m.matches()) return said;
        String g = m.group(1) != null ? m.group(1) : m.group(2);
        return g == null ? said : g.trim();
    }

    /**
     * Applies a step-level steer at a step boundary (the worker aborted the running attempt first). Returns a short
     * Hinglish line for the owner. S_REPLAN is not handled here: the worker asks the planner, then {@link #applyReplan}.
     */
    synchronized String applySteer(int kind, String said) {
        Step cur = current();
        switch (kind) {
            case S_PAUSE: paused = true; return "Ruk gayi — 'aage badho' bolo to wahi se chalu karungi.";
            case S_RESUME: paused = false; return "Aage badh rahi hoon.";
            case S_CANCEL: cancel(); return "Kaam rok diya.";
            case S_SKIP: {
                Step s = cur;
                if (s == null) for (Step x : steps) if (x.status.equals("todo")) { s = x; break; }
                if (s == null) return "Chhodne ko koi step nahi bacha.";
                s.status = "skipped";
                s.note = "Sachin ne chhodne ko kaha";
                paused = false;
                return "Theek, step " + (steps.indexOf(s) + 1) + " (" + s.title + ") chhod diya.";
            }
            case S_FIRST: {
                String what = clip(firstWhat(said), 140);
                int at = cur != null ? steps.indexOf(cur) : -1;
                if (cur != null) cur.status = "todo";              // the aborted attempt does not count as a try
                if (at < 0) { at = steps.size(); for (int i = 0; i < steps.size(); i++) if (steps.get(i).status.equals("todo")) { at = i; break; } }
                steps.add(at, new Step(what, "", "Sachin ne beech mein kaha: " + said, "", "", ""));
                paused = false;
                return "Theek, pehle '" + what + "' karti hoon, phir baaki plan.";
            }
            default:
                if (cur != null) cur.status = "todo";
                paused = false;
                return "Plan badal rahi hoon.";
        }
    }

    // ------------------------------------------------------------------ step outcome

    /**
     * Reads a step worker's report. The last STEP_DONE / STEP_FAILED marker wins; tool-level FAILED/BLOCKED/CANCELLED
     * prefixes from the worker itself count too. Anything else is UNSURE (checked by the plan's own check, if any).
     */
    static int stepOutcome(String r) {
        if (r == null || r.trim().isEmpty()) return OUT_FAIL;
        String t = r.trim();
        if (t.startsWith("STEERED")) return OUT_STEERED;
        if (t.startsWith("CANCELLED")) return OUT_CANCELLED;
        int d = t.lastIndexOf("STEP_DONE"), f = t.lastIndexOf("STEP_FAILED");
        if (d >= 0 || f >= 0) {
            if (f > d) return needsOwner(t.substring(f)) ? OUT_BLOCKED : OUT_FAIL;
            return OUT_DONE;
        }
        if (t.startsWith("BLOCKED")) return OUT_BLOCKED;
        if (t.startsWith("FAILED")) return OUT_FAIL;
        return OUT_UNSURE;
    }

    /** Text after the last marker (proof or reason), short. */
    static String stepDetail(String r) {
        if (r == null) return "";
        int d = r.lastIndexOf("STEP_DONE"), f = r.lastIndexOf("STEP_FAILED");
        int k = Math.max(d, f);
        String s = k >= 0 ? r.substring(k).replaceFirst("^STEP_(DONE|FAILED)\\s*:?\\s*", "") : r;
        return clip(s.replace('\n', ' ').trim(), 240);
    }

    /** check field → {"screen", "a|b"} / {"file", "/path"} / {"", text} (model-verified only). */
    static String[] checkKind(String check) {
        String c = check == null ? "" : check.trim();
        String l = c.toLowerCase(Locale.ROOT);
        if (l.startsWith("screen:")) return new String[]{"screen", c.substring(7).trim()};
        if (l.startsWith("file:")) return new String[]{"file", c.substring(5).trim()};
        return new String[]{"", c};
    }

    /** Does the screen text show any of the '|' alternatives (case-insensitive)? */
    static boolean screenHas(String screen, String alts) {
        if (screen == null || alts == null || alts.trim().isEmpty()) return false;
        String s = screen.toLowerCase(Locale.ROOT);
        for (String a : alts.split("\\|")) {
            String t = a.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty() && s.contains(t)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ when to plan

    // v38-brain: Sachin wants short orders done directly, no over-planning. A plan is made only when the order has
    // 3+ distinct actions (split on phir/then/aur/and/uske baad/commas...), or the brain chose a coding/content scope,
    // or mode says so. Keyword "heaviness" and length no longer force a plan.
    private static final Pattern SPLIT = Pattern.compile("(?iu)(?:\\b(?:aur phir|and then|uske baad|iske baad|baad mein|phir|fir|then|and|aur|after that)\\b|उसके बाद|इसके बाद|फिर|और|[,;\\n]|\\.\\s)");

    /** Number of distinct actions in an order (segments between connectors that have at least 2 letters). */
    static int actionCount(String task) {
        if (task == null || task.trim().isEmpty()) return 0;
        int n = 0;
        for (String seg : SPLIT.split(task)) {
            int letters = 0;
            for (int k = 0; k < seg.length(); k++) if (Character.isLetter(seg.charAt(k))) letters++;
            if (letters >= 2) n++;
        }
        return n;
    }

    /** auto mode: plan only orders with 3+ distinct actions; 1-2 step orders run directly as a one-shot worker. */
    static boolean needsPlan(String task, List<String> scopes, String mode) {
        String m = mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT);
        if (m.equals("plan")) return true;
        if (m.equals("direct")) return false;
        if (scopes != null && (scopes.contains("coding") || scopes.contains("content"))) return true;
        return actionCount(task) >= 3;
    }

    // ------------------------------------------------------------------ text for screen / voice / report

    private static String mark(Step s) {
        switch (s.status) {
            case "done": return s.unsure ? "✓?" : "✓";
            case "running": return "▶";
            case "failed": return "✗";
            case "skipped": return "↷";
            default: return "○";
        }
    }

    synchronized int doneCount() {
        int n = 0;
        for (Step s : steps) if (s.status.equals("done") || s.status.equals("skipped")) n++;
        return n;
    }

    /**
     * Task panel text. Collapsed = one line. Expanded = goal line + at most 2 finished steps, the current step (with what
     * the worker is doing right now), next 2 steps and "+N aur".
     */
    synchronized String overlayText(boolean collapsed, String now) {
        Step cur = current();
        int total = steps.size(), done = doneCount();
        String head = (paused ? "⏸ " : cancelled ? "■ " : "") ;
        if (collapsed) {
            String what = cur != null ? cur.title : (finished() ? (allDone() ? "Kaam poora" : "Ruk gaya") : "Plan…");
            return head + "▶ " + Math.min(total, done + (cur != null ? 1 : 0)) + "/" + total + " " + clip(what, 38);
        }
        StringBuilder sb = new StringBuilder();
        sb.append(head).append("🧠 ").append(clip(goal, 44)).append("  (").append(done).append('/').append(total).append(")\n");
        int ci = cur == null ? -1 : steps.indexOf(cur);
        if (ci < 0) for (int i = 0; i < total; i++) if (steps.get(i).status.equals("todo")) { ci = i; break; }
        if (ci < 0) ci = total;
        int from = Math.max(0, ci - 2), to = Math.min(total, ci + 3);
        if (from > 0) sb.append("  … ").append(from).append(" pehle\n");
        for (int i = from; i < to; i++) {
            Step s = steps.get(i);
            sb.append(mark(s)).append(' ').append(i + 1).append(". ").append(clip(s.title, 40));
            if (s.status.equals("running") && s.tries > 0) sb.append(" (koshish ").append(s.tries + 1).append(')');
            sb.append('\n');
            if (s.status.equals("running") && now != null && !now.trim().isEmpty()) sb.append("   ↳ ").append(clip(now.trim(), 42)).append('\n');
        }
        if (to < total) sb.append("  +").append(total - to).append(" aur\n");
        return sb.toString().trim();
    }

    /** One spoken line after planning. */
    synchronized String spokenSummary() {
        StringBuilder sb = new StringBuilder("Plan bana liya, ").append(steps.size()).append(steps.size() == 1 ? " step: " : " step: ");
        if (!summary.trim().isEmpty()) return sb.append(summary.trim()).toString();
        for (int i = 0; i < Math.min(3, steps.size()); i++) {
            if (i > 0) sb.append(", phir ");
            sb.append(clip(steps.get(i).title, 40));
        }
        if (steps.size() > 3) sb.append("…");
        return sb.toString();
    }

    /** Answer to "kya kar rahi ho?". */
    synchronized String statusLine(String now) {
        Step cur = current();
        StringBuilder sb = new StringBuilder("PLAN: ").append(goal).append(" — ").append(doneCount()).append('/').append(steps.size()).append(" step poore. ");
        if (paused) sb.append("Abhi RUKA hua hai (resume_task se chalega). ");
        if (cur != null) {
            sb.append("Abhi step ").append(steps.indexOf(cur) + 1).append(": ").append(cur.title);
            if (cur.tries > 0) sb.append(" (koshish ").append(cur.tries + 1).append(", pichli wajah: ").append(clip(cur.note, 80)).append(')');
            if (now != null && !now.isEmpty()) sb.append(" — ").append(clip(now, 80));
            sb.append(". ");
        }
        sb.append("\n").append(overlayText(false, null));
        return sb.toString();
    }

    /** Compact plan state for the step worker's prompt. */
    synchronized String brief() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < steps.size(); i++) {
            Step s = steps.get(i);
            sb.append(mark(s)).append(' ').append(i + 1).append(". ").append(s.title);
            if ((s.status.equals("done") || s.status.equals("failed")) && !s.note.isEmpty()) sb.append(" → ").append(clip(s.note, 120));
            sb.append('\n');
        }
        return sb.toString();
    }

    /** Honest final report (first word = status for PriyaJobs). */
    synchronized String report(String why) {
        boolean ok = allDone();
        boolean anyUnsure = false;
        for (Step s : steps) if (s.status.equals("done") && s.unsure) anyUnsure = true;
        StringBuilder sb = new StringBuilder();
        if (cancelled) sb.append("CANCELLED: Sachin ke kehne par roka. ");
        else if (ok) sb.append(anyUnsure ? "DONE (kuch step pakke verify nahi): " : "DONE: ");
        else sb.append("FAILED: plan poora nahi hua").append(why == null || why.isEmpty() ? "" : " — " + clip(why, 200)).append(". ");
        sb.append(goal).append(" (").append(doneCount()).append('/').append(steps.size()).append(" step)\n").append(brief());
        return sb.toString().trim();
    }

    static String clip(String s, int n) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= n ? s : s.substring(0, Math.max(0, n - 1)).trim() + "…";
    }

    static List<String> listOf(String... v) {
        List<String> l = new ArrayList<>();
        Collections.addAll(l, v);
        return l;
    }
}
