package com.priya.ai;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/** Schedules screen (v37-sched: self-check with Fix buttons, per-schedule status + run log, alarm test, LEARN row) and an audio file picker for faceless video. */
public class BrainActivity extends Activity {

    private static final int REQ_AUDIO = 41;
    private LinearLayout list;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if ("pick_audio".equals(getIntent().getStringExtra("page"))) {
            openPicker();
            return;
        }
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (16 * getResources().getDisplayMetrics().density);
        list.setPadding(p, p, p, p);
        sv.addView(list);
        setContentView(sv);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        if (list == null) return;
        // v37-sched: Sachin is looking at the results now (Maya won't repeat them) + re-arm everything (force-stop wipes alarms)
        try { new ScheduleLog(getFilesDir()).markAllSeen(); } catch (Throwable ignored) { }
        try { ScheduleHealth.onAppOpen(this); } catch (Throwable ignored) { }
        render();
        // re-render once the background re-arm has updated next/missed states
        list.postDelayed(() -> { if (!isFinishing() && list != null) render(); }, 1500);
    }

    private void openPicker() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*");
            startActivityForResult(i, REQ_AUDIO);
        } catch (Exception e) {
            try {
                startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("audio/*"), REQ_AUDIO);
            } catch (Exception e2) {
                note("[SYSTEM NOTE] Audio picker nahi khula. Sachin se list_recent_audio wali file chunwao.");
                finish();
            }
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_AUDIO) return;
        final Uri uri = (res == RESULT_OK && data != null) ? data.getData() : null;
        if (uri == null) {
            note("[SYSTEM NOTE] Sachin ne koi audio file nahi chuni (picker band kiya).");
            if (list == null) finish();
            return;
        }
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            String msg;
            try {
                String path = Studio.importPicked(app, uri);
                msg = "[SYSTEM NOTE] Sachin ne audio chuni, path: " + path + " — make_faceless_video mein audio_path yahi do.";
            } catch (Exception e) {
                msg = "[SYSTEM NOTE] Chuni hui audio copy nahi ho payi: " + e.getMessage();
            }
            note(msg);
            final String m = msg;
            runOnUiThread(() -> Toast.makeText(app, m.contains("path:") ? "Audio mil gayi" : "Audio copy fail", Toast.LENGTH_SHORT).show());
        }).start();
        if (list == null) finish();
    }

    private static void note(String s) {
        PriyaJobs.LiveSink l = PriyaJobs.live;
        if (l != null) try { l.note(s); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ v37-sched: Schedules screen

    private static final int REQ_PERM = 42;

    private TextView label(String t, float sp, int color, boolean bold) {
        TextView v = Ui.text(this, t, sp, color, bold);
        v.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
        return v;
    }

    private LinearLayout buttonRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, Ui.dp(this, 6), 0, 0);
        return row;
    }

    private static int statusColor(String st) {
        if ("DONE".equals(st) || "active".equals(st)) return Ui.GOOD;
        if ("FAILED".equals(st) || "MISSED".equals(st) || "missed".equals(st)) return Ui.BAD;
        return Ui.SUB;
    }

    /** Self-check: what stops schedules on this phone, each with a Fix button. */
    private void renderHealth() {
        java.util.List<ScheduleHealth.Issue> issues;
        try { issues = ScheduleHealth.check(this); } catch (Throwable t) { issues = new java.util.ArrayList<>(); }
        LinearLayout card = Ui.card(this);
        if (issues.isEmpty()) {
            card.addView(label("✅ Self-check: sab theek — schedules time par chalenge.", 14, Ui.GOOD, true));
            list.addView(card);
            return;
        }
        card.addView(label("⚠️ Self-check: " + issues.size() + " cheez schedules ko rok sakti hai", 15, Ui.BAD, true));
        for (final ScheduleHealth.Issue is : issues) {
            card.addView(label((is.critical ? "• " : "◦ ") + is.title, 14, is.critical ? Ui.BAD : Ui.TEXT, true));
            card.addView(label(is.detail, 12, Ui.SUB, false));
            if (is.fix == null && is.perm == null) continue;
            Button fix = Ui.button(this, "Fix", Ui.ACCENT, Ui.BG);
            fix.setOnClickListener(v -> {
                try {
                    if (is.perm != null && android.os.Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{is.perm}, REQ_PERM);
                    else startActivity(new Intent(is.fix).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable t) {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Throwable ignored) { }
                    Toast.makeText(this, "Settings > Apps > Maya AI mein khud on karo: " + is.title, Toast.LENGTH_LONG).show();
                }
            });
            LinearLayout row = buttonRow();
            row.addView(fix);
            card.addView(row);
        }
        list.addView(card);
    }

    private void addRunLog(LinearLayout card, String id) {
        java.util.List<ScheduleLog.Run> runs = new ScheduleLog(getFilesDir()).runs(id, 5);
        if (runs.isEmpty()) { card.addView(label("Abhi tak koi run nahi.", 12, Ui.SUB, false)); return; }
        card.addView(label("Pichhle " + runs.size() + " run:", 12, Ui.SUB, true));
        for (ScheduleLog.Run r : runs) {
            String late = r.lateMs > 2 * 60 * 1000L ? " (" + (r.lateMs / 60000L) + " min late)" : "";
            String body = r.error.isEmpty() ? r.result : r.error;
            card.addView(label("• " + ScheduleMath.fmt(r.at) + " " + r.status + " [" + r.trigger + "]" + late
                    + (body.isEmpty() ? "" : " — " + GeminiRest.clip(body, 160)), 12, statusColor(r.status), false));
        }
    }

    private void renderSchedule(final JSONObject s) {
        final String id = s.optString("id");
        final String st = s.optString("status");
        LinearLayout card = Ui.card(this);
        card.addView(label(GeminiRest.clip(s.optString("task"), 160), 15, Ui.TEXT, true));
        card.addView(label(id + " · " + ScheduleMath.when(Scheduler.spec(s)) + " IST", 12, Ui.SUB, false));
        card.addView(label("Status: " + st, 13, statusColor(st), true));
        long next = s.optLong("next", -1);
        card.addView(label("Agla run: " + ("active".equals(st) && next > 0 ? ScheduleMath.fmt(next) : "—"), 13, Ui.TEXT, false));
        ScheduleLog.Run last = new ScheduleLog(getFilesDir()).last(id);
        if (last != null) {
            card.addView(label("Pichhla run: " + ScheduleMath.fmt(last.at) + " — " + last.status, 13, statusColor(last.status), false));
            if (!last.error.isEmpty()) card.addView(label("Error: " + GeminiRest.clip(last.error, 240), 12, Ui.BAD, false));
        } else if (s.optLong("lastRun", 0) > 0) {
            card.addView(label("Pichhla run: " + ScheduleMath.fmt(s.optLong("lastRun")) + " — " + GeminiRest.clip(s.optString("lastResult"), 160), 13, Ui.TEXT, false));
        } else {
            card.addView(label("Pichhla run: —", 13, Ui.SUB, false));
        }
        addRunLog(card, id);
        LinearLayout row = buttonRow();
        row.addView(btn("Abhi chalao", () -> {
            String r = Scheduler.runNow(this, id);
            return r.startsWith("JOB_STARTED") ? "Chal raha hai — result notification aur yahan log mein aayega." : r;
        }));
        row.addView(btn("Alarm test (1 min)", () -> Scheduler.testAlarm(this, id)));
        card.addView(row);
        LinearLayout row2 = buttonRow();
        final boolean active = "active".equals(st);
        if (active || "paused".equals(st) || "missed".equals(st)) {
            row2.addView(btn(active ? "Pause" : "Resume", () -> Scheduler.setStatus(this, id, active ? "paused" : "active")));
            card.addView(row2);
        }
        list.addView(card);
    }

    private void renderLearn() {
        LinearLayout card = Ui.card(this);
        boolean on = Prefs.aiLearn(this);
        card.addView(label("📚 Roz AI tools seekhna (LEARN)", 15, Ui.TEXT, true));
        card.addView(label("Status: " + (on ? "ON — roz " + ScheduleMath.hm(Prefs.aiLearnHour(this), Prefs.aiLearnMinute(this)) + " IST" : "OFF"),
                13, on ? Ui.GOOD : Ui.SUB, true));
        card.addView(label("Agla run: " + (on ? ScheduleMath.fmt(AiTools.nextLearning(this)) : "—"), 13, Ui.TEXT, false));
        long last = Prefs.aiLearnLast(this);
        card.addView(label("Pichhli kamyab seekh: " + (last > 0 ? ScheduleMath.fmt(last) : "—"), 13, Ui.TEXT, false));
        ScheduleLog.Run lr = new ScheduleLog(getFilesDir()).last(ScheduleJobService.LEARN_ID);
        if (lr != null && !lr.error.isEmpty()) card.addView(label("Error: " + GeminiRest.clip(lr.error, 240), 12, Ui.BAD, false));
        addRunLog(card, ScheduleJobService.LEARN_ID);
        LinearLayout row = buttonRow();
        row.addView(btn("Abhi seekho", () -> {
            TaskRunnerService.runLearning(this, true);
            return "Maya abhi naye AI tools seekh rahi hai — result notification mein aayega.";
        }));
        row.addView(btn(on ? "Pause" : "Resume", () -> {
            Prefs.setAiLearn(this, !on);
            AiTools.armLearning(this);
            return on ? "Roz seekhna band." : "Roz seekhna chalu.";
        }));
        card.addView(row);
        list.addView(card);
    }

    private void render() {
        list.removeAllViews();
        list.setBackgroundColor(Ui.BG);
        list.addView(label("Maya — Scheduled tasks", 20, Ui.TEXT, true));
        list.addView(label("Sab time IST (India) mein.", 12, Ui.SUB, false));
        renderHealth();
        JSONArray a = Scheduler.load(this);
        int shown = 0;
        for (int i = 0; i < a.length(); i++) {
            final JSONObject s = a.optJSONObject(i);
            if (s == null || "cancelled".equals(s.optString("status"))) continue;
            shown++;
            renderSchedule(s);
        }
        if (shown == 0) list.addView(label("Koi schedule nahi. Maya se bolo: 'roz subah 9 baje ... karna'.", 14, Ui.SUB, false));
        renderLearn();
        Button pick = Ui.button(this, "Audio file chuno (faceless video)", Ui.CARD, Ui.TEXT);
        pick.setOnClickListener(v -> openPicker());
        list.addView(pick, Ui.matchWrap(this, 8));
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_PERM && list != null) render();
    }

    private interface Act { String go(); }

    private Button btn(String label, final Act a) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> {
            String r;
            try { r = a.go(); } catch (Exception e) { r = "Error: " + e.getMessage(); }
            Toast.makeText(this, GeminiRest.clip(r, 160), Toast.LENGTH_LONG).show();
            render();
        });
        return b;
    }
}
