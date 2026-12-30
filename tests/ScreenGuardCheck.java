package com.priya.ai;

/**
 * v38-visible: plain-JVM checks for ScreenGuardLogic (not part of the APK: build.sh compiles only src/).
 * Run:  javac -encoding UTF-8 -d /tmp/sg src/com/priya/ai/ScreenGuardLogic.java tests/ScreenGuardCheck.java
 *       java -cp /tmp/sg com.priya.ai.ScreenGuardCheck
 */
public class ScreenGuardCheck {
    static int fails = 0;

    static void ok(String what, boolean cond, Object got) {
        System.out.println((cond ? "PASS " : "FAIL ") + what + (got == null ? "" : " -> " + got));
        if (!cond) fails++;
    }

    static final String WA = "com.whatsapp", YT = "com.google.android.youtube", INSTA = "com.instagram.android";

    static ScreenGuardLogic live(long t) {
        ScreenGuardLogic g = new ScreenGuardLogic("com.priya.ai");
        g.addKeyboard("com.google.android.inputmethod.latin");
        g.addLauncher("com.google.android.apps.nexuslauncher");
        g.begin("j1", true, WA, true, t);
        return g;
    }

    public static void main(String[] a) {
        long t = 1_000_000L;

        // ---- live order: fg app is part of the task
        ScreenGuardLogic g = live(t);
        ok("live: fg app allowed", g.allowed.contains(WA) && !g.paused, g.allowed);
        ok("live: canAct on WhatsApp", g.canAct(WA, WA) == null, g.canAct(WA, WA));

        // ---- own gesture does not pause
        g.gestureStart(t + 100, 300);
        ok("own gesture touch during stroke ignored", g.onTouch(t + 150, false) == ScreenGuardLogic.IGNORE && !g.paused, g.paused);
        ok("own gesture touch slightly before (grace) ignored", g.onTouch(t + 100 - 50, false) == ScreenGuardLogic.IGNORE && !g.paused, null);
        g.gestureEnd(t + 400);
        ok("touch within after-grace ignored", g.onTouch(t + 700, false) == ScreenGuardLogic.IGNORE && !g.paused, null);
        ok("touch on Maya's own panel ignored", g.onTouch(t + 5000, true) == ScreenGuardLogic.IGNORE && !g.paused, null);

        // ---- Sachin's touch pauses
        ok("Sachin's touch (outside grace) pauses", g.onTouch(t + 5000, false) == ScreenGuardLogic.PAUSE && g.paused
                && ScreenGuardLogic.R_TOUCH.equals(g.pauseReason), g.pauseReason);
        ok("paused: canAct refuses", "PAUSED".equals(g.canAct(WA, WA)), g.canAct(WA, WA));
        ok("explain PAUSED is a BLOCKED line", ScreenGuardLogic.explain("PAUSED", WA).startsWith("BLOCKED: PAUSED"), null);

        // ---- resume only after voice
        ok("resume without voice refused", "NO_VOICE".equals(g.resume(0, t + 6000)) && g.paused, null);
        ok("resume with voice BEFORE pause refused", "NO_VOICE".equals(g.resume(t + 4000, t + 6000)) && g.paused, null);
        ok("resume with voice after pause works", g.resume(t + 5500, t + 6000) == null && !g.paused, g.pauseReason);
        ok("after resume canAct ok", g.canAct(WA, WA) == null, null);
        ok("resume when not paused", "NOT_PAUSED".equals(g.resume(t + 7000, t + 7000)), null);

        // ---- app switch not caused by Maya pauses; caused by Maya adopts
        g = live(t);
        g.mayaAction(t + 100);
        ok("switch soon after Maya's action adopted", g.onWindow(YT, t + 1000) == ScreenGuardLogic.ADOPT && g.allowed.contains(YT) && !g.paused, g.allowed);
        ok("back to allowed app ignored", g.onWindow(WA, t + 20_000) == ScreenGuardLogic.IGNORE && !g.paused, null);
        ok("keyboard window never pauses", g.onWindow("com.google.android.inputmethod.latin", t + 30_000) == ScreenGuardLogic.IGNORE && !g.paused, null);
        ok("system UI never pauses", g.onWindow("com.android.systemui", t + 30_000) == ScreenGuardLogic.IGNORE && !g.paused, null);
        ok("switch to other app NOT caused by Maya pauses", g.onWindow(INSTA, t + 30_000) == ScreenGuardLogic.PAUSE && g.paused
                && ScreenGuardLogic.R_SWITCH.equals(g.pauseReason) && INSTA.equals(g.pauseDetail), g.pauseDetail);
        ok("Insta not added to allowed", !g.allowed.contains(INSTA), g.allowed);

        // launch grace
        g = live(t);
        g.mayaLaunch(null, t);
        ok("window within launch grace adopted", g.onWindow(YT, t + 6500) == ScreenGuardLogic.ADOPT && !g.paused, null);
        g = live(t);
        g.mayaLaunch(YT, t);
        ok("named launch pkg allowed immediately", g.allowed.contains(YT) && YT.equals(g.lastTaskPkg), g.lastTaskPkg);

        // not task app / not foreground
        g = live(t);
        ok("non-task app in front refused", g.canAct(INSTA, null).startsWith("NOT_TASK_APP:"), g.canAct(INSTA, null));
        ok("background window target refused", g.canAct(WA, YT).startsWith("NOT_FOREGROUND:"), g.canAct(WA, YT));
        ok("Maya's own app in front refused", "MAYA_APP".equals(g.canAct("com.priya.ai", null)), null);
        ok("no window refused", "NO_WINDOW".equals(g.canAct("", null)), null);

        // ---- scheduled run while Sachin busy starts paused
        ScreenGuardLogic s = new ScreenGuardLogic("com.priya.ai");
        s.begin("sched", false, INSTA, true, t);
        ok("scheduled run while user busy begins paused", s.paused && ScreenGuardLogic.R_BUSY.equals(s.pauseReason), s.pauseReason);
        s = new ScreenGuardLogic("com.priya.ai");
        s.begin("sched", false, INSTA, false, t);
        ok("scheduled run, user not busy, not paused", !s.paused, null);

        // ---- 20-min timeout
        g = live(t);
        g.onTouch(t + 10_000, false);
        long pAt = t + 10_000;
        ok("not expired at 19:59", !g.pauseExpired(pAt + ScreenGuardLogic.PAUSE_TIMEOUT_MS - 1000), null);
        ok("expired after 20 min", g.pauseExpired(pAt + ScreenGuardLogic.PAUSE_TIMEOUT_MS + 1), null);
        ok("timeout is 20 min", ScreenGuardLogic.PAUSE_TIMEOUT_MS == 20 * 60 * 1000L, ScreenGuardLogic.PAUSE_TIMEOUT_MS);

        // ---- no session: nothing pauses
        ScreenGuardLogic n = new ScreenGuardLogic("com.priya.ai");
        ok("no session: touch ignored", n.onTouch(t, false) == ScreenGuardLogic.IGNORE && !n.paused, null);
        ok("no session: window ignored", n.onWindow(INSTA, t) == ScreenGuardLogic.IGNORE && !n.paused, null);
        g = live(t);
        g.end("other");
        ok("end with other job id keeps session", g.session, null);
        g.end("j1");
        ok("end clears session", !g.session && g.allowed.isEmpty(), null);

        // ---- outside a job: Sachin's own foreground orders are never refused (Maya's app in front included)
        ok("no session: Maya app in front, coordinate tap allowed", n.canAct("com.priya.ai", null) == null, n.canAct("com.priya.ai", null));
        ok("no session: Maya app node allowed", n.canAct("com.priya.ai", "com.priya.ai") == null, null);
        ok("no session: no window info -> allowed", n.canAct("", null) == null && n.canAct(null, WA) == null, null);
        ok("no session: any fg app allowed", n.canAct(INSTA, INSTA) == null, null);
        ok("no session: keyboard over app allowed", n.canAct(WA, "com.android.systemui") == null, null);
        ok("no session: node behind front app still refused", ("NOT_FOREGROUND:" + YT).equals(n.canAct(WA, YT)), n.canAct(WA, YT));
        n.pause(ScreenGuardLogic.R_OWNER, "", t);
        ok("no session: stray pause flag never blocks", n.canAct(WA, WA) == null, null);
        ok("after end: Maya app tap allowed again", g.canAct("com.priya.ai", null) == null, null);

        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAIL");
        if (fails != 0) System.exit(1);
    }
}
