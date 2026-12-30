package com.priya.ai;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.List;

/**
 * v38-visible: Maya acts only on the app in front, visibly, and stops the moment Sachin uses the phone himself.
 * Android glue around {@link ScreenGuardLogic}:
 *  - session per screen-driving job (ensureSession from HeadlessAgent, endSession from PriyaJobs when the job ends);
 *  - mayAct(...) is asked by every PriyaAccessibilityService action (gesture, node click, text set, global action);
 *  - gate(...) is asked by ActionExecutor before each acting tool on the job's own worker thread and BLOCKS while paused;
 *  - takeover detection: a 1-px watcher overlay (FLAG_WATCH_OUTSIDE_TOUCH) gets ACTION_OUTSIDE for every touch-down
 *    on the screen; touches that coincide with Maya's own injected gestures are ignored. TYPE_TOUCH_INTERACTION_START
 *    (only sent while touch exploration is on) is used too. Window changes not caused by Maya pause as well;
 *  - on pause: Maya says "Aap use kar rahe ho, main ruk gayi — bolo to aage badhun" (live note), task panel + notification;
 *  - resume only through resume_task after Sachin's own voice was heard after the pause; the task's app is brought back
 *    to the front visibly before the next step.
 * Everything is a no-op without the accessibility service. All methods are thread-safe.
 */
final class ScreenGuard {

    static final String PAUSE_LINE = "Aap use kar rahe ho, main ruk gayi — bolo to aage badhun";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ScreenGuardLogic L = new ScreenGuardLogic("com.priya.ai");
    private static volatile Thread sessionThread;
    private static volatile PriyaJobs.Job sessionJob;
    private static final ThreadLocal<String> REFUSAL = new ThreadLocal<>();
    private static View watcher;
    private static WindowManager wm;
    private static volatile boolean inited;

    private ScreenGuard() {}

    private static long now() { return SystemClock.uptimeMillis(); }

    /** Called from PriyaAccessibilityService.onServiceConnected: learns keyboards and launchers. */
    static void init(Context c) {
        try {
            synchronized (L) {
                InputMethodManager imm = (InputMethodManager) c.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    List<InputMethodInfo> l = imm.getEnabledInputMethodList();
                    if (l != null) for (InputMethodInfo i : l) L.addKeyboard(i.getPackageName());
                }
                Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                List<ResolveInfo> hs = c.getPackageManager().queryIntentActivities(home, 0);
                if (hs != null) for (ResolveInfo r : hs) L.addLauncher(r.activityInfo.packageName);
            }
            inited = true;
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ session

    static boolean active() { synchronized (L) { return L.session; } }

    static boolean paused() { synchronized (L) { return L.session && L.paused; } }

    static String sessionJobId() { synchronized (L) { return L.session ? L.job : ""; } }

    /** Starts (once per job) the screen session; called on the worker thread right before its first acting screen tool. */
    static void ensureSession(PriyaJobs.Job job, boolean live) {
        PriyaAccessibilityService a = PriyaAccessibilityService.get();
        if (a == null) return;
        String id = job != null ? job.id : "run-" + Thread.currentThread().getId();
        boolean fresh;
        synchronized (L) {
            fresh = !(L.session && L.job.equals(id));
            if (fresh) {
                String fg = activePkg(a);
                L.begin(id, live, fg, userBusy(a, fg), now());
                sessionThread = Thread.currentThread();
                sessionJob = job;
            }
        }
        if (fresh) {
            MAIN.post(ScreenGuard::addWatcher);
            if (paused()) announcePause();
        }
    }

    /** Ends the session of this job (PriyaJobs when the job finished; HeadlessAgent for a job-less scheduled run). */
    static void endSession(String jobId) {
        boolean ended;
        synchronized (L) {
            ended = L.session && (jobId == null || jobId.isEmpty() || L.job.equals(jobId));
            if (ended) { L.end(jobId); sessionThread = null; sessionJob = null; }
        }
        if (ended) {
            MAIN.post(ScreenGuard::removeWatcher);
            TaskPanel.notice(null);
        }
    }

    /** Screen on, unlocked, and a normal app in front = Sachin is using the phone. */
    private static boolean userBusy(Context c, String fg) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            android.app.KeyguardManager km = (android.app.KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            boolean on = pm != null && pm.isInteractive();
            boolean locked = km != null && km.isKeyguardLocked();
            synchronized (L) { return on && !locked && L.userApp(fg); }
        } catch (Throwable t) {
            return false;
        }
    }

    static String activePkg(PriyaAccessibilityService a) {
        try {
            AccessibilityNodeInfo r = a.getRootInActiveWindow();
            CharSequence p = r == null ? null : r.getPackageName();
            return p == null ? "" : p.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    // ------------------------------------------------------------------ Maya's own actions (called by the service)

    static void gestureStart(long durMs) { synchronized (L) { L.gestureStart(now(), durMs); } }

    static void gestureEnd() { synchronized (L) { L.gestureEnd(now()); } }

    static void mayaAction() { synchronized (L) { L.mayaAction(now()); } }

    /** Maya starts an app herself; pkg may be null when unknown. */
    static void mayaLaunch(String pkg) { synchronized (L) { L.mayaLaunch(pkg, now()); } }

    /** Resolves which app an intent opens (null when unknown / chooser). */
    static String pkgFor(Context c, Intent i) {
        try {
            if (i.getPackage() != null) return i.getPackage();
            if (i.getComponent() != null) return i.getComponent().getPackageName();
            ResolveInfo r = c.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
            if (r == null || r.activityInfo == null) return null;
            String p = r.activityInfo.packageName;
            return "android".equals(p) ? null : p;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Non-blocking check right before an accessibility action. targetPkg = package of the node's window (null for a
     * coordinate gesture). false = refused; the reason is kept for {@link #takeRefusal()}.
     */
    static boolean mayAct(PriyaAccessibilityService a, String targetPkg) {
        String active = activePkg(a);
        String code;
        synchronized (L) { code = L.canAct(active, targetPkg); }
        if (code == null) return true;
        REFUSAL.set(ScreenGuardLogic.explain(code, active));
        return false;
    }

    static void clearRefusal() { REFUSAL.remove(); }

    /** The refusal of the last mayAct on this thread (then cleared), or null. */
    static String takeRefusal() {
        String r = REFUSAL.get();
        REFUSAL.remove();
        return r;
    }

    // ------------------------------------------------------------------ blocking gate for the job's worker

    /**
     * Before an acting screen tool. On the session's own worker thread it waits while the session is paused
     * (Sachin took over), brings the task's app back after his "aage badho", and returns null to go on.
     * Returns a refusal when the pause ran out or the job was cancelled. Other threads are never blocked.
     */
    static String gate(String tool) {
        if (Thread.currentThread() != sessionThread) return null;
        boolean waited = false;
        while (true) {
            PriyaJobs.Job j = sessionJob;
            if (j != null && j.cancel) return "CANCELLED: owner ne roka.";
            boolean p, expired;
            synchronized (L) { p = L.session && L.paused; expired = L.pauseExpired(now()); }
            if (!p) break;
            if (expired) {
                if (j != null) PriyaJobs.cancel(j.id);
                endSession(j == null ? null : j.id);
                return "CANCELLED: Sachin ne khud phone use kiya aur 20 minute tak 'aage badho' nahi kaha — kaam yahin roka.";
            }
            waited = true;
            if (j != null) PriyaJobs.stage(j, "⏸ ruka hua — Sachin phone use kar rahe hain");
            try { Thread.sleep(300); } catch (InterruptedException e) { return "CANCELLED: roka gaya."; }
        }
        if (waited) bringBack();
        return null;
    }

    /** After a resume: the task's app back in front (visibly) before the next step. */
    private static void bringBack() {
        PriyaAccessibilityService a = PriyaAccessibilityService.get();
        if (a == null) return;
        String pkg;
        synchronized (L) { pkg = L.lastTaskPkg; }
        if (pkg == null || pkg.isEmpty() || pkg.equals(activePkg(a))) return;
        try {
            Intent li = a.getPackageManager().getLaunchIntentForPackage(pkg);
            if (li == null) return;
            li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            mayaLaunch(pkg);
            PriyaJobs.Job j = sessionJob;
            if (j != null) PriyaJobs.progress(j, "Wapas kaam wala app saamne la rahi hoon, phir aage badhti hoon");
            TaskPanel.action("↩ Wapas kaam wala app khol rahi hoon");
            a.startActivity(li);
            for (int i = 0; i < 10 && !pkg.equals(activePkg(a)); i++) SystemClock.sleep(300);
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ pause / resume

    /** Accessibility event from the service. */
    static void onEvent(AccessibilityEvent e) {
        if (e == null) return;
        int t = e.getEventType();
        if (t == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) { userTouch(false, e.getEventTime() > 0 ? e.getEventTime() : now()); return; }
        if (t != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.getPackageName() == null) return;
        int d;
        synchronized (L) { d = L.onWindow(e.getPackageName().toString(), now()); }
        if (d == ScreenGuardLogic.PAUSE) announcePause();
    }

    /** at = uptime of the touch-down (decided a little later, so the time is passed in). */
    private static void userTouch(boolean ownPanel, long at) {
        int d;
        synchronized (L) { d = L.onTouch(at, ownPanel); }
        if (d == ScreenGuardLogic.PAUSE) announcePause();
    }

    /** Sachin said "ruko" for a job that has no plan (plain background_task): hold it the same way. */
    static String pauseByOwner() {
        synchronized (L) {
            if (!L.session) return null;
            L.pause(ScreenGuardLogic.R_OWNER, "", now());
        }
        TaskPanel.notice("⏸ Ruki hui — 'Maya aage badho' bolo to wahi se chalu karungi");
        return "PAUSED: phone wala kaam agle chhote kadam par ruk gaya. Sachin ko bas 'ji, ruk gayi' bolo. Aage ke liye resume_task.";
    }

    /** resume_task: only after Sachin's own voice was heard after the pause. null = not paused here. */
    static String resume() {
        String r;
        synchronized (L) {
            if (!(L.session && L.paused)) return null;
            r = L.resume(PriyaJobs.ownerHeardMs == 0 ? 0 : toUptime(PriyaJobs.ownerHeardMs), now());
        }
        if (r == null) {
            TaskPanel.notice(null);
            return "RESUMED: wahi se aage chal raha hai (kaam wala app wapas saamne aayega). Ek chhoti line: 'ji, aage badh rahi hoon'.";
        }
        return "NOT_RESUMED: pause ke baad Sachin ki apni awaaz mein 'aage badho' nahi suna — kaam ruka hi rahega. Unse poochho: 'aage badhun?'";
    }

    /** PriyaJobs.ownerHeardMs is wall-clock; the logic runs on uptime. */
    private static long toUptime(long wallMs) {
        return wallMs - System.currentTimeMillis() + SystemClock.uptimeMillis();
    }

    private static void announcePause() {
        String why, detail;
        synchronized (L) { why = L.pauseReason; detail = L.pauseDetail; }
        AgentLoop al = AgentLoop.current;
        if (al != null) al.plan.paused = true;
        PriyaJobs.Job j = sessionJob;
        if (j != null) PriyaJobs.stage(j, "⏸ ruka hua — Sachin phone use kar rahe hain");
        TaskPanel.notice("⏸ " + PAUSE_LINE + " ('Maya aage badho')");
        String how = ScreenGuardLogic.R_BUSY.equals(why) ? "schedule ka waqt aaya par Sachin abhi khud phone par '" + detail + "' use kar rahe hain, isliye shuru hi nahi kiya"
                : ScreenGuardLogic.R_SWITCH.equals(why) ? "Sachin ne khud doosra app ('" + detail + "') khola"
                : "Sachin ne khud screen chhui";
        PriyaJobs.LiveSink l = PriyaJobs.live;
        if (l != null) {
            try {
                l.note("[SYSTEM NOTE, user ne nahi bola] " + how + " — isliye phone wala kaam TURANT rok diya. Abhi bas ye ek line bolo: '"
                        + PAUSE_LINE + "'. Jab tak Sachin khud 'aage badho / continue' na bolein, resume_task mat chalana aur koi screen tool mat chalana.");
            } catch (Throwable ignored) { }
        }
        Context c = j != null ? j.app : null;
        if (c == null) { PriyaAccessibilityService a = PriyaAccessibilityService.get(); c = a; }
        if (c != null) PriyaJobs.notifyOwner(c, "⏸ Maya ruk gayi", PAUSE_LINE + " (" + how + ")", 4242);
    }

    // ------------------------------------------------------------------ takeover watcher overlay (main thread)

    private static void addWatcher() {
        try {
            if (watcher != null || !active()) return;
            PriyaAccessibilityService a = PriyaAccessibilityService.get();
            if (a == null) return;
            if (!inited) init(a);
            wm = (WindowManager) a.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            View v = new View(a);
            v.setOnTouchListener((view, ev) -> {
                if (ev.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                    final float x = ev.getRawX(), y = ev.getRawY();
                    final long at = ev.getEventTime();
                    // let the task panel's own buttons register first (same frame, other window)
                    MAIN.postDelayed(() -> userTouch(TaskPanel.ownTouch(x, y, at), at), 120);
                }
                return false;
            });
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(1, 1,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = 0;
            lp.y = 0;
            wm.addView(v, lp);
            watcher = v;
        } catch (Throwable ignored) {
            watcher = null;
        }
    }

    private static void removeWatcher() {
        try { if (watcher != null && wm != null) wm.removeView(watcher); } catch (Throwable ignored) { }
        watcher = null;
    }

    /** For TaskPanel / job_status: one line about the guard state, "" when idle. */
    static String stateLine() {
        synchronized (L) {
            if (!L.session) return "";
            return L.paused ? "⏸ ruka hua (Sachin phone use kar rahe the)" : "📱 screen par: " + (L.lastTaskPkg.isEmpty() ? "-" : L.lastTaskPkg);
        }
    }
}
