package com.priya.ai;

/**
 * v37-avatar: plain-JVM checks for the video face rules (VideoAvatarLogic) and its bundled loops.
 * Run:  javac -encoding UTF-8 -d /tmp/va src/com/priya/ai/PriyaBus.java src/com/priya/ai/VideoAvatarLogic.java tests/VideoAvatarCheck.java
 *       java -cp /tmp/va com.priya.ai.VideoAvatarCheck [repoRoot]
 */
public class VideoAvatarCheck {
    static int fails = 0;
    static void ok(String what, boolean c) { System.out.println((c ? "PASS " : "FAIL ") + what); if (!c) fails++; }

    public static void main(String[] a) {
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
