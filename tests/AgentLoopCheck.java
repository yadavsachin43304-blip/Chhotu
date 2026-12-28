package com.priya.ai;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * Plain-JVM checks for the v37-agent plan logic (TaskPlan state machine + steer classifier + panel/report text, LearnNote).
 * AgentLoop itself needs Android (accessibility, Gemini, PriyaJobs) and is not run here.
 * Run:  javac -encoding UTF-8 -d /tmp/al src/com/priya/ai/MiniJson.java src/com/priya/ai/TaskPlan.java \
 *           src/com/priya/ai/LearnNote.java tests/AgentLoopCheck.java
 *       java -cp /tmp/al com.priya.ai.AgentLoopCheck
 */
public class AgentLoopCheck {
    static int fails = 0;

    static void ok(String what, boolean cond, Object got) {
        System.out.println((cond ? "PASS " : "FAIL ") + what + (got == null ? "" : " -> " + got));
        if (!cond) fails++;
    }

    static boolean throwsIAE(String s) {
        try { TaskPlan.parse(s); return false; } catch (IllegalArgumentException e) { return true; }
    }

    static final String PLAN = "Sure! ```json\n{\"goal\":\"Thumbnail banao\",\"done_when\":\"PNG Pictures mein\",\"summary\":\"Canva se thumbnail banati hoon\","
            + "\"steps\":[{\"title\":\"Canva kholo\",\"tool\":\"Canva\",\"how\":\"open_app Canva\",\"check\":\"screen:Create|Search\",\"learn\":\"\",\"kind\":\"phone\"},"
            + "{\"title\":\"Design banao\",\"tool\":\"Canva\",\"how\":\"YouTube thumbnail template\",\"check\":\"\",\"learn\":\"canva youtube thumbnail template\",\"kind\":\"phone\"},"
            + "\"Download karo\","
            + "{\"title\":\"Code likho\",\"tool\":\"Termux\",\"how\":\"x\",\"check\":\"file:~/PriyaCode/a/main.py\",\"learn\":\"\",\"kind\":\"CODE\"}]}\n``` done";

    public static void main(String[] x) throws Exception {
        // ---------------------------------------------------------------- parse / validate
        TaskPlan p = TaskPlan.parse(PLAN);
        ok("parse goal", p.goal.equals("Thumbnail banao"), p.goal);
        ok("parse 4 steps (string step too)", p.steps.size() == 4, p.steps.size());
        ok("string step title", p.steps.get(2).title.equals("Download karo"), p.steps.get(2).title);
        ok("kind lower-cased + code()", p.steps.get(3).code() && p.steps.get(3).maxTries() == TaskPlan.MAX_CODE_TRIES, p.steps.get(3).kind);
        ok("doneWhen", p.doneWhen.equals("PNG Pictures mein"), p.doneWhen);
        ok("no JSON rejected", throwsIAE("koi plan nahi"), null);
        ok("null rejected", throwsIAE(null), null);
        ok("no goal rejected", throwsIAE("{\"steps\":[{\"title\":\"a\"}]}"), null);
        ok("no steps rejected", throwsIAE("{\"goal\":\"g\",\"steps\":[]}"), null);
        ok("blank titles skipped -> rejected", throwsIAE("{\"goal\":\"g\",\"steps\":[{\"title\":\"  \"}]}"), null);
        StringBuilder many = new StringBuilder("{\"goal\":\"g\",\"steps\":[");
        for (int i = 0; i < 20; i++) many.append(i > 0 ? "," : "").append("\"s").append(i).append('"');
        many.append("]}");
        ok("capped at MAX_STEPS", TaskPlan.parse(many.toString()).steps.size() == TaskPlan.MAX_STEPS, null);
        TaskPlan one = TaskPlan.single("WhatsApp kholo aur Rahul ko hi bolo");
        ok("single fallback", one.steps.size() == 1 && one.validate() == null, one.steps.get(0).title);

        // ---------------------------------------------------------------- done / fail / retry / learn / replan / give up
        TaskPlan.Step s1 = p.next();
        ok("next = step 1 running", s1 == p.steps.get(0) && s1.status.equals("running"), s1.status);
        ok("next again returns the running step", p.next() == s1, null);
        p.done(s1, "Canva home dikha", false);
        TaskPlan.Step s2 = p.next();
        ok("next = step 2", s2 == p.steps.get(1), s2.title);
        int v = p.fail(s2, "button nahi mila");
        ok("1st fail -> RETRY", v == TaskPlan.RETRY && s2.status.equals("todo") && s2.tries == 1, v);
        ok("retried step comes back", p.next() == s2, null);
        v = p.fail(s2, "phir nahi mila");
        ok("2nd fail -> LEARN_THEN_RETRY", v == TaskPlan.LEARN_THEN_RETRY, v);
        s2.learned = "1. Create dabao";
        p.next();
        v = p.fail(s2, "teesri baar bhi nahi");
        ok("3rd fail -> REPLAN", v == TaskPlan.REPLAN && s2.status.equals("failed"), v);
        TaskPlan np = TaskPlan.parse("{\"goal\":\"g2\",\"done_when\":\"naya done\",\"steps\":[\"Gemini kholo\",\"Image banao\"]}");
        p.applyReplan(np);
        ok("replan keeps done step + new steps", p.steps.size() == 3 && p.steps.get(0) == s1 && p.steps.get(1).title.equals("Gemini kholo"), p.steps.size());
        ok("replan count", p.replans == 1, p.replans);
        ok("replan doneWhen", p.doneWhen.equals("naya done"), p.doneWhen);
        // exhaust: fail a step 3x twice more -> second REPLAN then GIVE_UP
        TaskPlan.Step g = p.next();
        for (int i = 0; i < 2; i++) { p.fail(g, "x"); p.next(); }
        v = p.fail(g, "x");
        ok("2nd replan allowed", v == TaskPlan.REPLAN, v);
        p.applyReplan(TaskPlan.parse("{\"goal\":\"g3\",\"steps\":[\"last\"]}"));
        g = p.next();
        for (int i = 0; i < 2; i++) { p.fail(g, "x"); p.next(); }
        v = p.fail(g, "x");
        ok("after MAX_REPLANS -> GIVE_UP", v == TaskPlan.GIVE_UP, v);
        ok("finished, not allDone", p.finished() && !p.allDone(), null);
        String rep = p.report("step 2 nahi hua");
        ok("report FAILED honest", rep.startsWith("FAILED: plan poora nahi hua") && rep.contains("step 2 nahi hua") && rep.contains("✗"), rep.split("\n")[0]);

        // owner-only blockers
        TaskPlan b = TaskPlan.parse("{\"goal\":\"g\",\"steps\":[\"a\"]}");
        TaskPlan.Step bs = b.next();
        ok("login -> NEEDS_OWNER", b.fail(bs, "Canva login maang raha hai") == TaskPlan.NEEDS_OWNER, null);
        ok("needsOwner captcha/payment", TaskPlan.needsOwner("captcha aaya") && TaskPlan.needsOwner("Payment page") && !TaskPlan.needsOwner("button nahi mila"), null);

        // code steps: 5 tries, learn at 3
        TaskPlan c = TaskPlan.parse("{\"goal\":\"g\",\"steps\":[{\"title\":\"run\",\"kind\":\"code\"}]}");
        TaskPlan.Step cs = c.next();
        int[] verdicts = new int[5];
        for (int i = 0; i < 5; i++) { verdicts[i] = c.fail(cs, "error"); c.next(); }
        ok("code step verdicts R,R,L,R,REPLAN", Arrays.equals(verdicts, new int[]{TaskPlan.RETRY, TaskPlan.RETRY, TaskPlan.LEARN_THEN_RETRY, TaskPlan.RETRY, TaskPlan.REPLAN}), Arrays.toString(verdicts));

        // all done report
        TaskPlan d = TaskPlan.parse("{\"goal\":\"Done goal\",\"steps\":[\"a\",\"b\"]}");
        d.done(d.next(), "ok", false);
        d.done(d.next(), "ok?", true);
        ok("next null when all done", d.next() == null, null);
        String dr = d.report("");
        ok("report DONE with unsure note", dr.startsWith("DONE (kuch step pakke verify nahi)") && dr.contains("✓?"), dr.split("\n")[0]);

        // ---------------------------------------------------------------- cancel
        TaskPlan k = TaskPlan.parse("{\"goal\":\"g\",\"steps\":[\"a\",\"b\"]}");
        k.next();
        k.paused = true;
        k.cancel();
        ok("cancel stops next + unpauses", k.next() == null && k.cancelled && !k.paused, null);
        ok("cancel report", k.report("").startsWith("CANCELLED"), null);

        // ---------------------------------------------------------------- steer classifier
        Object[][] cls = {
                {"ruko", TaskPlan.S_PAUSE}, {"thoda ruko", TaskPlan.S_PAUSE}, {"Maya ruko ji", TaskPlan.S_PAUSE}, {"रुको", TaskPlan.S_PAUSE},
                {"aage badho", TaskPlan.S_RESUME}, {"chalo aage badho", TaskPlan.S_RESUME}, {"continue", TaskPlan.S_RESUME},
                {"ye step chhodo", TaskPlan.S_SKIP}, {"skip karo", TaskPlan.S_SKIP},
                {"pehle VPN on karo", TaskPlan.S_FIRST}, {"nahi, pehle Canva login check karo, phir baaki", TaskPlan.S_FIRST},
                {"band karo", TaskPlan.S_CANCEL}, {"cancel", TaskPlan.S_CANCEL},
                {"Canva ki jagah Gemini use karo", TaskPlan.S_REPLAN}, {"caption Hindi mein likhna", TaskPlan.S_REPLAN},
                {"ruko mat, video ko 30 second ka banao aur music band karo please abhi", TaskPlan.S_REPLAN},
        };
        for (Object[] e : cls) {
            int got = TaskPlan.classifySteer((String) e[0]);
            ok("steer '" + e[0] + "'", got == (Integer) e[1], got);
        }
        ok("firstWhat", TaskPlan.firstWhat("pehle VPN on karo").equals("VPN on"), TaskPlan.firstWhat("pehle VPN on karo"));

        // ---------------------------------------------------------------- steer application
        TaskPlan st = TaskPlan.parse("{\"goal\":\"g\",\"steps\":[\"a\",\"b\",\"c\"]}");
        TaskPlan.Step a = st.next();
        String line = st.applySteer(TaskPlan.S_FIRST, "pehle VPN on karo");
        ok("FIRST inserts before current", st.steps.get(0).title.equals("VPN on") && a.status.equals("todo") && a.tries == 0, line);
        ok("FIRST step runs next", st.next() == st.steps.get(0), null);
        st.done(st.steps.get(0), "VPN ON", false);
        TaskPlan.Step cur = st.next();
        ok("then original step", cur == a, cur.title);
        line = st.applySteer(TaskPlan.S_SKIP, "ye step chhodo");
        ok("SKIP marks current skipped", a.status.equals("skipped"), line);
        ok("after skip next = b", st.next().title.equals("b"), null);
        st.applySteer(TaskPlan.S_REPLAN, "kuch aur");
        ok("REPLAN steer resets running to todo", st.steps.get(2).status.equals("todo"), st.steps.get(2).status);
        st.applySteer(TaskPlan.S_PAUSE, "ruko");
        ok("PAUSE flag", st.paused, null);
        st.applySteer(TaskPlan.S_RESUME, "aage badho");
        ok("RESUME flag", !st.paused, null);

        // ---------------------------------------------------------------- step outcome
        ok("outcome done", TaskPlan.stepOutcome("kiya\nSTEP_DONE: Saved dikha") == TaskPlan.OUT_DONE, null);
        ok("outcome fail last wins", TaskPlan.stepOutcome("STEP_DONE: x\nphir\nSTEP_FAILED: crash") == TaskPlan.OUT_FAIL, null);
        ok("outcome blocked", TaskPlan.stepOutcome("STEP_FAILED: login screen aaya") == TaskPlan.OUT_BLOCKED, null);
        ok("outcome steered", TaskPlan.stepOutcome("STEERED: Sachin ne plan badla\nAb tak:") == TaskPlan.OUT_STEERED, null);
        ok("outcome cancelled", TaskPlan.stepOutcome("CANCELLED: owner ne roka") == TaskPlan.OUT_CANCELLED, null);
        ok("outcome plain FAILED", TaskPlan.stepOutcome("FAILED: limit") == TaskPlan.OUT_FAIL, null);
        ok("outcome unsure", TaskPlan.stepOutcome("kaam kar diya shayad") == TaskPlan.OUT_UNSURE, null);
        ok("outcome empty = fail", TaskPlan.stepOutcome("  ") == TaskPlan.OUT_FAIL, null);
        ok("stepDetail", TaskPlan.stepDetail("x\nSTEP_DONE: file /sdcard/a.png").equals("file /sdcard/a.png"), TaskPlan.stepDetail("x\nSTEP_DONE: file /sdcard/a.png"));
        String[] ck = TaskPlan.checkKind("Screen: Saved|Export");
        ok("checkKind screen", ck[0].equals("screen") && ck[1].equals("Saved|Export"), ck[1]);
        ok("checkKind file", TaskPlan.checkKind("file:/sdcard/x.mp4")[0].equals("file"), null);
        ok("checkKind soft", TaskPlan.checkKind("dekho ki bana")[0].isEmpty(), null);
        ok("screenHas alt", TaskPlan.screenHas("... EXPORT done ...", "Saved|export") && !TaskPlan.screenHas("abc", "Saved|"), null);

        // ---------------------------------------------------------------- needsPlan
        List<String> none = TaskPlan.listOf("phone");
        ok("plain open -> direct", !TaskPlan.needsPlan("WhatsApp kholo", none, "auto"), null);
        // v38-brain: 1-2 step orders run directly; only 3+ distinct actions get a plan
        ok("2 steps -> direct", !TaskPlan.needsPlan("WhatsApp kholo phir Rahul ko hi bhejo", none, "auto"), null);
        ok("creative 1 step -> direct", !TaskPlan.needsPlan("Canva mein thumbnail banao", none, null), null);
        ok("long single order -> direct", !TaskPlan.needsPlan("YouTube par Arijit Singh ka sabse naya gaana chalao jo pichhle hafte aaya tha kyunki main abhi ghar par padh raha hoon to dheere se bajana please", none, "auto"), null);
        ok("3 steps -> plan", TaskPlan.needsPlan("Canva kholo, thumbnail banao phir gallery mein save karo", none, "auto"), null);
        ok("3 steps hindi -> plan", TaskPlan.needsPlan("कैमरा खोलो फिर फोटो लो और Rahul को भेजो", none, "auto"), null);
        ok("actionCount 2", TaskPlan.actionCount("WhatsApp kholo then message bhejo") == 2, TaskPlan.actionCount("WhatsApp kholo then message bhejo"));
        ok("actionCount 0", TaskPlan.actionCount("") == 0, null);
        ok("coding scope -> plan", TaskPlan.needsPlan("x", TaskPlan.listOf("coding"), "auto"), null);
        ok("mode direct wins", !TaskPlan.needsPlan("video edit karo phir upload", none, "direct"), null);
        ok("mode plan wins", TaskPlan.needsPlan("torch on", none, "plan"), null);

        // ---------------------------------------------------------------- panel / voice text
        TaskPlan pt = TaskPlan.parse("{\"goal\":\"Reel edit karke save karo\",\"summary\":\"CapCut se reel banati hoon\",\"steps\":[\"CapCut kholo\",\"Video import\",\"Captions\",\"Music\",\"Export\",\"Gallery check\",\"Report\"]}");
        ok("spokenSummary uses summary", pt.spokenSummary().equals("Plan bana liya, 7 step: CapCut se reel banati hoon"), pt.spokenSummary());
        for (int i = 0; i < 3; i++) pt.done(pt.next(), "ok", false);
        TaskPlan.Step r4 = pt.next();
        pt.fail(r4, "load nahi hua");
        pt.next();
        String full = pt.overlayText(false, "step 3: tap_at");
        ok("panel header count", full.startsWith("🧠 Reel edit karke save karo  (3/7)"), full.split("\n")[0]);
        ok("panel shows current + try + now", full.contains("▶ 4. Music (koshish 2)") && full.contains("↳ step 3: tap_at"), null);
        ok("panel window: … 1 pehle, +1 aur", full.contains("… 1 pehle") && full.contains("+1 aur") && !full.contains("1. CapCut"), "\n" + full);
        String small = pt.overlayText(true, null);
        ok("collapsed one line", small.equals("▶ 4/7 Music") && !small.contains("\n"), small);
        pt.paused = true;
        ok("paused mark", pt.overlayText(true, null).startsWith("⏸ "), null);
        ok("statusLine", pt.statusLine("tap").contains("RUKA") && pt.statusLine("tap").contains("Abhi step 4: Music (koshish 2"), null);
        ok("brief marks", pt.brief().startsWith("✓ 1. CapCut kholo → ok"), pt.brief().split("\n")[0]);

        // ---------------------------------------------------------------- LearnNote save / find / merge
        File dir = new File(Files.createTempDirectory("learn").toFile(), "skills");
        ok("slug", LearnNote.slug("CapCut: Auto Captions kaise!").equals("capcut-auto-captions-kaise"), LearnNote.slug("CapCut: Auto Captions kaise!"));
        ok("too short not saved", LearnNote.save(dir, "x", "short", null, 0L) == null, null);
        File f1 = LearnNote.save(dir, "CapCut: auto captions add", "1. Text tab kholo\n2. Auto captions dabao\n3. Hindi chuno", Arrays.asList("https://a.example/1", "https://b.example/2"), 1764400000000L);
        ok("saved learned-*.skill", f1 != null && f1.getName().equals("learned-capcut-auto-captions-add.skill"), f1);
        String txt = LearnNote.read(f1);
        String[] parts = txt.split("\n", 3);
        ok("3-part skill format", parts.length == 3 && parts[0].startsWith("Seekha: CapCut") && parts[1].startsWith("Maya ne khud") && parts[2].contains("Auto captions dabao") && parts[2].contains("https://a.example/1"), parts[0]);
        LearnNote.save(dir, "Canva: thumbnail download png", "1. Share dabao\n2. Download\n3. PNG chuno", null, 1764400000000L);
        String found = LearnNote.find(dir, "capcut mein captions kaise lagaye");
        ok("find best match", found.contains("Auto captions dabao") && !found.contains("PNG"), null);
        ok("find none", LearnNote.find(dir, "whatsapp status").isEmpty(), null);
        ok("find missing dir", LearnNote.find(new File(dir, "nope"), "capcut captions").isEmpty(), null);
        File f2 = LearnNote.save(dir, "CapCut: auto captions add", "1. Naya tareeka: Captions > Auto\n2. Generate", null, 1764500000000L);
        String merged = LearnNote.read(f2);
        ok("merge keeps old below new (never deletes)", f2.equals(f1) && merged.indexOf("Naya tareeka") < merged.indexOf("Pehle ka seekha") && merged.contains("Text tab kholo"), null);
        ok("sources parse", LearnNote.sources("ans\nSOURCES:\n- https://x.y/a\n- not a url\nhttps://z.w").equals(Arrays.asList("https://x.y/a", "https://z.w")), LearnNote.sources("ans\nSOURCES:\n- https://x.y/a\nhttps://z.w"));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 800; i++) big.append("step ").append(i).append(" dabao\n");
        File f3 = LearnNote.save(dir, "big topic here", big.toString(), null, 0L);
        ok("body capped", LearnNote.read(f3).length() < LearnNote.MAX_BODY + 300, LearnNote.read(f3).length());

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        if (fails > 0) System.exit(1);
    }
}
