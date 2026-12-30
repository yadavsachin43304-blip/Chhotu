package com.priya.ai;

import java.util.HashMap;
import java.util.Map;

/**
 * v38-termux: plain-JVM checks for TermuxStatus + GithubPlan (not part of the APK).
 * Run:  javac -encoding UTF-8 -d /tmp/ts src/com/priya/ai/TermuxStatus.java src/com/priya/ai/GithubPlan.java tests/TermuxStatusCheck.java
 *       java -cp /tmp/ts com.priya.ai.TermuxStatusCheck
 */
public class TermuxStatusCheck {
    static int fails = 0;

    static void ok(String what, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + what);
        if (!cond) fails++;
    }

    static Map<String, String> m(String... kv) {
        Map<String, String> r = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) r.put(kv[i], kv[i + 1]);
        return r;
    }

    static boolean allowed(String act, Map<String, String> a) {
        GithubPlan.Plan p = GithubPlan.build(act, a);
        return p.blocked == null && p.script != null && !p.script.isEmpty();
    }

    static boolean refused(String act, Map<String, String> a) {
        return GithubPlan.build(act, a).blocked != null;
    }

    public static void main(String[] x) {
        // ---- classify Termux build
        TermuxStatus.Build b = TermuxStatus.classify(null, -1, null, null);
        ok("not installed", b.source == TermuxStatus.Source.NOT_INSTALLED && !b.usable && b.fix.contains("f-droid"));
        String fd = "22:8F:B2:CF:E9:08:31:C1:49:9E:C3:CC:AF:61:E9:6E:8E:1C:E7:07:66:B9:47:46:72:CE:42:73:34:D4:1C:42";
        b = TermuxStatus.classify("0.118.3", 1002, "org.fdroid.fdroid", fd);
        ok("fdroid by cert (colons)", b.source == TermuxStatus.Source.FDROID && b.usable && b.fix == null);
        b = TermuxStatus.classify("0.118.3+github-debug_arm64-v8a", 1002, null, "deadbeef");
        ok("github by versionName", b.source == TermuxStatus.Source.GITHUB && b.usable);
        b = TermuxStatus.classify("googleplay.2024.01.01", 1000, "com.android.vending", "aa");
        ok("play build refused", b.source == TermuxStatus.Source.PLAY && !b.usable && b.fix != null);
        b = TermuxStatus.classify("0.101", 101, "com.android.vending", "aa");
        ok("old play 0.101 -> OLD", b.source == TermuxStatus.Source.OLD && !b.usable);
        b = TermuxStatus.classify("0.118.0", 118, "com.looker.droidify", "zz");
        ok("droidify installer -> fdroid", b.source == TermuxStatus.Source.FDROID && b.usable);
        b = TermuxStatus.classify("0.118.0", 118, "com.whatever", "zz");
        ok("unknown source usable w/ hint", b.source == TermuxStatus.Source.UNKNOWN && b.usable && b.fix != null);

        // ---- setup command
        ok("setup cmd exact", TermuxStatus.SETUP_CMD.equals(
                "curl -fsSL https://raw.githubusercontent.com/yadavsachin43304-blip/Chhotu/priya-ai/maya-setup.sh | bash"));
        ok("gh login script uses web login", TermuxStatus.GH_LOGIN_SCRIPT.contains("gh auth login --web -h github.com -p https"));

        // ---- probe parser
        String out = "MAYA_PING\ntermux_version=0.118.3\nhome=/data/data/com.termux/files/home\n"
                + "tool_git=1\ntool_gh=1\ntool_ffmpeg=0\ntool_python=1\ntool_node=0\ntool_curl=1\ntool_jq=1\ntool_termux-open-url=1\n"
                + "storage=1\nprops=1\nsetup_missing=ffmpeg nodejs\n"
                + "gh_begin\ngithub.com\n  ✓ Logged in to github.com account yadavsachin43304-blip (keyring)\n"
                + "  - Token scopes: 'gist', 'read:org', 'repo', 'workflow'\ngh_rc=0\ngh_end\n";
        TermuxStatus.Probe p = TermuxStatus.parseProbe(out);
        ok("probe ping", p.ping);
        ok("probe version", "0.118.3".equals(p.termuxVersion));
        ok("probe storage+props", p.storage && p.props);
        ok("probe missing tools", "ffmpeg node".equals(p.missingTools()) && !p.allTools());
        ok("probe setup_missing", "ffmpeg nodejs".equals(p.setupMissing));
        ok("probe gh logged in", p.gh != null && p.gh.loggedIn && "yadavsachin43304-blip".equals(p.gh.user));
        ok("probe gh scopes", p.gh.scopes.contains("repo"));
        p = TermuxStatus.parseProbe("MAYA_PING\nstorage=0\nprops=0\n");
        ok("probe minimal: no gh, no setup", p.ping && !p.storage && !p.props && p.gh == null && p.setupMissing == null
                && p.missingTools().startsWith("git gh"));
        p = TermuxStatus.parseProbe("MAYA_PING\r\ntool_git=1\r\ngh_begin\r\nYou are not logged into any GitHub hosts. To log in, run: gh auth login\r\n");
        ok("probe CRLF + cut before gh_end", p.ping && p.tools.get("git") && p.gh != null && !p.gh.loggedIn);
        ok("probe null", !TermuxStatus.parseProbe(null).ping);
        ok("probe empty no ping", !TermuxStatus.parseProbe("").ping);

        // ---- gh auth status
        TermuxStatus.GhAuth g = TermuxStatus.parseGhAuth("github.com\n  ✓ Logged in to github.com as olduser (/x/hosts.yml)\n", 0);
        ok("gh old format", g.loggedIn && "olduser".equals(g.user));
        g = TermuxStatus.parseGhAuth("github.com\n  X Failed to log in to github.com account sachin (default)\n  - The token in default is invalid.\n", 1);
        ok("gh invalid token", !g.loggedIn && g.tokenInvalid && "sachin".equals(g.user) && g.summary().contains("dobara"));
        g = TermuxStatus.parseGhAuth("You are not logged into any GitHub hosts.", 1);
        ok("gh not logged", !g.loggedIn && !g.tokenInvalid && g.summary().contains("nahi"));
        g = TermuxStatus.parseGhAuth("✓ Logged in to github.com account u1 (keyring)", 1);
        ok("gh ok line but rc=1 -> not logged", !g.loggedIn);
        ok("gh null text", !TermuxStatus.parseGhAuth(null, -1).loggedIn);

        // ---- failure classification
        ok("cls allow-external-apps", TermuxStatus.classifyError("RUN_COMMAND requires allow-external-apps property to be set to true", null, false)
                == TermuxStatus.Problem.NO_EXTERNAL_APPS);
        ok("cls permission", TermuxStatus.classifyError(null, "java.lang.SecurityException: Not allowed to start service Intent requires permission com.termux.permission.RUN_COMMAND", false)
                == TermuxStatus.Problem.NO_PERMISSION);
        ok("cls real android perm text", TermuxStatus.classifyError(null, "java.lang.SecurityException: Not allowed to start service Intent { act=com.termux.RUN_COMMAND } without permission com.termux.permission.RUN_COMMAND", false)
                == TermuxStatus.Problem.NO_PERMISSION);
        ok("cls app in background", TermuxStatus.classifyError(null, "java.lang.IllegalStateException: Not allowed to start service Intent { }: app is in background uid 10123", false)
                == TermuxStatus.Problem.BACKGROUND_BLOCKED);
        ok("cls background", TermuxStatus.classifyError(null, "android.app.BackgroundServiceStartNotAllowedException: Not allowed to start service", false)
                == TermuxStatus.Problem.BACKGROUND_BLOCKED);
        ok("cls fg-start", TermuxStatus.classifyError(null, "ForegroundServiceStartNotAllowedException", false)
                == TermuxStatus.Problem.BACKGROUND_BLOCKED);
        ok("cls bash missing", TermuxStatus.classifyError("Executable /data/data/com.termux/files/usr/bin/bash does not exist", null, false)
                == TermuxStatus.Problem.NOT_OPENED_ONCE);
        ok("cls timeout", TermuxStatus.classifyError(null, null, true) == TermuxStatus.Problem.TIMEOUT);
        ok("cls none", TermuxStatus.classifyError("", "", false) == TermuxStatus.Problem.NONE);
        ok("cls other", TermuxStatus.classifyError("weird", null, false) == TermuxStatus.Problem.OTHER);
        for (TermuxStatus.Problem pr : TermuxStatus.Problem.values()) {
            String fx = TermuxStatus.fix(pr);
            ok("fix text " + pr, pr == TermuxStatus.Problem.NONE ? fx.isEmpty() : !fx.isEmpty());
        }
        ok("fix props has setup cmd", TermuxStatus.fix(TermuxStatus.Problem.NO_EXTERNAL_APPS).contains(TermuxStatus.SETUP_CMD));

        // ---- GithubPlan accepts
        ok("gh status", allowed("status", m()));
        ok("gh clone", allowed("clone", m("repo", "https://github.com/owner/calc.git")));
        GithubPlan.Plan cp = GithubPlan.build("clone", m("repo", "https://github.com/owner/calc.git"));
        ok("clone url normalised + dir", "owner/calc".equals(cp.args[1]) && "calc".equals(cp.args[0]) && cp.timeoutSec >= 300);
        ok("gh pull", allowed("pull", m("project", "calc")));
        ok("gh commit", allowed("commit", m("project", "calc", "message", "add button; echo $(id) \"quoted\"")));
        GithubPlan.Plan cm = GithubPlan.build("commit", m("project", "calc", "message", "x\"; touch /tmp/pwn; echo \""));
        ok("commit msg passed as arg, not in script", cm.blocked == null && !cm.script.contains("pwn") && cm.args[1].contains("pwn"));
        ok("gh push", allowed("push", m("project", "calc", "branch", "main")));
        ok("push has no force", !GithubPlan.build("push", m("project", "calc")).script.contains("--force"));
        ok("commit missing msg refused", refused("commit", m("project", "calc")));
        ok("pull missing project refused", refused("pull", m()));

        // ---- GithubPlan refuses
        for (String act : new String[]{"delete", "delete_repo", "remove", "reset", "force_push", "rm", "Delete", "archive", "rename"}) {
            ok("refuse action " + act, refused(act, m("project", "calc", "repo", "owner/calc")));
        }
        ok("refuse branch --force", refused("push", m("project", "calc", "branch", "--force")));
        ok("refuse push force field", refused("push", m("project", "calc", "force", "true", "extra", "force")));
        ok("refuse msg with reset", refused("commit", m("project", "calc", "message", "git reset --hard")));
        ok("refuse msg with rm", refused("commit", m("project", "calc", "message", "rm -rf all")));
        ok("refuse hindi delete", refused("commit", m("project", "calc", "message", "repo डिलीट करो")));
        ok("refuse unknown action", refused("exec", m("project", "calc")));
        ok("refuse self project PriyaAI", refused("commit", m("project", "PriyaAI", "message", "x")));
        ok("refuse self project priyaself", refused("pull", m("project", "priyaself")));
        ok("refuse self repo url", refused("clone", m("repo", "https://github.com/x/PriyaAI")));
        ok("refuse self clone target", refused("clone", m("repo", "owner/calc", "project", "PriyaSelf")));
        ok("refuse bad project path", refused("pull", m("project", "../etc")));
        ok("refuse bad branch ..", refused("push", m("project", "calc", "branch", "a..b")));

        System.out.println(fails == 0 ? "ALL OK" : (fails + " FAILED"));
        if (fails != 0) System.exit(1);
    }
}
