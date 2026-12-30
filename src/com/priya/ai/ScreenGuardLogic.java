package com.priya.ai;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * v38-visible: the pure decision core of {@link ScreenGuard} (no Android types, so tests/ScreenGuardCheck.java runs it
 * on a plain JVM). Sachin's rule: every step Maya takes must be visible on his screen, only on the app in front, and
 * she must never keep operating his phone while he is using it himself.
 *
 * A "session" = one background job that drives the screen (HeadlessAgent / AgentLoop / video job's phone part).
 *  - allowed apps: the app that was in front when Sachin gave the live order, plus every app Maya brought to the
 *    front herself (her launch / tap caused the window change). Nothing else may be touched.
 *  - user takeover: a real touch that is not one of Maya's own injected gestures, or a switch to another app that
 *    Maya did not cause, PAUSES the session at once. It resumes only on Sachin's voice heard after the pause.
 *  - scheduled (not live) runs never start acting while Sachin is busy in an app: they begin paused.
 * Clock values are passed in (ms), so every decision is deterministic in tests.
 */
final class ScreenGuardLogic {

    static final int IGNORE = 0, PAUSE = 1, ADOPT = 2;

    /** A touch this close before/after one of Maya's own gestures is treated as that gesture. */
    static final long TOUCH_GRACE_BEFORE_MS = 80, TOUCH_GRACE_AFTER_MS = 400;
    /** A window change this soon after Maya's own action (tap / back / global) is caused by her. */
    static final long WINDOW_GRACE_MS = 4500;
    /** After Maya starts an app (intent launch) its window may take this long to come up. */
    static final long LAUNCH_GRACE_MS = 7000;
    /** A paused session that Sachin does not resume within this time is cancelled (same as the 20 min order window). */
    static final long PAUSE_TIMEOUT_MS = 20 * 60 * 1000L;

    static final String R_TOUCH = "touch", R_SWITCH = "switch", R_BUSY = "busy", R_OWNER = "owner";

    final String mayaPkg;
    /** Packages Maya may act on in any session: system UI, permission dialogs, keyboards, launchers. */
    final Set<String> system = new HashSet<>();
    /** Packages whose windows come and go on their own (status bar, keyboard): never a sign of a user switch. */
    final Set<String> transientPkgs = new HashSet<>();

    boolean session;
    boolean live;
    String job = "";
    final Set<String> allowed = new LinkedHashSet<>();
    /** The task's app Maya worked in last (brought back to the front on resume). */
    String lastTaskPkg = "";

    long gestureFrom = Long.MIN_VALUE / 4, gestureTo = Long.MIN_VALUE / 4;
    long lastMayaActMs = Long.MIN_VALUE / 4;
    long launchUntil = Long.MIN_VALUE / 4;

    boolean paused;
    String pauseReason = "";
    String pauseDetail = "";
    long pausedAt;

    ScreenGuardLogic(String mayaPkg) {
        this.mayaPkg = mayaPkg == null ? "" : mayaPkg;
        transientPkgs.add("com.android.systemui");
        system.add("com.android.systemui");
        system.add("android");
        system.add("com.android.permissioncontroller");
        system.add("com.google.android.permissioncontroller");
        system.add("com.android.packageinstaller");
        system.add("com.google.android.packageinstaller");
        system.add("com.android.intentresolver");
    }

    void addKeyboard(String pkg) { if (pkg != null && !pkg.isEmpty()) { system.add(pkg); transientPkgs.add(pkg); } }

    void addLauncher(String pkg) { if (pkg != null && !pkg.isEmpty()) system.add(pkg); }

    /** A normal app the owner could be using (not Maya, not system UI / keyboard / launcher). */
    boolean userApp(String pkg) {
        return pkg != null && !pkg.isEmpty() && !pkg.equals(mayaPkg) && !system.contains(pkg);
    }

    // ------------------------------------------------------------------ session

    /**
     * Starts the screen session for a job (idempotent for the same job).
     * fgPkg = app in front right now; userBusy = screen on + unlocked + a normal app in front (Sachin is using it).
     */
    void begin(String jobId, boolean liveOrder, String fgPkg, boolean userBusy, long now) {
        String id = jobId == null ? "" : jobId;
        if (session && job.equals(id)) return;
        session = true;
        live = liveOrder;
        job = id;
        allowed.clear();
        lastTaskPkg = "";
        paused = false;
        pauseReason = "";
        pauseDetail = "";
        gestureFrom = gestureTo = lastMayaActMs = launchUntil = Long.MIN_VALUE / 4;
        if (liveOrder) {
            // Sachin gave the order by voice while this app was in front ("is chat mein likh do"): it is part of the task.
            if (userApp(fgPkg)) { allowed.add(fgPkg); lastTaskPkg = fgPkg; }
        } else if (userBusy && userApp(fgPkg)) {
            pause(R_BUSY, fgPkg, now); // a scheduled run must not take over the app he is using right now
        }
    }

    void end(String jobId) {
        if (!session) return;
        if (jobId != null && !jobId.isEmpty() && !job.equals(jobId)) return;
        session = false;
        paused = false;
        job = "";
        allowed.clear();
        lastTaskPkg = "";
    }

    // ------------------------------------------------------------------ Maya's own actions

    void gestureStart(long now, long durMs) {
        gestureFrom = now;
        gestureTo = now + Math.max(0, durMs);
        lastMayaActMs = Math.max(lastMayaActMs, gestureTo);
    }

    void gestureEnd(long now) {
        if (now > gestureTo) gestureTo = now;
        lastMayaActMs = Math.max(lastMayaActMs, now);
    }

    /** Node click, text set, back / home: no finger, but it can change the window. */
    void mayaAction(long now) { lastMayaActMs = Math.max(lastMayaActMs, now); }

    /** Maya is starting an app herself (open_app, link, WhatsApp chat...). pkg may be unknown (null). */
    void mayaLaunch(String pkg, long now) {
        launchUntil = now + LAUNCH_GRACE_MS;
        lastMayaActMs = Math.max(lastMayaActMs, now);
        if (session && userApp(pkg)) { allowed.add(pkg); lastTaskPkg = pkg; }
    }

    boolean mayaTouchAt(long now) {
        return now >= gestureFrom - TOUCH_GRACE_BEFORE_MS && now <= gestureTo + TOUCH_GRACE_AFTER_MS;
    }

    // ------------------------------------------------------------------ owner signals

    /** A touch-down somewhere on the screen. onOwnPanel = it landed on Maya's own task panel buttons. */
    int onTouch(long now, boolean onOwnPanel) {
        if (!session || paused || onOwnPanel) return IGNORE;
        if (mayaTouchAt(now)) return IGNORE;
        pause(R_TOUCH, "", now);
        return PAUSE;
    }

    /** The front window changed to pkg. */
    int onWindow(String pkg, long now) {
        if (!session || paused || pkg == null || pkg.isEmpty()) return IGNORE;
        if (transientPkgs.contains(pkg)) return IGNORE;
        boolean mayaCaused = now - lastMayaActMs <= WINDOW_GRACE_MS || now <= launchUntil;
        if (allowed.contains(pkg)) { lastTaskPkg = pkg; return IGNORE; }
        if (mayaCaused) {
            if (userApp(pkg)) { allowed.add(pkg); lastTaskPkg = pkg; }
            return ADOPT;
        }
        if (pkg.equals(mayaPkg) && !live) return IGNORE; // her own screen popping up (e.g. an approval page) during a scheduled run
        pause(R_SWITCH, pkg, now);
        return PAUSE;
    }

    void pause(String reason, String detail, long now) {
        if (paused) return;
        paused = true;
        pauseReason = reason == null ? "" : reason;
        pauseDetail = detail == null ? "" : detail;
        pausedAt = now;
    }

    /** null = resumed; otherwise why not. ownerVoiceMs = when Sachin's own voice was last heard (0 = never). */
    String resume(long ownerVoiceMs, long now) {
        if (!paused) return "NOT_PAUSED";
        if (ownerVoiceMs <= 0 || ownerVoiceMs < pausedAt) return "NO_VOICE";
        paused = false;
        pauseReason = "";
        pauseDetail = "";
        // the owner's touch that caused the pause must not count against the next gesture
        lastMayaActMs = Math.max(lastMayaActMs, now);
        return null;
    }

    boolean pauseExpired(long now) { return paused && now - pausedAt > PAUSE_TIMEOUT_MS; }

    // ------------------------------------------------------------------ may Maya act now?

    /**
     * null = Maya may act now on the window in front. activePkg = package of the active (front) window,
     * targetPkg = package of the window the node / gesture is meant for (null for a plain coordinate gesture).
     */
    String canAct(String activePkg, String targetPkg) {
        if (session && paused) return "PAUSED";
        if (!session) {
            // v38-visible: outside a job Sachin is giving the order himself with the app in front (Maya's own screen
            // included): never refuse it. Only a node sitting in a window BEHIND the front app stays refused.
            if (activePkg == null || activePkg.isEmpty() || targetPkg == null || targetPkg.isEmpty()) return null;
            if (!targetPkg.equals(activePkg) && !system.contains(targetPkg) && !targetPkg.equals(mayaPkg)) return "NOT_FOREGROUND:" + targetPkg;
            return null;
        }
        if (activePkg == null || activePkg.isEmpty()) return "NO_WINDOW";
        if (activePkg.equals(mayaPkg)) return "MAYA_APP";
        if (targetPkg != null && !targetPkg.isEmpty() && !targetPkg.equals(activePkg) && !system.contains(targetPkg)) {
            return "NOT_FOREGROUND:" + targetPkg;
        }
        if (session && userApp(activePkg) && !allowed.contains(activePkg)) return "NOT_TASK_APP:" + activePkg;
        return null;
    }

    /** Refusal text for the model / report (Hinglish), from a canAct code. */
    static String explain(String code, String activePkg) {
        if (code == null) return null;
        if (code.equals("PAUSED")) return "BLOCKED: PAUSED — Sachin khud phone use kar rahe hain, kaam ruka hua hai. Unke 'aage badho' bolne tak kuch mat chhuo.";
        if (code.equals("NO_WINDOW")) return "BLOCKED: NOT_FOREGROUND — screen par saamne koi app window nahi mili (screen band/lock?). Kuch nahi dabaya.";
        if (code.equals("MAYA_APP")) return "BLOCKED: NOT_FOREGROUND — abhi Maya ka apna screen saamne hai. Jis app mein kaam hai use pehle open_app se saamne lao, phir tap karo.";
        if (code.startsWith("NOT_FOREGROUND:")) return "BLOCKED: NOT_FOREGROUND — ye cheez saamne wale app (" + activePkg + ") mein nahi, peeche ki window ("
                + code.substring(15) + ") mein hai. Maya sirf saamne dikh rahe app par kaam karti hai.";
        if (code.startsWith("NOT_TASK_APP:")) return "BLOCKED: NOT_TASK_APP — abhi saamne '" + code.substring(13) + "' hai, jo is kaam ka app nahi (Sachin ne ise kholne ko nahi kaha). "
                + "Uspe kuch nahi dabaya. Sahi app open_app se kholo.";
        return "BLOCKED: " + code;
    }
}
