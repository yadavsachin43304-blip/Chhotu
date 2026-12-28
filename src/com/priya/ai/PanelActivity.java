package com.priya.ai;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One activity for the menu pages: permissions, api, memory, settings. */
public class PanelActivity extends Activity {

    private static final int REQ_PERMS = 21;

    private String page = "permissions";
    private LinearLayout content;
    private boolean rendered = false;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String p = getIntent().getStringExtra("page");
        if (p != null) page = p;
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        TextView back = Ui.text(this, "←", 26, Ui.TEXT, true);
        back.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 4));
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        bar.addView(Ui.text(this, titleFor(page), 20, Ui.TEXT, true));
        root.addView(bar);

        ScrollView sv = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 16);
        content.setPadding(pad, Ui.dp(this, 4), pad, pad * 2);
        sv.addView(content);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        PriyaBus.appVisible = true;
        if (!rendered || "permissions".equals(page)) {
            render();
            rendered = true;
        }
    }

    private static String titleFor(String p) {
        switch (p) {
            case "api": return "API (Gemini)";
            case "memory": return "Memory (30 MB)";
            case "settings": return "Settings";
            case "skills": return "Skills";
            case "selfup": return "Self-upgrade";
            default: return "Permissions";
        }
    }

    private void render() {
        content.removeAllViews();
        switch (page) {
            case "api": renderApi(); break;
            case "memory": renderMemory(); break;
            case "settings": renderSettings(); break;
            case "skills": renderSkills(); break;
            case "selfup": renderSelfUp(); break;
            default: renderPermissions(); break;
        }
    }

    @Override protected void onPause() {
        super.onPause();
        PriyaBus.appVisible = false;
    }

    private String aiLearnInfo() {
        long last = Prefs.aiLearnLast(this);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d MMM, HH:mm", new Locale("en", "IN"));
        f.setTimeZone(AiTools.IST);
        return (Prefs.aiLearn(this) ? "Roz " + String.format(Locale.ROOT, "%02d:%02d", Prefs.aiLearnHour(this), Prefs.aiLearnMinute(this)) + " baje (India time)" : "Band hai")
                + " • Pichhli baar seekha: " + (last > 0 ? f.format(new java.util.Date(last)) : "abhi tak nahi");
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void start(Intent i) {
        try {
            startActivity(i);
        } catch (Exception e) {
            toast("Ye screen is phone par nahi khul paayi.");
        }
    }

    // ================================================================== self-upgrade

    private void renderSelfUp() {
        TextView intro = Ui.text(this,
                "Maya Termux mein apna source badal kar, naya APK bana kar khud ko update kar sakti hai. Bolo: \"Maya, apne aap ko upgrade karo — ...\". "
                        + "Har badlav se pehle backup banta hai, install se pehle aapki 'haan' zaroori hai, aur kuch bigde to rollback hota hai. "
                        + "Safety files (delete-block, voice lock, installer) Maya khud nahi badal sakti.", 13, Ui.SUB, false);
        intro.setPadding(0, 0, 0, Ui.dp(this, 10));
        content.addView(intro);

        LinearLayout c1 = Ui.card(this);
        c1.addView(Ui.text(this, "Source folder (Termux home mein)", 16, Ui.TEXT, true));
        final EditText dir = new EditText(this);
        dir.setText(Prefs.selfSrcDir(this));
        dir.setHint("PriyaAI");
        dir.setHintTextColor(Ui.SUB);
        dir.setTextColor(Ui.TEXT);
        dir.setSingleLine(true);
        c1.addView(dir, Ui.matchWrap(this, 4));
        Button sv = Ui.button(this, "Save", Ui.LINE, Ui.TEXT);
        sv.setOnClickListener(v -> {
            String d = dir.getText().toString().trim();
            if (!d.matches("[A-Za-z0-9._-]+")) { toast("Sirf folder ka naam (jaise PriyaAI)."); return; }
            Prefs.setSelfSrcDir(this, d);
            toast("Save ✓  ~/" + d);
        });
        c1.addView(sv, Ui.matchWrap(this, 6));
        content.addView(c1);

        LinearLayout c2 = Ui.card(this);
        c2.addView(Ui.text(this, "Taiyaari check", 16, Ui.TEXT, true));
        final TextView st = Ui.text(this, "Check dabao — Termux se source, tools aur backup dekhi jayegi.", 12.5f, Ui.SUB, false);
        st.setPadding(0, Ui.dp(this, 4), 0, 0);
        c2.addView(st);
        final Button chk = Ui.button(this, "🔧  Check karo", Ui.ACCENT, 0xFF06202A);
        chk.setOnClickListener(v -> {
            chk.setEnabled(false);
            st.setText("Termux se pooch rahi hoon…");
            new Thread(() -> {
                final String r = SelfUpdate.status(this);
                ui.post(() -> { st.setText(r); chk.setEnabled(true); });
            }).start();
        });
        c2.addView(chk, Ui.matchWrap(this, 10));
        content.addView(c2);

        LinearLayout c3 = Ui.card(this);
        c3.addView(Ui.text(this, "Pehli baar setup (Termux mein)", 16, Ui.TEXT, true));
        TextView steps = Ui.text(this,
                "1) cd ~ && unzip -o /sdcard/Download/PriyaAI-v35.zip   (folder ka naam PriyaAI)\n"
                        + "2) cd ~/PriyaAI && bash selfup.sh guard-reset   (ek baar: safety files lock)\n"
                        + "3) pkg install -y openjdk-21 aapt2 apksigner d8 zip python\n"
                        + "4) Menu > Permissions: 'Termux commands' aur 'Install unknown apps' allow.\n"
                        + "5) Termux: mkdir -p ~/.termux && echo 'allow-external-apps=true' >> ~/.termux/termux.properties && termux-reload-settings",
                12.5f, Ui.SUB, false);
        steps.setPadding(0, Ui.dp(this, 4), 0, 0);
        steps.setTextIsSelectable(true);
        c3.addView(steps);
        content.addView(c3);

        LinearLayout c4 = Ui.card(this);
        c4.addView(Ui.text(this, "Kuch bigad jaye to", 16, Ui.TEXT, true));
        TextView rb = Ui.text(this,
                "Maya se bolo: \"pichla version wapas lao\" (rollback).\n"
                        + "Ya khud Termux mein:  cd ~/PriyaAI && bash selfup.sh rollback && termux-open PriyaAI.apk\n"
                        + "Backups: ~/PriyaSelf/backups  |  Build log: ~/PriyaSelf/log/build.log",
                12.5f, Ui.SUB, false);
        rb.setPadding(0, Ui.dp(this, 4), 0, 0);
        rb.setTextIsSelectable(true);
        c4.addView(rb);
        content.addView(c4);
    }

    // ================================================================== permissions

    private boolean has(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean accessibilityOn(Context c) {
        if (PriyaAccessibilityService.get() != null) return true;
        String s = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return s != null && s.contains(c.getPackageName() + "/");
    }

    private void permCard(String title, String desc, boolean ok, String btnLabel, View.OnClickListener l) {
        LinearLayout c = Ui.card(this);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(this, title, 16, Ui.TEXT, true);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(Ui.text(this, ok ? "✓ Allowed" : "✗ Off", 13, ok ? Ui.GOOD : Ui.BAD, true));
        c.addView(head);
        TextView d = Ui.text(this, desc, 12.5f, Ui.SUB, false);
        d.setPadding(0, Ui.dp(this, 4), 0, 0);
        c.addView(d);
        if (!ok && btnLabel != null && l != null) {
            Button b = Ui.button(this, btnLabel, Ui.ACCENT, 0xFF06202A);
            c.addView(b, Ui.matchWrap(this, 10));
            b.setOnClickListener(l);
        }
        content.addView(c);
    }

    private void renderPermissions() {
        TextView intro = Ui.text(this,
                "Maya ko poori tarah kaam karne ke liye ye saari permissions chahiye. Har card par status dikh raha hai.",
                13, Ui.SUB, false);
        intro.setPadding(0, 0, 0, Ui.dp(this, 10));
        content.addView(intro);

        Button all = Ui.button(this, "Saari runtime permissions ek saath do", Ui.ACCENT, 0xFF06202A);
        all.setOnClickListener(v -> {
            List<String> need = new ArrayList<>();
            String[] all1 = {Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS,
                    Manifest.permission.CALL_PHONE};
            for (String p : all1) if (!has(p)) need.add(p);
            if (Build.VERSION.SDK_INT >= 33 && !has("android.permission.POST_NOTIFICATIONS")) {
                need.add("android.permission.POST_NOTIFICATIONS");
            }
            String audioPerm = Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_AUDIO"
                    : Manifest.permission.READ_EXTERNAL_STORAGE;
            if (!has(audioPerm)) need.add(audioPerm);
            if (Build.VERSION.SDK_INT >= 33) {   // v37-video: scene images + CapCut export check
                if (!has("android.permission.READ_MEDIA_IMAGES")) need.add("android.permission.READ_MEDIA_IMAGES");
                if (!has("android.permission.READ_MEDIA_VIDEO")) need.add("android.permission.READ_MEDIA_VIDEO");
            }
            if (TermuxBridge.installed(this) && !has(TermuxBridge.PERM)) need.add(TermuxBridge.PERM);
            if (need.isEmpty()) toast("Saari runtime permissions pehle se allowed hain.");
            else requestPermissions(need.toArray(new String[0]), REQ_PERMS);
        });
        content.addView(all, Ui.matchWrap(this, 0));
        Button appInfo = Ui.button(this, "App settings kholo (Allow restricted settings ke liye)", Ui.CARD, Ui.TEXT);
        appInfo.setOnClickListener(v -> start(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()))));
        content.addView(appInfo, Ui.matchWrap(this, 8));
        View gap = new View(this);
        content.addView(gap, new LinearLayout.LayoutParams(1, Ui.dp(this, 14)));

        permCard("Microphone", "Maya ki awaaz sunne ke liye (RECORD_AUDIO).",
                has(Manifest.permission.RECORD_AUDIO), "Allow karo",
                v -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMS));

        if (Build.VERSION.SDK_INT >= 33) {
            permCard("Notifications", "Background listening ka notification (aur Stop button) dikhane ke liye.",
                    has("android.permission.POST_NOTIFICATIONS"), "Allow karo",
                    v -> requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_PERMS));
        }

        final String audioP = Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_AUDIO"
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        permCard("Music & audio files", "Studio / faceless video ke liye phone ki audio files padhna ("
                        + (Build.VERSION.SDK_INT >= 33 ? "READ_MEDIA_AUDIO" : "READ_EXTERNAL_STORAGE") + ").",
                has(audioP), "Allow karo",
                v -> requestPermissions(new String[]{audioP}, REQ_PERMS));

        if (Build.VERSION.SDK_INT >= 33) {   // v37-video
            final String[] mediaP = {"android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO"};
            permCard("Photos & videos", "Video editor ke liye: AI apps ki save ki hui scene images dhoondhna aur CapCut ka export check karna (READ_MEDIA_IMAGES / VIDEO).",
                    has(mediaP[0]) && has(mediaP[1]), "Allow karo",
                    v -> requestPermissions(mediaP, REQ_PERMS));
        }

        if (Build.VERSION.SDK_INT >= 31) {
            android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(Context.ALARM_SERVICE);
            boolean exact = am != null && am.canScheduleExactAlarms();
            permCard("Alarms & reminders", "Schedules aur reminders theek time par chalane ke liye (exact alarm).",
                    exact, "Alarms & reminders kholo",
                    v -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) {
                            start(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:" + getPackageName())));
                        }
                    });
        }

        permCard("Accessibility Service",
                "Phone control: app kholna, tap, type, scroll, drag, CapCut editing, screen dekhna, YouTube par gana chalana.\n"
                        + "Update ke baad screenshot (look_at_screen) ke liye ise ek baar OFF karke phir ON karo.\n"
                        + "Android 13+ par agar switch grey ho to: App settings > ⋮ (teen dot) > 'Allow restricted settings', phir yahan wapas aao.",
                accessibilityOn(this), "Accessibility settings kholo",
                v -> start(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        permCard("Display over other apps",
                "Background se apps/YouTube kholne ke liye zaroori (Android background-launch rule).",
                Settings.canDrawOverlays(this), "Allow karo",
                v -> start(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()))));

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        permCard("Battery: Unrestricted",
                "Always-listening ke dauran Android Maya ko band na kare.",
                pm.isIgnoringBatteryOptimizations(getPackageName()), "Allow karo",
                v -> start(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName()))));

        if (Build.VERSION.SDK_INT >= 26) {
            permCard("Install unknown apps (self-upgrade)",
                    "Maya apna naya version (jo Termux mein bana) install kar sake — sirf aapki 'haan' ke baad. Termux ka 'Termux commands' permission bhi upar ke 'Saari runtime permissions' se do.",
                    SelfUpdate.canInstall(this), "Allow karo",
                    v -> start(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))));
        }

        permCard("Contacts", "'Mummy ko call lagao' jaise commands mein naam dhundhne ke liye (READ_CONTACTS).",
                has(Manifest.permission.READ_CONTACTS), "Allow karo",
                v -> requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_PERMS));

        permCard("Phone calls", "Call seedha laga dene ke liye (CALL_PHONE). Maya call se pehle aapse confirm karegi.",
                has(Manifest.permission.CALL_PHONE), "Allow karo",
                v -> requestPermissions(new String[]{Manifest.permission.CALL_PHONE}, REQ_PERMS));

        boolean termux = TermuxBridge.installed(this);
        permCard("Termux commands (Coding)",
                termux ? "Maya Termux mein code likh kar chala sake (RUN_COMMAND). Termux mein ek baar ye bhi chalana:\n"
                        + "mkdir -p ~/.termux && echo \"allow-external-apps=true\" >> ~/.termux/termux.properties && termux-reload-settings\n"
                        + "termux-setup-storage\npkg install -y python nodejs git clang"
                        : "Coding ke liye Termux chahiye — F-Droid se install karo (Play Store wala purana hai). Install ke baad yahan wapas aakar Allow karo.",
                termux && has(TermuxBridge.PERM), termux ? "Allow karo" : "Termux download (F-Droid)",
                v -> {
                    if (TermuxBridge.installed(this)) requestPermissions(new String[]{TermuxBridge.PERM}, REQ_PERMS);
                    else start(new Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/")));
                });

        permCard("Install-time permissions",
                "Ye install ke saath apne aap mil jaati hain:\n"
                        + "• INTERNET  • ACCESS_NETWORK_STATE\n"
                        + "• FOREGROUND_SERVICE  • FOREGROUND_SERVICE_MICROPHONE\n"
                        + "• MODIFY_AUDIO_SETTINGS (echo-cancel / speaker routing)\n"
                        + "• WAKE_LOCK (background listening)",
                true, null, null);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_PERMS && "permissions".equals(page)) render();
    }

    // ================================================================== API

    private TextView[] voiceChips;
    private String chosenVoice;

    private TextView chip(String label, boolean selected) {
        TextView t = Ui.text(this, label, 13, selected ? 0xFF06202A : Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        int p = Ui.dp(this, 10);
        t.setPadding(p, Ui.dp(this, 8), p, Ui.dp(this, 8));
        t.setBackground(selected ? Ui.round(this, Ui.ACCENT, 20) : Ui.roundStroke(this, Ui.CARD, Ui.LINE, 20));
        return t;
    }

    private void styleChip(TextView t, boolean selected) {
        t.setTextColor(selected ? 0xFF06202A : Ui.TEXT);
        t.setBackground(selected ? Ui.round(this, Ui.ACCENT, 20) : Ui.roundStroke(this, Ui.CARD, Ui.LINE, 20));
    }

    private void renderApi() {
        LinearLayout c1 = Ui.card(this);
        c1.addView(Ui.text(this, "Gemini API key", 16, Ui.TEXT, true));
        TextView h = Ui.text(this, "Key sirf is phone mein save hoti hai. Google AI Studio se free key milti hai.", 12.5f, Ui.SUB, false);
        h.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
        c1.addView(h);
        final EditText key = new EditText(this);
        key.setText(Prefs.apiKey(this));
        key.setHint("AIza…");
        key.setHintTextColor(Ui.SUB);
        key.setTextColor(Ui.TEXT);
        key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        c1.addView(key, Ui.matchWrap(this, 0));
        LinearLayout kr = new LinearLayout(this);
        kr.setOrientation(LinearLayout.HORIZONTAL);
        Button show = Ui.button(this, "Show / Hide", Ui.CARD, Ui.TEXT);
        show.setOnClickListener(v -> {
            boolean hidden = (key.getInputType() & InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0;
            key.setInputType(InputType.TYPE_CLASS_TEXT | (hidden
                    ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            key.setSelection(key.getText().length());
        });
        Button get = Ui.button(this, "Key banao ↗", Ui.CARD, Ui.ACCENT);
        get.setOnClickListener(v -> start(new Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))));
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l1.setMargins(0, Ui.dp(this, 6), Ui.dp(this, 6), 0);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l2.setMargins(0, Ui.dp(this, 6), 0, 0);
        kr.addView(show, l1);
        kr.addView(get, l2);
        c1.addView(kr);
        content.addView(c1);

        LinearLayout c2 = Ui.card(this);
        c2.addView(Ui.text(this, "Gemini Live model", 16, Ui.TEXT, true));
        TextView mh = Ui.text(this, "Agar ye model na chale to Maya khud agla model try karti hai.", 12.5f, Ui.SUB, false);
        mh.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
        c2.addView(mh);
        final EditText model = new EditText(this);
        model.setText(Prefs.model(this));
        model.setTextColor(Ui.TEXT);
        model.setSingleLine(true);
        c2.addView(model, Ui.matchWrap(this, 0));
        for (final String m : Prefs.MODELS) {
            TextView ch = chip(m, false);
            ch.setOnClickListener(v -> model.setText(m));
            c2.addView(ch, Ui.matchWrap(this, 6));
        }
        content.addView(c2);

        LinearLayout c3 = Ui.card(this);
        c3.addView(Ui.text(this, "Maya ki awaaz (female voice)", 16, Ui.TEXT, true));
        chosenVoice = Prefs.VOICE;
        TextView vh = Ui.text(this, "Ek hi pakki female awaaz: " + Prefs.VOICE
                + ". Har connection / reconnect par yahi awaaz rehti hai, kabhi nahi badalti.", 12.5f, Ui.SUB, false);
        vh.setPadding(0, Ui.dp(this, 4), 0, 0);
        c3.addView(vh);
        content.addView(c3);

        Button save = Ui.button(this, "Save karo", Ui.ACCENT, 0xFF06202A);
        save.setOnClickListener(v -> {
            Prefs.setApiKey(this, key.getText().toString());
            String m = model.getText().toString().trim();
            Prefs.setModel(this, m.isEmpty() ? Prefs.MODELS[0] : m);
            Prefs.setVoice(this, chosenVoice);
            toast("Save ho gaya ✓");
        });
        content.addView(save, Ui.matchWrap(this, 2));

        final TextView result = Ui.text(this, "", 13, Ui.SUB, false);
        Button test = Ui.button(this, "Connection test karo", Ui.CARD, Ui.TEXT);
        test.setOnClickListener(v -> {
            String k = key.getText().toString().trim();
            String m = model.getText().toString().trim();
            if (k.isEmpty()) { result.setTextColor(Ui.BAD); result.setText("Pehle key daalo."); return; }
            testConnection(k, m.isEmpty() ? Prefs.MODELS[0] : m, chosenVoice, result);
        });
        content.addView(test, Ui.matchWrap(this, 8));
        result.setPadding(0, Ui.dp(this, 8), 0, 0);
        content.addView(result);
    }

    private void testConnection(final String key, final String model, String voice, final TextView out) {
        out.setTextColor(Ui.SUB);
        out.setText("Test chal raha hai…");
        final boolean[] done = {false};
        final GeminiLiveClient[] holder = new GeminiLiveClient[1];
        holder[0] = new GeminiLiveClient(key, model, voice, "Test.", false, "", new GeminiLiveClient.Callback() {
            @Override public void onSetupComplete() {
                ui.post(() -> {
                    if (done[0]) return;
                    done[0] = true;
                    out.setTextColor(Ui.GOOD);
                    out.setText("✓ Connected — key aur model (" + model + ") sahi hain.");
                    holder[0].close();
                });
            }
            @Override public void onAudio(byte[] pcm24k) { }
            @Override public void onInputText(String text) { }
            @Override public void onOutputText(String text) { }
            @Override public void onTurnComplete() { }
            @Override public void onInterrupted() { }
            @Override public void onToolCall(String id, String name, JSONObject args) { }
            @Override public void onResumeHandle(String handle) { }
            @Override public void onGoAway() { }
            @Override public void onClosed(final int code, final String reason, boolean afterSetup) {
                ui.post(() -> {
                    if (done[0]) return;
                    done[0] = true;
                    out.setTextColor(Ui.BAD);
                    String r = reason == null ? "" : reason;
                    out.setText("✗ Fail (" + code + "): " + (r.length() > 300 ? r.substring(0, 300) + "…" : r));
                });
            }
        });
        holder[0].connect();
        ui.postDelayed(() -> {
            if (done[0]) return;
            done[0] = true;
            out.setTextColor(Ui.BAD);
            out.setText("✗ Timeout — internet ya model check karo.");
            holder[0].close();
        }, 12000);
    }

    // ================================================================== memory

    private void renderMemory() {
        final MemoryStore mem = new MemoryStore(this);

        LinearLayout c1 = Ui.card(this);
        c1.addView(Ui.text(this, "Storage", 16, Ui.TEXT, true));
        long used = mem.usedBytes();
        double usedMb = used / (1024.0 * 1024.0);
        TextView u = Ui.text(this, String.format(Locale.US, "%.2f MB / 30 MB used", usedMb), 13, Ui.SUB, false);
        u.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 6));
        c1.addView(u);
        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(1000);
        pb.setProgress((int) Math.min(1000, used * 1000 / MemoryStore.CAP_BYTES));
        c1.addView(pb, Ui.matchWrap(this, 0));
        TextView info = Ui.text(this,
                "Notes (vaade/facts): " + mem.notesBytes() / 1024 + " KB • Conversation: " + mem.conversationBytes() / 1024
                        + " KB\n30 MB bharne par sabse purani conversation apne aap hat jaati hai; notes/vaade sabse aakhir mein hatte hain.",
                12, Ui.SUB, false);
        info.setPadding(0, Ui.dp(this, 8), 0, 0);
        c1.addView(info);
        content.addView(c1);

        LinearLayout c2 = Ui.card(this);
        c2.addView(Ui.text(this, "Search", 16, Ui.TEXT, true));
        final EditText q = new EditText(this);
        q.setHint("Keyword, jaise: vaada, mummy, meeting");
        q.setHintTextColor(Ui.SUB);
        q.setTextColor(Ui.TEXT);
        q.setSingleLine(true);
        c2.addView(q, Ui.matchWrap(this, 4));
        final TextView res = Ui.text(this, "", 12.5f, Ui.TEXT, false);
        res.setTextIsSelectable(true);
        Button go = Ui.button(this, "Dhundho", Ui.ACCENT, 0xFF06202A);
        go.setOnClickListener(v -> {
            String r = mem.search(q.getText().toString(), 15);
            res.setText(r.isEmpty() ? "Kuch nahi mila." : r);
        });
        c2.addView(go, Ui.matchWrap(this, 6));
        res.setPadding(0, Ui.dp(this, 8), 0, 0);
        c2.addView(res);
        content.addView(c2);

        LinearLayout c3 = Ui.card(this);
        c3.addView(Ui.text(this, "Saved vaade / notes (latest 40)", 16, Ui.TEXT, true));
        List<String> notes = mem.recentNotes(40);
        TextView nt = Ui.text(this, notes.isEmpty() ? "Abhi kuch save nahi hai. Maya se bolo: \"ye yaad rakhna…\""
                : TextUtilsJoin(notes), 12.5f, Ui.TEXT, false);
        nt.setPadding(0, Ui.dp(this, 6), 0, 0);
        nt.setTextIsSelectable(true);
        c3.addView(nt);
        content.addView(c3);

        Button clearConv = Ui.button(this, "Conversation log saaf karo", Ui.CARD, Ui.TEXT);
        clearConv.setOnClickListener(v -> confirm("Sirf conversation log delete hoga. Notes/vaade bache rahenge.", () -> {
            mem.clearConversation();
            render();
        }));
        content.addView(clearConv, Ui.matchWrap(this, 2));
        Button clearAll = Ui.button(this, "Poori memory saaf karo", Ui.CARD, Ui.BAD);
        clearAll.setOnClickListener(v -> confirm("Notes, vaade aur conversation sab delete ho jayenge.", () -> {
            mem.clearAll();
            render();
        }));
        content.addView(clearAll, Ui.matchWrap(this, 8));
    }

    private static String TextUtilsJoin(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String s : lines) sb.append(s).append("\n\n");
        return sb.toString().trim();
    }

    private void confirm(String msg, final Runnable yes) {
        new AlertDialog.Builder(this)
                .setMessage(msg)
                .setPositiveButton("Haan", (d, w) -> yes.run())
                .setNegativeButton("Nahi", null)
                .show();
    }

    // ================================================================== settings

    private void renderSettings() {
        LinearLayout c1 = Ui.card(this);
        // v37-duplex: call-style full duplex (default ON); OFF = old mode with the two switches below
        c1.addView(Ui.switchRow(this, "Call jaisi baat (full duplex)",
                "ON (naya): phone call jaisa — echo-cancel wala call audio, Maya ke bolte waqt bhi mic khula, aap bolte hi wo ruk jaati hai. "
                        + "Agar Maya apni hi awaaz sun kar baar-baar ruk jaye ya awaaz kharab lage to OFF karo (purana mode: Echo guard + Natural HD). Maya OFF/ON karne par lagu.",
                CallControl.duplex(this), (b, on) -> CallControl.setDuplex(this, on)));
        c1.addView(Ui.switchRow(this, "Background mein hamesha sunna",
                "ON: app band/minimise karne par bhi Maya sunti rahegi (notification dikhega). OFF: sirf app khula ho tab.",
                Prefs.alwaysOn(this), (b, on) -> Prefs.setAlwaysOn(this, on)));
        c1.addView(Ui.switchRow(this, "Echo guard (khud ki awaaz na sune)",
                "Maya bolte waqt mic stream band rehta hai. OFF karne par aap beech mein tok sakte ho, par echo ka risk badhta hai.",
                Prefs.strictEcho(this), (b, on) -> Prefs.setStrictEcho(this, on)));
        c1.addView(Ui.switchRow(this, "Speaker se bolna",
                "Headphone ya Bluetooth laga ho to wahi use hota hai.",
                Prefs.forceSpeaker(this), (b, on) -> Prefs.setForceSpeaker(this, on)));
        c1.addView(Ui.switchRow(this, "Natural HD awaaz",
                "ON (best): Maya ki asli 24 kHz awaaz, bina phone-call wali processing ke — robotic nahi lagegi. "
                        + "Agar Maya apni hi awaaz sun kar khud ko rokne lage to OFF karo (call mode, strong echo cancel).",
                Prefs.naturalVoice(this), (b, on) -> Prefs.setNaturalVoice(this, on)));
        content.addView(c1);

        LinearLayout c2 = Ui.card(this);
        c2.addView(Ui.text(this, "Mic sensitivity", 16, Ui.TEXT, true));
        final TextView lab = Ui.text(this, "Level " + Prefs.sensitivity(this) + " / 10  (zyada = halki awaaz bhi pakdegi)",
                12.5f, Ui.SUB, false);
        lab.setPadding(0, Ui.dp(this, 4), 0, 0);
        c2.addView(lab);
        SeekBar sb = new SeekBar(this);
        sb.setMax(9);
        sb.setProgress(Prefs.sensitivity(this) - 1);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                Prefs.setSensitivity(PanelActivity.this, p + 1);
                lab.setText("Level " + (p + 1) + " / 10  (zyada = halki awaaz bhi pakdegi)");
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        c2.addView(sb, Ui.matchWrap(this, 6));
        c2.addView(Ui.text(this, "Rok-tok (beech mein bolkar Maya ko rokna)", 14, Ui.TEXT, true), Ui.matchWrap(this, 12));
        LinearLayout bargeRow = new LinearLayout(this);
        bargeRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] bl = {"Dheere", "Normal", "Turant"};
        final Button[] bbtn = new Button[3];
        for (int k = 0; k < 3; k++) {
            final int lvl = k;
            bbtn[k] = Ui.button(this, bl[k], Ui.LINE, Ui.TEXT);
            bbtn[k].setAlpha(Prefs.bargeLevel(this) == k ? 1f : 0.45f);
            bbtn[k].setOnClickListener(v -> {
                Prefs.setBargeLevel(this, lvl);
                for (int q = 0; q < 3; q++) bbtn[q].setAlpha(q == lvl ? 1f : 0.45f);
                toast("Rok-tok: " + bl[lvl] + " (Maya ko OFF/ON karne par lagu)");
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(k == 0 ? 0 : Ui.dp(this, 4), 0, 0, 0);
            bargeRow.addView(bbtn[k], lp);
        }
        c2.addView(bargeRow, Ui.matchWrap(this, 4));
        c2.addView(Ui.text(this, "Turant = Maya ke bolte waqt aap bolein to ~0.3 sec mein chup. Agar wo apni hi awaaz se khud ruk jaye to Normal/Dheere karo (ya Voice Lock enroll karo).", 12, Ui.SUB, false));
        content.addView(c2);

        LinearLayout c3 = Ui.card(this);
        c3.addView(Ui.text(this, "Aapka naam", 16, Ui.TEXT, true));
        final EditText name = new EditText(this);
        name.setText(Prefs.userName(this));
        name.setHint("Maya aapko kis naam se bulaye?");
        name.setHintTextColor(Ui.SUB);
        name.setTextColor(Ui.TEXT);
        name.setSingleLine(true);
        c3.addView(name, Ui.matchWrap(this, 4));
        Button sv = Ui.button(this, "Save", Ui.ACCENT, 0xFF06202A);
        sv.setOnClickListener(v -> { Prefs.setUserName(this, name.getText().toString()); toast("Save ho gaya ✓"); });
        c3.addView(sv, Ui.matchWrap(this, 6));
        content.addView(c3);

        LinearLayout cv = Ui.card(this);
        cv.addView(Ui.text(this, "Voice Lock (sirf meri awaaz)", 16, Ui.TEXT, true));
        final TextView vInfo = Ui.text(this, voiceLockInfo(), 12.5f, Ui.SUB, false);
        vInfo.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        cv.addView(vInfo);
        cv.addView(Ui.switchRow(this, "Voice Lock ON", "Doosre logon / TV ki awaaz par kaam nahi karegi.",
                Prefs.voiceLock(this), (b, on) -> {
                    if (on && !SpeakerVerifier.hasVoiceprint(this) && Prefs.voiceF0(this) <= 0) {
                        toast("Pehle apni awaaz enroll karo."); b.setChecked(false); return;
                    }
                    Prefs.setVoiceLock(this, on);
                }));

        cv.addView(Ui.text(this, "Owner ka naam", 13.5f, Ui.TEXT, true), Ui.matchWrap(this, 10));
        final EditText owner = new EditText(this);
        owner.setText(Prefs.ownerName(this));
        owner.setHint("Sachin");
        owner.setHintTextColor(Ui.SUB);
        owner.setTextColor(Ui.TEXT);
        owner.setSingleLine(true);
        cv.addView(owner, Ui.matchWrap(this, 2));
        Button osv = Ui.button(this, "Owner naam save karo", Ui.LINE, Ui.TEXT);
        osv.setOnClickListener(v -> {
            Prefs.setOwnerName(this, owner.getText().toString());
            owner.setText(Prefs.ownerName(this));
            toast("Save ✓ Anjaan awaaz par: 'Main sirf " + Prefs.ownerName(this) + " ki baat sunti hoon, kisi aur ki nahi.'");
        });
        cv.addView(osv, Ui.matchWrap(this, 4));

        cv.addView(Ui.text(this, "Strictness", 13.5f, Ui.TEXT, true), Ui.matchWrap(this, 10));
        LinearLayout strictRow = new LinearLayout(this);
        strictRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] sl = {"Low", "Medium", "High"};
        final Button[] sbtn = new Button[3];
        for (int k = 0; k < 3; k++) {
            final int lvl = k;
            sbtn[k] = Ui.button(this, sl[k], Ui.LINE, Ui.TEXT);
            sbtn[k].setAlpha(Prefs.voiceStrictness(this) == k ? 1f : 0.45f);
            sbtn[k].setOnClickListener(v -> {
                Prefs.setVoiceStrictness(this, lvl);
                for (int q = 0; q < 3; q++) sbtn[q].setAlpha(q == lvl ? 1f : 0.45f);
                toast("Strictness: " + sl[lvl] + (lvl == 2 ? " (kabhi-kabhi aapko bhi dobara bolna pad sakta hai)" : ""));
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(k == 0 ? 0 : Ui.dp(this, 4), 0, 0, 0);
            strictRow.addView(sbtn[k], lp);
        }
        cv.addView(strictRow, Ui.matchWrap(this, 4));
        cv.addView(Ui.text(this, "Low = aasaan (shor wali jagah), High = sabse sakht (koi aur bilkul nahi).", 12, Ui.SUB, false));

        final String[] phrases = {
                "Maya, mera naam " + Prefs.ownerName(this) + " hai aur ye meri awaaz hai.",
                "Aaj ka mausam kaisa hai, zara bata do.",
                "WhatsApp kholo aur Rahul ko message bhejo.",
                "Ek, do, teen, chaar, paanch, chhe, saat, aath, nau, das.",
                "Mujhe kal subah saat baje yaad dila dena, theek hai?"};
        Button rec = Ui.button(this, SpeakerVerifier.hasVoiceprint(this)
                ? "🎙  Dobara enroll karo (5 lines)" : "🎙  Meri awaaz enroll karo (5 lines)", Ui.ACCENT, 0xFF06202A);
        Button restore = Ui.button(this, "↺  Original enrollment wapas lao", Ui.LINE, Ui.TEXT);
        rec.setOnClickListener(v -> {
            if (PriyaBus.running()) { toast("Pehle Maya OFF karo."); return; }
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 7); return;
            }
            rec.setEnabled(false);
            restore.setEnabled(false);
            new Thread(() -> {
                List<SpeakerVerifier.Phrase> got = new ArrayList<>();
                String fail = null;
                for (int k = 0; k < phrases.length && fail == null; k++) {
                    SpeakerVerifier.Phrase best = null;
                    for (int tryN = 0; tryN < 3; tryN++) {
                        final String say = "Line " + (k + 1) + "/5 — normal awaaz mein boliye:\n\n\"" + phrases[k] + "\""
                                + (tryN > 0 ? "\n\n(Awaaz kam aayi, ek baar aur boliye)" : "");
                        ui.post(() -> vInfo.setText(say));
                        SystemClock.sleep(700);
                        SpeakerVerifier.Phrase ph = AudioEngine.recordPhrase(5);
                        if (ph == null) { fail = "Mic nahi khul paya. Microphone permission check karo."; break; }
                        if (ph.mfcc.size() >= 50) { best = ph; break; }
                    }
                    if (fail == null && best == null) fail = "Line " + (k + 1) + " mein awaaz saaf nahi mili. Shaant jagah mein dobara try karo.";
                    if (best != null) got.add(best);
                }
                SpeakerVerifier vp = fail == null ? SpeakerVerifier.enroll(this, got) : null;
                final String err = fail;
                ui.post(() -> {
                    rec.setEnabled(true);
                    restore.setEnabled(true);
                    if (vp != null) {
                        if (vp.ownerPitch() > 0) Prefs.setVoiceF0(this, vp.ownerPitch());
                        Prefs.setVoiceLock(this, true);
                        rec.setText("🎙  Dobara enroll karo (5 lines)");
                        vInfo.setText("Ho gaya ✓ Aapka voiceprint save hai. Voice Lock ON. Maya ko OFF/ON karo.");
                    } else {
                        vInfo.setText(err != null ? err : "Awaaz kaafi nahi mili. Shaant jagah mein dobara try karo.");
                    }
                });
            }).start();
        });
        cv.addView(rec, Ui.matchWrap(this, 10));
        restore.setOnClickListener(v -> {
            if (SpeakerVerifier.restoreBackup(this)) {
                vInfo.setText(voiceLockInfo());
                toast("Original enrollment wapas aa gaya ✓ Maya ko OFF/ON karo.");
            } else toast("Abhi koi backup nahi hai — pehle enroll karo.");
        });
        cv.addView(restore, Ui.matchWrap(this, 6));
        content.addView(cv);

        LinearLayout cf = Ui.card(this);
        cf.addView(Ui.switchRow(this, "Home screen par Maya ka chhota face",
                "Maya ON ho aur aap app se bahar ho to chhota face bolte hue dikhega. 'Overlay' permission chahiye.",
                Prefs.floatingFace(this), (b, on) -> {
                    Prefs.setFloatingFace(this, on);
                    if (on && !Settings.canDrawOverlays(this)) {
                        start(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + getPackageName())));
                    }
                }));
        cf.addView(Ui.switchRow(this, "3D avatar",
                "Maya ki apni tasveer zinda: bolte waqt asli honth hilte hain, palak jhapakti hai, sir halka ghoomta hai, saans. Band karo ya phone support na kare to seedhi tasveer dikhegi.",
                Prefs.avatar3D(this), (b, on) -> Prefs.setAvatar3D(this, on)));
        // v37-avatar
        cf.addView(Ui.switchRow(this, "Realistic video avatar",
                "Maya ka asli jaisa chehra: uski apni tasveer se bani video - chup ho to palak jhapakti aur sir halka hilta hai, sunte waqt dhyan se dekhti hai, bolte waqt honth chalte hain. Jis avatar ki video nahi hai us par 3D avatar / tasveer dikhegi.",
                Prefs.videoAvatar(this), (b, on) -> Prefs.setVideoAvatar(this, on)));
        content.addView(cf);

        // ---- v33: daily AI tools learning
        LinearLayout cl = Ui.card(this);
        final TextView lInfo = Ui.text(this, aiLearnInfo(), 12.5f, Ui.SUB, false);
        cl.addView(Ui.switchRow(this, "Roz AI tools seekho",
                "ON: Maya roz tay time par naye AI tools / updates research karke apni AI Tools Guide mein notes jodti hai (purane notes archive hote hain, delete nahi).",
                Prefs.aiLearn(this), (b, on) -> {
                    Prefs.setAiLearn(this, on);
                    AiTools.armLearning(this);
                    lInfo.setText(aiLearnInfo());
                }));
        lInfo.setPadding(0, Ui.dp(this, 4), 0, 0);
        cl.addView(lInfo);
        Button lTime = Ui.button(this, "⏰  Time badlo", Ui.LINE, Ui.TEXT);
        lTime.setOnClickListener(v -> new android.app.TimePickerDialog(this, (tp, h, m) -> {
            Prefs.setAiLearnTime(this, h, m);
            AiTools.armLearning(this);
            lInfo.setText(aiLearnInfo());
            toast("Roz " + String.format(Locale.ROOT, "%02d:%02d", h, m) + " baje (India time) ✓");
        }, Prefs.aiLearnHour(this), Prefs.aiLearnMinute(this), true).show());
        cl.addView(lTime, Ui.matchWrap(this, 10));
        Button lNow = Ui.button(this, "📚  Abhi seekho", Ui.LINE, Ui.TEXT);
        lNow.setOnClickListener(v -> {
            TaskRunnerService.runLearning(this, true);
            toast("Maya abhi seekh rahi hai — result notification mein aayega.");
        });
        cl.addView(lNow, Ui.matchWrap(this, 6));
        content.addView(cl);

        LinearLayout c4 = Ui.card(this);
        c4.addView(Ui.text(this, "Status", 16, Ui.TEXT, true));
        String echo = PriyaBus.echoInfo == null || PriyaBus.echoInfo.isEmpty() ? "Maya chalu hogi tab dikhega" : PriyaBus.echoInfo;
        TextView st = Ui.text(this, "Audio: " + echo + "\nLast good model: "
                + (Prefs.lastGoodModel(this).isEmpty() ? "-" : Prefs.lastGoodModel(this))
                + "\nAccessibility: " + (accessibilityOn(this) ? "ON" : "OFF")
                + (Prefs.lastCrash(this).isEmpty() ? "" : "\nLast error: " + Prefs.lastCrash(this).split("\n")[0]), 12.5f, Ui.SUB, false);
        st.setPadding(0, Ui.dp(this, 4), 0, 0);
        c4.addView(st);
        TextView note = Ui.text(this, "Settings badalne ke baad Maya ko ek baar band karke dobara chalu karo.", 12, Ui.SUB, false);
        note.setPadding(0, Ui.dp(this, 8), 0, 0);
        c4.addView(note);
        content.addView(c4);
    }

    private String voiceLockInfo() {
        if (SpeakerVerifier.hasVoiceprint(this)) {
            return "Voiceprint save hai (MFCC + pitch). Roz aapki saaf awaaz se thoda seekhti hai: aaj "
                    + SpeakerVerifier.adaptCountToday(this) + "/50, kul " + SpeakerVerifier.adaptTotal(this) + " update."
                    + (AudioEngine.lastConfidence >= 0 ? " Last match: " + Math.round(AudioEngine.lastConfidence * 100) + "%." : "");
        }
        if (Prefs.voiceF0(this) > 0) {
            return "Purana pitch-lock (" + Math.round(Prefs.voiceF0(this)) + " Hz) hai. Behtar lock ke liye neeche 5 lines enroll karo.";
        }
        return "Neeche button dabakar 5 chhoti lines normal awaaz mein boliye.";
    }

    // ================================================================== skills

    private static final int REQ_SKILL_MD = 31;
    private String editingSkillId = null;

    private void reRenderSkills() {
        content.removeAllViews();
        renderSkills();
    }

    private void renderSkills() {
        final SkillStore store = new SkillStore(this);
        TextView intro = Ui.text(this, "Maya har kaam se pehle dekhti hai ki uske paas us kaam ka skill hai ya nahi. "
                + "Nahi hota to aapse poochhti hai ki naya skill banaye ya nahi. Band (OFF) skills Maya ko nahi dikhte.", 12.5f, Ui.SUB, false);
        intro.setPadding(0, 0, 0, Ui.dp(this, 8));
        content.addView(intro);

        Button md = Ui.button(this, "📄 .md file se skill banao", Ui.ACCENT, 0xFF06202A);
        md.setOnClickListener(v -> pickSkillFile());
        content.addView(md, Ui.matchWrap(this, 0));

        final SkillStore.Skill editing = editingSkillId == null ? null : store.byId(editingSkillId);
        if (editing == null) editingSkillId = null;

        LinearLayout add = Ui.card(this);
        add.addView(Ui.text(this, editing == null ? "➕ Nayi skill" : "✏️ Skill edit karo", 16, Ui.TEXT, true));
        final EditText nm = field("Skill ka naam (jaise: Instagram Caption Writer)", true);
        final EditText ds = field("Kab use kare (ek line, optional)", true);
        final EditText in = field("Instructions (Maya ye follow karegi)", false);
        if (editing != null) {
            nm.setText(editing.name);
            ds.setText(editing.description);
            in.setText(editing.instructions);
        }
        add.addView(nm, Ui.matchWrap(this, 6));
        add.addView(ds, Ui.matchWrap(this, 6));
        add.addView(in, Ui.matchWrap(this, 6));
        Button save = Ui.button(this, editing == null ? "Save skill" : "Update skill", Ui.ACCENT, 0xFF06202A);
        save.setOnClickListener(v -> {
            String n = nm.getText().toString().trim();
            String ins = in.getText().toString().trim();
            if (n.isEmpty()) { toast("Naam likho."); return; }
            if (ins.isEmpty()) { toast("Instructions likho."); return; }
            String d = ds.getText().toString().trim();
            if (d.isEmpty()) d = ins.split("\n")[0];
            if (d.length() > 140) d = d.substring(0, 140) + "…";
            store.saveWithId(editingSkillId, n, d, ins);
            toast((editingSkillId == null ? "Skill save ho gaya ✓" : "Skill update ho gaya ✓") + " (Maya ko OFF/ON karo)");
            editingSkillId = null;
            reRenderSkills();
        });
        add.addView(save, Ui.matchWrap(this, 8));
        if (editing != null) {
            Button cancel = Ui.button(this, "Cancel edit", Ui.CARD, Ui.TEXT);
            cancel.setOnClickListener(v -> { editingSkillId = null; reRenderSkills(); });
            add.addView(cancel, Ui.matchWrap(this, 6));
        }
        content.addView(add);

        for (final SkillStore.Skill sk : store.list()) {
            LinearLayout c = Ui.card(this);
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = Ui.text(this, "🧩 " + sk.name, 16, sk.enabled ? Ui.TEXT : Ui.SUB, true);
            head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            final Switch sw = new Switch(this);
            sw.setChecked(sk.enabled);
            sw.setOnCheckedChangeListener((btn, on) -> {
                store.setEnabled(sk.id, on);
                toast(sk.name + (on ? " ON ✓" : " OFF") + " (Maya ko OFF/ON karo)");
                title.setTextColor(on ? Ui.TEXT : Ui.SUB);
            });
            head.addView(sw);
            c.addView(head);
            TextView d = Ui.text(this, (sk.enabled ? "" : "[OFF] ") + sk.description, 12.5f, Ui.SUB, false);
            d.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
            c.addView(d);
            c.setOnClickListener(v -> {
                editingSkillId = sk.id;
                reRenderSkills();
                toast("'" + sk.name + "' edit ho raha hai (upar form mein)");
            });
            Button del = Ui.button(this, "Hatao (sirf aap)", 0xFF3A2030, Ui.BAD);
            del.setOnClickListener(v -> confirm("'" + sk.name + "' skill hatana hai?", () -> {
                store.deleteByUser(sk.id);
                if (sk.id.equals(editingSkillId)) editingSkillId = null;
                reRenderSkills();
            }));
            c.addView(del, Ui.matchWrap(this, 6));
            content.addView(c);
        }
    }

    private void pickSkillFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/markdown", "text/x-markdown", "text/plain", "*/*"});
            startActivityForResult(i, REQ_SKILL_MD);
        } catch (Exception e) {
            toast("File picker nahi khula: " + e.getMessage());
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_SKILL_MD || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String fileName = "skill.md";
        try (android.database.Cursor cur = getContentResolver().query(uri, null, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int ix = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (ix >= 0 && cur.getString(ix) != null) fileName = cur.getString(ix);
            }
        } catch (Exception ignored) { }
        try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) { toast("File nahi khuli."); return; }
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0 && bo.size() < 256 * 1024) bo.write(buf, 0, n);
            String text = new String(bo.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            SkillStore.Skill sk = new SkillStore(this).importMarkdown(fileName, text);
            if (sk == null) toast("File khaali hai ya padhi nahi gayi.");
            else toast("Skill '" + sk.name + "' ban gaya ✓ (Maya ko OFF/ON karo)");
        } catch (Exception e) {
            toast("File padh nahi paayi: " + e.getMessage());
        }
        if ("skills".equals(page)) reRenderSkills();
    }

    private EditText field(String hint, boolean single) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(Ui.SUB);
        e.setTextColor(Ui.TEXT);
        e.setSingleLine(single);
        if (!single) e.setMinLines(3);
        return e;
    }
}
