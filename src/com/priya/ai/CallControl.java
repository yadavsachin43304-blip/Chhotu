package com.priya.ai;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * v37-duplex: call-style controls shared by the home screen, the floating face, the notification and the service.
 *
 *  - Mic MUTE (privacy mute, like a phone call): while muted the mic frames never leave the audio thread, nothing is
 *    streamed to Gemini, there is no barge-in and no voice command. Maya keeps running her task and can still speak.
 *    The state is saved and stays until Sachin taps unmute (no voice / wake word can unmute it). Tapping mute is not a
 *    voice order: it never touches the 20-minute owner-order window.
 *  - Stop speaking (tap on the avatar): cuts her current reply at once (~20-60 ms), the session stays open.
 *  - Call-style duplex setting (default ON): hardware echo-cancelled call path + mic streamed while she speaks.
 *    OFF = the old v30-v36 mode (Natural HD voice + echo guard), for phones whose echo canceller is bad.
 */
public final class CallControl {

    private CallControl() {}

    private static final String PREFS = "priya_prefs";
    private static final String K_MUTED = "mic_muted_v37";
    private static final String K_DUPLEX = "call_duplex_v37";

    /** Current mute state (read by UI every frame). */
    public static volatile boolean muted = false;
    /** The running audio engine (set by PriyaService while a session is active). */
    static volatile AudioEngine engine;
    /** Called on any mute change (PriyaService refreshes its notification). */
    static volatile Runnable onChange;
    private static volatile boolean loaded = false;

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void load(Context c) {
        if (loaded) return;
        try { muted = sp(c).getBoolean(K_MUTED, false); } catch (Throwable ignored) { }
        loaded = true;
    }

    public static boolean isMuted(Context c) { load(c); return muted; }

    public static void setMuted(Context c, boolean m) {
        load(c);
        muted = m;
        try { sp(c).edit().putBoolean(K_MUTED, m).apply(); } catch (Throwable ignored) { }
        AudioEngine e = engine;
        if (e != null) e.setMuted(m);
        Runnable r = onChange;
        if (r != null) try { r.run(); } catch (Throwable ignored) { }
    }

    /** @return the new state (true = muted). */
    public static boolean toggleMute(Context c) {
        boolean m = !isMuted(c);
        setMuted(c, m);
        return m;
    }

    /** Tap on the avatar: stop her current reply now. @return true if she was speaking. */
    public static boolean stopSpeaking() {
        AudioEngine e = engine;
        if (e == null || !e.isSpeaking()) return false;
        e.userStop();
        return true;
    }

    /** Call-style full duplex (default ON). OFF = old mode (Natural HD + echo guard settings apply). */
    public static boolean duplex(Context c) {
        try { return sp(c).getBoolean(K_DUPLEX, true); } catch (Throwable e) { return true; }
    }

    public static void setDuplex(Context c, boolean v) {
        try { sp(c).edit().putBoolean(K_DUPLEX, v).apply(); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ spoken stop words

    private static final java.util.regex.Pattern STOP_WORD = java.util.regex.Pattern.compile(
            "(?iu)(?:^|\\s)(?:ruko|ruk|rukk|rukiye|ruk jao|roko|stop|bas|bass|chup|chupp|shut up|wait|"
                    + "रुको|रुक|रुकिए|रोको|बस|चुप|स्टॉप|वेट)(?:\\s|$)");

    /**
     * True when the START of what Sachin is saying (first 4 words) is a stop word: "ruko", "Maya ruko", "stop",
     * "bas", "chup"... Used while she is speaking to cut her off without waiting for the server.
     */
    public static boolean isStopWord(String utterance) {
        if (utterance == null) return false;
        String u = utterance.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[\\p{Punct}।!?.,]+", " ").replaceAll("\\s+", " ").trim();
        if (u.isEmpty()) return false;
        String[] w = u.split(" ");
        StringBuilder head = new StringBuilder();
        for (int i = 0; i < Math.min(4, w.length); i++) head.append(i == 0 ? "" : " ").append(w[i]);
        return STOP_WORD.matcher(head.toString()).find();
    }
}
