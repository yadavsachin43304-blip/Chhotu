package com.priya.ai;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * v38-termux: pure (no android) builder for the github_task tool, tested in tests/TermuxStatusCheck.java.
 * Turns one action + its fields into a bash script with positional args (user text is never pasted into the
 * script text, only passed as "$1".. so quotes/`;` in a commit message cannot run anything).
 *
 * SAFETY: no delete of any kind — no `gh repo delete/archive/rename`, no branch delete, no force push, no reset,
 * no `git rm/clean`. Only the actions below exist; anything with delete/remove/reset/force words is BLOCKED.
 * Projects live in ~/PriyaCode/<project>; Maya's own source folders are refused.
 */
final class GithubPlan {

    private GithubPlan() {}

    static final String ROOT = "$HOME/PriyaCode";

    /** Actions that change something (default: run in a visible Termux window). */
    static final Set<String> WRITE = new HashSet<>(Arrays.asList("clone", "pull", "commit", "push", "create_repo", "setup_git"));
    static final Set<String> READ = new HashSet<>(Arrays.asList("status", "list_repos", "list_runs", "view_run", "repo_status"));

    static final class Plan {
        String blocked;      // non-null = refused, show this
        String script;       // bash script ($1.. = args)
        String[] args = new String[0];
        boolean visible;     // run in a visible Termux session
        int timeoutSec = 60;
        String summary = ""; // one line for the progress / log
    }

    private static final Pattern REPO = Pattern.compile("^[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}$|^[A-Za-z0-9._-]{1,100}$");
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9._-]{1,100}$");
    private static final Pattern BRANCH = Pattern.compile("^[A-Za-z0-9._/-]{1,120}$");
    private static final Pattern RUN_ID = Pattern.compile("^[0-9]{1,20}$");
    private static final Pattern URL = Pattern.compile("^https://github\\.com/([A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}?)(?:\\.git)?/?$");

    /** delete / remove / reset / force and their cousins (also enforced by ActionExecutor.forbidden in the app). */
    private static final Pattern DENY = Pattern.compile(
            "(?iu)delete|remove|reset|uninstall|erase|wipe|archive|unarchive|rename|transfer|--force|force-with-lease|\\bforce\\b"
                    + "|\\brm\\b|\\bclean\\b|\\brebase\\b|filter-branch|filter-repo|visibility|हटा|डिलीट|मिटा|रीसेट|hatao|hata do|mitao|mita do");

    static final String DENIED = "BLOCKED: GitHub par delete / remove / reset / force-push / archive / rename jaisa kaam Maya nahi karti "
            + "(safety rule). Repo ya branch delete karna ho to Sachin khud GitHub par karein.";

    /** Common prelude: non-interactive in background, git uses gh's login, identity set once from the GitHub account. */
    private static final String PRE =
            "export GIT_TERMINAL_PROMPT=0 GH_PROMPT_DISABLED=1 GH_NO_UPDATE_NOTIFIER=1 PAGER=cat GH_PAGER=cat\n"
            + "command -v git >/dev/null 2>&1 || { echo 'NEED_SETUP: git nahi hai (Maya > Termux connect > setup command chalao)'; exit 90; }\n"
            + "command -v gh >/dev/null 2>&1 || { echo 'NEED_SETUP: gh nahi hai (pkg install -y gh)'; exit 90; }\n"
            + "gh auth status -h github.com >/dev/null 2>&1 || { echo 'NEED_LOGIN: GitHub login nahi hai (Maya > Termux connect > GitHub login)'; exit 91; }\n"
            + "gh auth setup-git -h github.com >/dev/null 2>&1\n"
            + "if [ -z \"$(git config --global user.email)\" ]; then u=$(gh api user -q .login 2>/dev/null); i=$(gh api user -q .id 2>/dev/null);"
            + " [ -n \"$u\" ] && git config --global user.name \"$u\" && git config --global user.email \"$i+$u@users.noreply.github.com\"; fi\n"
            + "mkdir -p \"$HOME/PriyaCode\"\n";

    static String normRepo(String r) {
        if (r == null) return "";
        r = r.trim();
        java.util.regex.Matcher m = URL.matcher(r);
        if (m.matches()) return m.group(1);
        return r;
    }

    static boolean selfPath(String s) {
        String l = s == null ? "" : s.toLowerCase(Locale.ROOT);
        return l.contains("priyaai") || l.contains("priyaself") || l.contains("selfup") || l.contains(".jks") || l.contains("priya-release");
    }

    private static String f(Map<String, String> a, String k) {
        String v = a == null ? null : a.get(k);
        return v == null ? "" : v.trim();
    }

    private static Plan block(String why) {
        Plan p = new Plan();
        p.blocked = why;
        return p;
    }

    /** Builds the plan. `visibleArg` = "true"/"false"/"" (default by action). */
    static Plan build(String action, Map<String, String> a) {
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        // delete block first: the action name and every field
        if (DENY.matcher(act).find()) return block(DENIED);
        if (a != null) for (Map.Entry<String, String> e : a.entrySet()) {
            if ("message".equals(e.getKey()) || "description".equals(e.getKey())) {
                // free text: only the hard words (a commit message "fix reset button" is still refused — same as the app-wide block)
                if (e.getValue() != null && DENY.matcher(e.getValue()).find()) return block(DENIED);
            } else if (e.getValue() != null && DENY.matcher(e.getValue()).find()) return block(DENIED);
        }
        if (!WRITE.contains(act) && !READ.contains(act)) {
            return block("Ye action nahi hai. Actions: status, list_repos, repo_status, list_runs, view_run, clone, pull, commit, push, create_repo, setup_git.");
        }
        String project = f(a, "project");
        String repo = normRepo(f(a, "repo"));
        String branch = f(a, "branch");
        String msg = f(a, "message");
        String vis = f(a, "visible").toLowerCase(Locale.ROOT);
        if (selfPath(project) || selfPath(repo)) {
            return block("BLOCKED: Maya ka apna source sirf self_* tools se badalta hai, github_task se nahi.");
        }
        if (!project.isEmpty() && !NAME.matcher(project).matches()) return block("Project ka naam galat hai (sirf letters, number, . _ -), jaise 'calculator'.");
        if (!repo.isEmpty() && !REPO.matcher(repo).matches()) return block("Repo galat hai. 'owner/naam', 'naam' ya https://github.com/owner/naam do.");
        if (!branch.isEmpty() && (!BRANCH.matcher(branch).matches() || branch.contains(".."))) return block("Branch ka naam galat hai.");
        if (msg.length() > 500) msg = msg.substring(0, 500);

        Plan p = new Plan();
        StringBuilder s = new StringBuilder(PRE);
        String dir = "\"$HOME/PriyaCode/$1\"";
        switch (act) {
            case "status":
                s = new StringBuilder("export GH_PROMPT_DISABLED=1 PAGER=cat\n"
                        + "command -v gh >/dev/null 2>&1 || { echo 'NEED_SETUP: gh nahi hai'; exit 90; }\n"
                        + "gh auth status -h github.com 2>&1; rc=$?; git --version 2>&1; exit $rc\n");
                p.summary = "GitHub login status";
                break;
            case "setup_git":
                s.append("git config --global --get credential.https://github.com.helper; echo GH_OK\n");
                p.summary = "git ko GitHub login se joda";
                break;
            case "list_repos":
                s.append("gh repo list --limit 30 --json nameWithOwner,visibility,updatedAt -q '.[] | \"\\(.nameWithOwner)  \\(.visibility)  \\(.updatedAt)\"' && echo GH_OK\n");
                p.summary = "repos ki list";
                break;
            case "repo_status":
                if (project.isEmpty()) return block("Kaunsa project? (~/PriyaCode/<project>)");
                p.args = new String[]{project};
                s.append("cd ").append(dir).append(" || { echo 'NO_PROJECT'; exit 92; }\n"
                        + "git status -sb && git log --oneline -5 && git remote -v && echo GH_OK\n");
                p.summary = "project " + project + " ka git status";
                break;
            case "list_runs": {
                String r = repo;
                if (r.isEmpty() && project.isEmpty()) return block("Kis repo ke runs? repo ya project do.");
                p.args = new String[]{project, r};
                s.append("if [ -n \"$2\" ]; then R=(-R \"$2\"); else cd ").append(dir).append(" || { echo 'NO_PROJECT'; exit 92; }; R=(); fi\n"
                        + "gh run list \"${R[@]}\" --limit 10 && echo GH_OK\n");
                p.summary = "GitHub Actions runs";
                break;
            }
            case "view_run": {
                String id = f(a, "run_id");
                if (!RUN_ID.matcher(id).matches()) return block("run_id number do (list_runs se milta hai).");
                p.args = new String[]{project, repo, id};
                s.append("if [ -n \"$2\" ]; then R=(-R \"$2\"); else cd ").append(dir).append(" || { echo 'NO_PROJECT'; exit 92; }; R=(); fi\n"
                        + "gh run view \"$3\" \"${R[@]}\" && { gh run view \"$3\" \"${R[@]}\" --log-failed 2>/dev/null | tail -n 80; true; } && echo GH_OK\n");
                p.summary = "run " + id + " ki detail";
                p.timeoutSec = 90;
                break;
            }
            case "clone": {
                if (repo.isEmpty()) return block("Kaunsa repo clone karna hai? 'owner/naam' do.");
                String name = project.isEmpty() ? repo.substring(repo.lastIndexOf('/') + 1) : project;
                if (!NAME.matcher(name).matches() || selfPath(name)) return block("Project folder ka naam galat hai.");
                p.args = new String[]{name, repo, branch};
                s.append("if [ -d ").append(dir).append("/.git ]; then echo \"Pehle se hai: ~/PriyaCode/$1 — latest la rahi hoon\"; cd ").append(dir)
                        .append(" && git pull --ff-only && echo GH_OK; exit $?; fi\n"
                        + "if [ -e ").append(dir).append(" ]; then echo \"~/PriyaCode/$1 pehle se hai (git repo nahi). Doosra project naam do.\"; exit 93; fi\n"
                        + "if [ -n \"$3\" ]; then gh repo clone \"$2\" ").append(dir).append(" -- -b \"$3\"; else gh repo clone \"$2\" ").append(dir).append("; fi"
                        + " && echo \"cloned to ~/PriyaCode/$1\" && echo GH_OK\n");
                p.summary = "clone " + repo + " → ~/PriyaCode/" + name;
                p.timeoutSec = 600;
                break;
            }
            case "pull":
                if (project.isEmpty()) return block("Kaunsa project? (~/PriyaCode/<project>)");
                p.args = new String[]{project};
                s.append("cd ").append(dir).append(" || { echo 'NO_PROJECT'; exit 92; }\ngit pull --ff-only && echo GH_OK\n");
                p.summary = "pull " + project;
                p.timeoutSec = 300;
                break;
            case "commit":
                if (project.isEmpty()) return block("Kaunsa project? (~/PriyaCode/<project>)");
                if (msg.isEmpty()) return block("Commit message do (kya badla, ek line).");
                p.args = new String[]{project, msg};
                s.append("cd ").append(dir).append(" || { echo 'NO_PROJECT'; exit 92; }\n"
                        + "[ -d .git ] || git init -b main\n"
                        + "git add -A && if git diff --cached --quiet; then echo 'NOTHING_TO_COMMIT: koi badlav nahi'; echo GH_OK; exit 0; fi\n"
                        + "git commit -m \"$2\" && git log --oneline -1 && echo GH_OK\n");
                p.summary = "commit in " + project;
                break;
            case "push":
                if (project.isEmpty()) return block("Kaunsa project push karna hai? (~/PriyaCode/<project>)");
                p.args = new String[]{project, branch};
                s.append("cd ").append(dir).append(" || { echo 'NO_PROJECT'; exit 92; }\n"
                        + "git remote get-url origin >/dev/null 2>&1 || { echo 'NO_REMOTE: pehle create_repo karo'; exit 94; }\n"
                        + "if [ -n \"$2\" ]; then git push -u origin \"HEAD:$2\"; else git push -u origin HEAD; fi && git log --oneline -1 && echo GH_OK\n");
                p.summary = "push " + project + (branch.isEmpty() ? "" : " → " + branch);
                p.timeoutSec = 300;
                break;
            case "create_repo": {
                String name = repo.isEmpty() ? project : repo;
                if (name.isEmpty()) return block("Naye repo ka naam do.");
                String proj = project.isEmpty() ? name.substring(name.lastIndexOf('/') + 1) : project;
                if (!NAME.matcher(proj).matches() || selfPath(proj)) return block("Project folder ka naam galat hai.");
                boolean pub = "public".equalsIgnoreCase(f(a, "visibility_choice")) || "true".equalsIgnoreCase(f(a, "public"));
                String desc = f(a, "description");
                if (desc.length() > 300) desc = desc.substring(0, 300);
                p.args = new String[]{proj, name, pub ? "--public" : "--private", desc, msg.isEmpty() ? "Initial commit (Maya AI)" : msg};
                s.append("mkdir -p ").append(dir).append(" && cd ").append(dir).append(" || exit 92\n"
                        + "[ -d .git ] || git init -b main\n"
                        + "[ -n \"$(ls -A | grep -v '^.git$')\" ] || printf '# %s\\n\\nMade with Maya AI.\\n' \"$1\" > README.md\n"
                        + "git add -A; git diff --cached --quiet || git commit -m \"$5\"\n"
                        + "if git remote get-url origin >/dev/null 2>&1; then echo \"origin pehle se hai: $(git remote get-url origin)\"; git push -u origin HEAD && echo GH_OK; exit $?; fi\n"
                        + "gh repo create \"$2\" \"$3\" --description \"$4\" --source . --remote origin --push && gh repo view \"$2\" --json url -q .url && echo GH_OK\n");
                p.summary = "naya " + (pub ? "public" : "private") + " repo " + name;
                p.timeoutSec = 300;
                break;
            }
            default:
                return block("Ye action nahi hai.");
        }
        p.script = s.toString();
        p.visible = vis.equals("true") || (vis.isEmpty() && WRITE.contains(act));
        if (vis.equals("false")) p.visible = false;
        return p;
    }
}
