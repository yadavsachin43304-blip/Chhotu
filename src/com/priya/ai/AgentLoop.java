package com.priya.ai;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v37-agent: Maya as a real agent for any spoken order, on top of the v36 background worker.
 *   understand → THINK (written plan, gemini-4-argon high thinking, fallback models) → speak one-line plan →
 *   per step: (learn first if the app/tool is unknown) → execute with the accessibility tools (one HeadlessAgent run per
 *   step, same scopes / recipients / delete block / owner-order gate) → VERIFY (worker's STEP_DONE proof + the plan's
 *   own screen/file check) → on failure retry another way, then learn from the internet (saved as a skill), then
 *   re-plan → honest short report.
 * Runs inside a PriyaJobs "bg" job, so the Live session never waits on it; the owner can ask status, pause, resume,
 * steer ("pehle X karo", "ye step chhodo", any change) or cancel at any time through instant tools.
 * A small task panel (TaskPanel) shows the plan on screen.
 */
final class AgentLoop {

    /** The planned job that is running right now (background jobs run one at a time). */
    static volatile AgentLoop current;

    private static final long MAX_TOTAL_MS = 45 * 60 * 1000L;

    private final Context ctx;
    private final JSONObject sched;
    private final String task;
    private final boolean coding;
    private PriyaJobs.Job job;
    final TaskPlan plan;
    private final List<Object[]> steers = new ArrayList<>();
    private volatile boolean abortStep;
    private long lastPanelMs;

    AgentLoop(Context c, JSONObject schedule) {
        ctx = c.getApplicationContext();
        sched = schedule;
        task = schedule.optString("task", "");
        coding = schedule.optBoolean("coding", false);
        plan = new TaskPlan();
        plan.goal = TaskPlan.clip(task, 200);
    }

    AgentLoop attach(PriyaJobs.Job j) {
        job = j;
        JSONArray sc = sched.optJSONArray("scopes");   // screen is busy from the planning phase on (BUSY gate in PriyaService)
        if (j != null && sc != null) for (int i = 0; i < sc.length(); i++) if ("phone".equals(sc.optString(i))) j.phone = true;
        return this;
    }

    private boolean cancelled() { return (job != null && job.cancel) || plan.cancelled; }

    private void say(String line) { if (job != null) PriyaJobs.progress(job, line); }

    // ------------------------------------------------------------------ run

    String run() throws Exception {
        current = this;
        long started = System.currentTimeMillis();
        TaskPanel.show("🧠 " + TaskPlan.clip(task, 44) + "\n… soch kar plan bana rahi hoon", "🧠 plan…", this::stopFromPanel);
        try {
            say("Soch kar plan bana rahi hoon");
            TaskPlan p = makePlan(null, null);
            synchronized (plan) {
                plan.goal = p.goal; plan.doneWhen = p.doneWhen; plan.summary = p.summary;
                plan.steps.clear(); plan.steps.addAll(p.steps);
            }
            say(plan.spokenSummary());
            panel(true);
            String why = "";
            while (true) {
                if (cancelled()) { plan.cancel(); break; }
                if (System.currentTimeMillis() - started > MAX_TOTAL_MS) { why = "45 minute ki limit poori"; break; }
                applySteers();
                waitWhilePaused();
                if (cancelled()) { plan.cancel(); break; }
                TaskPlan.Step s = plan.next();
                if (s == null) break;
                panel(true);
                int idx = plan.index(s) + 1;
                if (s.tries == 0 && !s.learn.isEmpty() && s.learned.isEmpty()) {
                    String known = LearnNote.find(skillsDir(), s.tool + " " + s.learn);
                    if (!known.isEmpty()) s.learned = TaskPlan.clip(known, 2500);
                    else learn(s, s.learn);
                }
                String r = runStep(s, idx);
                int out = TaskPlan.stepOutcome(r);
                if (out == TaskPlan.OUT_STEERED) continue;             // applied at the top of the loop
                if (out == TaskPlan.OUT_CANCELLED || cancelled()) { plan.cancel(); break; }
                String detail = TaskPlan.stepDetail(r);
                if (out == TaskPlan.OUT_DONE || out == TaskPlan.OUT_UNSURE) {
                    String bad = verify(s);
                    if (bad == null) {
                        boolean hard = !TaskPlan.checkKind(s.check)[0].isEmpty();
                        plan.done(s, detail, out == TaskPlan.OUT_UNSURE && !hard);
                        say("Step " + idx + " poora: " + TaskPlan.clip(s.title, 50));
                        panel(true);
                        continue;
                    }
                    detail = bad;
                    out = TaskPlan.OUT_FAIL;
                }
                if (out == TaskPlan.OUT_BLOCKED) detail = "BLOCKED: " + detail;
                int v = plan.fail(s, detail);
                panel(true);
                if (v == TaskPlan.RETRY) {
                    say("Step " + idx + " nahi hua (" + TaskPlan.clip(detail, 60) + ") — doosra tareeka try karti hoon");
                } else if (v == TaskPlan.LEARN_THEN_RETRY) {
                    say("Step " + idx + " phir nahi hua — internet se sahi tareeka seekh kar dobara karti hoon");
                    learn(s, (s.learn.isEmpty() ? s.title : s.learn) + (s.tool.isEmpty() ? "" : " in " + s.tool));
                } else if (v == TaskPlan.REPLAN) {
                    say("Ye raasta kaam nahi kar raha — plan badal rahi hoon");
                    try {
                        TaskPlan np = makePlan("Step " + idx + " (" + s.title + ") " + s.tries + " koshish ke baad fail: " + detail, null);
                        plan.applyReplan(np);
                        say("Naya plan: " + np.spokenSummary().replaceFirst("^Plan bana liya, ", ""));
                    } catch (Exception e) {
                        why = "naya plan nahi bana (" + e.getMessage() + ")";
                        break;
                    }
                } else if (v == TaskPlan.NEEDS_OWNER) {
                    why = "Sachin ki zaroorat — " + detail;
                    break;
                } else {
                    why = "step " + idx + " " + s.tries + " koshish aur " + TaskPlan.MAX_REPLANS + " naye plan ke baad bhi nahi hua: " + detail;
                    break;
                }
            }
            panel(true);
            return plan.report(why);
        } finally {
            current = null;
            TaskPanel.hide(cancelled() ? 1500 : 6000);
        }
    }

    // ------------------------------------------------------------------ planning

    private static final String PLANNER =
            "You are Maya's TASK PLANNER. Sachin (the owner) gave a spoken order in Hinglish. Write a short executable plan for an Android "
            + "phone agent that drives apps through accessibility tools (open_app, list_apps, read_screen, look_at_screen, click_on_screen, "
            + "tap_at, type_text, swipe, scroll_until, wait_for_text, dismiss_popup, open_link), plus research (Google Search), web_fetch, "
            + "generate_text, use_skill and — only when listed as allowed — content / coding / message tools. RULES: 1-8 steps (max 12); "
            + "each step is one verifiable chunk (one app screen flow, one file, one research); pick the best app / AI tool per step from the "
            + "AI TOOLS info (prefer INSTALLED apps; Maya OPERATES apps/websites, she generates with her own API only if the order says so or "
            + "nothing else works); first step checks preconditions when they matter (e.g. VPN on, file exists, logged in). "
            + "'check' = how to verify the step: 'screen:<text visible when done>|<alternative>' or 'file:<absolute path>' or a short phrase. "
            + "'learn' = a how-to web query when you are NOT sure how that app/tool works (else ''). 'kind' = phone|code|research|content|message|other. "
            + "NEVER plan deleting / removing / resetting / uninstalling anything, payments, purchases, subscriptions, or messaging anyone the "
            + "order did not name. If login / paid plan / captcha may appear, the step must stop and report for Sachin. Do not plan tools outside "
            + "the ALLOWED list; put what stays for Sachin into done_when. Output ONLY JSON: {\"goal\":\"..\",\"done_when\":\"..\","
            + "\"summary\":\"one spoken Hinglish line, max 15 words\",\"steps\":[{\"title\":\"..\",\"tool\":\"..\",\"how\":\"..\",\"check\":\"..\","
            + "\"learn\":\"..\",\"kind\":\"..\"}]}. Titles short Hinglish.";

    private static final String CODING_RULES =
            " CODING ORDER (Termux, project folder ~/PriyaCode/<project>): plan like a senior developer: step 1 termux_check (install missing "
            + "tools with code_run 'pkg install -y ..'), then one step per file 'likho <path>' (kind code, code_write_file with the WHOLE file), "
            + "then 'chalao aur theek karo' (kind code: code_run, read the error, find the real cause, fix the file, run again), then a final "
            + "check step that runs it / its test and states the expected output. Never rm / delete / uninstall / reset commands.";

    /** problem / ownerChange null = first plan. Falls back to a one-step plan when no model answers usable JSON (first plan only). */
    private TaskPlan makePlan(String problem, String ownerChange) throws Exception {
        Set<String> allowed = allowedTools();
        StringBuilder in = new StringBuilder();
        in.append("ORDER: ").append(task).append('\n');
        in.append("ALLOWED TOOLS: ").append(allowed).append('\n');
        String rec = sched.optString("recipients", "");
        if (!rec.isEmpty()) in.append("MESSAGE ONLY TO: ").append(rec).append('\n');
        if (allowed.contains("video_edit_job")) in.append("video_edit_job is available: use it for real video editing jobs (one step, kind content).\n");
        if (!coding) {
            try { in.append("AI TOOLS (guide + installed check):\n").append(GeminiRest.clip(AiTools.findBest(ctx, task), 2500)).append('\n'); }
            catch (Throwable ignored) { }
        }
        String known = LearnNote.find(skillsDir(), task);
        if (!known.isEmpty()) in.append("LEARNED BEFORE (from the internet, trust but verify):\n").append(GeminiRest.clip(known, 1500)).append('\n');
        try {
            String sk = new SkillStore(ctx).summaryForPrompt();
            if (!sk.isEmpty()) in.append("SAVED SKILLS (use_skill name):\n").append(GeminiRest.clip(sk, 1500)).append('\n');
        } catch (Throwable ignored) { }
        boolean first = problem == null && ownerChange == null;
        if (!first) {
            in.append("\nCURRENT PLAN STATE:\n").append(plan.brief());
            if (problem != null) in.append("PROBLEM: ").append(problem).append('\n');
            if (ownerChange != null) in.append("SACHIN CHANGED THE PLAN (follow exactly): ").append(ownerChange).append('\n');
            in.append("Make a NEW plan for the REMAINING work only (do not repeat done steps). For a failed part use a different approach or tool.\n");
        }
        String sys = PLANNER + (coding ? CODING_RULES : "");
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                String reply = askPlanner(sys, in.toString() + (attempt > 0 ? "\nYOUR LAST REPLY WAS NOT VALID JSON (" + last.getMessage() + "). Reply with JSON only." : ""));
                return TaskPlan.parse(reply);
            } catch (IllegalArgumentException e) {
                last = e;
            }
        }
        if (first) return TaskPlan.single(task);
        throw last == null ? new Exception("plan nahi bana") : last;
    }

    /** gemini-4-argon (thinking high) first, then the GeminiRest fallbacks; Google Search grounding when accepted. */
    private String askPlanner(String system, String input) throws Exception {
        Exception last = null;
        for (String m : GeminiRest.textModels()) {
            boolean search = true;
            for (int k = 0; k < 2; k++) {
                try {
                    JSONObject b = new JSONObject().put("model", m).put("input", input).put("store", false).put("system_instruction", system);
                    if (search) b.put("tools", new JSONArray().put(new JSONObject().put("type", "google_search")));
                    GeminiRest.withThinking(b, m, "high");
                    String t = GeminiRest.outputText(GeminiRest.create(ctx, b, GeminiRest.ARGON.equals(m) ? 420 : 120));
                    if (!t.trim().isEmpty()) return t;
                    last = new Exception("planner ne khaali jawab diya");
                    break;
                } catch (GeminiRest.ApiError e) {
                    last = e;
                    if (e.code == 400 && search) { search = false; continue; }
                    GeminiRest.noteFail(m, e);
                    if (!GeminiRest.tryNext(e)) throw e;
                    break;
                } catch (Exception e) {
                    last = e;
                    GeminiRest.noteFail(m, e);
                    if (!GeminiRest.tryNext(e)) throw e;
                    break;
                }
            }
        }
        throw last == null ? new Exception("planner model nahi mila") : last;
    }

    private Set<String> allowedTools() {
        Set<String> s = new HashSet<>(HeadlessAgent.ALWAYS);
        JSONArray sc = sched.optJSONArray("scopes");
        if (sc != null) for (int i = 0; i < sc.length(); i++) {
            switch (sc.optString(i)) {
                case "phone": s.addAll(HeadlessAgent.PHONE); break;
                case "content": s.addAll(HeadlessAgent.CONTENT); break;
                case "messages": s.addAll(HeadlessAgent.MESSAGES); break;
                case "coding": s.addAll(HeadlessAgent.CODING); break;
                default: break;
            }
        }
        if (s.contains("video_edit_job") && !declared("video_edit_job")) s.remove("video_edit_job");
        return s;
    }

    private static boolean declared(String tool) {
        try {
            JSONArray a = GeminiLiveClient.toolDeclarations(false);
            for (int i = 0; i < a.length(); i++) if (tool.equals(a.getJSONObject(i).optString("name"))) return true;
        } catch (Throwable ignored) { }
        return false;
    }

    // ------------------------------------------------------------------ one step

    private String runStep(TaskPlan.Step s, int idx) throws Exception {
        StringBuilder t = new StringBuilder();
        t.append("PLAN KA GOAL: ").append(plan.goal).append('\n');
        if (!plan.doneWhen.isEmpty()) t.append("DONE KI PEHCHAAN: ").append(plan.doneWhen).append('\n');
        t.append("PLAN:\n").append(plan.brief());
        t.append("ABHI SIRF STEP ").append(idx).append('/').append(plan.steps.size()).append(" KARO: ").append(s.title).append('\n');
        if (!s.tool.isEmpty()) t.append("App/tool: ").append(s.tool).append('\n');
        if (!s.how.isEmpty()) t.append("Kaise: ").append(s.how).append('\n');
        if (!s.check.isEmpty()) t.append("Verify: ").append(s.check).append('\n');
        if (s.tries > 0) t.append("PICHLI KOSHISH (").append(s.tries).append(") FAIL: ").append(s.note)
                .append("\nIs baar DOOSRA tareeka: popup band, back, scroll_until, doosra label, look_at_screen + tap_at, wait_for_text, ya doosra app/tool. Wahi cheez wahi tareeke se dobara nahi.\n");
        if (!s.learned.isEmpty()) t.append("INTERNET SE SEEKHE STEPS (inhe follow karo, screen se milao):\n").append(s.learned).append('\n');
        if (s.code()) t.append("CODING STEP (Termux): poori file code_write_file se likho, code_run se chalao, error padho, asli wajah fix karo, dobara chalao. rm/delete kabhi nahi.\n");
        t.append("Sirf is step ka kaam karo, aage ke steps nahi. Pehle screen DEKHO (read_screen), andaze se tap nahi. Kaam ke baad screen/file se verify karo.\n")
                .append("Report ki AAKHRI line bilkul aisi: 'STEP_DONE: <saboot: screen par kya dikha / file path / output>' ya 'STEP_FAILED: <asli wajah>'.");
        JSONObject st = new JSONObject(sched.toString());
        st.put("task", t.toString()).put("live", true).put("step_mode", true)
                .put("max_turns", s.code() ? 30 : 25).put("max_minutes", s.code() ? 12 : 10);
        HeadlessAgent a = new HeadlessAgent(ctx, st).attach(job).hook(this::between);
        return a.run();
    }

    /** Hard check from the plan (screen text / file). null = OK or nothing to check. */
    private String verify(TaskPlan.Step s) {
        String[] k = TaskPlan.checkKind(s.check);
        try {
            if (k[0].equals("screen")) {
                PriyaAccessibilityService a = PriyaAccessibilityService.get();
                if (a == null) return null; // cannot check without accessibility: the worker's proof stands
                for (int i = 0; i < 3; i++) {
                    if (TaskPlan.screenHas(a.dumpScreen(8000), k[1])) return null;
                    Thread.sleep(1500);
                }
                return "check fail: screen par '" + k[1] + "' nahi dikha";
            }
            if (k[0].equals("file")) {
                String p = k[1];
                if (p.startsWith("~/")) p = TermuxBridge.HOME + p.substring(1);
                if (p.startsWith("/data/data/com.termux")) {
                    TermuxBridge.Result r = TermuxBridge.bash(ctx, "test -s \"$1\" && echo FILE_OK", new String[]{p}, 20);
                    if (r.setupProblem != null || !r.ok) return null; // Termux unreachable: keep the worker's proof
                    return r.stdout.contains("FILE_OK") ? null : "check fail: file " + p + " nahi bani / khaali hai";
                }
                File f = new File(p);
                return f.exists() && f.length() > 0 ? null : "check fail: file " + p + " nahi mili / khaali hai";
            }
        } catch (InterruptedException e) {
            return null;
        } catch (Throwable ignored) { }
        return null;
    }

    // ------------------------------------------------------------------ learn from the internet

    private File skillsDir() { return new File(ctx.getFilesDir(), "skills"); }

    /** Research + read the best source + distil numbered steps, save as a skill, attach to the step. */
    private void learn(TaskPlan.Step s, String query) {
        if (cancelled()) return;
        String topic = TaskPlan.clip((s.tool.isEmpty() ? "" : s.tool + ": ") + query, 80);
        say("Ye mujhe pakka nahi aata — internet se seekh rahi hoon: " + TaskPlan.clip(query, 50));
        try {
            String r = GeminiRest.research(ctx, "Android phone par step by step (screen par dikhne wale exact button naam ke saath) kaise karein: "
                    + query + (s.tool.isEmpty() ? "" : " (app/tool: " + s.tool + ")") + ". Latest app version ke hisaab se, chhote numbered steps.");
            List<String> src = LearnNote.sources(r);
            String page = "";
            if (!src.isEmpty()) {
                String w = Studio.webFetch(src.get(0), 5000);
                if (w != null && !w.startsWith("FAILED")) page = w;
            }
            String steps;
            try {
                steps = GeminiRest.text(ctx, "Extract a concise how-to for a phone automation agent: max 10 numbered steps in Hinglish, keep exact on-screen "
                                + "button labels as shown in the app (usually English), mention common popups and where things hide (menus, 'More'). "
                                + "If the sources disagree or are unsure, say so in one line. No intro.",
                        "TOPIC: " + topic + "\nRESEARCH:\n" + GeminiRest.clip(r, 4000) + "\nPAGE:\n" + GeminiRest.clip(page, 4000), 120);
            } catch (Exception e) {
                steps = "";
            }
            if (steps == null || steps.trim().length() < 20) steps = GeminiRest.clip(r, 2500);
            File f = LearnNote.save(skillsDir(), topic, steps, src, System.currentTimeMillis());
            s.learned = TaskPlan.clip(steps, 2500);
            say(f != null ? "Seekh liya, agli baar ke liye skill mein save kar diya" : "Seekh liya, ab koshish karti hoon");
        } catch (Exception e) {
            say("Internet se seekhna nahi hua (" + TaskPlan.clip(e.getMessage(), 40) + "), apne tareeke se koshish karti hoon");
        }
    }

    // ------------------------------------------------------------------ steering (called from the Live tool thread: never blocks)

    /** Between two tool calls of the running step: refresh panel, hold while paused, abort the step when steered. */
    private String between() {
        panel(false);
        waitWhilePaused();
        if (abortStep) {
            abortStep = false;
            return "STEERED: Sachin ne plan badla";
        }
        return null;
    }

    private void waitWhilePaused() {
        boolean shown = false;
        while (plan.paused && !cancelled()) {
            if (!shown) { panel(true); shown = true; }
            try { Thread.sleep(300); } catch (InterruptedException e) { return; }
            if (abortStep) return;
        }
        if (shown) panel(true);
    }

    /** Applies queued steers in the worker thread at a step boundary. */
    private void applySteers() {
        abortStep = false;      // we are between steps: a pending abort has nothing left to abort
        while (true) {
            Object[] st;
            synchronized (steers) {
                if (steers.isEmpty()) return;
                st = steers.remove(0);
            }
            int kind = (Integer) st[0];
            String said = (String) st[1];
            if (kind == TaskPlan.S_REPLAN) {
                plan.applySteer(kind, said);
                say("Theek, aapke hisaab se plan badal rahi hoon");
                try {
                    TaskPlan np = makePlan(null, said);
                    plan.applyReplan(np);
                    plan.replans = Math.max(0, plan.replans - 1);   // the owner's change does not use up a re-plan
                    say("Naya plan: " + np.spokenSummary().replaceFirst("^Plan bana liya, ", ""));
                } catch (Exception e) {
                    say("Naya plan nahi ban paya, purane plan se aage badh rahi hoon");
                }
            } else {
                say(plan.applySteer(kind, said));
            }
            panel(true);
        }
    }

    private void stopFromPanel() {
        if (job != null) PriyaJobs.cancel(job.id);
        plan.cancel();
        panel(true);
        PriyaJobs.LiveSink l = PriyaJobs.live;
        if (l != null) {
            try { l.note("[SYSTEM NOTE, user ne nahi bola] Sachin ne screen par task panel ka Stop dabaya — kaam rok diya. Bas ek chhoti line: 'ji, rok diya'."); }
            catch (Throwable ignored) { }
        }
    }

    private void panel(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastPanelMs < 700) return;
        lastPanelMs = now;
        String stage = job == null ? "" : job.stage;
        TaskPanel.update(plan.overlayText(false, stage), plan.overlayText(true, null));
    }

    /** Owner's words about the running plan → instant reply for the Live session. forced = a TaskPlan.S_* kind or 0. */
    static String steer(String said, int forced) {
        AgentLoop a = current;
        if (a == null) {
            PriyaJobs.Job bj = null;
            for (PriyaJobs.Job j : PriyaJobs.all()) if (j.kind.equals("bg") && j.status.equals("RUNNING")) bj = j;
            if (bj == null) return "Abhi koi kaam nahi chal raha.";
            if (forced == TaskPlan.S_CANCEL) return PriyaJobs.cancel(bj.id);
            return "Ye kaam (" + bj.title + ") bina plan wala seedha kaam hai: ise roka ja sakta hai (cancel_task) par beech mein badla/ruka nahi ja sakta. "
                    + "Badlav chahiye to cancel karke naya background_task do.";
        }
        int kind = forced > 0 ? forced : TaskPlan.classifySteer(said);
        switch (kind) {
            case TaskPlan.S_PAUSE:
                a.plan.paused = true;
                a.panel(true);
                return "PAUSED: kaam agle chhote kadam par ruk jayega (jo tap/type chal raha hai wo poora hoga). Sachin ko bas 'ji, ruk gayi' bolo. Aage ke liye resume_task.";
            case TaskPlan.S_RESUME:
                a.plan.paused = false;
                a.panel(true);
                return "RESUMED: wahi se aage chal raha hai. Ek chhoti line: 'ji, aage badh rahi hoon'.";
            case TaskPlan.S_CANCEL:
                a.plan.cancel();
                return a.job == null ? "CANCELLED." : PriyaJobs.cancel(a.job.id);
            default:
                synchronized (a.steers) { a.steers.add(new Object[]{kind, said == null ? "" : said}); }
                a.abortStep = true;
                a.plan.paused = false;
                String what = kind == TaskPlan.S_SKIP ? "ye step chhod kar agla"
                        : kind == TaskPlan.S_FIRST ? "pehle '" + TaskPlan.firstWhat(said) + "', phir baaki plan" : "plan aapke kehne ke hisaab se badal kar";
                return "STEER_ACCEPTED: chalta kadam poora hote hi " + what + " karungi. Ek chhoti line mein Sachin ko batao — 'ho gaya' mat bolo.";
        }
    }

    static String status() {
        AgentLoop a = current;
        if (a == null) return PriyaJobs.status("", 0);
        return a.plan.statusLine(a.job == null ? "" : a.job.stage)
                + "\n(Sachin ko 1 line mein batao abhi kya kar rahi ho aur kitna bacha.)";
    }

    // ------------------------------------------------------------------ live tools

    static final Set<String> NAMES = new HashSet<>(Arrays.asList(
            "task_status", "steer_task", "pause_task", "resume_task", "cancel_task", "code_task"));
    /** Instant, read-only / stopping tools: allowed without a fresh order (like cancel_background). */
    static final Set<String> READ_ONLY = new HashSet<>(Arrays.asList("task_status", "pause_task", "cancel_task"));

    private static JSONObject str(String d) throws JSONException { return new JSONObject().put("type", "STRING").put("description", d); }

    private static JSONObject fn(String name, String desc, JSONObject props, String... req) throws JSONException {
        JSONObject f = new JSONObject().put("name", name).put("description", desc);
        if (props != null) {
            JSONObject p = new JSONObject().put("type", "OBJECT").put("properties", props);
            if (req.length > 0) { JSONArray r = new JSONArray(); for (String s : req) r.put(s); p.put("required", r); }
            f.put("parameters", p);
        }
        return f;
    }

    static void declare(JSONArray a) throws JSONException {
        a.put(fn("task_status", "Instant: what the running agent job is doing now (plan, done steps, current step). Use for 'kya kar rahi ho?', 'kahan tak pahuncha?'.", null));
        a.put(fn("steer_task", "Instant: Sachin changes the RUNNING planned job mid-way: 'pehle X karo', 'ye step chhodo', 'Canva ki jagah Gemini use karo', 'caption Hindi mein'. Pass his exact words; the worker applies it after the current small action. Never wait.",
                new JSONObject().put("instruction", str("Sachin's exact words about the change")), "instruction"));
        a.put(fn("pause_task", "Instant: pause the running planned job ('thoda ruko', 'ek minute ruko'). It holds before its next small action until resume_task.", null));
        a.put(fn("resume_task", "Instant: continue the paused planned job ('chalo', 'aage badho').", null));
        a.put(fn("cancel_task", "Instant: stop the running job completely ('band karo', 'cancel'). Empty job_id = every running background job.",
                new JSONObject().put("job_id", str("Optional job id"))));
        a.put(fn("code_task", "Start a planned CODING job in Termux in the background while you keep talking: plans the files, writes them, runs, reads errors, fixes (max 5 tries per step) and reports. Never deletes anything. Returns JOB_STARTED at once (not done).",
                new JSONObject().put("goal", str("What to build/fix, with language, inputs, expected output"))
                        .put("project", str("Folder name under ~/PriyaCode, e.g. 'calculator'")), "goal"));
    }

    static String tool(Context ctx, String name, JSONObject args) {
        switch (name) {
            case "task_status": return status();
            case "steer_task": {
                String w = args.optString("instruction", "").trim();
                if (w.isEmpty()) return "Kya badalna hai, Sachin ke shabdon mein do.";
                return steer(w, 0);
            }
            case "pause_task": return steer("ruko", TaskPlan.S_PAUSE);
            case "resume_task": return steer("aage badho", TaskPlan.S_RESUME);
            case "cancel_task": {
                String id = args.optString("job_id", "").trim();
                AgentLoop a = current;
                if (a != null && (id.isEmpty() || (a.job != null && a.job.id.equals(id)))) a.plan.cancel();
                return PriyaJobs.cancel(id);
            }
            case "code_task": {
                String goal = args.optString("goal", "").trim();
                if (goal.length() < 8) return "Kya banana hai poora batao (language, input, output).";
                String proj = args.optString("project", "").trim().replaceAll("[^A-Za-z0-9_.-]+", "-");
                if (proj.isEmpty()) proj = "maya-project";
                try {
                    JSONObject sched = new JSONObject().put("task", "CODING: " + goal + " (project folder ~/PriyaCode/" + proj + ")")
                            .put("recipients", "").put("scopes", new JSONArray().put("coding")).put("live", true).put("coding", true);
                    return start(ctx, sched, "Coding: " + TaskPlan.clip(goal, 36), false);
                } catch (Exception e) {
                    return "FAILED: coding kaam shuru nahi hua — " + e.getMessage();
                }
            }
            default: return null;
        }
    }

    /** Starts a planned job in the background worker queue (used by background_task in plan mode and code_task). */
    static String start(Context ctx, JSONObject sched, String title, boolean phone) {
        int running = 0;
        for (PriyaJobs.Job x : PriyaJobs.all()) if (x.kind.equals("bg") && x.status.equals("RUNNING")) running++;
        if (running >= 3) return "BLOCKED: pehle se 3 background kaam chal rahe hain. Ek khatam hone do ya cancel_task karo.";
        final AgentLoop loop = new AgentLoop(ctx, sched);
        PriyaJobs.Job j = PriyaJobs.start(ctx, "bg", title, jb -> loop.attach(jb).run());
        return "JOB_STARTED: " + j.id + " (" + title + ") — PLAN MODE: pehle soch kar plan banegi (uski ek line [PROGRESS] mein aayegi, wahi bolo), phir step-by-step kaam, "
                + "screen par chhota task panel dikhega" + (running > 0 ? "; pehle ke kaam ke baad shuru hoga (line mein)" : "") + ". Ye 'ho gaya' NAHI hai. "
                + (phone ? "Phone scope hai: jab tak ye chale, screen/phone tools khud mat chalao. " : "")
                + "Sachin se baat karti raho; 'kya kar rahi ho' → task_status, badlav → steer_task, ruko → pause_task, band → cancel_task.";
    }
}
