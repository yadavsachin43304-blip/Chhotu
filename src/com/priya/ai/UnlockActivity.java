package com.priya.ai;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * v37-sched: shown over the lock screen when a scheduled task needs to drive the phone (accessibility steps cannot
 * run on a locked screen). Turns the screen on and asks Sachin to unlock; "Abhi nahi" lets the run continue
 * without phone steps. Opened through a full-screen-intent notification (and directly when overlay is allowed).
 */
public class UnlockActivity extends Activity {

    static final String ALERT_CHANNEL = "maya_sched_alert";
    private static final int NOTIF = 0x5CA1;

    static void ensureAlertChannel(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(ALERT_CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(ALERT_CHANNEL, "Maya — scheduled task alert (unlock)", NotificationManager.IMPORTANCE_HIGH);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
    }

    static void prompt(Context c, String task) {
        Intent i = new Intent(c, UnlockActivity.class).putExtra("task", task)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            ensureAlertChannel(c);
            PendingIntent fs = PendingIntent.getActivity(c, NOTIF, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification n = new Notification.Builder(c, ALERT_CHANNEL)
                    .setContentTitle("⏰ Maya ko phone chahiye — unlock karo")
                    .setContentText("Scheduled kaam: " + GeminiRest.clip(task, 90))
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setFullScreenIntent(fs, true)
                    .setContentIntent(fs)
                    .setAutoCancel(true)
                    .build();
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF, n);
        } catch (Throwable ignored) { }
        // apps with "Display over other apps" may start activities from the background
        try { if (Settings.canDrawOverlays(c)) c.startActivity(i); } catch (Throwable ignored) { }
    }

    static void clear(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF);
        } catch (Throwable ignored) { }
        Activity a = current;
        if (a != null) a.runOnUiThread(a::finish);
    }

    private static volatile UnlockActivity current;

    @SuppressWarnings("deprecation")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = this;
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setBackgroundColor(0xFF101418);
        int p = (int) (24 * getResources().getDisplayMetrics().density);
        l.setPadding(p, p, p, p);
        TextView t = new TextView(this);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(20);
        t.setGravity(Gravity.CENTER);
        t.setText("⏰ Scheduled kaam ka time ho gaya\n\n\"" + GeminiRest.clip(getIntent().getStringExtra("task"), 160)
                + "\"\n\nIs kaam mein phone chalana hai — unlock karo, Maya khud kar degi.");
        l.addView(t);
        Button u = new Button(this);
        u.setText("Unlock karo");
        u.setOnClickListener(v -> dismissKeyguard());
        l.addView(u);
        Button n = new Button(this);
        n.setText("Abhi nahi (bina phone ke karo)");
        n.setOnClickListener(v -> { ScheduleRun.unlockSkipped = true; finish(); });
        l.addView(n);
        setContentView(l);
        dismissKeyguard();
    }

    private void dismissKeyguard() {
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        if (km == null) return;
        try {
            km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override public void onDismissSucceeded() { finish(); }
            });
        } catch (Throwable ignored) { }
    }

    @Override protected void onDestroy() {
        if (current == this) current = null;
        super.onDestroy();
    }
}
