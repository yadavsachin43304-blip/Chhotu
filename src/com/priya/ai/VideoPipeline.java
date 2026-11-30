package com.priya.ai;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.net.NetworkInterface;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * v37-video: the "Pro Video Editor" background job (video_edit_job). Turns one of Sachin's voice recordings into a
 * finished faceless video, the way a human editor would, and says every step out loud (PriyaJobs.progress):
 *
 *  1. pick the audio from his hint and CONFIRM it with him (he answers through video_edit_job(reply=...));
 *  2. Termux: mp3 copy in the project folder /sdcard/Maya/projects/<name>;
 *  3. Gemini listens to the audio (transcript with timings, topic, mood, hook, sections);
 *  4. research (Google-grounded) on the niche / visual style;
 *  5. the edit plan (scenes, image prompts, captions, transitions), normalised so the scenes cover the audio exactly;
 *     plan.json / plan.md / captions.srt / captions.ass are written (Termux, else Documents/Maya);
 *  6. scene images in batches of 3 made by the chosen AI app on the screen (Gemini → Meta AI → ChatGPT) through a
 *     nested HeadlessAgent (all its safety gates apply); new files are detected and copied as scene_NN; after 2 app
 *     failures the Nano Banana API makes the rest;
 *  7. before the phone steps the owner-order window is checked (asks him when his last order is older than 20 min);
 *  8. VPN (CapCut is blocked in India): open his VPN app only when he allowed it, else ask and wait max 5 min;
 *  9. CapCut via the screen worker: one ready "timeline video" when ffmpeg works, else the images + audio;
 * 10. the export is verified with ffprobe (captions burnt in with ffmpeg when CapCut did not add them);
 * 11. CapCut failing twice / VPN never on / CapCut missing → full ffmpeg render, and the report says so honestly.
 * The job ends VERIFIED only after the final file passed its check.
 */
final class VideoPipeline {

    private VideoPipeline() {}

    static final String SKILL = "Pro Video Editor";
    static final String SD = "/sdcard";
    static final String MOVIES_OUT = SD + "/Movies/Maya";
    private static final String[] MEDIA_DIRS = {
            SD + "/Pictures", SD + "/DCIM", SD + "/Download", SD + "/Movies",
            SD + "/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images",
            SD + "/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video",
            SD + "/WhatsApp/Media/WhatsApp Images"};

    static final class Opts {
        String audioHint = "", style = "", length = "", imageSource = "", editor = "capcut";
        boolean vpnAppOk;
    }

    // ================================================================== tool entry points

    /** video_edit_job: starts the job, or (reply set) hands Sachin's answer to the job that is waiting for it. */
    static String tool(Context c, JSONObject args) {
        String reply = args.optString("reply", "").trim();
        if (!reply.isEmpty()) return reply(reply);
        Ask w = pending;
        if (w != null) {
            return "Ek video job (" + w.jobId + ") abhi Sachin ke jawab ka intezaar kar raha hai: '" + w.question
                    + "'. Pehle wo jawab video_edit_job(reply=...) se do; naya video tab shuru karna jab wo khatam ho.";
        }
        for (PriyaJobs.Job x : PriyaJobs.all()) {
            if (x.kind.equals("video") && x.status.equals("RUNNING")) {
                return "BLOCKED: ek video job (" + x.id + ") pehle se chal raha hai — stage: " + x.stage + ". Wo khatam hone do ya cancel_background.";
            }
        }
        final Opts o = new Opts();
        o.audioHint = args.optString("audio_hint", "").trim();
        o.style = args.optString("style", "").trim();
        o.length = args.optString("length", "").trim();
        o.imageSource = args.optString("image_source", "").trim();
        o.editor = args.optString("editor", "capcut").trim();
        o.vpnAppOk = args.optBoolean("vpn_app_ok", false);
        String title = "Video edit" + (o.audioHint.isEmpty() ? "" : ": " + GeminiRest.clip(o.audioHint, 36));
        final Context app = c.getApplicationContext();
        PriyaJobs.Job j = PriyaJobs.start(app, "video", title, job -> new Run(app, job, o).run());
        return "JOB_STARTED " + j.id + ": Pro video edit peeche chal raha hai (audio confirm → samajhna → research → plan → images → VPN → CapCut → verify). "
                + "Ye POORA NAHI hua. Har step ki khabar [PROGRESS] mein aayegi. Job beech mein Sachin se sawaal poochhega (SYSTEM NOTE) — "
                + "unka jawab video_edit_job(reply='<unke shabd>') se dena. Asli natija final SYSTEM NOTE / job_status mein.";
    }

    // ================================================================== asking the owner from inside the job

    static final class Ask {
        final String jobId, question;
        volatile String answer;
        Ask(String jobId, String question) { this.jobId = jobId; this.question = question; }
    }

    static volatile Ask pending;

    static String reply(String text) {
        Ask a = pending;
        if (a == null) return "Koi video job abhi jawab ka intezaar nahi kar raha. (Naya video chahiye to video_edit_job bina reply ke.)";
        a.answer = text;
        return "VERIFIED: jawab video job " + a.jobId + " ko de diya ('" + GeminiRest.clip(text, 60) + "'). Job aage badhega; progress aata rahega.";
    }

    interface Check { boolean done(); }

    // ================================================================== one run

    static final class Run {
        final Context c;
        final PriyaJobs.Job j;
        final Opts o;
        boolean termux, ffmpeg;
        String dir = "", name = "", audioPath = "", audioName = "", mp3 = "";
        String planFile = "", assFile = "", timeline = "";
        final List<String> notes = new ArrayList<>();
        VideoPlan plan = new VideoPlan();
        double dur = 0, cut = 0;
        int fromApp = 0, fromApi = 0, reused = 0;
        String imageAppUsed = "";

        Run(Context c, PriyaJobs.Job j, Opts o) { this.c = c; this.j = j; this.o = o; }

        void say(String line) { PriyaJobs.progress(j, line); }

        boolean stop() { return j.cancel; }

        String cancelled() { return "CANCELLED: owner ne roka." + (dir.isEmpty() ? "" : " Ab tak ka kaam: " + dir); }

        /** Asks Sachin through the live session (+ notification) and waits; null = no answer / cancelled / check came true. */
        String ask(String question, int waitSec, Check early) {
            Ask a = new Ask(j.id, question);
            pending = a;
            try {
                String note = "[SYSTEM NOTE, user ne nahi bola] Video job " + j.id + " ko Sachin ka jawab chahiye: " + question
                        + "\nAbhi Sachin se ye EK chhota sawaal apne shabdon mein poochho. Unka jawab aate hi video_edit_job(reply='<unke shabd>') call karo "
                        + "(naya video shuru mat karna). Jawab na dein to job " + (waitSec / 60) + " min baad khud tay karega.";
                if (PriyaJobs.live != null) PriyaJobs.Pacer.finalNote(j.id + "-ask" + System.currentTimeMillis(), note);
                PriyaJobs.notifyOwner(c, "Maya: video ke liye sawaal", question, (j.id + "ask").hashCode());
                PriyaJobs.stage(j, "Sachin ke jawab ka intezaar: " + GeminiRest.clip(question, 80));
                long until = System.currentTimeMillis() + waitSec * 1000L;
                long nextCheck = 0;
                while (System.currentTimeMillis() < until) {
                    if (j.cancel) return null;
                    if (a.answer != null) return a.answer;
                    if (early != null && System.currentTimeMillis() >= nextCheck) {
                        nextCheck = System.currentTimeMillis() + 5000;
                        try { if (early.done()) return null; } catch (Throwable ignored) { }
                    }
                    try { Thread.sleep(500); } catch (InterruptedException e) { return null; }
                }
                return a.answer;
            } finally {
                if (pending == a) pending = null;
            }
        }

        // -------------------------------------------------------------- the pipeline

        String run() throws Exception {
            say("Kaam shuru: Termux aur ffmpeg check kar rahi hoon");
            termux = TermuxBridge.installed(c) && TermuxBridge.permitted(c);
            if (termux) {
                String prob = Studio.ensureFfmpeg(c, j);
                ffmpeg = prob == null;
                if (!ffmpeg) notes.add("ffmpeg/Termux taiyaar nahi (" + GeminiRest.clip(prob.split("\n")[0], 90) + ")");
            } else {
                notes.add("Termux nahi chal raha — plan Documents/Maya mein, ffmpeg wala fallback nahi milega");
            }
            if (stop()) return cancelled();

            // ---- 1. audio: pick + confirm
            String a = pickAudio();
            if (a != null) return a;
            if (stop()) return cancelled();

            // ---- 2. project + mp3
            name = VideoFiles.slug(audioName) + "_" + new SimpleDateFormat("MMdd_HHmm", Locale.ROOT).format(new Date());
            dir = VideoFiles.projectDir(name);
            byte[] understandBytes;
            String understandMime;
            if (termux) {
                say("Project folder bana rahi hoon aur audio ko mp3 mein badal rahi hoon");
                TermuxBridge.bash(c, "mkdir -p \"$1/images\" \"$1/work\" " + FfmpegCmd.q(MOVIES_OUT), new String[]{dir}, 30);
            }
            if (ffmpeg) {
                mp3 = dir + "/audio.mp3";
                String um = dir + "/work/understand.mp3";
                TermuxBridge.Result r = TermuxBridge.bash(c,
                        "ffmpeg -y -v error -i \"$1\" -vn -ac 2 -ar 44100 -b:a 192k \"$2\" && ffmpeg -y -v error -i \"$1\" -vn -ac 1 -ar 22050 -b:a 48k \"$3\" "
                                + "&& stat -c %s \"$3\"", new String[]{audioPath, mp3, um}, 300);
                if (!r.ok || r.exitCode != 0) {
                    return "FAILED: audio ko mp3 mein nahi badal payi (" + GeminiRest.clip(r.err + " " + r.stderr, 200).trim() + "). File: " + audioPath;
                }
                long size = 0;
                try { size = Long.parseLong(r.stdout.trim().split("\\s+")[r.stdout.trim().split("\\s+").length - 1]); } catch (Exception ignored) { }
                dur = Studio.probeDuration(c, mp3);
                if (size > 18L * 1024 * 1024) return "FAILED: audio bahut lamba hai (" + Math.round(dur / 60) + " min) — 60 min tak ka audio do.";
                understandBytes = Studio.readFileDirect(um);
                if (understandBytes == null || understandBytes.length == 0) understandBytes = Studio.readViaTermux(c, um, size);
                understandMime = "audio/mpeg";
                say("Audio mp3 ban gaya (" + Math.round(dur) + " sec), ab Gemini se audio samjha rahi hoon");
            } else {
                mp3 = audioPath;
                understandBytes = Studio.readFileDirect(audioPath);
                if (understandBytes == null && termux) {
                    TermuxBridge.Result st = TermuxBridge.bash(c, "stat -c %s \"$1\"", new String[]{audioPath}, 20);
                    try { understandBytes = Studio.readViaTermux(c, audioPath, Long.parseLong(st.stdout.trim())); } catch (Exception ignored) { }
                }
                if (understandBytes == null) {
                    return "FAILED: audio file padh nahi payi (" + audioPath + "). Maya Menu > Permissions mein 'Music & audio files' Allow karo, ya Termux setup karo.";
                }
                if (understandBytes.length > 18L * 1024 * 1024) return "FAILED: audio file 18 MB se badi hai aur ffmpeg nahi hai jo use chhota kare.";
                understandMime = mimeOf(audioPath);
                dur = androidDuration(audioPath);
                say("Audio mil gaya, ab Gemini se audio samjha rahi hoon");
            }
            if (stop()) return cancelled();

            // ---- 3. understanding
            understand(understandBytes, understandMime);
            if (dur <= 0 && !plan.transcript.isEmpty()) dur = plan.transcript.get(plan.transcript.size() - 1).end;
            if (dur <= 0) return "FAILED: audio ki length pata nahi chali (ffprobe/MediaMetadata dono fail). File: " + audioPath;
            cut = VideoPlan.cutPoint(plan.transcript, dur, VideoPlan.parseLength(o.length));
            if (cut < dur - 0.5) notes.add(String.format(Locale.ROOT, "length %s maangi thi, isliye audio %.1fs par kata (poora %.1fs)", o.length, cut, dur));
            if (stop()) return cancelled();

            // ---- 4. research
            say("Ab is topic ke liye research kar rahi hoon — style, hook, captions");
            try {
                String q = "Main ek faceless short video edit kar raha hoon. Topic: " + nz(plan.topic, "(audio se)") + ". Niche: " + nz(plan.niche, "general")
                        + ". Mood: " + nz(plan.mood, "?") + ". Language: " + nz(plan.language, "Hindi/Hinglish") + ". Style wish: " + nz(o.style, "koi nahi")
                        + ". Batao (short bullets): is niche ke viral faceless videos mein kaunsa visual style, color grade, image types, caption style, "
                        + "hook pattern aur pacing chalta hai (2025-2026), aur kya avoid karna chahiye.";
                plan.research = GeminiRest.clip(GeminiRest.research(c, q), 1800);
                say("Research ho gayi, ab edit plan bana rahi hoon");
            } catch (Exception e) {
                notes.add("research nahi hui (" + GeminiRest.clip(e.getMessage(), 60) + ")");
                say("Research nahi ho payi, bina uske edit plan bana rahi hoon");
            }
            if (stop()) return cancelled();

            // ---- 5. plan
            makePlan();
            say(plan.summaryLine() + ". Ab plan files save kar rahi hoon");
            writePlanFiles();
            if (stop()) return cancelled();

            // ---- 6. images
            String im = makeImages();
            if (im != null) return im;
            if (stop()) return cancelled();

            // ---- 7-11. edit + render
            return edit();
        }

        // -------------------------------------------------------------- 1. audio

        String pickAudio() {
            say("Ab aapka audio dhoondh rahi hoon");
            List<Studio.AudioItem> list = Studio.recentAudio(c, 10);
            if (list.isEmpty()) {
                return "FAILED: phone par koi audio nahi mila. pick_audio_file se Sachin file chun lein, ya Menu > Permissions > 'Music & audio files' Allow karein.";
            }
            List<String> names = new ArrayList<>();
            for (Studio.AudioItem it : list) names.add(it.name == null ? new File(it.path).getName() : it.name);
            int idx = VideoFiles.matchAudio(names, o.audioHint);
            boolean hintHit = idx >= 0 && !o.audioHint.trim().isEmpty();
            if (idx < 0) idx = 0;
            boolean confirmed = false;
            for (int round = 0; round < 3 && !confirmed; round++) {
                Studio.AudioItem it = list.get(idx);
                StringBuilder q = new StringBuilder("Ye audio use karun: '").append(names.get(idx)).append("'");
                if (it.durSec > 0) q.append(" (").append(it.durSec).append(" sec)");
                q.append("? 'Haan' bolo, ya number/naam batao:");
                for (int i = 0; i < Math.min(5, names.size()); i++) q.append(' ').append(i + 1).append(") ").append(GeminiRest.clip(names.get(i), 40));
                String ans = ask(q.toString(), 180, null);
                if (j.cancel) return cancelled();
                if (ans == null) {
                    if (PriyaJobs.live == null && hintHit) {
                        notes.add("audio confirm nahi ho saka (live baat band thi) — hint se mila '" + names.get(idx) + "' use kiya");
                        confirmed = true;
                        break;
                    }
                    return "FAILED: audio confirm nahi hua (3 min jawab nahi aaya). Kuch shuru nahi kiya — Sachin bolein to dobara video_edit_job.";
                }
                int k = VideoFiles.answerChoice(ans, names, idx);
                if (k == idx) { confirmed = true; break; }
                if (k >= 0) { idx = k; confirmed = VideoFiles.yesNo(ans) == Boolean.TRUE || ans.matches(".*\\d.*"); continue; }
                if (k == -2 && round == 2) return "CANCELLED: Sachin ne audio ke liye mana kiya.";
                if (k == -2 && names.size() > 1) { idx = (idx + 1) % names.size(); continue; }
                if (k == -2) return "CANCELLED: Sachin ne audio ke liye mana kiya.";
            }
            if (!confirmed) return "FAILED: audio pakka nahi ho paya (3 baar poochha, jawab saaf nahi). Kuch shuru nahi kiya.";
            audioPath = list.get(idx).path;
            audioName = names.get(idx).replace(" (aapne abhi chuna)", "");
            say("Audio pakka: " + GeminiRest.clip(audioName, 40));
            return null;
        }

        // -------------------------------------------------------------- 3. understanding

        void understand(byte[] audio, String mime) {
            String prompt = "Listen to this whole voice recording (it is the voiceover of a faceless social video). Reply with ONLY one JSON object:\n"
                    + "{\"title\":\"short catchy title\",\"topic\":\"one line\",\"niche\":\"e.g. motivation, finance, horror story, tech\","
                    + "\"mood\":\"e.g. dark suspense / energetic\",\"language\":\"Hindi | Hinglish | English\",\"hook\":\"the strongest line, exact words\","
                    + "\"aspect\":\"9:16\",\"sections\":[{\"name\":\"intro\",\"start\":0}],"
                    + "\"transcript\":[{\"start\":0.0,\"end\":2.4,\"text\":\"exact spoken words\"}]}\n"
                    + "Rules: transcript covers EVERY spoken word in order, one entry per short phrase (2-8 words), times in seconds with 1 decimal, "
                    + "matching the audio exactly. Hindi words in Devanagari, English words in English letters, exactly as spoken (no translation, no summary). "
                    + "Names and numbers exactly right.";
            Exception last = null;
            for (int t = 0; t < 2; t++) {
                try {
                    String raw = GeminiRest.audioText(c, audio, mime, prompt);
                    plan = VideoPlan.parseUnderstanding(raw);
                    say("Audio samajh liya: " + GeminiRest.clip(nz(plan.topic, "topic"), 60) + (plan.mood.isEmpty() ? "" : ", mood " + GeminiRest.clip(plan.mood, 30)));
                    return;
                } catch (Exception e) {
                    last = e;
                }
            }
            plan = new VideoPlan();
            notes.add("audio ki samajh (transcript) nahi mili: " + GeminiRest.clip(last == null ? "" : last.getMessage(), 80) + " — captions nahi honge");
            say("Audio ka transcript nahi mil paya, bina captions ke aage badh rahi hoon");
        }

        // -------------------------------------------------------------- 5. plan

        String rules() {
            try {
                SkillStore.Skill s = new SkillStore(c).find(SKILL);
                if (s != null && s.enabled) return s.instructions;
            } catch (Throwable ignored) { }
            return "";
        }

        void makePlan() {
            String sys = "You are a professional short-form video editor making the EDIT PLAN of a faceless video from a voiceover. "
                    + "Reply with ONLY one JSON object: {\"title\":\"\",\"hook\":\"\",\"caption_style\":\"\",\"music\":\"\",\"scenes\":[{\"start\":0.0,\"end\":3.2,"
                    + "\"visual\":\"what the viewer sees\",\"image_prompt\":\"detailed English prompt for an AI image (subject, setting, lighting, camera, style), no text in image, no visible faces\","
                    + "\"caption\":\"the exact words spoken in this scene\",\"transition\":\"cut|fade|zoom|slide|whoosh|flash|glitch\",\"sfx\":\"optional\"}]}. "
                    + "Rules: scenes cover 0 to the end time with NO gaps and NO overlaps, cut on phrase boundaries of the transcript; a visual change every 3-7 s "
                    + "(never longer than 10 s); the first scene is the hook and must be the strongest image; every image matches the exact words spoken at that moment; "
                    + "one consistent visual style for the whole video; captions = the spoken words (not a summary); straight cuts by default, "
                    + "zoom/whoosh only at section changes, max one flash for a reveal.";
            String rules = rules();
            StringBuilder in = new StringBuilder();
            in.append(String.format(Locale.ROOT, "Video length: %.2f seconds (plan must end exactly at %.2f). Aspect %s.\n", cut, cut, nz(plan.aspect, "9:16")));
            in.append("Topic: ").append(plan.topic).append("\nNiche: ").append(plan.niche).append("\nMood: ").append(plan.mood)
                    .append("\nHook: ").append(plan.hook).append("\nOwner's style wish: ").append(nz(o.style, "(none - choose the best for the niche)")).append('\n');
            if (!plan.sections.isEmpty()) in.append("Sections: ").append(plan.sections).append('\n');
            if (!plan.research.isEmpty()) in.append("Research notes:\n").append(GeminiRest.clip(plan.research, 1500)).append('\n');
            if (!rules.isEmpty()) in.append("Owner's editing playbook (follow it):\n").append(GeminiRest.clip(rules, 1500)).append('\n');
            in.append("Transcript (seconds):\n");
            for (VideoPlan.Line l : plan.transcript) {
                if (l.start >= cut) break;
                in.append(String.format(Locale.ROOT, "[%.1f-%.1f] %s\n", l.start, Math.min(l.end, cut), l.text));
            }
            if (plan.transcript.isEmpty()) in.append("(no transcript available — plan visuals from the topic, captions empty)\n");
            String extra = "";
            for (int t = 0; t < 2; t++) {
                try {
                    String raw = GeminiRest.text(c, sys, in + extra, 150);
                    plan.readScenes(raw);
                    List<String> fixes = plan.normalize(cut);
                    List<String> left = plan.validate(cut);
                    if (left.isEmpty()) {
                        if (fixes.size() > 2) notes.add("plan ki timing " + fixes.size() + " jagah theek ki");
                        return;
                    }
                    extra = "\n\nYour previous plan had these problems, fix them: " + left;
                } catch (Exception e) {
                    extra = "\n\nPrevious reply was not usable (" + GeminiRest.clip(e.getMessage(), 80) + "). Reply with the JSON only.";
                }
            }
            plan.fallbackScenes(cut, o.style);
            notes.add("AI ka plan do baar sahi nahi bana — transcript se apna simple plan (har ~5 sec ek scene) use kiya");
        }

        void writePlanFiles() {
            int[] wh = FfmpegCmd.dims(plan.aspect, true);
            String md = plan.toMarkdown(), js = plan.toJson(), srt = plan.srt(), ass = plan.ass(wh[0], wh[1]);
            if (termux) {
                boolean ok = writeText(dir + "/plan.md", md) & writeText(dir + "/plan.json", js)
                        & writeText(dir + "/captions.srt", srt) & writeText(dir + "/captions.ass", ass);
                if (ok) {
                    planFile = dir + "/plan.md";
                    assFile = dir + "/captions.ass";
                    say("Plan files save ho gayi (plan.md, captions), ab scene images banwa rahi hoon");
                    return;
                }
            }
            try {
                String rel = "Documents/Maya/" + name;
                planFile = Studio.saveShared(c, md.getBytes("UTF-8"), "text/markdown", rel, "plan.md");
                Studio.saveShared(c, js.getBytes("UTF-8"), "application/json", rel, "plan.json");
                Studio.saveShared(c, srt.getBytes("UTF-8"), "application/x-subrip", rel, "captions.srt");
                say("Plan Documents/Maya mein save ho gaya, ab scene images banwa rahi hoon");
            } catch (Exception e) {
                notes.add("plan file save nahi hui: " + GeminiRest.clip(e.getMessage(), 60));
            }
        }

        boolean writeText(String path, String text) {
            TermuxBridge.Result r = TermuxBridge.bash(c, "mkdir -p \"$(dirname \"$1\")\" && printf '%s' \"$2\" > \"$1\" && echo W_OK", new String[]{path, text}, 30);
            return r.ok && r.stdout.contains("W_OK");
        }

        // -------------------------------------------------------------- 6. images

        String makeImages() throws Exception {
            String app = chooseImageApp();
            int n = plan.scenes.size();
            List<Integer> pendingIdx = new ArrayList<>();
            for (int i = 0; i < n; i++) pendingIdx.add(i);
            int appFails = 0;
            final boolean appTried = !app.isEmpty();
            String aspect = Studio.normAspect(plan.aspect);
            while (!pendingIdx.isEmpty() && !app.isEmpty() && appFails < 2) {
                if (stop()) return cancelled();
                if (!ownerWindow("Scene images ke liye " + VideoFiles.appLabel(app) + " screen par chalaun?")) {
                    notes.add("phone chalane ki taaza haan nahi mili — images API se banayi");
                    app = "";
                    break;
                }
                List<Integer> batchIdx = new ArrayList<>(pendingIdx.subList(0, Math.min(3, pendingIdx.size())));
                List<VideoPlan.Scene> batch = new ArrayList<>();
                for (int i : batchIdx) batch.add(plan.scenes.get(i));
                int first = batchIdx.get(0) + 1, last = batchIdx.get(batchIdx.size() - 1) + 1;
                say("Scene " + first + (last > first ? "-" + last : "") + " ki images " + VideoFiles.appLabel(app) + " mein banwa rahi hoon");
                double since = System.currentTimeMillis() / 1000.0 - 2;
                String report;
                try {
                    report = screenWorker(VideoTasks.imageBatch(app, batch, first, o.style, aspect, guideSteps(app)),
                            VideoTasks.recipientsFor(app), true);
                } catch (Exception e) {
                    report = "FAILED: " + e.getMessage();
                }
                if (stop()) return cancelled();
                List<VideoFiles.Found> got = VideoFiles.newImages(listMedia(since), since, dir);
                int used = 0;
                for (int k = 0; k < batchIdx.size() && k < got.size(); k++) {
                    int si = batchIdx.get(k);
                    if (copyScene(got.get(k).path, si)) {
                        plan.scenes.get(si).imageSource = VideoFiles.appLabel(app);
                        pendingIdx.remove(Integer.valueOf(si));
                        used++;
                        fromApp++;
                    }
                }
                imageAppUsed = VideoFiles.appLabel(app);
                if (used < batchIdx.size()) {
                    appFails++;
                    say(VideoFiles.appLabel(app) + " se " + used + "/" + batchIdx.size() + " images hi mili"
                            + (appFails >= 2 ? ", baaki images API se banaungi" : ", phir koshish karti hoon"));
                    if (used == 0 && report != null && report.startsWith("BLOCKED")) appFails = 2;
                } else {
                    say("Scene " + first + (last > first ? "-" + last : "") + " ki images save ho gayi");
                }
            }
            if (!pendingIdx.isEmpty()) {
                if (appTried) notes.add(appFails >= 2 ? (nz(imageAppUsed, "image app") + " 2 baar fail hua — baaki images API se") : "baaki images API se banayi");
                else if (!o.imageSource.toLowerCase(Locale.ROOT).contains("api")) notes.add("Gemini/WhatsApp/ChatGPT app nahi mila — images API se");
                say(pendingIdx.size() + " scene images Nano Banana API se bana rahi hoon");
                for (int idx = 0; idx < pendingIdx.size(); idx++) {
                    if (stop()) return cancelled();
                    int si = pendingIdx.get(idx);
                    if (apiImage(si, aspect)) {
                        fromApi++;
                        pendingIdx.remove(idx);
                        idx--;
                        if (fromApi % 3 == 0) say(fromApi + " images API se ban gayi");
                    }
                }
            }
            for (int si : pendingIdx) {                       // still missing: reuse the nearest scene's image (said honestly)
                String near = nearestImage(si);
                if (near == null) continue;
                if (copyScene(near, si)) { plan.scenes.get(si).imageSource = "copy"; reused++; }
            }
            int have = 0;
            for (VideoPlan.Scene sc : plan.scenes) if (!sc.image.isEmpty()) have++;
            if (have == 0) return "FAILED: ek bhi scene image nahi bani (app aur API dono fail). Plan taiyaar hai: " + planFile;
            if (reused > 0) notes.add(reused + " scene mein image nahi bani, saath wale scene ki image dobara lagayi");
            if (termux) writeText(dir + "/plan.md", plan.toMarkdown());
            say("Saari " + have + " scene images taiyaar (" + fromApp + " app se, " + fromApi + " API se), ab edit ki taiyaari");
            return null;
        }

        String chooseImageApp() {
            String src = o.imageSource.toLowerCase(Locale.ROOT);
            if (src.contains("api") || src.contains("nano") || src.contains("maya") || src.contains("khud")) return "";
            return VideoFiles.pickImageApp(AiTools.installed(c, VideoFiles.GEMINI_PKG), AiTools.installed(c, VideoFiles.WHATSAPP_PKG),
                    AiTools.installed(c, VideoFiles.CHATGPT_PKG), src);
        }

        String guideSteps(String app) {
            try {
                String key = app.equals("meta") ? "meta" : app.equals("chatgpt") ? "chatgpt" : "gemini";
                for (AiTools.Tool t : AiTools.catalog(c)) {
                    if (t.name.toLowerCase(Locale.ROOT).contains(key) && !t.steps.isEmpty()) return t.steps;
                }
            } catch (Throwable ignored) { }
            return "";
        }

        boolean apiImage(int si, String aspect) {
            VideoPlan.Scene sc = plan.scenes.get(si);
            for (int t = 0; t < 2; t++) {
                try {
                    GeminiRest.Media m = GeminiRest.image(c, VideoTasks.appPrompt(sc, o.style, aspect), aspect);
                    String ext = Studio.ext(m.mime);
                    String fn = VideoFiles.imageName(si + 1, ext);
                    String shared = Studio.saveShared(c, m.bytes, m.mime, "Pictures/Maya/" + name, fn);
                    if (termux) {
                        if (!copyScene(shared, si)) continue;
                    } else {
                        sc.image = shared;
                    }
                    sc.imageSource = "api";
                    return true;
                } catch (Exception e) {
                    if (t == 1) notes.add("scene " + (si + 1) + " API image fail: " + GeminiRest.clip(e.getMessage(), 50));
                }
            }
            return false;
        }

        String nearestImage(int si) {
            for (int d = 1; d < plan.scenes.size(); d++) {
                if (si - d >= 0 && !plan.scenes.get(si - d).image.isEmpty()) return plan.scenes.get(si - d).image;
                if (si + d < plan.scenes.size() && !plan.scenes.get(si + d).image.isEmpty()) return plan.scenes.get(si + d).image;
            }
            return null;
        }

        /** Copies an image into the project as scene_NN.ext (Termux; else keeps the gallery copy). */
        boolean copyScene(String src, int si) {
            String ext = VideoFiles.extOf(src);
            if (ext.isEmpty() || ext.equals("heic")) ext = ext.isEmpty() ? "png" : ext;
            String fn = VideoFiles.imageName(si + 1, ext);
            if (termux) {
                String dst = dir + "/images/" + fn;
                TermuxBridge.Result r = TermuxBridge.bash(c, "cp -f \"$1\" \"$2\" && [ -s \"$2\" ] && echo CP_OK", new String[]{src, dst}, 40);
                if (r.ok && r.stdout.contains("CP_OK")) { plan.scenes.get(si).image = dst; return true; }
                byte[] b = Studio.readFileDirect(src);                  // e.g. WhatsApp's private media folder: read with our media permission
                if (b == null || b.length == 0) return false;
                try {
                    String shared = Studio.saveShared(c, b, "image/" + (ext.equals("jpg") ? "jpeg" : ext), "Pictures/Maya/" + name, fn);
                    r = TermuxBridge.bash(c, "cp -f \"$1\" \"$2\" && [ -s \"$2\" ] && echo CP_OK", new String[]{shared, dst}, 40);
                    if (r.ok && r.stdout.contains("CP_OK")) { plan.scenes.get(si).image = dst; return true; }
                    plan.scenes.get(si).image = shared;
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }
            byte[] b = Studio.readFileDirect(src);
            if (b == null || b.length == 0) return false;
            try {
                plan.scenes.get(si).image = Studio.saveShared(c, b, "image/" + (ext.equals("jpg") ? "jpeg" : ext), "Pictures/Maya/" + name, fn);
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        // -------------------------------------------------------------- media listing (Termux find + MediaStore)

        List<VideoFiles.Found> listMedia(double sinceSec) {
            List<VideoFiles.Found> out = new ArrayList<>();
            if (termux) {
                StringBuilder dirs = new StringBuilder();
                for (String d : MEDIA_DIRS) dirs.append(' ').append(FfmpegCmd.q(d));
                TermuxBridge.Result r = TermuxBridge.bash(c, "for d in" + dirs + "; do [ -d \"$d\" ] && find \"$d\" -type f -newermt \"@$1\" "
                        + "-printf '%T@\\t%s\\t%p\\n' 2>/dev/null; done; true", new String[]{String.valueOf((long) sinceSec - 5)}, 60);
                if (r.ok) out.addAll(VideoFiles.parseFind(r.stdout));
            }
            out.addAll(mediaStoreSince(c, sinceSec));
            List<VideoFiles.Found> keep = new ArrayList<>();
            for (VideoFiles.Found f : out) {
                if (f.path.startsWith("/storage/emulated/0/")) f.path = SD + f.path.substring("/storage/emulated/0".length());
                if (f.path.startsWith(SD + "/Maya/") || f.path.startsWith(SD + "/Pictures/Maya/") || f.path.startsWith(MOVIES_OUT + "/")) continue;
                keep.add(f);
            }
            return keep;
        }

        // -------------------------------------------------------------- 7-11. edit

        String edit() throws Exception {
            String ed = o.editor.toLowerCase(Locale.ROOT);
            boolean wantCapcut = !(ed.contains("ffmpeg") || ed.contains("maya") || ed.contains("khud") || ed.equals("none"));
            String why = null;
            if (!wantCapcut) why = "Sachin ne ffmpeg/Maya editor chuna";
            else if (!AiTools.installed(c, VideoTasks.CAPCUT_PKG)) why = "CapCut phone par install nahi hai";
            else if (!ownerWindow("Ab CapCut mein edit karun? Kuch minute phone screen main chalaungi.")) why = "CapCut ke liye phone chalane ki haan nahi mili";
            if (why == null) {
                why = vpnReady();
            }
            if (stop()) return cancelled();
            if (why == null) {
                String r = capcut();
                if (r != null && r.startsWith("VERIFIED")) return r;
                if (r != null && r.startsWith("CANCELLED")) return r;
                why = r == null ? "CapCut 2 baar fail hua" : r;
            }
            return fallback(why);
        }

        /** null = VPN on; else why CapCut cannot run. */
        String vpnReady() {
            say("CapCut ke liye VPN check kar rahi hoon");
            if (VpnState.isOn(probe(c))) { say("VPN on hai"); return null; }
            SharedPreferences sp = c.getSharedPreferences("maya_video", Context.MODE_PRIVATE);
            String pkg = VpnState.pickVpnApp(launcherApps(c), sp.getString("vpn_pkg", ""));
            VpnState.Action act = VpnState.decide(false, pkg, o.vpnAppOk);
            if (act == VpnState.Action.OPEN_VPN_APP) {
                say("VPN band hai, aapki ijazat se VPN app khol kar connect kar rahi hoon");
                try {
                    screenWorker(VideoTasks.vpnConnect(pkg), "", false);
                } catch (Exception e) {
                    notes.add("VPN app nahi chala: " + GeminiRest.clip(e.getMessage(), 50));
                }
                for (int i = 0; i < 6 && !VpnState.isOn(probe(c)); i++) {
                    try { Thread.sleep(1500); } catch (InterruptedException e) { break; }
                }
                if (VpnState.isOn(probe(c))) {
                    sp.edit().putString("vpn_pkg", pkg).apply();
                    say("VPN on ho gaya");
                    return null;
                }
                say("VPN app se connect nahi hua, aapse on karne ko kehti hoon");
            }
            String ans = ask("CapCut India mein VPN ke bina nahi chalta. VPN on kar do — on hote hi main khud aage badhungi (5 min tak rukti hoon). "
                    + "Na karna ho to 'nahi' bolo, main khud ffmpeg se video bana dungi.", 300, () -> VpnState.isOn(probe(c)));
            if (j.cancel) return "owner ne roka";
            for (int i = 0; i < 4 && !VpnState.isOn(probe(c)); i++) {           // answered "on kar diya": give it a moment
                if (ans == null || Boolean.FALSE.equals(VideoFiles.yesNo(ans))) break;
                try { Thread.sleep(2000); } catch (InterruptedException e) { break; }
            }
            if (VpnState.isOn(probe(c))) { say("VPN on mil gaya, ab CapCut"); return null; }
            if (ans != null && Boolean.FALSE.equals(VideoFiles.yesNo(ans))) return "Sachin ne VPN on nahi kiya (mana kiya)";
            return "VPN 5 minute mein on nahi hua";
        }

        /** CapCut, max 2 tries. VERIFIED... on success, CANCELLED..., else the reason it failed (null = generic). */
        String capcut() throws Exception {
            boolean timelineMode = ffmpeg;
            String tl = null, tlName = null;
            double[] durs = new double[plan.scenes.size()];
            for (int i = 0; i < durs.length; i++) durs[i] = plan.scenes.get(i).dur();
            if (timelineMode) {
                say("CapCut ke liye scenes ki timing wala ek timeline video bana rahi hoon (ffmpeg)");
                String t = renderTimeline();
                if (t == null) {
                    tlName = name + "_timeline.mp4";
                    String pub = MOVIES_OUT + "/" + tlName;
                    TermuxBridge.Result r = TermuxBridge.bash(c, "cp -f \"$1\" \"$2\" && touch \"$2\" && echo CP_OK", new String[]{timeline, pub}, 120);
                    if (r.ok && r.stdout.contains("CP_OK")) { Studio.scan(c, pub); tl = pub; }
                    else timelineMode = false;
                } else {
                    notes.add("timeline video nahi bana (" + t + ") — CapCut mein images wala tareeka");
                    timelineMode = false;
                }
            }
            if (!timelineMode) publishImages();
            if (stop()) return "CANCELLED: owner ne roka.";
            String why = null;
            for (int attempt = 1; attempt <= 2; attempt++) {
                if (stop()) return "CANCELLED: owner ne roka.";
                if (!VpnState.isOn(probe(c))) { why = "VPN beech mein band ho gaya"; break; }
                say("CapCut mein edit shuru kar rahi hoon" + (attempt > 1 ? " (doosri koshish)" : ""));
                double since = System.currentTimeMillis() / 1000.0 - 2;
                String task = VideoTasks.capcut(tl, plan.scenes.size(), "Maya", audioName, durs, plan.language, plan.captionStyle, rules());
                String report;
                try { report = screenWorker(task, "", false); } catch (Exception e) { report = "FAILED: " + e.getMessage(); }
                if (stop()) return "CANCELLED: owner ne roka.";
                Boolean exported = VideoFiles.flag(report, "EXPORTED");
                Boolean caps = VideoFiles.flag(report, "CAPTIONS");
                List<VideoFiles.Found> all = listMedia(since);
                List<VideoFiles.Found> vids = new ArrayList<>();
                for (VideoFiles.Found f : all) if (tl == null || !f.path.endsWith(tlName)) vids.add(f);
                VideoFiles.Found v = VideoFiles.newestVideo(vids, since, MOVIES_OUT);
                if (v == null) {
                    why = Boolean.FALSE.equals(exported) ? "CapCut export nahi hua (" + reportTail(report) + ")" : "CapCut ka export phone mein nahi mila";
                    say("CapCut se video file nahi mili" + (attempt < 2 ? ", ek baar aur koshish" : ""));
                    continue;
                }
                say("CapCut ka export mil gaya, ab file verify kar rahi hoon");
                String r = finishCapcut(v.path, !Boolean.TRUE.equals(caps));
                if (r.startsWith("VERIFIED")) return r;
                why = r;
            }
            return why;
        }

        String finishCapcut(String exportPath, boolean needCaptions) {
            String out = MOVIES_OUT + "/" + name + ".mp4";
            if (ffmpeg) {
                FfmpegCmd.Probe p = probeFile(exportPath);
                String bad = FfmpegCmd.checkExport(p, cut);
                if (bad != null) return "CapCut export theek nahi: " + bad;
                String src = dir + "/capcut_export.mp4";
                TermuxBridge.bash(c, "cp -f \"$1\" \"$2\"", new String[]{exportPath, src}, 120);
                String capNote = "captions CapCut ne lagaye";
                if (needCaptions && !assFile.isEmpty() && !plan.captionCues().isEmpty()) {
                    say("CapCut mein captions nahi lage, ffmpeg se captions jala rahi hoon");
                    TermuxBridge.Result r = TermuxBridge.bash(c, FfmpegCmd.burnCaptions(src, assFile, out), null, 1800);
                    if (r.ok && r.stdout.contains("BURN_OK")) capNote = "captions ffmpeg se lagaye (CapCut ne nahi lagaye)";
                    else {
                        TermuxBridge.bash(c, "cp -f \"$1\" \"$2\"", new String[]{src, out}, 120);
                        capNote = "captions NAHI lage (CapCut aur ffmpeg dono fail)";
                    }
                } else {
                    TermuxBridge.bash(c, "cp -f \"$1\" \"$2\"", new String[]{src, out}, 120);
                    if (plan.captionCues().isEmpty()) capNote = "captions nahi (transcript nahi tha)";
                }
                FfmpegCmd.Probe fp = probeFile(out);
                String bad2 = FfmpegCmd.checkExport(fp, cut);
                if (bad2 != null) return "final file check fail: " + bad2;
                Studio.scan(c, out);
                return verified(out, fp, "CapCut (" + capNote + ")");
            }
            long[] m = androidProbe(exportPath);
            if (m == null || m[0] < 200 * 1024 || m[1] <= 0) return "CapCut export padh nahi payi / khaali hai";
            double d = m[1] / 1000.0;
            if (d < cut - 1.5 || d > cut + 4) return String.format(Locale.ROOT, "CapCut export ki length %.1fs, plan %.1fs", d, cut);
            FfmpegCmd.Probe fp = new FfmpegCmd.Probe();
            fp.size = m[0]; fp.duration = d; fp.width = (int) m[2]; fp.height = (int) m[3];
            return verified(exportPath, fp, "CapCut (" + (needCaptions ? "captions CapCut mein nahi lage, ffmpeg na hone se baad mein nahi jala saki" : "captions CapCut ne lagaye") + ")");
        }

        String fallback(String why) throws Exception {
            if (!ffmpeg) {
                return "FAILED: video edit poora nahi hua — " + why + ", aur ffmpeg (Termux) bhi taiyaar nahi jo khud bana sake. "
                        + "Taiyaar hai: plan " + nz(planFile, "(save nahi hua)") + ", scene images Pictures/Maya/" + name + ". "
                        + "Termux + 'pkg install ffmpeg' ho jaye to main poora video khud bana dungi." + notesText();
            }
            say(why + " — isliye ab poora video khud ffmpeg se bana rahi hoon");
            if (timeline.isEmpty()) {
                String t = renderTimeline();
                if (t != null) return "FAILED: ffmpeg render bhi fail hua (" + t + "). Wajah CapCut na chalne ki: " + why + ". Plan: " + planFile + notesText();
            }
            String out = MOVIES_OUT + "/" + name + ".mp4";
            String capNote;
            if (!assFile.isEmpty() && !plan.captionCues().isEmpty()) {
                say("Timeline ban gayi, ab captions jala rahi hoon");
                TermuxBridge.Result r = TermuxBridge.bash(c, FfmpegCmd.burnCaptions(timeline, assFile, out), null, 1800);
                if (r.ok && r.stdout.contains("BURN_OK")) capNote = "captions ke saath";
                else {
                    TermuxBridge.bash(c, "cp -f \"$1\" \"$2\"", new String[]{timeline, out}, 120);
                    capNote = "captions NAHI lage (burn fail: " + GeminiRest.clip(r.stderr, 80) + ")";
                }
            } else {
                TermuxBridge.bash(c, "cp -f \"$1\" \"$2\"", new String[]{timeline, out}, 120);
                capNote = "bina captions (transcript nahi tha)";
            }
            say("Final video verify kar rahi hoon");
            FfmpegCmd.Probe p = probeFile(out);
            String bad = FfmpegCmd.checkExport(p, cut);
            if (bad != null) return "FAILED: final video check fail — " + bad + ". File: " + out + notesText();
            Studio.scan(c, out);
            return verified(out, p, "Maya ka ffmpeg render, " + capNote + " — CapCut nahi chala kyunki: " + why);
        }

        /** Ken-Burns segments + concat + audio into dir/work/timeline.mp4. null = OK, else what failed. */
        String renderTimeline() {
            int[] wh = FfmpegCmd.dims(plan.aspect, true);
            int[] fr = FfmpegCmd.frames(plan.scenes, FfmpegCmd.FPS);
            List<String> segs = new ArrayList<>();
            int n = plan.scenes.size();
            for (int i = 0; i < n; i++) {
                if (stop()) return "owner ne roka";
                VideoPlan.Scene sc = plan.scenes.get(i);
                if (sc.image.isEmpty()) return "scene " + (i + 1) + " ki image nahi";
                String next = i + 1 < n ? plan.scenes.get(i + 1).transition : "cut";
                boolean nextFades = next.equals("fade") || next.equals("slide");
                String seg = dir + "/work/" + String.format(Locale.ROOT, "seg_%03d.mp4", i + 1);
                TermuxBridge.Result r = TermuxBridge.bash(c, FfmpegCmd.segment(sc.image, seg, wh[0], wh[1], fr[i], i, sc.transition, nextFades, true), null, 600);
                if (!r.ok || !r.stdout.contains("SEG_OK")) {
                    r = TermuxBridge.bash(c, FfmpegCmd.segment(sc.image, seg, wh[0], wh[1], fr[i], i, sc.transition, nextFades, false), null, 300);
                    if (!r.ok || !r.stdout.contains("SEG_OK")) return "scene " + (i + 1) + " render fail: " + GeminiRest.clip(r.stderr + r.err, 100);
                }
                segs.add(seg);
                if ((i + 1) % 4 == 0 && i + 1 < n) say("Video scenes " + (i + 1) + "/" + n + " jud gaye");
            }
            String list = dir + "/work/concat.txt";
            if (!writeText(list, FfmpegCmd.concatList(segs))) return "concat list nahi likhi";
            String tl = dir + "/work/timeline.mp4";
            TermuxBridge.Result r = TermuxBridge.bash(c, FfmpegCmd.concatWithAudio(list, mp3, cut, tl), null, 900);
            if (!r.ok || !r.stdout.contains("FINAL_OK")) return "scenes + audio jodna fail: " + GeminiRest.clip(r.stderr + r.err, 100);
            timeline = tl;
            return null;
        }

        /** Images into the gallery so CapCut's newest-first grid shows scene 1 first (scene 1 gets the newest time). */
        void publishImages() {
            int n = plan.scenes.size();
            long base = System.currentTimeMillis() / 1000 - n - 5;
            String gdir = SD + "/Pictures/Maya/" + name;
            for (int k : VideoFiles.publishOrder(n)) {
                VideoPlan.Scene sc = plan.scenes.get(k - 1);
                if (sc.image.isEmpty()) continue;
                if (termux) {
                    String dst = gdir + "/" + VideoFiles.imageName(k, VideoFiles.extOf(sc.image));
                    TermuxBridge.Result r = TermuxBridge.bash(c, "mkdir -p \"$(dirname \"$2\")\" && cp -f \"$1\" \"$2\" && touch -d \"@$3\" \"$2\" && echo P_OK",
                            new String[]{sc.image, dst, String.valueOf(VideoFiles.mtimeFor(k, n, base))}, 30);
                    if (r.ok && r.stdout.contains("P_OK")) Studio.scan(c, dst);
                } else {
                    Studio.scan(c, sc.image);
                }
            }
            say(n + " scene images gallery mein kram se rakh di (scene 1 sabse upar)");
        }

        String screenWorker(String task, String recipients, boolean messages) throws Exception {
            JSONArray scopes = new JSONArray().put("phone");
            if (messages && !recipients.isEmpty()) scopes.put("messages");
            JSONObject sched = new JSONObject().put("task", task).put("recipients", recipients).put("scopes", scopes).put("live", true);
            return new HeadlessAgent(c, sched).attach(j).run();
        }

        /** Owner-order window: his voice in the last 20 min, else ask (5 min). */
        boolean ownerWindow(String question) {
            long now = System.currentTimeMillis();
            if (PriyaJobs.ownerHeardMs == 0 || now - PriyaJobs.ownerHeardMs <= PriyaJobs.ORDER_WINDOW_MS - 60_000) return true;
            String ans = ask(question + " (aapka pichhla order 20 min se purana hai, isliye poochh rahi hoon)", 300, null);
            return ans != null && Boolean.TRUE.equals(VideoFiles.yesNo(ans));
        }

        FfmpegCmd.Probe probeFile(String path) {
            TermuxBridge.Result r = TermuxBridge.bash(c, FfmpegCmd.probe(path), null, 60);
            return FfmpegCmd.parseProbe(r.ok ? r.stdout : "");
        }

        String verified(String path, FfmpegCmd.Probe p, String how) {
            if (termux) writeText(dir + "/plan.md", plan.toMarkdown());
            return String.format(Locale.ROOT, "VERIFIED: video taiyaar aur check ho gaya — %s (%.1f sec, %dx%d, %.1f MB). Editor: %s. "
                            + "Scenes: %d (images %d app se%s, %d API se). Plan: %s. Project: %s.%s",
                    path, p.duration, p.width, p.height, p.size / 1048576.0, how, plan.scenes.size(), fromApp,
                    imageAppUsed.isEmpty() ? "" : " [" + imageAppUsed + "]", fromApi, nz(planFile, "-"), nz(dir, "-"), notesText());
        }

        String notesText() {
            if (notes.isEmpty()) return "";
            return " Dhyan dein: " + String.join("; ", notes) + ".";
        }
    }

    // ================================================================== android helpers

    static String nz(String s, String d) { return s == null || s.trim().isEmpty() ? d : s; }

    static String reportTail(String r) {
        if (r == null) return "";
        String t = r.trim();
        return GeminiRest.clip(t.length() > 160 ? t.substring(t.length() - 160) : t, 160).replace('\n', ' ');
    }

    static String mimeOf(String path) {
        switch (VideoFiles.extOf(path)) {
            case "m4a": case "aac": return "audio/aac";
            case "wav": return "audio/wav";
            case "ogg": case "opus": return "audio/ogg";
            case "flac": return "audio/flac";
            case "amr": return "audio/amr";
            default: return "audio/mpeg";
        }
    }

    static double androidDuration(String path) {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(path);
            String d = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d == null ? -1 : Long.parseLong(d) / 1000.0;
        } catch (Exception e) {
            return -1;
        } finally {
            try { m.release(); } catch (Exception ignored) { }
        }
    }

    /** {size, durationMs, width, height} of a video read with Android's own APIs (needs READ_MEDIA_VIDEO), null = unreadable. */
    static long[] androidProbe(String path) {
        File f = new File(path);
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(path);
            long d = Long.parseLong(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            String w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            String h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            return new long[]{f.length(), d, w == null ? 0 : Long.parseLong(w), h == null ? 0 : Long.parseLong(h)};
        } catch (Exception e) {
            return null;
        } finally {
            try { m.release(); } catch (Exception ignored) { }
        }
    }

    /** Images + videos added since sinceSec according to MediaStore (needs READ_MEDIA_IMAGES / READ_MEDIA_VIDEO). */
    static List<VideoFiles.Found> mediaStoreSince(Context c, double sinceSec) {
        List<VideoFiles.Found> out = new ArrayList<>();
        android.net.Uri[] uris = {MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI};
        String[] perms = Build.VERSION.SDK_INT >= 33
                ? new String[]{"android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO"}
                : new String[]{"android.permission.READ_EXTERNAL_STORAGE", "android.permission.READ_EXTERNAL_STORAGE"};
        for (int i = 0; i < uris.length; i++) {
            if (c.checkSelfPermission(perms[i]) != PackageManager.PERMISSION_GRANTED) continue;
            String[] cols = {MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.DATE_ADDED};
            try (Cursor q = c.getContentResolver().query(uris[i], cols, MediaStore.MediaColumns.DATE_ADDED + " >= ?",
                    new String[]{String.valueOf((long) sinceSec - 5)}, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
                while (q != null && q.moveToNext() && out.size() < 200) {
                    VideoFiles.Found f = new VideoFiles.Found();
                    f.path = q.getString(0);
                    f.size = q.getLong(1);
                    f.mtime = Math.max(q.getLong(2), q.getLong(3));
                    if (f.path != null) out.add(f);
                }
            } catch (Exception ignored) { }
        }
        return out;
    }

    static VpnState.Probe probe(final Context c) {
        return new VpnState.Probe() {
            @Override public List<Boolean> networksVpn() {
                List<Boolean> l = new ArrayList<>();
                try {
                    ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
                    if (cm == null) return l;
                    for (Network n : cm.getAllNetworks()) {
                        NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                        l.add(nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
                    }
                } catch (Throwable ignored) { }
                return l;
            }

            @Override public List<String> upInterfaces() {
                List<String> l = new ArrayList<>();
                try {
                    Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces();
                    if (e == null) return l;
                    for (NetworkInterface ni : Collections.list(e)) if (ni.isUp()) l.add(ni.getName());
                } catch (Throwable ignored) { }
                return l;
            }
        };
    }

    static List<String[]> launcherApps(Context c) {
        List<String[]> out = new ArrayList<>();
        try {
            PackageManager pm = c.getPackageManager();
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (ResolveInfo ri : pm.queryIntentActivities(i, 0)) {
                out.add(new String[]{String.valueOf(ri.loadLabel(pm)), ri.activityInfo.packageName});
            }
        } catch (Throwable ignored) { }
        return out;
    }
}
