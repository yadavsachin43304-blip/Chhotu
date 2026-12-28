package com.priya.ai;

import android.graphics.Color;
import android.accessibilityservice.GestureDescription;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * v37-agent: small always-on-top task panel while a planned job runs: plan, ✓ done steps, ▶ current step, Stop.
 * Added through the accessibility service as TYPE_ACCESSIBILITY_OVERLAY (no extra permission).
 * Two windows so the apps Maya drives keep getting taps:
 *  - text window: FLAG_NOT_TOUCHABLE (every touch / injected gesture passes through to the app below);
 *  - button pill (top-right, small): ▾/▸ collapse + ■ Stop, FLAG_NOT_TOUCH_MODAL so touches outside it pass through.
 *    Maya's own injected gestures that hit the pill pass through it too (beforeGesture/afterGesture) and never press Stop.
 * Our own windows are never part of read_screen (PriyaAccessibilityService.roots() skips Maya's package).
 * look_at_screen screenshots may include the panel; it is translucent and collapses to one line.
 * Everything runs on the main thread; all calls are safe from any thread and no-ops without accessibility.
 */
final class TaskPanel {

    interface StopListener { void onStop(); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static TextView text;
    private static LinearLayout pill;
    private static TextView fold;
    private static WindowManager wm;
    private static volatile boolean collapsed = false;
    private static volatile String lastFull = "", lastShort = "";
    private static StopListener stop;
    private static WindowManager.LayoutParams pillLp;
    /** Taps on the pill before this uptime are treated as Maya's own injected gesture, not the owner's. */
    private static volatile long ignoreTapsUntil;
    private static volatile int lifts;
    // v38-visible: what Maya is doing right now (every tap / type / launch), a pause banner, and background-work lines
    private static volatile String actionLine = "", noticeLine = "";
    private static final java.util.Map<String, String> BG = new java.util.LinkedHashMap<>();
    private static volatile boolean autoShown;
    private static volatile long actionAt, pillTouchAt = Long.MIN_VALUE / 4;
    private static volatile int gen;

    private TaskPanel() {}

    private static final StopListener STOP_ALL = () -> {
        AgentLoop al = AgentLoop.current;
        if (al != null) al.plan.cancel();
        PriyaJobs.cancel("");
    };

    /** v38-visible: the step Maya is doing right now (shown in the panel; panel appears for it when none is up). */
    static void action(String line) {
        final String l = line == null ? "" : line.trim();
        actionLine = l;
        actionAt = android.os.SystemClock.uptimeMillis();
        MAIN.post(() -> {
            try {
                if (text == null && !l.isEmpty()) { autoShown = true; stop = STOP_ALL; create(); }
                render();
            } catch (Throwable ignored) { }
        });
        if (!l.isEmpty()) MAIN.postDelayed(TaskPanel::autoHideIfIdle, 6000);
    }

    /** v38-visible: a banner line at the top (pause notice); null/empty removes it. */
    static void notice(String line) {
        final String l = line == null ? "" : line.trim();
        noticeLine = l;
        MAIN.post(() -> {
            try {
                if (text == null && !l.isEmpty()) { autoShown = true; if (stop == null) stop = STOP_ALL; create(); }
                render();
                if (l.isEmpty()) autoHideIfIdle();
            } catch (Throwable ignored) { }
        });
    }

    /** v38-visible: announce background-only work (Gemini REST, Termux, render) under a key (job id); null line removes it. */
    static void bg(String key, String line) {
        if (key == null) return;
        synchronized (BG) {
            if (line == null || line.trim().isEmpty()) BG.remove(key); else BG.put(key, line.trim());
        }
        final boolean any = !bgText().isEmpty();
        MAIN.post(() -> {
            try {
                if (text == null && any) { autoShown = true; if (stop == null) stop = STOP_ALL; create(); }
                render();
                if (!any) autoHideIfIdle();
            } catch (Throwable ignored) { }
        });
    }

    private static String bgText() {
        StringBuilder sb = new StringBuilder();
        synchronized (BG) { for (String v : BG.values()) sb.append(sb.length() == 0 ? "" : "\n").append(v); }
        return sb.toString();
    }

    /** Main thread: removes a panel that only came up for actions / notices once nothing is left to show. */
    private static void autoHideIfIdle() {
        if (!autoShown || text == null) return;
        boolean idleAction = actionLine.isEmpty() || android.os.SystemClock.uptimeMillis() - actionAt > 5500;
        if (idleAction && noticeLine.isEmpty() && bgText().isEmpty() && lastFull.isEmpty() && lastShort.isEmpty()) {
            actionLine = "";
            removeNow();
        }
    }

    /** v38-visible: true when a touch at (x,y)/time `at` was on the panel's own buttons (not Sachin using an app). */
    static boolean ownTouch(float x, float y, long at) {
        if (Math.abs(at - pillTouchAt) < 300) return true;
        try {
            LinearLayout p = pill;
            if (p == null || p.getWidth() == 0 || (x == 0 && y == 0)) return false;
            int[] loc = new int[2];
            p.getLocationOnScreen(loc);
            return x >= loc[0] && x <= loc[0] + p.getWidth() && y >= loc[1] && y <= loc[1] + p.getHeight();
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean collapsed() { return collapsed; }

    /** Shows (or refreshes) the panel. full = expanded text, small = one-line collapsed text. */
    static void show(final String full, final String small, final StopListener onStop) {
        lastFull = full == null ? "" : full;
        lastShort = small == null ? "" : small;
        gen++;
        MAIN.post(() -> {
            try {
                stop = onStop;
                autoShown = false;
                if (text == null) create();
                render();
            } catch (Throwable ignored) { }
        });
    }

    static void update(String full, String small) {
        lastFull = full == null ? "" : full;
        lastShort = small == null ? "" : small;
        MAIN.post(() -> { try { render(); } catch (Throwable ignored) { } });
    }

    /** Removes the panel after delayMs (0 = now). */
    static void hide(long delayMs) {
        final int g = gen;
        MAIN.postDelayed(() -> {
            if (g != gen) return; // v38-visible: a newer task panel was shown meanwhile — keep it
            lastFull = ""; lastShort = ""; actionLine = "";
            if (!noticeLine.isEmpty() || !bgText().isEmpty()) { // background work still running: keep its lines
                autoShown = true; stop = STOP_ALL;
                try { render(); } catch (Throwable ignored) { }
                return;
            }
            removeNow();
        }, Math.max(0, delayMs));
    }

    /** Main thread. */
    private static void removeNow() {
        try {
            if (wm != null) {
                if (text != null) wm.removeView(text);
                if (pill != null) wm.removeView(pill);
            }
        } catch (Throwable ignored) { }
        text = null; pill = null; fold = null; wm = null; stop = null; pillLp = null; lifts = 0; autoShown = false;
    }

    private static int dp(float v) {
        PriyaAccessibilityService a = PriyaAccessibilityService.get();
        if (a == null) return (int) v;
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics());
    }

    private static int statusBar(PriyaAccessibilityService a) {
        int id = a.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? a.getResources().getDimensionPixelSize(id) : dp(24);
    }

    private static GradientDrawable bg(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(14));
        return g;
    }

    private static void create() {
        PriyaAccessibilityService a = PriyaAccessibilityService.get();
        if (a == null) return;
        wm = (WindowManager) a.getSystemService(android.content.Context.WINDOW_SERVICE);
        if (wm == null) return;
        int top = statusBar(a) + dp(4);

        text = new TextView(a);
        text.setTextColor(Color.WHITE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        text.setLineSpacing(0, 1.1f);
        text.setPadding(dp(10), dp(6), dp(10), dp(6));
        text.setBackground(bg(0xCC1B1430));
        text.setMaxLines(9);
        WindowManager.LayoutParams tl = new WindowManager.LayoutParams(
                Math.min(a.screenW() - dp(104), dp(340)), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        tl.gravity = Gravity.TOP | Gravity.START;
        tl.x = dp(8);
        tl.y = top;
        tl.alpha = 0.92f;
        wm.addView(text, tl);

        pill = new LinearLayout(a);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setBackground(bg(0xE61B1430));
        pill.setPadding(dp(4), dp(2), dp(4), dp(2));
        fold = button(a, "▾");
        fold.setOnClickListener(v -> { if (android.os.SystemClock.uptimeMillis() < ignoreTapsUntil) return; collapsed = !collapsed; render(); });
        TextView stopBtn = button(a, "■ Stop");
        stopBtn.setTextColor(0xFFFF8A80);
        stopBtn.setOnClickListener(v -> {
            if (android.os.SystemClock.uptimeMillis() < ignoreTapsUntil) return; // Maya's own tap landed here
            StopListener s = stop;
            if (s != null) { try { s.onStop(); } catch (Throwable ignored) { } }
        });
        pill.setOnTouchListener((v, ev) -> { // v38-visible: Sachin's own tap on the panel is not "using another app"
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) pillTouchAt = ev.getEventTime();
            return false;
        });
        fold.setOnTouchListener((v, ev) -> { if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) pillTouchAt = ev.getEventTime(); return false; });
        stopBtn.setOnTouchListener((v, ev) -> { if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) pillTouchAt = ev.getEventTime(); return false; });
        pill.addView(fold);
        pill.addView(stopBtn);
        WindowManager.LayoutParams pl = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        pl.gravity = Gravity.TOP | Gravity.END;
        pl.x = dp(8);
        pl.y = top;
        wm.addView(pill, pl);
        pillLp = pl;
    }

    // ------------------------------------------------------------------ injected gestures pass through the pill

    /**
     * Called by PriyaAccessibilityService right before it dispatches a gesture. When the gesture touches the pill, the
     * pill is made NOT_TOUCHABLE for the gesture's duration (so the app below gets Maya's tap, e.g. a ⋮ menu at the top
     * right) and taps on it are ignored meanwhile. Returns true when the pill was lifted (then call afterGesture).
     */
    static boolean beforeGesture(GestureDescription g) {
        try {
            if (g == null || pill == null) return false;
            final RectF gb = new RectF();
            long dur = 0;
            boolean first = true;
            for (int i = 0; i < g.getStrokeCount(); i++) {
                GestureDescription.StrokeDescription st = g.getStroke(i);
                RectF r = new RectF();
                st.getPath().computeBounds(r, true);
                if (first) { gb.set(r); first = false; } else gb.union(r);
                dur = Math.max(dur, st.getStartTime() + st.getDuration());
            }
            if (first) return false;
            final long until = android.os.SystemClock.uptimeMillis() + dur + 450;
            if (Looper.myLooper() == Looper.getMainLooper()) return lift(gb, until);
            final boolean[] res = {false};
            final CountDownLatch l = new CountDownLatch(1);
            MAIN.post(() -> { try { res[0] = lift(gb, until); } catch (Throwable ignored) { } l.countDown(); });
            l.await(400, TimeUnit.MILLISECONDS);
            return res[0];
        } catch (Throwable t) {
            return false;
        }
    }

    /** Main thread. */
    private static boolean lift(RectF gb, long until) {
        if (pill == null || wm == null || pillLp == null || pill.getWidth() == 0) return false;
        int[] at = new int[2];
        pill.getLocationOnScreen(at);
        RectF pr = new RectF(at[0] - 4, at[1] - 4, at[0] + pill.getWidth() + 4, at[1] + pill.getHeight() + 4);
        if (!pr.intersects(gb.left - 1, gb.top - 1, gb.right + 1, gb.bottom + 1)) return false;
        ignoreTapsUntil = Math.max(ignoreTapsUntil, until);
        lifts++;
        if ((pillLp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0) {
            pillLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            wm.updateViewLayout(pill, pillLp);
        }
        return true;
    }

    /** Restores the pill's touch after a lifted gesture (delayMs lets a non-blocking dispatch finish first). */
    static void afterGesture(long delayMs) {
        MAIN.postDelayed(() -> {
            try {
                if (--lifts > 0) return;
                lifts = 0;
                if (pill != null && wm != null && pillLp != null && (pillLp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) {
                    pillLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                    wm.updateViewLayout(pill, pillLp);
                }
            } catch (Throwable ignored) { }
        }, Math.max(0, delayMs));
    }

    private static TextView button(android.content.Context c, String label) {
        TextView b = new TextView(c);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setGravity(Gravity.CENTER);
        return b;
    }

    private static void render() {
        if (text == null) return;
        StringBuilder sb = new StringBuilder(); // v38-visible: notice + plan + current action + background lines
        if (!noticeLine.isEmpty()) sb.append(noticeLine);
        String main = collapsed ? lastShort : lastFull;
        if (!main.isEmpty()) sb.append(sb.length() > 0 ? "\n" : "").append(main);
        if (!actionLine.isEmpty() && !collapsed) sb.append(sb.length() > 0 ? "\n" : "").append("👆 ").append(actionLine);
        String b = bgText();
        if (!b.isEmpty() && !collapsed) sb.append(sb.length() > 0 ? "\n" : "").append(b);
        else if (!b.isEmpty() && main.isEmpty()) sb.append(sb.length() > 0 ? "\n" : "").append(b.split("\n")[0]);
        text.setText(sb.toString());
        text.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);
        if (fold != null) fold.setText(collapsed ? "▸" : "▾");
    }
}
