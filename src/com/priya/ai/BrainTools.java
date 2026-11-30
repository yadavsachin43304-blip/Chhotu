package com.priya.ai;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * v27 "smart brain" tools: research, web pages, text/script, images, voiceover, faceless video, recent audio,
 * email compose, notifications, scheduled tasks. Declarations are appended to the Live tool list; calls are routed
 * here from ActionExecutor's default branch (so the delete hard-block and the owner-order gate still wrap them).
 */
final class BrainTools {

    private BrainTools() {}

    /** Tools that only read/think (no phone action): allowed without a fresh owner order. */
    static final Set<String> READ_ONLY = new HashSet<>(Arrays.asList(
            "web_fetch", "research", "generate_text", "job_status", "list_schedules", "list_recent_audio", "find_best_tool",
            "deep_think", "cancel_background", "list_agents", "agent_report", "agent_approvals",
            "task_status", "pause_task", "cancel_task")); // v37-agent: instant status / stop tools

    // ------------------------------------------------------------------ declaration helpers (Live API schema, upper-case types)

    private static JSONObject str(String d) throws JSONException { return new JSONObject().put("type", "STRING").put("description", d); }
    private static JSONObject integer(String d) throws JSONException { return new JSONObject().put("type", "INTEGER").put("description", d); }
    private static JSONObject bool(String d) throws JSONException { return new JSONObject().put("type", "BOOLEAN").put("description", d); }
    private static JSONObject enumStr(String d, String... v) throws JSONException {
        JSONArray a = new JSONArray();
        for (String s : v) a.put(s);
        return new JSONObject().put("type", "STRING").put("description", d).put("enum", a);
    }
    private static JSONObject fn(String name, String desc, JSONObject props, String... req) throws JSONException {
        JSONObject f = new JSONObject().put("name", name).put("description", desc);
        if (props != null) {
            JSONObject p = new JSONObject().put("type", "OBJECT").put("properties", props);
            if (req.length > 0) {
                JSONArray r = new JSONArray();
                for (String s : req) r.put(s);
                p.put("required", r);
            }
            f.put("parameters", p);
        }
        return f;
    }

    static void declare(JSONArray a) throws JSONException {
        a.put(fn("find_best_tool", "MANAGER MODE, call FIRST for any creative/production job (image, thumbnail, poster, video/reel edit, voiceover, song, script, presentation, website, research, leads). Returns the top 2 AI apps/websites for the job from Maya's AI Tools Guide, whether each app is INSTALLED on this phone, step-by-step phone steps, and the latest learned AI-tool notes.",
                new JSONObject().put("task", str("The job in Sachin's words, e.g. 'YouTube thumbnail banana', 'reel edit with captions', 'Hindi voiceover'")), "task"));
        a.put(fn("research", "Research the web with Google Search and get a factual answer with source links. Use whenever you lack knowledge, need latest info, prices, how-to steps, business leads (e.g. 'cafes in Pune with email'), or are unsure how to do a task.",
                new JSONObject().put("question", str("Exact question, with place/time/details")), "question"));
        a.put(fn("web_fetch", "Open a web page (HTTP GET) and read its text (title + readable content, capped). Use to check a website, read an article, find a contact email on a business site, verify facts.",
                new JSONObject().put("url", str("Full URL"))
                        .put("max_chars", integer("Max characters to return, default 6000, max 20000")), "url"));
        a.put(fn("generate_text", "Write text with a Gemini text model (scripts, captions, emails, proposals, reports, prompts for other AI apps, plans); long results saved to Documents/Priya. OK for prompts/briefs that Maya then types into an AI app, and for emails. For big creative deliverables Sachin wants made in an app (ChatGPT/Claude/Canva...), operate that app instead unless he asks Maya to write it herself.",
                new JSONObject().put("task", str("Exactly what to write, with topic, language (Hinglish/Hindi/English), length, tone, audience"))
                        .put("kind", str("script | caption | email | prompt | report | plan | other"))
                        .put("save_file", bool("true = also save as a .txt file")), "task"));
        a.put(fn("generate_image", "FALLBACK image maker (Nano Banana API), saves to Pictures/Priya. Manager rule: for images first use find_best_tool and operate the right app/website (Canva, Gemini, ChatGPT, Leonardo, Designer...). Use this only when Sachin asks Maya to make it herself, or no suitable app/website is available/working.",
                new JSONObject().put("prompt", str("Detailed English prompt: subject, setting, lighting, camera, style; say 'no text' if no text wanted"))
                        .put("aspect", str("9:16 (shorts/reels, default), 16:9 (YouTube), 1:1, 4:5"))
                        .put("folder", str("Optional sub-folder name")), "prompt"));
        a.put(fn("text_to_speech", "FALLBACK voiceover (WAV, Maya's own voice) saved to Music/Priya. Manager rule: for voiceovers first find_best_tool (ElevenLabs app etc.); use this only if Sachin asks for Maya's voice or no app is available/working.",
                new JSONObject().put("text", str("Exact words to speak"))
                        .put("style", str("Delivery, e.g. 'warm and energetic', 'calm storyteller'")), "text"));
        a.put(fn("list_recent_audio", "List recent audio files on the phone (Downloads, WhatsApp audio/voice notes, Recordings, Music, picked files) with full paths, newest first.",
                new JSONObject().put("limit", integer("How many, default 8"))));
        a.put(fn("pick_audio_file", "Open the Android file picker so Sachin can choose an audio file himself. The chosen file's path arrives later as a SYSTEM NOTE.", null));
        a.put(fn("make_faceless_video", "Make a complete FACELESS video (MP4) from Sachin's voiceover: understands the audio, splits it into scenes, generates one AI image per scene, assembles images + his audio (ken-burns zoom) with ffmpeg in Termux, saves to Movies/Priya and verifies the file. Runs in background: returns JOB_STARTED; the real result comes as a SYSTEM NOTE / job_status. If no audio, can write narration with script_if_no_audio (Maya's voice).",
                new JSONObject().put("audio_path", str("Full path of the audio (from list_recent_audio / picker), or 'latest'. Empty = last picked file."))
                        .put("topic", str("What the video is about (helps scene images)"))
                        .put("style", str("Visual style, e.g. 'cinematic realistic', 'anime', '3D cartoon', 'dark documentary'"))
                        .put("aspect", str("9:16 (default, Shorts/Reels) or 16:9 (YouTube) or 1:1"))
                        .put("ken_burns", bool("Slow zoom motion on images, default true"))
                        .put("script_if_no_audio", str("Only when there is NO audio: the narration text to voice with TTS"))));
        // v37-video: Pro Video Editor job
        a.put(fn("video_edit_job", "PRO VIDEO EDITOR: Sachin ki recording (voiceover) se poora faceless video edit karwao, professional editor ki tarah, background mein: audio chun kar unse CONFIRM, audio samajhna (transcript, mood, hook), research, edit plan (scenes/captions/transitions, plan.md), har scene ki image AI app se screen par (Gemini app > WhatsApp Meta AI > ChatGPT, fail ho to Nano Banana API), VPN check, CapCut mein edit + captions + 1080p export, ffprobe se verify; CapCut na chale to ffmpeg se poora render (saaf batata hai). Returns JOB_STARTED. Job beech mein Sachin se sawaal poochhta hai (SYSTEM NOTE): unka jawab isi tool ko reply mein do.",
                new JSONObject().put("audio_hint", str("Kaunsa audio: Sachin ke shabd, e.g. 'latest', 'horror story wala', file ka naam. Empty = sabse naya"))
                        .put("style", str("Visual style, e.g. 'dark cinematic', 'anime', 'realistic documentary'. Empty = niche ke hisaab se best"))
                        .put("length", str("Video length: '30s', '1 min', 'full' (default = poora audio)"))
                        .put("image_source", str("Optional: gemini | meta | chatgpt | api (Sachin ne koi app kahi ho to)"))
                        .put("editor", str("capcut (default) | ffmpeg (Maya khud render kare)"))
                        .put("vpn_app_ok", bool("true sirf jab Sachin ne kaha ho ki VPN app tum khud khol kar on kar sakti ho"))
                        .put("reply", str("SIRF jab chal rahe video job ne sawaal poochha ho: Sachin ka jawab unke shabdon mein (haan / 2 / VPN on kar diya / nahi)"))));
        a.put(fn("job_status", "Check a background job (video etc.). wait_sec>0 waits for it to finish (max 600).",
                new JSONObject().put("job_id", str("Job id from JOB_STARTED; empty = latest job"))
                        .put("wait_sec", integer("Seconds to wait, default 0"))));
        a.put(fn("email_compose", "Open the Gmail app with a new email already filled (to, subject, body). Does NOT send. To send: read_screen to check the From account and the To address, then click_on_screen 'Send' (only with Sachin's yes or a standing GrowthPilot approval), then wait_for_text 'Sent|Sending'.",
                new JSONObject().put("to", str("Recipient email address"))
                        .put("subject", str("Subject"))
                        .put("body", str("Full email body")), "to", "subject", "body"));
        a.put(fn("notify_owner", "Post a phone notification to Sachin (result, reminder, report).",
                new JSONObject().put("title", str("Short title")).put("text", str("Message")), "title", "text"));
        // v37-sched: weekdays + hourly (were silently stored as "once"), all times IST
        a.put(fn("schedule_task", "Schedule ANY task for later or repeating (e.g. 'kal subah 9 baje', 'roz 8 baje', 'har Monday', 'Mon-Fri 10 baje', 'har 3 ghante'). Maya runs it headlessly at that time with ONLY the allowed tool scopes, then notifies the result; missed runs (phone off) are caught up once or reported. Before calling, confirm with Sachin: the exact task, time, repeat, and which scopes are allowed. All times are India time (IST, Asia/Kolkata).",
                new JSONObject().put("task", str("Exact task text in Sachin's words (what to do, for whom, what output)"))
                        .put("repeat", enumStr("Repeat: once | daily (roz) | weekly (har <din>) | weekdays (Mon-Fri, Sat/Sun chhod ke) | hourly (har N ghante, set every_hours)",
                                "once", "daily", "weekly", "weekdays", "hourly"))
                        .put("time", str("24h time HH:MM in IST (India time, Asia/Kolkata), e.g. 09:00 or 21:30. For hourly: the first run's time; later runs every every_hours hours from it."))
                        .put("date", str("For once: YYYY-MM-DD in IST (resolve 'kal' etc. from today's IST date). Empty = next occurrence of the time."))
                        .put("weekday", str("For weekly: monday..sunday (Hindi bhi chalega: somvar, mangalvar, budhvar, guruvar, shukravar, shanivar, ravivar)"))
                        .put("every_hours", integer("For hourly: every how many hours (1-24, default 4)"))
                        .put("scopes", new JSONObject().put("type", "ARRAY").put("items",
                                new JSONObject().put("type", "STRING").put("enum", new JSONArray().put("phone").put("content").put("messages").put("coding")))
                                .put("description", "Allowed tool groups: phone (open apps, tap, type, read screen), content (images, voiceover, faceless video), messages (WhatsApp/email ONLY to the recipients), coding (Termux). Research, writing, notes and notifications are always allowed."))
                        .put("recipients", str("Only for 'messages': the exact names / phone numbers / emails she may message in this task")),
                "task", "repeat", "time"));
        a.put(fn("list_schedules", "List scheduled tasks with status, next run and last result.", null));
        a.put(fn("set_schedule_status", "Pause, resume or cancel a scheduled task (cancel keeps it in the log, nothing is deleted).",
                new JSONObject().put("id", str("Schedule id")).put("status", enumStr("New status", "paused", "active", "cancelled")), "id", "status"));
        a.put(fn("run_schedule_now", "Run a scheduled task right now (to test it).",
                new JSONObject().put("id", str("Schedule id")), "id"));
        a.put(fn("background_task", "Run a LONG or multi-step job in the background WHILE you keep talking with the owner. USE IT for every phone task with 2+ steps (open app + find chat/item + type/tap, several screens, making something inside an app) and for research, content/video, coding in Termux, reports. Each step is announced to you as a [PROGRESS] note - say it in one short line at once. Returns JOB_STARTED at once - that does NOT mean it is done; the real result arrives later as a SYSTEM NOTE (or ask job_status). Only the tool groups you list are allowed. Never use it for payments, deleting things, or messaging people the owner did not name.",
                new JSONObject().put("task", str("The full job in clear words: goal, inputs (file paths, names), output wanted, language. The worker cannot ask questions, so include everything."))
                        .put("title", str("3-6 word name for the job"))
                        .put("scopes", new JSONObject().put("type", "ARRAY").put("items",
                                new JSONObject().put("type", "STRING").put("enum", new JSONArray().put("phone").put("content").put("messages").put("coding")))
                                .put("description", "Allowed tool groups: phone (open apps, tap, type, read screen - the screen is shared, so do not use phone tools yourself meanwhile), content (images, voiceover, faceless video), messages (WhatsApp/email ONLY to recipients), coding (Termux). Research, writing, notes are always allowed."))
                        .put("recipients", str("Only for 'messages': exact names / numbers / emails the owner named"))
                        .put("mode", enumStr("v37-agent: auto (default) = plan first for multi-step / creative / coding / research jobs, direct one-shot for simple ones; plan = always think + written plan + step-by-step verify; direct = old one-shot worker", "auto", "plan", "direct")),
                "task"));
        a.put(fn("cancel_background", "Stop a background job right now (owner said stop / ruko / cancel). Empty job_id = stop every running background job.",
                new JSONObject().put("job_id", str("Job id from JOB_STARTED; empty = all"))));
        a.put(fn("deep_think", "Think hard about a difficult problem before acting (strategy, maths, code design, many constraints, planning, debugging). Takes 10-40 seconds: say one short line first. Returns FINAL / STEPS / RISKS / UNSURE; judge it yourself, then act. Use search=true if it needs current facts.",
                new JSONObject().put("problem", str("The problem with all numbers, constraints and the goal"))
                        .put("context", str("Optional: what is already known or tried"))
                        .put("search", bool("true = may use Google Search, default false")), "problem"));
        AgentTools.declare(a);
        AgentLoop.declare(a); // v37-agent
        SelfUpdate.declare(a);
    }

    // ------------------------------------------------------------------ dispatch

    /** Returns null when the tool is not one of ours. */
    static String run(Context ctx, String name, JSONObject args) {
        switch (name) {
            case "research": {
                String q = args.optString("question", "");
                if (q.trim().isEmpty()) return "Sawaal do.";
                try { return "RESEARCH RESULT:\n" + GeminiRest.research(ctx, q); }
                catch (Exception e) { return "FAILED: research nahi hua — " + e.getMessage() + ". web_fetch se kisi site ko seedha padho ya web_search se browser kholo."; }
            }
            case "find_best_tool":   return AiTools.findBest(ctx, args.optString("task", ""));
            case "web_fetch":        return Studio.webFetch(args.optString("url", ""), args.optInt("max_chars", 6000));
            case "generate_text":    return Studio.generateText(ctx, args.optString("task", ""), args.optString("kind", ""), args.optBoolean("save_file", false));
            case "generate_image":   return Studio.generateImage(ctx, args.optString("prompt", ""), args.optString("aspect", "9:16"), args.optString("folder", ""));
            case "text_to_speech":   return Studio.tts(ctx, args.optString("text", ""), args.optString("style", ""));
            case "list_recent_audio":return Studio.listRecentAudio(ctx, args.optInt("limit", 8));
            case "pick_audio_file":  return pickAudio(ctx);
            case "make_faceless_video":
                return Studio.startFacelessVideo(ctx, args.optString("audio_path", ""), args.optString("topic", ""), args.optString("style", ""),
                        args.optString("aspect", "9:16"), args.optBoolean("ken_burns", true), args.optString("script_if_no_audio", ""));
            case "video_edit_job":   return VideoPipeline.tool(ctx, args);   // v37-video
            case "job_status":       return PriyaJobs.status(args.optString("job_id", ""), args.optInt("wait_sec", 0));
            case "email_compose":    return emailCompose(ctx, args.optString("to", ""), args.optString("subject", ""), args.optString("body", ""));
            case "notify_owner":
                PriyaJobs.notifyOwner(ctx, "Maya: " + args.optString("title", ""), args.optString("text", ""), (int) SystemClock.uptimeMillis());
                return "VERIFIED: notification bhej di.";
            case "schedule_task":    return Scheduler.createFromTool(ctx, args);
            case "list_schedules":   return Scheduler.describeAll(ctx);
            case "set_schedule_status": return Scheduler.setStatus(ctx, args.optString("id", ""), args.optString("status", ""));
            case "run_schedule_now": return Scheduler.runNow(ctx, args.optString("id", ""));
            case "background_task":  return backgroundTask(ctx, args);
            case "cancel_background":return PriyaJobs.cancel(args.optString("job_id", ""));
            case "deep_think": {
                String p = args.optString("problem", "");
                if (p.trim().length() < 5) return "Problem saaf likho.";
                try {
                    return "DEEP_THINK RESULT (khud parakho, phir kaam karo):\n"
                            + GeminiRest.think(ctx, p, args.optString("context", ""), args.optBoolean("search", false));
                } catch (Exception e) {
                    return "FAILED: gehri soch nahi chali — " + e.getMessage() + ". Khud step-by-step soch kar aage badho.";
                }
            }
            default:
                if (AgentTools.NAMES.contains(name)) return AgentTools.run(ctx, name, args);
                if (AgentLoop.NAMES.contains(name)) return AgentLoop.tool(ctx, name, args); // v37-agent
                if (SelfUpdate.isSelfTool(name)) return SelfUpdate.run(ctx, name, args);
                return null;
        }
    }

    /** Starts a HeadlessAgent for the owner's live order; same guards as a scheduled run (scopes, recipients, no delete/pay). */
    private static String backgroundTask(Context ctx, JSONObject args) {
        String task = args.optString("task", "").trim();
        if (task.length() < 8) return "Kaam poori tarah likho (kya, kis file par, output kya) — ye worker beech mein sawaal nahi poochh sakta.";
        String recipients = args.optString("recipients", "").trim();
        JSONArray in = args.optJSONArray("scopes"), sc = new JSONArray();
        boolean phone = false;
        StringBuilder dropped = new StringBuilder();
        if (in != null) {
            for (int i = 0; i < in.length(); i++) {
                String s = in.optString(i);
                if (!(s.equals("phone") || s.equals("content") || s.equals("messages") || s.equals("coding"))) continue;
                if (s.equals("messages") && recipients.isEmpty()) { dropped.append("messages (recipient nahi diya) "); continue; }
                sc.put(s);
                if (s.equals("phone")) phone = true;
            }
        }
        String title0 = args.optString("title", "").trim();
        java.util.List<String> scl = new java.util.ArrayList<>();
        for (int i = 0; i < sc.length(); i++) scl.add(sc.optString(i));
        if (TaskPlan.needsPlan(task, scl, args.optString("mode", "auto"))) { // v37-agent: think → plan → act → verify
            try {
                JSONObject ps = new JSONObject().put("task", task).put("recipients", recipients).put("scopes", sc).put("live", true);
                String r = AgentLoop.start(ctx, ps, title0.isEmpty() ? GeminiRest.clip(task.replace('\n', ' '), 48) : title0, phone);
                return dropped.length() > 0 ? r + " (hataye gaye scopes: " + dropped + ")" : r;
            } catch (Exception e) {
                return "FAILED: background kaam shuru nahi hua — " + e.getMessage();
            }
        }
        int running = 0;
        for (PriyaJobs.Job x : PriyaJobs.all()) if (x.kind.equals("bg") && x.status.equals("RUNNING")) running++;
        if (running >= 3) return "BLOCKED: pehle se 3 background kaam chal rahe hain. Ek khatam hone do ya cancel_background karo.";
        try {
            JSONObject sched = new JSONObject().put("task", task).put("recipients", recipients).put("scopes", sc).put("live", true);
            final HeadlessAgent agent = new HeadlessAgent(ctx, sched);
            String title = args.optString("title", "").trim();
            if (title.isEmpty()) title = GeminiRest.clip(task.replace('\n', ' '), 48);
            PriyaJobs.Job j = PriyaJobs.start(ctx, "bg", title, jb -> agent.attach(jb).run());
            return "JOB_STARTED: " + j.id + " (" + title + ") peeche chal raha hai" + (running > 0 ? " — pehle ke kaam ke baad shuru hoga (line mein)" : "") + ". "
                    + "Ye 'ho gaya' NAHI hai. Tools allowed: " + (sc.length() == 0 ? "sirf research/likhna/notes" : sc.toString())
                    + (dropped.length() > 0 ? "; hataye gaye: " + dropped : "") + ". "
                    + (phone ? "Phone scope hai: jab tak ye chale, screen/phone tools khud mat chalao. " : "")
                    + "Owner se baat karti raho; har step ki chhoti khabar [PROGRESS] note mein aayegi (ek line mein bolna), aur asli natija final SYSTEM NOTE mein, ya job_status se dekho.";
        } catch (Exception e) {
            return "FAILED: background kaam shuru nahi hua — " + e.getMessage();
        }
    }

    private static String pickAudio(Context ctx) {
        try {
            Intent i = new Intent(ctx, BrainActivity.class).putExtra("page", "pick_audio").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PriyaAccessibilityService a = PriyaAccessibilityService.get();
            if (a != null) a.startActivity(i); else ctx.startActivity(i);
            return "File picker khol diya. Sachin file chunega; chuni hui file ka path SYSTEM NOTE mein aayega — tab tak intezaar karo (abhi kuch 'ho gaya' mat bolo).";
        } catch (Exception e) {
            return "FAILED: picker nahi khula. Sachin Menu > Studio se audio chun sakte hain.";
        }
    }

    private static String emailCompose(Context ctx, String to, String subject, String body) {
        to = to.trim();
        if (!to.matches("[^@\\s,;]+@[^@\\s,;]+\\.[^@\\s,;]+")) return "Sahi email address do (ek hi).";
        String uri = "mailto:" + Uri.encode(to) + "?subject=" + Uri.encode(subject) + "&body=" + Uri.encode(body);
        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse(uri))
                .putExtra(Intent.EXTRA_EMAIL, new String[]{to})
                .putExtra(Intent.EXTRA_SUBJECT, subject)
                .putExtra(Intent.EXTRA_TEXT, body)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        i.setPackage("com.google.android.gm");
        try {
            PriyaAccessibilityService a = PriyaAccessibilityService.get();
            if (a != null) a.startActivity(i); else ctx.startActivity(i);
        } catch (Exception e) {
            try {
                i.setPackage(null);
                ctx.startActivity(i);
            } catch (Exception e2) {
                return "FAILED: Gmail / email app nahi khula.";
            }
        }
        PriyaAccessibilityService a = PriyaAccessibilityService.get();
        if (a == null) return "UNVERIFIED: email compose kholne ki request bheji (Accessibility band hai, check nahi kar sakti). Email BHEJA NAHI gaya.";
        String user = to.toLowerCase(Locale.ROOT);
        for (int k = 0; k < 14; k++) {
            SystemClock.sleep(500);
            String s = a.dumpScreen(3000).toLowerCase(Locale.ROOT);
            if (s.contains(user) || (s.contains(user.substring(0, user.indexOf('@'))) && s.contains("compose"))) {
                return "VERIFIED: Gmail compose khula, To = " + to + ", subject aur body bhare hain. Email abhi BHEJA NAHI gaya. "
                        + "Bhejne se pehle read_screen se 'From' account dekho (GrowthPilot ke liye growthpilotconsulting1@gmail.com), "
                        + "phir click_on_screen 'Send' aur wait_for_text 'Sent|Sending|भेजा' — tabhi 'bhej diya' bolna.";
            }
        }
        return "PARTIAL: email app khula par screen par To address confirm nahi hua (abhi app: " + PriyaAccessibilityService.currentPackage
                + "). read_screen se dekho; zarurat ho to type_text se To/Subject/Body bharo. Email BHEJA NAHI gaya.";
    }
}
