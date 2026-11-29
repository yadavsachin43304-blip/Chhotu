package com.priya.ai;

import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * v37-agent: small always-on-top task panel while a planned job runs: plan, ✓ done steps, ▶ current step, Stop.
 * Added through the accessibility service as TYPE_ACCESSIBILITY_OVERLAY (no extra permission).
 * Two windows so the apps Maya drives keep getting taps:
 *  - text window: FLAG_NOT_TOUCHABLE (every touch / injected gesture passes through to the app below);
 *  - button pill (top-right, small): ▾/▸ collapse + ■ Stop, FLAG_NOT_TOUCH_MODAL so touches outside it pass through.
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

    private TaskPanel() {}

    static boolean collapsed() { return collapsed; }

    /** Shows (or refreshes) the panel. full = expanded text, small = one-line collapsed text. */
    static void show(final String full, final String small, final StopListener onStop) {
        lastFull = full == null ? "" : full;
        lastShort = small == null ? "" : small;
        MAIN.post(() -> {
            try {
                stop = onStop;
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
        MAIN.postDelayed(() -> {
            try {
                if (wm != null) {
                    if (text != null) wm.removeView(text);
                    if (pill != null) wm.removeView(pill);
                }
            } catch (Throwable ignored) { }
            text = null; pill = null; fold = null; wm = null; stop = null;
        }, Math.max(0, delayMs));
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
        fold.setOnClickListener(v -> { collapsed = !collapsed; render(); });
        TextView stopBtn = button(a, "■ Stop");
        stopBtn.setTextColor(0xFFFF8A80);
        stopBtn.setOnClickListener(v -> {
            StopListener s = stop;
            if (s != null) { try { s.onStop(); } catch (Throwable ignored) { } }
        });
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
        text.setText(collapsed ? lastShort : lastFull);
        text.setVisibility(lastFull.isEmpty() && lastShort.isEmpty() ? View.GONE : View.VISIBLE);
        if (fold != null) fold.setText(collapsed ? "▸" : "▾");
    }
}
