package com.priya.ai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.regex.Pattern;

/**
 * Plain-JVM checks for the v37 video pipeline's pure parts (not part of the APK: build.sh compiles only src/).
 * Run:  javac -encoding UTF-8 -d /tmp/vp src/com/priya/ai/MiniJson.java src/com/priya/ai/VideoPlan.java \
 *           src/com/priya/ai/VideoFiles.java src/com/priya/ai/VpnState.java src/com/priya/ai/FfmpegCmd.java \
 *           src/com/priya/ai/VideoTasks.java tests/VideoPipelineCheck.java
 *       java -cp /tmp/vp com.priya.ai.VideoPipelineCheck
 */
public class VideoPipelineCheck {
    static int fails = 0, passes = 0;

    static void ok(String what, boolean cond, Object got) {
        if (cond) passes++;
        else fails++;
        System.out.println((cond ? "PASS " : "FAIL ") + what + (got == null ? "" : " -> " + got));
    }

    static boolean contiguous(VideoPlan p, double dur) {
        if (p.scenes.isEmpty()) return false;
        if (Math.abs(p.scenes.get(0).start) > 1e-6) return false;
        if (Math.abs(p.scenes.get(p.scenes.size() - 1).end - dur) > 1e-6) return false;
        for (int i = 1; i < p.scenes.size(); i++) if (Math.abs(p.scenes.get(i).start - p.scenes.get(i - 1).end) > 1e-9) return false;
        for (VideoPlan.Scene s : p.scenes) if (s.dur() <= 0) return false;
        return true;
    }

    public static void main(String[] x) {
        // ---------------------------------------------------------------- understanding parse
        String und = "Sure! Here it is:\n```json\n{\"title\":\"Raat ka Raaz\",\"topic\":\"ek purani haveli ki kahani\",\"niche\":\"horror story\","
                + "\"mood\":\"dark suspense\",\"language\":\"Hindi\",\"hook\":\"Us raat haveli mein koi tha\",\"aspect\":\"9:16\","
                + "\"sections\":[{\"name\":\"intro\",\"start\":\"0:00\"},{\"name\":\"twist\",\"start\":12.5}],"
                + "\"transcript\":[{\"start\":\"00:00.0\",\"end\":\"2.4s\",\"text\":\"Us raat haveli mein koi tha\"},"
                + "{\"start\":2.4,\"end\":5.1,\"text\":\"दरवाज़ा अपने आप खुला\"},{\"start\":5.1,\"text\":\"aur phir\"},"
                + "{\"start\":\"0:07\",\"end\":10.0,\"text\":\"ek awaaz aayi\"},{\"start\":10.0,\"end\":21.7,\"text\":\"main bhaaga\"}]}\n```";
        VideoPlan p = VideoPlan.parseUnderstanding(und);
        ok("understanding title", "Raat ka Raaz".equals(p.title), p.title);
        ok("understanding transcript count", p.transcript.size() == 5, p.transcript.size());
        ok("missing end = next start", Math.abs(p.transcript.get(2).end - 7.0) < 1e-9, p.transcript.get(2).end);
        ok("time '00:00.0'/'2.4s'", p.transcript.get(0).start == 0 && Math.abs(p.transcript.get(0).end - 2.4) < 1e-9, null);
        ok("sections read", p.sections.size() == 2, p.sections);
        boolean threw = false;
        try { VideoPlan.parseUnderstanding("sorry, I cannot"); } catch (IllegalArgumentException e) { threw = true; }
        ok("non-JSON understanding throws", threw, null);

        // ---------------------------------------------------------------- plan parse + coverage (gaps, overlaps, short, long, outside)
        double dur = 21.7;
        String planJs = "{\"hook\":\"Us raat...\",\"caption_style\":\"bold yellow\",\"scenes\":["
                + "{\"start\":0.3,\"end\":2.4,\"visual\":\"dark haveli at night\",\"image_prompt\":\"old haveli, moonlight\",\"caption\":\"Us raat haveli mein koi tha\",\"transition\":\"Cross dissolve\"},"
                + "{\"start\":2.9,\"end\":5.5,\"visual\":\"door opening\",\"caption\":\"दरवाज़ा अपने आप खुला\",\"transition\":\"punch in\"},"   // gap 0.5 + overlap below
                + "{\"start\":5.1,\"end\":5.6,\"image_prompt\":\"shadow\",\"caption\":\"aur phir\"},"                                     // too short
                + "{\"start\":5.6,\"end\":10.0,\"image_prompt\":\"ear, sound waves\",\"caption\":\"ek awaaz aayi\",\"transition\":\"whoosh\"},"
                + "{\"start\":10.0,\"end\":21.0,\"image_prompt\":\"running in corridor\",\"caption\":\"main bhaaga bahut tez andhere mein bina peeche dekhe\"},"  // too long
                + "{\"start\":25,\"end\":28,\"image_prompt\":\"after audio\"}]}";
        p.readScenes(planJs);
        ok("plan scenes read", p.scenes.size() == 6, p.scenes.size());
        ok("transition mapping dissolve->fade", "fade".equals(p.scenes.get(0).transition), p.scenes.get(0).transition);
        ok("transition mapping punch->zoom", "zoom".equals(p.scenes.get(1).transition), p.scenes.get(1).transition);
        ok("image prompt from visual", "door opening".equals(p.scenes.get(1).imagePrompt), p.scenes.get(1).imagePrompt);
        List<String> fixes = p.normalize(dur);
        ok("normalize reported fixes", fixes.size() >= 4, fixes);
        ok("coverage: contiguous 0..dur, no gaps/overlaps", contiguous(p, dur), null);
        ok("validate clean", p.validate(dur).isEmpty(), p.validate(dur));
        boolean lenOk = true;
        for (VideoPlan.Scene s : p.scenes) if (s.dur() < VideoPlan.MIN_SCENE - VideoPlan.EPS || s.dur() > VideoPlan.MAX_SCENE + VideoPlan.EPS) lenOk = false;
        ok("scene lengths within 1.2..10 s", lenOk, p.scenes.size());
        boolean noAfter = true;
        for (VideoPlan.Scene s : p.scenes) if (s.imagePrompt.contains("after audio")) noAfter = false;
        ok("scene after audio end dropped", noAfter, null);
        boolean capKept = false;
        for (VideoPlan.Scene s : p.scenes) if (s.caption.contains("aur phir")) capKept = true;
        ok("merged short scene keeps its caption", capKept, null);
        ok("total = duration", Math.abs(p.total() - dur) < 1e-9, p.total());

        // validate catches a broken plan
        VideoPlan bad = new VideoPlan();
        VideoPlan.Scene a1 = new VideoPlan.Scene(); a1.start = 0; a1.end = 4; a1.imagePrompt = "x";
        VideoPlan.Scene a2 = new VideoPlan.Scene(); a2.start = 5; a2.end = 9; a2.imagePrompt = "y";
        VideoPlan.Scene a3 = new VideoPlan.Scene(); a3.start = 8; a3.end = 10; a3.imagePrompt = "";
        bad.scenes.addAll(Arrays.asList(a1, a2, a3));
        List<String> probs = bad.validate(12);
        ok("validate finds gap", probs.toString().contains("gap"), probs);
        ok("validate finds overlap", probs.toString().contains("overlap"), null);
        ok("validate finds empty prompt + wrong end", probs.toString().contains("khaali") && probs.toString().contains("end"), null);

        // random plans → always contiguous after normalize
        Random rnd = new Random(7);
        boolean allGood = true;
        for (int t = 0; t < 300; t++) {
            VideoPlan r = new VideoPlan();
            double d = 5 + rnd.nextDouble() * 120;
            int n = 1 + rnd.nextInt(25);
            for (int i = 0; i < n; i++) {
                VideoPlan.Scene s = new VideoPlan.Scene();
                s.start = rnd.nextDouble() * d * 1.1;
                s.end = rnd.nextInt(10) == 0 ? Double.NaN : s.start + rnd.nextDouble() * 14;
                s.imagePrompt = rnd.nextBoolean() ? "p" + i : "";
                s.caption = "word " + i + " more words here";
                r.scenes.add(s);
            }
            r.normalize(d);
            if (!contiguous(r, d) || !r.validate(d).isEmpty()) { allGood = false; System.out.println("   random plan " + t + " bad: " + r.validate(d)); break; }
        }
        ok("300 random plans normalize to valid coverage", allGood, null);

        // fallback scenes
        VideoPlan fb = VideoPlan.parseUnderstanding(und);
        fb.fallbackScenes(dur, "dark cinematic");
        ok("fallback (transcript) coverage", contiguous(fb, dur) && fb.validate(dur).isEmpty(), fb.scenes.size());
        VideoPlan fb2 = new VideoPlan();
        fb2.fallbackScenes(47.3, "");
        ok("fallback (no transcript) coverage", contiguous(fb2, 47.3) && fb2.validate(47.3).isEmpty(), fb2.scenes.size());

        // length
        ok("parseLength 30s", VideoPlan.parseLength("30s") == 30, VideoPlan.parseLength("30s"));
        ok("parseLength 1 min", VideoPlan.parseLength("1 min") == 60, null);
        ok("parseLength 1:30", VideoPlan.parseLength("1:30") == 90, null);
        ok("parseLength full", VideoPlan.parseLength("full") == 0, null);
        ok("cutPoint ends on a phrase", Math.abs(VideoPlan.cutPoint(p.transcript, dur, 9) - 7.0) < 1e-9,
                VideoPlan.cutPoint(p.transcript, dur, 9));
        ok("cutPoint full when target 0", VideoPlan.cutPoint(p.transcript, dur, 0) == dur, null);

        // captions
        String srt = p.srt();
        ok("srt first cue", srt.startsWith("1\n00:00:00,000 --> "), srt.substring(0, Math.min(40, srt.length())).replace('\n', '|'));
        ok("srt devanagari kept", srt.contains("दरवाज़ा"), null);
        String ass = p.ass(1080, 1920);
        ok("ass devanagari font", ass.contains("Noto Sans Devanagari") && ass.contains("PlayResY: 1920"), null);
        boolean cuesOk = true;
        for (VideoPlan.Line l : p.captionCues()) if (l.text.split("\\s+").length > 5 || l.end <= l.start) cuesOk = false;
        ok("caption cues max 5 words, positive length", cuesOk, p.captionCues().size());
        ok("plan json + md", p.toJson().contains("\"scenes\"") && p.toMarkdown().contains("## Scenes"), null);

        // ---------------------------------------------------------------- VPN stubs
        ok("VPN via TRANSPORT_VPN", VpnState.isOn(probe(Arrays.asList(false, true), Collections.<String>emptyList())), null);
        ok("VPN via tun0", VpnState.isOn(probe(Collections.<Boolean>emptyList(), Arrays.asList("wlan0", "tun0"))), null);
        ok("no VPN (wlan only)", !VpnState.isOn(probe(Arrays.asList(false), Arrays.asList("wlan0", "rmnet_data0", "lo"))), null);
        ok("null probe = off", !VpnState.isOn(null), null);
        ok("decide on → proceed", VpnState.decide(true, null, false) == VpnState.Action.PROCEED, null);
        ok("decide app+allowed → open", VpnState.decide(false, "ch.protonvpn.android", true) == VpnState.Action.OPEN_VPN_APP, null);
        ok("decide app NOT allowed → ask", VpnState.decide(false, "ch.protonvpn.android", false) == VpnState.Action.ASK_OWNER, null);
        ok("decide no app → ask", VpnState.decide(false, null, true) == VpnState.Action.ASK_OWNER, null);
        List<String[]> apps = Arrays.asList(new String[]{"Maya AI", "com.priya.ai"}, new String[]{"Super VPN Fast", "com.some.vpn.app"},
                new String[]{"Proton VPN", "ch.protonvpn.android"});
        ok("pickVpnApp known first", "ch.protonvpn.android".equals(VpnState.pickVpnApp(apps, "")), VpnState.pickVpnApp(apps, ""));
        ok("pickVpnApp remembered wins", "com.some.vpn.app".equals(VpnState.pickVpnApp(apps, "com.some.vpn.app")), null);
        ok("pickVpnApp none", VpnState.pickVpnApp(Collections.singletonList(new String[]{"WhatsApp", "com.whatsapp"}), "") == null, null);

        // ---------------------------------------------------------------- naming / order
        ok("imageName", "scene_07.png".equals(VideoFiles.imageName(7, "PNG")) && "scene_120.jpg".equals(VideoFiles.imageName(120, "jpeg")), null);
        ok("sceneNumber", VideoFiles.sceneNumber("/sdcard/Maya/projects/x/images/scene_12.jpg") == 12 && VideoFiles.sceneNumber("/a/IMG_1.jpg") == -1, null);
        List<String> paths = Arrays.asList("/p/scene_10.png", "/p/scene_02.png", "/p/notes.txt", "/p/scene_01.jpg", "/p/scene_100.png");
        ok("ordered by scene number", VideoFiles.ordered(paths).equals(Arrays.asList("/p/scene_01.jpg", "/p/scene_02.png", "/p/scene_10.png", "/p/scene_100.png")),
                VideoFiles.ordered(paths));
        ok("publishOrder n..1", Arrays.equals(VideoFiles.publishOrder(4), new int[]{4, 3, 2, 1}), null);
        ok("scene 1 newest mtime", VideoFiles.mtimeFor(1, 5, 1000) > VideoFiles.mtimeFor(2, 5, 1000) && VideoFiles.mtimeFor(5, 5, 1000) == 1000, null);
        ok("slug", "my_voice_note_1".equals(VideoFiles.slug("My Voice Note (1).mp3")) && "video".equals(VideoFiles.slug("..")), VideoFiles.slug("My Voice Note (1).mp3"));
        ok("projectDir", VideoFiles.projectDir("abc").equals("/sdcard/Maya/projects/abc"), null);

        String find = "1700000010.5\t204800\t/sdcard/Download/Gemini_Generated_Image_a.png\n"
                + "1700000005.0\t300000\t/sdcard/Pictures/Screenshots/s.png\n"
                + "1700000012.0\t1024\t/sdcard/Download/tiny.png\n"
                + "1700000020.0\t250000\t/sdcard/Pictures/ChatGPT/b.webp\n"
                + "1700000020.5\t250000\t/sdcard/DCIM/b_copy.webp\n"
                + "1690000000.0\t500000\t/sdcard/Download/old.jpg\n"
                + "1700000030.0\t400000\t/sdcard/Maya/projects/x/images/scene_01.png\n"
                + "garbage line\n"
                + "1700000040.0\t9000000\t/sdcard/Movies/CapCut/export.mp4\n"
                + "1700000041.0\t100\t/sdcard/Movies/broken.mp4\n";
        List<VideoFiles.Found> all = VideoFiles.parseFind(find);
        ok("parseFind skips garbage", all.size() == 9, all.size());
        List<VideoFiles.Found> imgs = VideoFiles.newImages(all, 1700000000, "/sdcard/Maya/projects/x");
        List<String> ip = new ArrayList<>();
        for (VideoFiles.Found f : imgs) ip.add(f.path);
        ok("newImages: new, real size, no screenshots/own dir/dups, oldest first",
                ip.equals(Arrays.asList("/sdcard/Download/Gemini_Generated_Image_a.png", "/sdcard/Pictures/ChatGPT/b.webp")), ip);
        VideoFiles.Found v = VideoFiles.newestVideo(all, 1700000000, "/sdcard/Movies/Maya");
        ok("newestVideo", v != null && v.path.endsWith("export.mp4"), v == null ? null : v.path);

        // audio choice + answers
        List<String> names = Arrays.asList("voice_horror_story.mp3", "Recording 12.m4a", "song.mp3");
        ok("matchAudio latest", VideoFiles.matchAudio(names, "latest wala") == 0, null);
        ok("matchAudio words", VideoFiles.matchAudio(names, "horror story wala audio") == 0 && VideoFiles.matchAudio(names, "recording 12") == 1, null);
        ok("matchAudio none", VideoFiles.matchAudio(names, "zzzz") == -1, null);
        ok("yesNo", Boolean.TRUE.equals(VideoFiles.yesNo("haan kar do")) && Boolean.FALSE.equals(VideoFiles.yesNo("nahi rehne do"))
                && Boolean.TRUE.equals(VideoFiles.yesNo("VPN on kar diya")) && VideoFiles.yesNo("hmm") == null && Boolean.FALSE.equals(VideoFiles.yesNo("na")), null);
        ok("answerChoice yes keeps", VideoFiles.answerChoice("haan wahi", names, 1) == 1, VideoFiles.answerChoice("haan wahi", names, 1));
        ok("answerChoice number", VideoFiles.answerChoice("2 wala", names, 0) == 1 && VideoFiles.answerChoice("teesri", names, 0) == 2, null);
        ok("answerChoice name", VideoFiles.answerChoice("song wali", names, 0) == 2, VideoFiles.answerChoice("song wali", names, 0));
        ok("answerChoice no", VideoFiles.answerChoice("nahi", names, 0) == -2, null);

        // image app preference: Gemini → Meta AI → ChatGPT
        ok("pickImageApp gemini first", "gemini".equals(VideoFiles.pickImageApp(true, true, true, "")), null);
        ok("pickImageApp meta second", "meta".equals(VideoFiles.pickImageApp(false, true, true, "")), null);
        ok("pickImageApp chatgpt third", "chatgpt".equals(VideoFiles.pickImageApp(false, false, true, "")), null);
        ok("pickImageApp preferred", "chatgpt".equals(VideoFiles.pickImageApp(true, true, true, "ChatGPT se")), null);
        ok("pickImageApp none → api", "".equals(VideoFiles.pickImageApp(false, false, false, "gemini")), null);
        ok("report flags", Boolean.TRUE.equals(VideoFiles.flag("...\nEXPORTED: yes\nCAPTIONS: no", "EXPORTED"))
                && Boolean.FALSE.equals(VideoFiles.flag("...\nEXPORTED: yes\nCAPTIONS: no", "CAPTIONS"))
                && Boolean.TRUE.equals(VideoFiles.flag("**SAVED: 3**", "SAVED")) && Boolean.FALSE.equals(VideoFiles.flag("SAVED: 0", "SAVED"))
                && VideoFiles.flag("nothing", "EXPORTED") == null, null);

        // ---------------------------------------------------------------- ffmpeg strings + frame sums
        boolean sums = true;
        for (int t = 0; t < 200; t++) {
            VideoPlan r = new VideoPlan();
            double d = 3 + rnd.nextDouble() * 90;
            int n = 1 + rnd.nextInt(30);
            double[] cuts = new double[n + 1];
            cuts[0] = 0; cuts[n] = d;
            for (int i = 1; i < n; i++) cuts[i] = rnd.nextDouble() * d;
            Arrays.sort(cuts);
            for (int i = 0; i < n; i++) {
                VideoPlan.Scene s = new VideoPlan.Scene();
                s.start = cuts[i]; s.end = cuts[i + 1]; s.imagePrompt = "x";
                r.scenes.add(s);
            }
            r.normalize(d);
            int[] f = FfmpegCmd.frames(r.scenes, FfmpegCmd.FPS);
            int sum = 0;
            for (int k : f) sum += k;
            if (sum != Math.round(d * FfmpegCmd.FPS)) { sums = false; System.out.println("   frames sum " + sum + " vs " + Math.round(d * FfmpegCmd.FPS)); break; }
        }
        ok("frame sums = round(total*fps) (no audio drift), 200 plans", sums, null);
        int[] wh = FfmpegCmd.dims("9:16", true);
        ok("dims 9:16 1080p", wh[0] == 1080 && wh[1] == 1920, wh[0] + "x" + wh[1]);
        ok("dims 16:9 1080p", FfmpegCmd.dims("16:9", true)[0] == 1920 && FfmpegCmd.dims("16:9", true)[1] == 1080, null);
        String seg = FfmpegCmd.segment("/sdcard/Maya/projects/a b/images/scene_01.png", "/x/seg_001.mp4", 1080, 1920, 87, 0, "fade", true, true);
        ok("segment: quoted path, frames, zoompan d", seg.contains("-i '/sdcard/Maya/projects/a b/images/scene_01.png'") && seg.contains("-frames:v 87")
                && seg.contains("d=87:s=1080x1920") && seg.contains("fade=t=in") && seg.contains("fade=t=out") && seg.endsWith("&& echo SEG_OK"), seg);
        String seg2 = FfmpegCmd.segment("/i.png", "/o.mp4", 720, 1280, 50, 1, "cut", false, false);
        ok("segment no ken burns: loop + no fades", seg2.contains("-loop 1 -framerate 25") && !seg2.contains("fade=") && !seg2.contains("zoompan"), seg2);
        String q = FfmpegCmd.q("it's");
        ok("shell quote", q.equals("'it'\\''s'"), q);
        String cc = FfmpegCmd.concatWithAudio("/w/concat.txt", "/w/audio.mp3", 21.7, "/w/timeline.mp4");
        ok("concat with audio + exact length", cc.contains("-f concat -safe 0 -i '/w/concat.txt'") && cc.contains("-t 21.700") && cc.contains("-map 1:a:0")
                && cc.endsWith("FINAL_OK"), cc);
        ok("concat list", FfmpegCmd.concatList(Arrays.asList("/a/seg_001.mp4", "/a/seg 2.mp4")).equals("file '/a/seg_001.mp4'\nfile '/a/seg 2.mp4'\n"), null);
        String burn = FfmpegCmd.burnCaptions("/w/in.mp4", "/w/x:y/captions.ass", "/w/out.mp4");
        ok("burn captions escapes filter path", burn.contains("subtitles=/w/x\\:y/captions.ass:fontsdir=/system/fonts") && burn.endsWith("BURN_OK"), burn);
        FfmpegCmd.Probe pr = FfmpegCmd.parseProbe("5242880\n21.733000\n1080x1920\n");
        ok("parseProbe", pr.size == 5242880 && Math.abs(pr.duration - 21.733) < 1e-6 && pr.width == 1080 && pr.height == 1920, null);
        ok("checkExport ok (+outro)", FfmpegCmd.checkExport(FfmpegCmd.parseProbe("5242880\n23.9\n1080x1920"), 21.7) == null, null);
        ok("checkExport short", FfmpegCmd.checkExport(FfmpegCmd.parseProbe("5242880\n15.0\n1080x1920"), 21.7) != null, null);
        ok("checkExport missing", FfmpegCmd.checkExport(FfmpegCmd.parseProbe(""), 21.7) != null, null);
        ok("checkExport tiny", FfmpegCmd.checkExport(FfmpegCmd.parseProbe("1000\n21.7\n1080x1920"), 21.7) != null, null);

        // ---------------------------------------------------------------- worker orders: content + no forbidden words
        Pattern forbidden = Pattern.compile("(?i)\\b(delete|deleting|remove|uninstall|reset|erase|wipe|format|clear data|clear cache|factory|"
                + "payment|purchase|checkout|upi|add money|send money|recharge|rm -|rm\\s)\\b");
        List<String> orders = new ArrayList<>();
        List<VideoPlan.Scene> batch = p.scenes.subList(0, 3);
        for (String app : new String[]{"gemini", "meta", "chatgpt"}) orders.add(VideoTasks.imageBatch(app, batch, 1, "dark cinematic", "9:16", "Open app, type prompt"));
        orders.add(VideoTasks.vpnConnect("ch.protonvpn.android"));
        double[] durs = new double[p.scenes.size()];
        for (int i = 0; i < durs.length; i++) durs[i] = p.scenes.get(i).dur();
        orders.add(VideoTasks.capcut("/sdcard/Movies/Maya/x_timeline.mp4", p.scenes.size(), "Maya", "voice.mp3", durs, "Hindi", "bold yellow", "captions zaroori"));
        orders.add(VideoTasks.capcut(null, p.scenes.size(), "Maya", "voice.mp3", durs, "English", "", ""));
        for (VideoPlan.Scene s : batch) orders.add(VideoTasks.appPrompt(s, "", "9:16"));
        boolean clean = true;
        for (String o : orders) {
            java.util.regex.Matcher m = forbidden.matcher(o);
            if (m.find()) { clean = false; System.out.println("   forbidden word '" + m.group() + "' in: " + o.substring(0, Math.min(80, o.length()))); }
        }
        ok("no forbidden words in worker orders (" + orders.size() + ")", clean, null);
        ok("image order asks SAVED count", orders.get(0).contains("SAVED:") && orders.get(0).contains("Scene 1:") && orders.get(0).contains("Scene 3:"), null);
        ok("meta order limited to Meta AI number", orders.get(1).contains(VideoFiles.META_AI_NUMBER) && VideoTasks.recipientsFor("meta").equals(VideoFiles.META_AI_NUMBER), null);
        ok("capcut order flags", orders.get(4).contains("EXPORTED: yes/no") && orders.get(4).contains("CAPTIONS: yes/no") && orders.get(4).contains("x_timeline.mp4"), null);
        ok("capcut images order has durations", orders.get(5).contains("1=") && orders.get(5).contains("Add audio"), null);
        ok("capcut hindi captions", orders.get(4).contains("Hindi (हिन्दी)"), null);
        ok("app prompt faceless + no text", orders.get(orders.size() - 1).contains("no visible human faces") && orders.get(orders.size() - 1).contains("No text"), null);

        System.out.println(fails == 0 ? "\nALL " + passes + " CHECKS PASSED" : "\n" + fails + " FAILED, " + passes + " passed");
        if (fails > 0) System.exit(1);
    }

    static VpnState.Probe probe(final List<Boolean> nets, final List<String> ifs) {
        return new VpnState.Probe() {
            @Override public List<Boolean> networksVpn() { return nets; }
            @Override public List<String> upInterfaces() { return ifs; }
        };
    }
}
