package com.priya.ai;

/**
 * v38-lipsync: mouth motion that follows the voice the user actually HEARS.
 *
 * Root cause of the v37 bug "mouth moves only after she finishes": the video face switched its canned talk clips on
 * PriyaBus.state (set when the network chunk ARRIVED), built a new MediaPlayer per switch (prepare + first-frame +
 * 150 ms fade), started each talk clip on a closed mouth (first open ~0.8 s in), and kept the talk clip running for
 * the 350 ms speaking tail + 400 ms hold + prepare/fade after her voice ended. Short replies therefore showed the
 * mouth opening late and still moving after she stopped. The level-driven faces also read the playback HEAD, which
 * runs ahead of the speaker by the output latency, and zeroed the level when the buffer drained (before the last
 * samples were heard).
 *
 * This class is android-free (plain-JVM tested). The play thread stamps every 20 ms slice it writes with the frame
 * index where it will play ({@link #add}); the same thread asks for the state at the frame the speaker is presenting
 * now ({@link #at}), i.e. the playback head minus the measured output latency ({@link Latency}). Because the slices
 * already written are known before they are heard, {@link #talk} can look ahead: it opens the video face slightly
 * before the first audible sample (to cover the player's start-up) and keeps it open over short gaps between words,
 * but closes it right at the end of her voice.
 */
public final class LipSync {

    /** Slice RMS (16-bit scale) above which the slice counts as her voice (about -40 dBFS). */
    public static final float VOICE_RMS = 350f;
    /** RMS that maps to a fully open mouth level (same scale the faces used before). */
    public static final float FULL_RMS = 7000f;

    private static final int RING = 512;          // 512 x 20 ms = ~10 s of history + look-ahead
    private final long[] start = new long[RING];
    private final int[] len = new int[RING];
    private final float[] rms = new float[RING], wideA = new float[RING], roundA = new float[RING];
    private final float[] bandA = new float[RING * 4];
    private int w = 0;          // slices written (total)
    private int r = 0;          // first slice that may still be at/after the presented frame
    private long lastVoiceEnd = -1;   // end frame of the newest voiced slice already presented

    // ---- state at the presented frame (valid after at())
    public float level, wide, round, b0, b1, b2, b3;
    public boolean voiced;
    public long presented = -1;

    public void reset() {
        w = 0; r = 0; lastVoiceEnd = -1;
        level = wide = round = b0 = b1 = b2 = b3 = 0f;
        voiced = false; presented = -1;
    }

    /** One written slice: frames [startFrame, startFrame + frames) carry this level / mouth shape / band shares. */
    public void add(long startFrame, int frames, float sliceRms, float sliceWide, float sliceRound, float[] bands) {
        int k = w % RING;
        start[k] = startFrame; len[k] = frames; rms[k] = sliceRms; wideA[k] = sliceWide; roundA[k] = sliceRound;
        for (int i = 0; i < 4; i++) bandA[k * 4 + i] = bands != null && bands.length > i ? bands[i] : 0f;
        w++;
        if (w - r > RING) r = w - RING;
    }

    private long end(int i) { int k = i % RING; return start[k] + len[k]; }
    private boolean isVoiced(int i) { return rms[i % RING] > VOICE_RMS; }

    /** Move to the frame the speaker presents now and update the public fields. */
    public void at(long p) {
        presented = p;
        while (r < w && end(r) <= p) {            // slices fully heard: remember the last voiced one
            if (isVoiced(r)) lastVoiceEnd = end(r);
            r++;
        }
        if (r < w && start[r % RING] <= p) {
            int k = r % RING;
            level = Math.min(1f, rms[k] / FULL_RMS);
            voiced = rms[k] > VOICE_RMS;
            wide = wideA[k]; round = roundA[k];
            b0 = bandA[k * 4]; b1 = bandA[k * 4 + 1]; b2 = bandA[k * 4 + 2]; b3 = bandA[k * 4 + 3];
        } else {                                  // nothing audible at p (before the reply / after the end / underrun)
            level = wide = round = b0 = b1 = b2 = b3 = 0f;
            voiced = false;
        }
    }

    /** First frame >= from where a voiced slice is (or -1 if none of the written slices is voiced from there on). */
    public long nextVoiced(long from) {
        for (int i = r; i < w; i++) {
            if (end(i) <= from || !isVoiced(i)) continue;
            return Math.max(from, start[i % RING]);
        }
        return -1;
    }

    /** End frame of the newest voiced slice that started at or before p (-1 if none). */
    public long lastVoicedEnd(long p) {
        long e = lastVoiceEnd;
        for (int i = r; i < w && start[i % RING] <= p; i++) if (isVoiced(i)) e = Math.max(e, Math.min(end(i), p));
        return e;
    }

    /**
     * Should a talking face be shown at presented frame p (call {@link #at} first)?
     * @param leadFrames open this many frames BEFORE her voice is heard (covers the player's start-up)
     * @param bridgeFrames keep talking over a silence shorter than this between two voiced parts
     * @param holdFrames keep talking this long after her voice ends (0 = close at once)
     */
    public boolean talk(long p, long leadFrames, long bridgeFrames, long holdFrames) {
        if (voiced) return true;
        long next = nextVoiced(p);
        if (next >= 0 && next - p <= leadFrames) return true;          // her voice starts within the lead
        long last = lastVoicedEnd(p);
        if (last < 0) return false;
        if (p - last <= holdFrames) return true;
        return next >= 0 && next - last <= bridgeFrames;               // a short gap between words: keep talking
    }

    /** Output latency estimate: frames between the playback head and the frame the speaker presents now. */
    public static final class Latency {
        public long frames = 0;
        public boolean valid = false;
        private final long maxFrames;

        public Latency(int rate) { maxFrames = rate / 2; }   // > 500 ms is not plausible: ignore (stale timestamp)

        /**
         * @param rawHead AudioTrack.getPlaybackHeadPosition() (raw, unsigned)
         * @param tsFrame AudioTimestamp.framePosition, tsNano its nanoTime, nowNano System.nanoTime() now
         */
        public void sample(long rawHead, long tsFrame, long tsNano, long nowNano, int rate) {
            if (tsNano <= 0 || nowNano < tsNano || nowNano - tsNano > 1_000_000_000L) return;
            double presentedNow = tsFrame + (nowNano - tsNano) * (double) rate / 1e9;
            double lat = rawHead - presentedNow;
            if (lat < 0 || lat > maxFrames) return;
            frames = valid ? Math.round(frames * 0.8 + lat * 0.2) : Math.round(lat);
            valid = true;
        }

        public void reset() { valid = false; frames = 0; }
    }
}
