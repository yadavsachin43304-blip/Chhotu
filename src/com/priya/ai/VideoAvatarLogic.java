package com.priya.ai;

/** v37-avatar: pure (android-free) rules of the video face, so a plain-JVM test can check them. */
final class VideoAvatarLogic {
    static final String[] CHAR = {"holo", "cyber", "anime"};
    static final int IDLE = 0, LISTEN = 1, TALK = 2;
    /** Leave the talking loop only after she has been quiet this long (gaps between words). */
    static final long TALK_HOLD_MS = 400;

    private VideoAvatarLogic() {}

    static String assetName(int style, String kind) {
        return "maya_" + CHAR[Math.max(0, Math.min(2, style))] + "_" + kind + ".mp4";
    }

    /** Loop kind for the current voice state. */
    static int modeFor(int state, boolean userTalking) {
        if (userTalking) return LISTEN;                 // he started talking: stop the talking face at once
        if (state == PriyaBus.SPEAKING) return TALK;
        if (state == PriyaBus.THINKING) return LISTEN;          // attentive while she thinks
        return IDLE;
    }

    /** Should the face switch from {@code cur} to {@code want} now? {@code quietMs} = time since she last spoke. */
    static boolean shouldSwitch(int cur, int want, long quietMs, boolean userTalking) {
        if (want == cur) return false;
        if (cur != TALK) return true;
        return userTalking || quietMs > TALK_HOLD_MS;
    }
}
