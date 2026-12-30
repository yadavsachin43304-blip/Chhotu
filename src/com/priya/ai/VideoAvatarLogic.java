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

    // ---- v38-lipsync: talk layer that follows what is HEARD (PriyaBus.lipTalk), not chunk arrival / state
    /** View tick and the talk layer's fade time. */
    static final long TICK_MS = 16, LIP_FADE_MS = 60;

    /** Use the always-playing talk layer only when its loop exists, has rendered a frame, and never failed;
     *  otherwise the view falls back to the v37 clip switching. */
    static boolean lipLayerUsable(boolean hasAsset, boolean ready, boolean broken) {
        return hasAsset && ready && !broken;
    }

    /** Loop for the base layer under the talk layer: never a talk clip (the talk layer shows the mouth). */
    static int baseModeFor(int state, boolean userTalking) {
        int m = modeFor(state, userTalking);
        return m == TALK ? IDLE : m;
    }

    /** Talk layer target: visible while the speaker is (about to be) playing her voice and he is not talking. */
    static boolean showTalk(boolean lipTalk, boolean userTalking) {
        return lipTalk && !userTalking;
    }

    /** Talk layer alpha after {@code dtMs}: a linear fade of LIP_FADE_MS towards shown / hidden. */
    static float fade(float alpha, boolean show, long dtMs) {
        float step = dtMs <= 0 ? 0f : (float) dtMs / LIP_FADE_MS;
        return show ? Math.min(1f, alpha + step) : Math.max(0f, alpha - step);
    }
}
