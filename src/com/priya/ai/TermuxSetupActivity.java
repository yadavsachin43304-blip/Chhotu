package com.priya.ai;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.security.MessageDigest;

/**
 * v38-termux: Menu > Termux connect. One screen to get Termux + GitHub working, every step visible:
 * status line (TermuxStatus), copy the one-line setup command, open Termux, give RUN_COMMAND permission
 * (popup, else App settings), Test ping (one read-only background probe), and GitHub login in a VISIBLE Termux session.
 * Plain android views, no AppCompat. Nothing here deletes or changes anything on its own.
 */
public class TermuxSetupActivity extends Activity {

    private static final int REQ_PERM = 71;

    private TextView status;
    private TextView probeOut;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean pinging;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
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
        bar.addView(Ui.text(this, "Termux + GitHub connect", 19, Ui.TEXT, true));
        root.addView(bar);

        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 14);
        col.setPadding(p, 0, p, p * 2);
        sv.addView(col);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- status
        LinearLayout c0 = Ui.card(this);
        c0.addView(Ui.text(this, "Abhi ka haal", 16, Ui.TEXT, true));
        status = Ui.text(this, "", 13, Ui.SUB, false);
        status.setTextIsSelectable(true);
        c0.addView(status, Ui.matchWrap(this, 6));
        col.addView(c0, Ui.matchWrap(this, 8));

        // ---- step 1: setup command
        LinearLayout c1 = Ui.card(this);
        c1.addView(Ui.text(this, "1) Termux setup (ek baar)", 16, Ui.TEXT, true));
        c1.addView(Ui.text(this, "Command copy karo → Termux kholo → lamba dabao → Paste → Enter. "
                + "Ye packages, storage aur allow-external-apps sab set karta hai.", 12.5f, Ui.SUB, false), Ui.matchWrap(this, 4));
        TextView cmd = Ui.text(this, TermuxStatus.SETUP_CMD, 12, Ui.ACCENT, false);
        cmd.setTypeface(android.graphics.Typeface.MONOSPACE);
        cmd.setTextIsSelectable(true);
        cmd.setBackground(Ui.round(this, Ui.LINE, 8));
        cmd.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        c1.addView(cmd, Ui.matchWrap(this, 8));
        c1.addView(btn("Setup command copy karo", v -> copy(TermuxStatus.SETUP_CMD)), Ui.matchWrap(this, 8));
        c1.addView(btn("Open Termux", v -> openTermux()), Ui.matchWrap(this, 8));
        col.addView(c1, Ui.matchWrap(this, 10));

        // ---- step 2: permission
        LinearLayout c2 = Ui.card(this);
        c2.addView(Ui.text(this, "2) 'Termux commands' permission", 16, Ui.TEXT, true));
        c2.addView(Ui.text(this, "Isse Maya Termux mein command bhej sakti hai. Popup na aaye to App settings > Permissions > "
                + "Additional permissions > Run commands in Termux > Allow.", 12.5f, Ui.SUB, false), Ui.matchWrap(this, 4));
        c2.addView(btn("Permission do", v -> askPermission()), Ui.matchWrap(this, 8));
        c2.addView(btn("App settings kholo", v -> openAppSettings()), Ui.matchWrap(this, 8));
        col.addView(c2, Ui.matchWrap(this, 10));

        // ---- step 3: test
        LinearLayout c3 = Ui.card(this);
        c3.addView(Ui.text(this, "3) Test ping", 16, Ui.TEXT, true));
        c3.addView(Ui.text(this, "Termux se sirf haal poochti hai (tools, storage, GitHub login). Kuch badalta nahi.", 12.5f, Ui.SUB, false),
                Ui.matchWrap(this, 4));
        c3.addView(btn("Test ping", v -> ping()), Ui.matchWrap(this, 8));
        probeOut = Ui.text(this, "", 12.5f, Ui.SUB, false);
        probeOut.setTextIsSelectable(true);
        c3.addView(probeOut, Ui.matchWrap(this, 8));
        col.addView(c3, Ui.matchWrap(this, 10));

        // ---- step 4: GitHub
        LinearLayout c4 = Ui.card(this);
        c4.addView(Ui.text(this, "4) GitHub login", 16, Ui.TEXT, true));
        c4.addView(Ui.text(this, "Termux ki window khulegi (aapke saamne): Enter dabao → browser khulega → jo code dikhe wo daalo → Authorize. "
                + "Phir Maya par wapas aakar Test ping dabao.", 12.5f, Ui.SUB, false), Ui.matchWrap(this, 4));
        TextView gh = Ui.text(this, TermuxStatus.GH_LOGIN_CMD, 12, Ui.ACCENT, false);
        gh.setTypeface(android.graphics.Typeface.MONOSPACE);
        gh.setTextIsSelectable(true);
        c4.addView(gh, Ui.matchWrap(this, 6));
        c4.addView(btn("GitHub login (Termux mein)", v -> githubLogin()), Ui.matchWrap(this, 8));
        col.addView(c4, Ui.matchWrap(this, 10));

        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        refreshStatus(null);
    }

    private Button btn(String label, View.OnClickListener l) {
        Button b = Ui.button(this, label, Ui.ACCENT, Ui.BG);
        b.setOnClickListener(l);
        return b;
    }

    // ------------------------------------------------------------------ status

    private TermuxStatus.Build currentBuild() {
        PackageManager pm = getPackageManager();
        String vn = null, installer = null, cert = null;
        long vc = -1;
        try {
            PackageInfo pi;
            if (Build.VERSION.SDK_INT >= 28) {
                pi = pm.getPackageInfo(TermuxBridge.PKG, PackageManager.GET_SIGNING_CERTIFICATES);
                Signature[] s = pi.signingInfo == null ? null : pi.signingInfo.getApkContentsSigners();
                if (s != null && s.length > 0) cert = sha256(s[0].toByteArray());
                vc = pi.getLongVersionCode();
            } else {
                pi = pm.getPackageInfo(TermuxBridge.PKG, PackageManager.GET_SIGNATURES);
                if (pi.signatures != null && pi.signatures.length > 0) cert = sha256(pi.signatures[0].toByteArray());
                vc = pi.versionCode;
            }
            vn = pi.versionName;
            try {
                if (Build.VERSION.SDK_INT >= 30) installer = pm.getInstallSourceInfo(TermuxBridge.PKG).getInstallingPackageName();
                else installer = pm.getInstallerPackageName(TermuxBridge.PKG);
            } catch (Exception ignored) { }
        } catch (PackageManager.NameNotFoundException e) {
            vc = -1;
        } catch (Exception e) {
            if (vc < 0) vc = 0; // installed but unreadable: classify as unknown/old rather than "not installed"
        }
        return TermuxStatus.classify(vn, vc, installer, cert);
    }

    private static String sha256(byte[] d) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(d);
            StringBuilder sb = new StringBuilder();
            for (byte x : h) sb.append(String.format("%02X", x));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** probe == null: only the local checks (install, build, permission). */
    private void refreshStatus(TermuxStatus.Probe probe) {
        TermuxStatus.Build bld = currentBuild();
        StringBuilder sb = new StringBuilder();
        boolean ok = bld.usable;
        sb.append(bld.usable ? "✓ " : "✗ ").append(bld.label);
        if (bld.fix != null) sb.append("\n   → ").append(bld.fix);
        if (bld.source != TermuxStatus.Source.NOT_INSTALLED) {
            boolean perm = TermuxBridge.permitted(this);
            ok &= perm;
            sb.append("\n").append(perm ? "✓ 'Termux commands' permission mili hai" : "✗ 'Termux commands' permission nahi hai → step 2");
        }
        if (probe != null) {
            ok &= probe.ping;
            sb.append("\n").append(probe.ping ? "✓ Termux jawab de raha hai" : "✗ Termux ne ping ka jawab nahi diya");
            if (probe.ping) {
                sb.append("\n").append(probe.props ? "✓ allow-external-apps on" : "✗ allow-external-apps off → step 1 command chalao");
                sb.append("\n").append(probe.storage ? "✓ Storage access" : "✗ Storage access nahi → step 1 command chalao");
                String miss = probe.missingTools();
                sb.append("\n").append(miss.isEmpty() ? "✓ Saare tools (git, gh, ffmpeg, python, node…)" : "✗ Tools missing: " + miss + " → step 1 command chalao");
                sb.append("\n").append(probe.gh == null ? "✗ gh install nahi → step 1 ya step 4" : (probe.gh.loggedIn ? "✓ " : "✗ ") + probe.gh.summary());
                ok &= probe.props && probe.storage && probe.gh != null && probe.gh.loggedIn;
            }
        }
        String head = probe == null
                ? (ok ? "Termux tayyar lagta hai — confirm karne ke liye Test ping dabao." : "Kuch steps baaki hain:")
                : (ok ? "Sab connect ho gaya ✓" : "Kuch steps baaki hain:");
        status.setText(head + "\n" + sb);
        status.setTextColor(ok ? Ui.GOOD : Ui.TEXT);
    }

    // ------------------------------------------------------------------ actions

    private void copy(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("Maya setup", s));
            Toast.makeText(this, "Copy ho gaya — ab Open Termux dabao aur paste karo", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Copy nahi hua: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void openTermux() {
        if (!TermuxBridge.installed(this)) {
            Toast.makeText(this, "Termux install nahi hai — F-Droid khol rahi hoon", Toast.LENGTH_LONG).show();
            openUrl(TermuxStatus.FDROID_URL);
            return;
        }
        Intent i = getPackageManager().getLaunchIntentForPackage(TermuxBridge.PKG);
        if (i == null) {
            Toast.makeText(this, "Termux khul nahi raha", Toast.LENGTH_SHORT).show();
            return;
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    private void openUrl(String u) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Toast.makeText(this, u, Toast.LENGTH_LONG).show();
        }
    }

    private void askPermission() {
        if (!TermuxBridge.installed(this)) {
            Toast.makeText(this, "Pehle Termux install karo (F-Droid se) — tabhi ye permission dikhegi", Toast.LENGTH_LONG).show();
            return;
        }
        if (TermuxBridge.permitted(this)) {
            Toast.makeText(this, "Permission pehle se mili hui hai ✓", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{TermuxBridge.PERM}, REQ_PERM);
        else openAppSettings();
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_PERM) return;
        boolean granted = res != null && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            Toast.makeText(this, "Permission mil gayi ✓ — ab Test ping dabao", Toast.LENGTH_LONG).show();
        } else {
            // Denied, "don't ask again", or Maya was installed before Termux (popup never appears): App settings.
            Toast.makeText(this, "Popup se nahi mili — App settings > Permissions > Additional permissions > Run commands in Termux > Allow",
                    Toast.LENGTH_LONG).show();
            openAppSettings();
        }
        refreshStatus(null);
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Toast.makeText(this, "Settings nahi khula: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void ping() {
        if (pinging) return;
        pinging = true;
        probeOut.setTextColor(Ui.SUB);
        probeOut.setText("Termux se pooch rahi hoon… (25 sec tak)");
        final Context app = getApplicationContext();
        new Thread(() -> {
            TermuxBridge.Result r = TermuxBridge.bash(app, TermuxStatus.PROBE_SCRIPT, null, 25);
            main.post(() -> {
                pinging = false;
                if (isFinishing()) return;
                showPing(r);
            });
        }, "maya-termux-ping").start();
    }

    private void showPing(TermuxBridge.Result r) {
        if (r.setupProblem != null) {
            probeOut.setTextColor(Ui.BAD);
            probeOut.setText("✗ " + r.setupProblem);
            refreshStatus(new TermuxStatus.Probe());
            return;
        }
        if (!r.ok) {
            probeOut.setTextColor(Ui.BAD);
            String fix = r.err.isEmpty() ? TermuxStatus.fix(TermuxStatus.classifyError(null, null, r.timedOut)) : r.err;
            probeOut.setText("✗ " + fix);
            refreshStatus(new TermuxStatus.Probe());
            return;
        }
        TermuxStatus.Probe p = TermuxStatus.parseProbe(r.stdout);
        if (!p.ping) {
            TermuxStatus.Problem pr = TermuxStatus.classifyError(r.err + " " + r.stderr, null, false);
            probeOut.setTextColor(Ui.BAD);
            probeOut.setText("✗ Termux ne command chalayi par sahi jawab nahi aaya (exit " + r.exitCode + ").\n"
                    + TermuxBridge.clip(r.stderr.isEmpty() ? r.err : r.stderr, 300)
                    + (pr == TermuxStatus.Problem.NONE ? "" : "\n→ " + TermuxStatus.fix(pr)));
        } else {
            probeOut.setTextColor(Ui.GOOD);
            probeOut.setText("✓ Ping ok" + (p.termuxVersion.isEmpty() ? "" : " (Termux " + p.termuxVersion + ")")
                    + (p.setupMissing == null ? "\nSetup script abhi tak nahi chali — step 1 karo."
                    : (p.setupMissing.isEmpty() ? "\nSetup script poori ho chuki hai." : "\nSetup mein baaki: " + p.setupMissing)));
        }
        refreshStatus(p);
    }

    private void githubLogin() {
        String err = TermuxBridge.session(getApplicationContext(), TermuxStatus.GH_LOGIN_SCRIPT, null, "Maya GitHub login");
        if (err != null) {
            probeOut.setTextColor(Ui.BAD);
            probeOut.setText("✗ " + err);
            Toast.makeText(this, "GitHub login shuru nahi hua — neeche wajah dekho", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, "Termux khul raha hai — wahan Enter dabao, code daalo, phir wapas aakar Test ping", Toast.LENGTH_LONG).show();
        }
    }
}
