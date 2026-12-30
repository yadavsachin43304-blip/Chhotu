package com.priya.ai;

/**
 * v37-avatar: plain-JVM checks for the video face rules (VideoAvatarLogic) and its bundled loops.
 * Run:  javac -encoding UTF-8 -d /tmp/va src/com/priya/ai/PriyaBus.java src/com/priya/ai/VideoAvatarLogic.java \
 *           src/com/priya/ai/LipSync.java tests/VideoAvatarCheck.java
 *       java -cp /tmp/va com.priya.ai.VideoAvatarCheck [repoRoot]
 */
public class VideoAvatarCheck {
    static int fails = 0;
    static void ok(String what, boolean c) { System.out.println((c ? "PASS " : "FAIL ") + what); if (!c) fails++; }


    // ---- v38-lipsync: mirror of VideoAvatarView.tick's layer decision (pure parts only)
    static int mode; static float alpha;
    /** One view tick: returns true if the talk layer path was used (else v37 clip fallback). */
    static boolean tick(boolean hasAsset, boolean ready, boolean broken, int state, boolean user, boolean lipTalk) {
        if (VideoAvatarLogic.lipLayerUsable(hasAsset, ready, broken)) {
            mode = VideoAvatarLogic.baseModeFor(state, user);
            alpha = VideoAvatarLogic.fade(alpha, VideoAvatarLogic.showTalk(lipTalk, user), VideoAvatarLogic.TICK_MS);
            return true;
        }
        mode = VideoAvatarLogic.modeFor(state, user);
        alpha = 0f;
        return false;
    }
    static void ticks(int n, boolean hasAsset, boolean ready, boolean broken, int state, boolean user, boolean lipTalk) {
        for (int i = 0; i < n; i++) tick(hasAsset, ready, broken, state, user, lipTalk);
    }

    static void talkLayerChecks() {
        final int FPMS = 24;                         // 24 kHz -> 24 frames per ms
        LipSync lip = new LipSync();
        // 200 ms silence, 600 ms voice, then silence; 20 ms slices
        long f = 0;
        for (int i = 0; i < 10; i++, f += 20 * FPMS) lip.add(f, 20 * FPMS, 50f, 0f, 0f, null);
        long voiceStart = f;
        for (int i = 0; i < 30; i++, f += 20 * FPMS) lip.add(f, 20 * FPMS, 3000f, .5f, .2f, new float[]{.4f, .3f, .2f, .1f});
        long voiceEnd = f;
        for (int i = 0; i < 20; i++, f += 20 * FPMS) lip.add(f, 20 * FPMS, 40f, 0f, 0f, null);
        long lead = 80L * FPMS, bridge = 250L * FPMS, hold = 0;

        lip.at(0);
        boolean lt = lip.talk(0, lead, bridge, hold);
        ok("lip: no talk long before voice", !lt);
        alpha = 0f; ticks(10, true, true, false, PriyaBus.SPEAKING, false, lt);
        ok("talk layer hidden before voice", alpha == 0f);
        ok("base layer never talk clip on lip path", mode == VideoAvatarLogic.IDLE);

        long p = voiceStart - 40L * FPMS;           // within the lead: open early
        lip.at(p); lt = lip.talk(p, lead, bridge, hold);
        ok("lip: opens within lead before voice", lt);
        p = voiceStart + 100L * FPMS; lip.at(p); lt = lip.talk(p, lead, bridge, hold);
        ok("lip: talk during voice", lt && lip.voiced);
        alpha = 0f; ticks(3, true, true, false, PriyaBus.SPEAKING, false, lt);
        ok("talk layer fading in (3 ticks)", alpha > 0.5f && alpha < 1f);
        ticks(2, true, true, false, PriyaBus.SPEAKING, false, lt);
        ok("talk layer fully shown on lipTalk (<=80 ms)", alpha == 1f);
        ok("lip path used when ready", tick(true, true, false, PriyaBus.SPEAKING, false, lt));
        ok("base stays idle while talk layer shows", mode == VideoAvatarLogic.IDLE);

        // owner interrupts while she is audible: hide at once (fade), base -> listen
        ticks(5, true, true, false, PriyaBus.SPEAKING, true, lt);
        ok("talk layer hidden while owner talking", alpha == 0f);
        ok("base listens while owner talking", mode == VideoAvatarLogic.LISTEN);
        ticks(5, true, true, false, PriyaBus.SPEAKING, false, lt);
        ok("talk layer back after owner stops", alpha == 1f);

        // voice ended: state may still say SPEAKING (tail) but lipTalk is false -> hide
        p = voiceEnd + 20L * FPMS; lip.at(p); lt = lip.talk(p, lead, bridge, hold);
        ok("lip: stops right after voice ends", !lt);
        ticks(5, true, true, false, PriyaBus.SPEAKING, false, lt);
        ok("talk layer hidden when not talking (even in SPEAKING tail)", alpha == 0f);
        ok("lip: mouth ~closed after end", lip.level < 0.02f && !lip.voiced);

        // fallbacks to v37 clip switching
        alpha = 1f;
        ok("no talkloop asset -> fallback", !tick(false, true, false, PriyaBus.SPEAKING, false, true));
        ok("fallback plays v37 talk clip", mode == VideoAvatarLogic.TALK);
        ok("fallback forces talk layer alpha 0", alpha == 0f);
        alpha = 1f;
        ok("talkReady false -> fallback", !tick(true, false, false, PriyaBus.SPEAKING, false, true));
        ok("not-ready fallback talk clip + alpha 0", mode == VideoAvatarLogic.TALK && alpha == 0f);
        ok("broken talk player -> fallback", !tick(true, true, true, PriyaBus.SPEAKING, false, true));
        ok("fallback idle when not speaking", !tick(false, false, false, PriyaBus.LISTENING, false, false) && mode == VideoAvatarLogic.IDLE);
        ok("fallback listens on interrupt", !tick(true, false, false, PriyaBus.SPEAKING, true, true) && mode == VideoAvatarLogic.LISTEN);
        ok("fade dt<=0 no change", VideoAvatarLogic.fade(.5f, true, 0) == .5f);
        ok("baseModeFor THINKING -> listen", VideoAvatarLogic.baseModeFor(PriyaBus.THINKING, false) == VideoAvatarLogic.LISTEN);
        ok("lipLayerUsable all good", VideoAvatarLogic.lipLayerUsable(true, true, false));
    }

    public static void main(String[] a) {
        talkLayerChecks();
        ok("cyber idle name", VideoAvatarLogic.assetName(1, "idle").equals("maya_cyber_idle.mp4"));
        ok("anime talk name", VideoAvatarLogic.assetName(2, "talk3").equals("maya_anime_talk3.mp4"));
        ok("bad style clamps", VideoAvatarLogic.assetName(9, "idle").equals("maya_anime_idle.mp4"));
        ok("speaking -> talk", VideoAvatarLogic.modeFor(PriyaBus.SPEAKING, false) == VideoAvatarLogic.TALK);
        ok("user interrupts -> listen", VideoAvatarLogic.modeFor(PriyaBus.SPEAKING, true) == VideoAvatarLogic.LISTEN);
        ok("thinking -> listen", VideoAvatarLogic.modeFor(PriyaBus.THINKING, false) == VideoAvatarLogic.LISTEN);
        ok("listening quiet -> idle", VideoAvatarLogic.modeFor(PriyaBus.LISTENING, false) == VideoAvatarLogic.IDLE);
        ok("off -> idle", VideoAvatarLogic.modeFor(PriyaBus.OFF, false) == VideoAvatarLogic.IDLE);
        ok("first frame switches", VideoAvatarLogic.shouldSwitch(-1, VideoAvatarLogic.IDLE, 0, false));
        ok("gap between words keeps talk", !VideoAvatarLogic.shouldSwitch(VideoAvatarLogic.TALK, VideoAvatarLogic.IDLE, 200, false));
        ok("long quiet leaves talk", VideoAvatarLogic.shouldSwitch(VideoAvatarLogic.TALK, VideoAvatarLogic.IDLE, 600, false));
        ok("interrupt leaves talk at once", VideoAvatarLogic.shouldSwitch(VideoAvatarLogic.TALK, VideoAvatarLogic.LISTEN, 0, true));
        ok("idle -> talk at once", VideoAvatarLogic.shouldSwitch(VideoAvatarLogic.IDLE, VideoAvatarLogic.TALK, 0, false));
        ok("same mode no switch", !VideoAvatarLogic.shouldSwitch(VideoAvatarLogic.TALK, VideoAvatarLogic.TALK, 9999, false));
        // bundled assets: any character with an idle loop must also have talk1, and stay small
        java.io.File dir = new java.io.File(a.length > 0 ? a[0] : ".", "assets");
        long total = 0;
        java.io.File[] fs = dir.listFiles();
        if (fs != null) for (java.io.File f : fs) if (f.getName().startsWith("maya_") && f.getName().endsWith(".mp4")) total += f.length();
        for (int s = 0; s < 3; s++) {
            boolean idle = new java.io.File(dir, VideoAvatarLogic.assetName(s, "idle")).exists();
            if (idle) ok("char " + s + " has talk1 with idle", new java.io.File(dir, VideoAvatarLogic.assetName(s, "talk1")).exists());
        }
        ok("video loops total < 15 MB (" + total / 1024 + " KB)", total < 15L * 1024 * 1024);
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAIL");
        if (fails > 0) System.exit(1);
    }
}
