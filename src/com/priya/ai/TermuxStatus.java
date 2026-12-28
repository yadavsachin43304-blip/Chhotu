package com.priya.ai;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * v38-termux: pure (no android) logic of the Termux / GitHub connect screen, tested in tests/TermuxStatusCheck.java:
 * which Termux build is installed (F-Droid / GitHub / Play / too old), the probe command and its parser,
 * `gh auth status` parsing, and turning a RUN_COMMAND failure into the exact fix in Hinglish.
 */
final class TermuxStatus {

    private TermuxStatus() {}

    // ------------------------------------------------------------------ setup command (one paste)

    /** maya-setup.sh on the release branch (served raw by GitHub). */
    static final String SETUP_URL = "https://raw.githubusercontent.com/yadavsachin43304-blip/Chhotu/priya-ai/maya-setup.sh";
    static final String SETUP_CMD = "curl -fsSL " + SETUP_URL + " | bash";
    /** Same, plus the GitHub login at the end (needs the visible terminal for the device code). */
    static final String SETUP_CMD_GITHUB = "curl -fsSL " + SETUP_URL + " | bash -s -- --github";
    /** Fallback when curl itself is missing on a brand-new Termux. */
    static final String SETUP_CMD_FRESH = "pkg install -y curl && " + SETUP_CMD;

    static final String GH_LOGIN_CMD = "gh auth login --web -h github.com -p https";

    /** Runs inside a VISIBLE Termux session (RUN_COMMAND foreground) so Sachin sees the one-time code and presses Enter. */
    static final String GH_LOGIN_SCRIPT =
            "export BROWSER=termux-open-url\n"
            + "command -v gh >/dev/null 2>&1 || { echo '[Maya] gh nahi mila, install kar rahi hoon...'; pkg install -y gh < /dev/null; }\n"
            + "echo '[Maya] GitHub login: Enter dabao -> browser khulega -> jo code dikhe wo daalo -> Authorize.'\n"
            + "if " + GH_LOGIN_CMD + "; then gh auth setup-git -h github.com\n"
            + "  if [ -z \"$(git config --global user.email)\" ]; then u=$(gh api user -q .login); i=$(gh api user -q .id);"
            + " [ -n \"$u\" ] && git config --global user.name \"$u\" && git config --global user.email \"$i+$u@users.noreply.github.com\"; fi\n"
            + "  echo MAYA_GH_OK; else echo MAYA_GH_FAIL; fi\n"
            + "echo; echo '[Maya] Ho gaya. Ab Maya app par wapas jao (ye window band kar sakte ho).'\n";

    // ------------------------------------------------------------------ which Termux build

    /** F-Droid signing cert of com.termux (from f-droid.org/repo/com.termux_1002.apk, v0.118.3). */
    static final String CERT_FDROID = "228FB2CFE90831C1499EC3CCAF61E96E8E1CE70766B9474672CE427334D41C42";
    /** GitHub release builds (termux-app_v0.118.3+github-debug_*.apk, "APK Signer / Earth" test key). */
    static final String CERT_GITHUB = "B6DA01480EEFD5FBF2CD3771B8D1021EC791304BDD6C4BF41D3FAABAD48EE5E1";
    /** First Termux with RUN_COMMAND results through a PendingIntent (0.109 added it; 0.118 = current stable). */
    static final int MIN_GOOD_VERSION_CODE = 118;

    static final String FDROID_URL = "https://f-droid.org/packages/com.termux/";
    static final String GITHUB_RELEASES_URL = "https://github.com/termux/termux-app/releases/latest";

    enum Source { FDROID, GITHUB, PLAY, OLD, UNKNOWN, NOT_INSTALLED }

    static final class Build {
        Source source;
        boolean usable;   // RUN_COMMAND results come back on this build
        String label;     // one line for the screen
        String fix;       // null when nothing to do
    }

    static String normCert(String hex) {
        if (hex == null) return "";
        return hex.replace(":", "").replace(" ", "").trim().toUpperCase(Locale.ROOT);
    }

    /**
     * @param versionCode -1 = not installed
     * @param installer   installing package (com.android.vending = Play Store, org.fdroid.fdroid = F-Droid), may be null
     * @param certSha256  SHA-256 of the signing cert, hex (colons ok), may be null
     */
    static Build classify(String versionName, long versionCode, String installer, String certSha256) {
        Build b = new Build();
        if (versionCode < 0) {
            b.source = Source.NOT_INSTALLED;
            b.label = "Termux install nahi hai";
            b.fix = "Termux F-Droid se install karo (Play Store wala nahi): " + FDROID_URL;
            return b;
        }
        String vn = versionName == null ? "" : versionName.toLowerCase(Locale.ROOT);
        String cert = normCert(certSha256);
        String inst = installer == null ? "" : installer;
        boolean play = vn.contains("googleplay") || "com.android.vending".equals(inst);
        if (cert.equals(CERT_FDROID)) b.source = Source.FDROID;
        else if (cert.equals(CERT_GITHUB) || vn.contains("+github")) b.source = Source.GITHUB;
        else if (play) b.source = Source.PLAY;
        else if (inst.startsWith("org.fdroid") || inst.equals("com.looker.droidify") || inst.equals("com.machiav3lli.fdroid")) b.source = Source.FDROID;
        else b.source = Source.UNKNOWN;
        // The Play listing's old build (0.101, 2020) and very old F-Droid builds cannot return results.
        if (versionCode < MIN_GOOD_VERSION_CODE && !vn.startsWith("googleplay")) b.source = Source.OLD;

        String ver = (versionName == null ? "?" : versionName) + " (" + versionCode + ")";
        switch (b.source) {
            case FDROID:
                b.usable = true; b.label = "Termux " + ver + " — F-Droid build ✓"; break;
            case GITHUB:
                b.usable = true; b.label = "Termux " + ver + " — GitHub build ✓"; break;
            case PLAY:
                b.usable = false;
                b.label = "Termux " + ver + " — Google Play build ✗";
                b.fix = "Play Store wala Termux Maya ke saath theek se kaam nahi karta (packages/plugins alag hain). "
                        + "Termux ka zaroori data backup karke Play wala Termux khud uninstall karo, phir F-Droid se install karo: " + FDROID_URL;
                break;
            case OLD:
                b.usable = false;
                b.label = "Termux " + ver + " — bahut purana ✗";
                b.fix = "Ye purana Termux Maya ko command ka result wapas nahi bhejta. F-Droid se naya Termux (0.118+) lo: " + FDROID_URL;
                break;
            default:
                b.usable = true;
                b.label = "Termux " + ver + " — source pata nahi (chal sakta hai)";
                b.fix = "Agar Test ping fail ho to F-Droid wala Termux lo: " + FDROID_URL;
                break;
        }
        return b;
    }

    // ------------------------------------------------------------------ probe (one background RUN_COMMAND)

    /** Prints key=value lines; parsed by parseProbe. Never changes anything. */
    static final String PROBE_SCRIPT =
            "echo MAYA_PING\n"
            + "echo \"termux_version=${TERMUX_VERSION:-}\"\n"
            + "echo \"home=$HOME\"\n"
            + "for t in git gh ffmpeg python node curl jq termux-open-url; do command -v \"$t\" >/dev/null 2>&1 && echo \"tool_$t=1\" || echo \"tool_$t=0\"; done\n"
            + "if [ -d \"$HOME/storage\" ] && ls /sdcard >/dev/null 2>&1; then echo storage=1; else echo storage=0; fi\n"
            + "grep -Eq '^[[:space:]]*allow-external-apps[[:space:]]*[=:][[:space:]]*true' \"$HOME/.termux/termux.properties\" \"$HOME/.config/termux/termux.properties\" 2>/dev/null && echo props=1 || echo props=0\n"
            + "[ -f \"$HOME/.maya/setup_state\" ] && echo \"setup_$(grep '^missing=' \"$HOME/.maya/setup_state\")\"\n"
            + "if command -v gh >/dev/null 2>&1; then echo 'gh_begin'; gh auth status -h github.com 2>&1 | head -n 12; echo \"gh_rc=${PIPESTATUS[0]}\"; echo 'gh_end'; fi\n";

    static final String[] TOOLS = {"git", "gh", "ffmpeg", "python", "node", "curl", "jq"};

    static final class Probe {
        boolean ping;
        boolean storage;
        boolean props;
        String termuxVersion = "";
        String setupMissing;            // null = setup script never ran
        final Map<String, Boolean> tools = new LinkedHashMap<>();
        GhAuth gh;                      // null = gh not installed
        String missingTools() {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Boolean> e : tools.entrySet()) if (!e.getValue()) sb.append(e.getKey()).append(' ');
            return sb.toString().trim();
        }
        boolean allTools() { return missingTools().isEmpty(); }
    }

    static Probe parseProbe(String stdout) {
        Probe p = new Probe();
        for (String t : TOOLS) p.tools.put(t, false);
        if (stdout == null) return p;
        StringBuilder gh = null;
        int ghRc = -1;
        for (String raw : stdout.split("\r?\n")) {
            String line = raw.trim();
            if (gh != null) {
                if (line.equals("gh_end")) { p.gh = parseGhAuth(gh.toString(), ghRc); gh = null; continue; }
                if (line.startsWith("gh_rc=")) { ghRc = toInt(line.substring(6), -1); continue; }
                gh.append(raw).append('\n');
                continue;
            }
            if (line.equals("MAYA_PING")) p.ping = true;
            else if (line.equals("gh_begin")) gh = new StringBuilder();
            else if (line.startsWith("tool_")) {
                int eq = line.indexOf('=');
                if (eq > 5) {
                    String name = line.substring(5, eq);
                    if (p.tools.containsKey(name)) p.tools.put(name, line.endsWith("=1"));
                }
            } else if (line.equals("storage=1")) p.storage = true;
            else if (line.equals("props=1")) p.props = true;
            else if (line.startsWith("termux_version=")) p.termuxVersion = line.substring(15);
            else if (line.startsWith("setup_missing=")) p.setupMissing = line.substring(14).trim();
        }
        if (gh != null) p.gh = parseGhAuth(gh.toString(), ghRc); // output cut before gh_end
        return p;
    }

    private static int toInt(String s, int d) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return d; }
    }

    // ------------------------------------------------------------------ gh auth status

    static final class GhAuth {
        boolean loggedIn;
        boolean tokenInvalid;
        String user = "";
        String scopes = "";
        String summary() {
            if (loggedIn) return "GitHub login ✓ " + (user.isEmpty() ? "" : "(" + user + ")");
            if (tokenInvalid) return "GitHub token kharab ho gaya ✗ — dobara login karo";
            return "GitHub login nahi hai ✗";
        }
    }

    /**
     * Parses `gh auth status` (stdout+stderr). Handles gh ≥2.40 ("✓ Logged in to github.com account USER (…)",
     * "X Failed to log in to github.com account USER", "The token in … is invalid") and older gh
     * ("✓ Logged in to github.com as USER (…)"), plus "You are not logged into any GitHub hosts".
     */
    static GhAuth parseGhAuth(String text, int exitCode) {
        GhAuth g = new GhAuth();
        if (text == null) text = "";
        String low = text.toLowerCase(Locale.ROOT);
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)logged in to github\\.com (?:account|as) ([A-Za-z0-9-]+)").matcher(text);
        boolean okLine = m.find();
        if (okLine) g.user = m.group(1);
        boolean failed = low.contains("failed to log in") || low.contains("is invalid") || low.contains("token is no longer valid")
                || low.contains("bad credentials");
        if (failed) {
            g.tokenInvalid = true;
            java.util.regex.Matcher f = java.util.regex.Pattern
                    .compile("failed to log in to github\\.com (?:account|as) ([A-Za-z0-9-]+)").matcher(low);
            if (f.find() && g.user.isEmpty()) g.user = f.group(1);
        }
        boolean notLogged = low.contains("not logged into any") || low.contains("you are not logged in");
        g.loggedIn = okLine && !failed && !notLogged && exitCode <= 0;
        java.util.regex.Matcher s = java.util.regex.Pattern.compile("token scopes:\\s*(.+)").matcher(low);
        if (s.find()) g.scopes = s.group(1).trim();
        return g;
    }

    // ------------------------------------------------------------------ RUN_COMMAND failures → fix

    enum Problem { NONE, NOT_INSTALLED, NO_PERMISSION, NO_EXTERNAL_APPS, NOT_OPENED_ONCE, BACKGROUND_BLOCKED, TIMEOUT, OLD_TERMUX, OTHER }

    static final String FIX_PROPS = "Termux kholo aur ye ek command paste karke Enter dabao:\n" + SETUP_CMD
            + "\n(isme allow-external-apps=true set hota hai). Phir Maya > Menu > Termux connect > Test ping.";

    /** Classifies a failure: errmsg from Termux's result bundle, an exception class/message from startService, timeout. */
    static Problem classifyError(String termuxErrmsg, String exception, boolean timedOut) {
        String e = ((termuxErrmsg == null ? "" : termuxErrmsg) + " " + (exception == null ? "" : exception)).toLowerCase(Locale.ROOT);
        if (e.contains("allow-external-apps")) return Problem.NO_EXTERNAL_APPS;
        // permission first: Android's real text is "Not allowed to start service ... without permission com.termux.permission.RUN_COMMAND"
        if (e.contains("com.termux.permission.run_command") || e.contains("permission denial") || e.contains("requires permission")
                || (e.contains("securityexception") && e.contains("permission"))) return Problem.NO_PERMISSION;
        if (e.contains("foregroundservicestartnotallowed") || e.contains("not allowed to start service")
                || e.contains("backgroundservicestartnotallowed") || e.contains("app is in background")) return Problem.BACKGROUND_BLOCKED;
        if (e.contains("no such file") || e.contains("not found") && e.contains("/usr/bin")
                || e.contains("executable") && (e.contains("does not exist") || e.contains("not found"))
                || e.contains("bootstrap")) return Problem.NOT_OPENED_ONCE;
        if (timedOut) return Problem.TIMEOUT;
        if (e.trim().isEmpty()) return Problem.NONE;
        return Problem.OTHER;
    }

    static String fix(Problem p) {
        switch (p) {
            case NOT_INSTALLED:
                return "Termux install nahi hai. F-Droid se install karo (Play Store wala nahi): " + FDROID_URL;
            case NO_PERMISSION:
                return "Maya ko 'Termux commands' permission nahi mili. Maya > Menu > Termux connect > 'Permission do' dabao "
                        + "(popup na aaye to App settings > Permissions > Additional permissions > Run commands in Termux > Allow).";
            case NO_EXTERNAL_APPS:
                return "Termux ne bola allow-external-apps band hai. " + FIX_PROPS;
            case NOT_OPENED_ONCE:
                return "Termux abhi tayyar nahi hai (bash nahi mila). Termux app ek baar khud kholo, setup poora hone do, phir ye command chalao:\n" + SETUP_CMD;
            case BACKGROUND_BLOCKED:
                return "Android ne Termux ko background mein shuru nahi hone diya. Phone Settings > Apps > Termux > Battery > Unrestricted karo "
                        + "(Maya ke liye bhi), aur ek baar Termux khol kar rakho, phir dobara try karo.";
            case TIMEOUT:
                return "Termux se jawab nahi aaya. Wajah aksar: (1) Play Store / purana Termux — F-Droid wala lo; "
                        + "(2) allow-external-apps set nahi — " + SETUP_CMD + " chalao; (3) Termux battery-restricted — Settings > Apps > Termux > Battery > Unrestricted.";
            case OLD_TERMUX:
                return "Termux purana hai — F-Droid se naya lo: " + FDROID_URL;
            case OTHER:
                return "Termux ne error diya. Maya > Menu > Termux connect > Test ping dabao, wahan poori wajah dikhegi.";
            default:
                return "";
        }
    }
}
