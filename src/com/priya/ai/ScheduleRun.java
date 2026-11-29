package com.priya.ai;

import android.app.KeyguardManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * v37-sched: one scheduled run, shared by TaskRunnerService (foreground service, normal path) and
 * ScheduleJobService (fallback when Android refuses the foreground service).
 *
 * Order: claim (no double runs) -> preflight (API key, internet wait, screen/unlock when the task drives the phone)
 * -> HeadlessAgent / AgentRunner (unchanged safety: scopes, delete/remove/reset block, pay-word block, recipients)
 * -> log (ScheduleLog + schedule_runs.jsonl) -> notification EVERY run -> live Maya note (or spoken next time).
 */
final class ScheduleRun {

    private ScheduleRun() {}

    static final long NET_WAIT_MS = 90 * 1000L;
    static final long UNLOCK_WAIT_MS = 5 * 60 * 1000L;
    static final int MAX_NET_RETRIES = 2;
    static final long NET_RETRY_MS = 15 * 60 * 1000L;

    /** Set by UnlockActivity's "Abhi nahi" — run continues without phone steps. */
    static volatile boolean unlockSkipped;

    static void execute(Context c, String id, boolean manual, String trigger) {
        Context ctx = c.getApplicationContext();
        String[] why = new String[1];
        JSONObject s = Scheduler.claim(ctx, id, manual, why);
        if (s == null) return; // not due / already ran / paused — nothing to do (normal for backup jobs)
        if (!manual && s.optLong("catchup_late", 0) > ScheduleMath.MISSED_AFTER_MS && "alarm".equals(trigger)) trigger = "catchup";
        String task = s.optString("task");
        String sid = s.optString("id");

        // ---------------------------------------------------------------- preflight
        if (GeminiRest.key(ctx).trim().isEmpty()) {
            done(ctx, s, "FAILED", "", "Gemini API key save nahi hai — Menu > API (Gemini) mein key daalo, phir 'Abhi chalao'.", trigger, manual);
            return;
        }
        if (!waitForNetwork(ctx, NET_WAIT_MS)) {
            int tries = s.optInt("net_retries", 0);
            if (!manual && tries < MAX_NET_RETRIES) {
                retryLater(ctx, sid, tries + 1);
                PriyaJobs.notifyOwner(ctx, "⏰📶 Internet nahi mila", "\"" + GeminiRest.clip(task, 80) + "\" — 15 minute baad dobara koshish karungi.", sid.hashCode());
                return;
            }
            done(ctx, s, "FAILED", "", "Internet nahi mila (90 sec ruki" + (manual ? "" : ", " + MAX_NET_RETRIES + " baar dobara koshish ki")
                    + ") — data/WiFi on rakho. Battery saver data rokta ho to Maya ko 'Unrestricted' karo.", trigger, manual);
            return;
        }
        String agentId = s.optString("agent_id", "");
        boolean needsScreen = needsScreen(ctx, s);
        String screenNote = "";
        JSONObject runSpec = s;
        if (needsScreen) {
            if (PriyaAccessibilityService.get() == null) {
                screenNote = "Accessibility band thi — phone wale steps nahi ho sakte the (Menu > Permissions > Accessibility on karo).";
            } else if (!screenReady(ctx, task)) {
                screenNote = "Phone lock tha aur unlock nahi hua — sirf bina-screen wala kaam kiya.";
            }
            if (!screenNote.isEmpty() && agentId.isEmpty()) runSpec = withoutPhone(s, screenNote);
        }

        // ---------------------------------------------------------------- run
        String result, status, error = "";
        try {
            result = agentId.isEmpty() ? new HeadlessAgent(ctx, runSpec).run() : AgentRunner.runScheduled(ctx, agentId, manual);
            if (result == null) result = "";
            status = result.startsWith("FAILED") || result.startsWith("BLOCKED") ? "FAILED" : "DONE";
            if (status.equals("FAILED")) error = GeminiRest.clip(result.split("\n", 2)[0], 200);
        } catch (Throwable e) {
            int code = e instanceof GeminiRest.ApiError ? ((GeminiRest.ApiError) e).code : 0;
            error = ScheduleMath.explainError(code, e.getClass().getSimpleName(), e.getMessage());
            result = "";
            status = "FAILED";
        }
        if (!screenNote.isEmpty()) result = "(" + screenNote + ")\n" + result;
        done(ctx, s, status, result, error, trigger, manual);
    }

    /** Records, notifies, tells live Maya. */
    private static void done(Context ctx, JSONObject s, String status, String result, String error, String trigger, boolean manual) {
        String sid = s.optString("id"), task = s.optString("task");
        String shown = !error.isEmpty() && result.trim().isEmpty() ? "FAILED: " + error : result;
        Scheduler.finished(ctx, sid, status, shown, error, trigger, manual);
        boolean ok = "DONE".equals(status);
        String body = ok ? GeminiRest.clip(result, 700) : ("Kyun: " + (error.isEmpty() ? GeminiRest.clip(result, 300) : error)
                + (result.trim().isEmpty() || error.isEmpty() ? "" : "\n" + GeminiRest.clip(result, 400)));
        PriyaJobs.notifyOwner(ctx, (ok ? "⏰✅ " : "⏰⚠️ ") + GeminiRest.clip(task, 60), body, sid.hashCode());
        ScheduleHealth.deliverUnseen(ctx);
    }

    /** Daily AI-tools learning (alarm / backup job / manual). Logged under LEARN, notified every run. */
    static void learn(Context c, boolean manual, String trigger) {
        Context ctx = c.getApplicationContext();
        String r, err = "";
        if (!waitForNetwork(ctx, NET_WAIT_MS)) r = "FAILED: internet nahi mila";
        else {
            try { r = AiTools.learnNow(ctx); } catch (Throwable e) {
                int code = e instanceof GeminiRest.ApiError ? ((GeminiRest.ApiError) e).code : 0;
                err = ScheduleMath.explainError(code, e.getClass().getSimpleName(), e.getMessage());
                r = "FAILED: " + err;
            }
        }
        boolean ok = r.startsWith("VERIFIED");
        if (!ok && err.isEmpty()) err = GeminiRest.clip(r.replaceFirst("^FAILED:\\s*", ""), 200);
        ScheduleLog.Run lr = new ScheduleLog.Run();
        lr.at = System.currentTimeMillis(); lr.trigger = manual ? "manual" : trigger; lr.status = ok ? "DONE" : "FAILED";
        lr.result = GeminiRest.clip(r, 1500); lr.error = ok ? "" : err;
        new ScheduleLog(ctx.getFilesDir()).record(ScheduleJobService.LEARN_ID, "Roz AI tools seekhna", lr);
        PriyaJobs.notifyOwner(ctx, ok ? "📚 Maya ne aaj naye AI tools seekhe" : "📚 AI tools seekhna fail hua",
                GeminiRest.clip(ok ? r.replaceFirst("^VERIFIED: [^\\n]*\\n?", "") : "Kyun: " + err + "\nKal phir koshish hogi.", 600), 0x41494c);
        try { AiTools.armLearning(ctx); } catch (Throwable ignored) { }
    }

    // ---------------------------------------------------------------- preflight helpers

    static boolean online(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable t) {
            return true; // cannot tell: let the request try
        }
    }

    /** After a Doze wake the network firewall is lifted a moment after the foreground service starts — wait for it. */
    static boolean waitForNetwork(Context c, long maxMs) {
        long end = System.currentTimeMillis() + maxMs;
        while (true) {
            if (online(c)) return true;
            if (System.currentTimeMillis() > end) return false;
            try { Thread.sleep(3000); } catch (InterruptedException e) { return online(c); }
        }
    }

    private static void retryLater(Context c, String id, int tries) {
        JSONObject s = Scheduler.get(c, id);
        if (s == null) return;
        try {
            long at = System.currentTimeMillis() + NET_RETRY_MS;
            s.put("net_retries", tries).put("next", at);
            s.remove("running_for");
            Scheduler.put(c, s);
            Scheduler.arm(c, s);
        } catch (Exception ignored) { }
    }

    static boolean needsScreen(Context c, JSONObject s) {
        String agentId = s.optString("agent_id", "");
        if (!agentId.isEmpty()) {
            try {
                AgentStore.Agent a = AgentRunner.store(c).get(agentId);
                return a != null && a.hasTool("phone");
            } catch (Throwable t) { return false; }
        }
        JSONArray sc = s.optJSONArray("scopes");
        if (sc != null) for (int i = 0; i < sc.length(); i++) {
            String v = sc.optString(i);
            if ("phone".equals(v) || "messages".equals(v)) return true;
        }
        return false;
    }

    /** Same schedule without the phone scope, with a note for the model (privileges only go DOWN here). */
    static JSONObject withoutPhone(JSONObject s, String note) {
        try {
            JSONObject o = new JSONObject(s.toString());
            JSONArray in = s.optJSONArray("scopes"), out = new JSONArray();
            if (in != null) for (int i = 0; i < in.length(); i++) {
                String v = in.optString(i);
                if (!"phone".equals(v) && !"messages".equals(v)) out.put(v);
            }
            o.put("scopes", out);
            o.put("task", s.optString("task") + "\n[SYSTEM NOTE: " + note + " Screen/app wale steps mat karo; jo research/likhna ho sake wo karo"
                    + " aur report mein saaf likho ki phone wala hissa baaki hai.]");
            return o;
        } catch (Exception e) {
            return s;
        }
    }

    /** Wakes the screen; when locked, asks Sachin to unlock (full-screen prompt) and waits up to 5 min. */
    @SuppressWarnings("deprecation")
    static boolean screenReady(Context c, String task) {
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        PowerManager.WakeLock wl = null;
        try {
            wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "priya:sched-screen");
            wl.acquire(UNLOCK_WAIT_MS + 60000L);
        } catch (Throwable ignored) { }
        try {
            if (km == null || !km.isKeyguardLocked()) return true;
            unlockSkipped = false;
            UnlockActivity.prompt(c, task);
            long end = System.currentTimeMillis() + UNLOCK_WAIT_MS;
            while (System.currentTimeMillis() < end && !unlockSkipped) {
                if (!km.isKeyguardLocked()) {
                    try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
                    UnlockActivity.clear(c);
                    return true;
                }
                try { Thread.sleep(2000); } catch (InterruptedException e) { break; }
            }
            UnlockActivity.clear(c);
            return !km.isKeyguardLocked();
        } finally {
            if (wl != null) try { if (wl.isHeld()) wl.release(); } catch (Throwable ignored) { }
        }
    }
}
