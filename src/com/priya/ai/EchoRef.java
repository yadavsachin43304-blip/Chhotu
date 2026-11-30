package com.priya.ai;

/**
 * v37-duplex: time-aligned estimate of how much of HER OWN voice the microphone hears right now.
 *
 * Plain Java (no android), one instance per AudioEngine, fed once per 20 ms mic frame from the mic thread only.
 *
 *  - Every frame gets the level of the audio at the speaker head right now ({@link #push}); a short history of those
 *    levels is kept per mic frame.
 *  - The mic frame's echo comes from speaker audio some frames ago (acoustic path + AEC + buffers, 0..300 ms). That
 *    lag is learned by correlating the mic level with each delayed speaker level on frames that are echo only.
 *  - The coupling (mic level / speaker level at that lag) is tracked as an UPPER envelope: it jumps up quickly on
 *    echo-only frames and decays slowly, so a louder syllable of her own voice never looks like the owner.
 *  - Frames that look like someone else talking (candidates) never teach the model, so the owner's own voice can
 *    not raise the threshold he has to beat.
 *
 * echo() = coupling * max(speaker level around the learned lag) = the most echo this frame can plausibly contain.
 */
public final class EchoRef {
    static final int LAGS = 16;              // 0..15 frames = 0..300 ms
    private static final int HIST = 32;
    private final float[] hist = new float[HIST];
    private int n = 0;
    private final double[] sxy = new double[LAGS], sxx = new double[LAGS];
    private double syy = 0;
    private int lag = 3;
    private float couple;
    private int learned = 0, coupleN = 0;

    /** @param startCouple coupling before anything was learned (high = safe: 1.0 = no echo cancellation at all). */
    public EchoRef(float startCouple) { couple = startCouple; }

    public void reset(float startCouple) {
        java.util.Arrays.fill(hist, 0f); n = 0;
        java.util.Arrays.fill(sxy, 0); java.util.Arrays.fill(sxx, 0); syy = 0;
        lag = 3; couple = startCouple; learned = 0; coupleN = 0;
    }

    /** Level (16-bit RMS scale) leaving the speaker now; call once per mic frame, before echo()/learn(). */
    public void push(float outLevel) { hist[n++ % HIST] = Math.max(0f, outLevel); }

    private float at(int k) { int i = n - 1 - k; return i < 0 ? 0f : hist[i % HIST]; }

    /** Speaker level the current mic frame's echo comes from (max over lag-1..lag+1: timing jitter). */
    public float ref() { return Math.max(at(lag), Math.max(at(Math.max(0, lag - 1)), at(lag + 1))); }

    /** Largest echo level this mic frame can plausibly hold. */
    public float echo() { return couple * ref(); }

    public float couple() { return couple; }
    public int lagFrames() { return lag; }
    /** The coupling was measured on at least ~1 s of her clearly audible voice. */
    public boolean warm() { return coupleN >= 50; }

    /**
     * Teach the model with an echo-only frame (nobody else talking). micNoNoise = mic RMS with the room floor removed.
     */
    public void learn(float micNoNoise) {
        float m = Math.max(0f, micNoNoise);
        // lag: normalised correlation with exponential forgetting (~3 s)
        syy = syy * 0.993 + (double) m * m;
        double best = -1; int bl = lag;
        for (int k = 0; k < LAGS; k++) {
            float o = at(k);
            sxy[k] = sxy[k] * 0.993 + (double) m * o;
            sxx[k] = sxx[k] * 0.993 + (double) o * o;
            double c = sxx[k] > 1 && syy > 1 ? sxy[k] / Math.sqrt(sxx[k] * syy) : 0;
            if (c > best + 1e-6) { best = c; bl = k; }
        }
        learned++;
        if (learned > 10 && best > 0.3) lag = bl;
        float r = ref();
        if (r < 800f) return;                    // too quiet to say anything about the coupling
        coupleN++;
        float ratio = Math.min(2.5f, m / r);
        if (ratio > couple) couple += (ratio - couple) * 0.5f;     // up fast
        else couple -= (couple - ratio) * (coupleN < 150 ? 0.06f : 0.015f); // down slowly (upper envelope)
        couple = Math.max(0.02f, Math.min(2.5f, couple));
    }
}
