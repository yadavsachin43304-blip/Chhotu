package qa;

import java.util.*;

/** Shared state between the fake AudioTrack (speaker), fake AudioRecord (mic) and the test driver. */
public class World {
    public static int mixMs = 20;
    public static boolean af = Boolean.getBoolean("af"); // AudioFlinger-like: full-buffer rule + ramp on pause            // fake mixer period (head advances in these steps)
    public static int minBufBytes = 1920;     // AudioTrack.getMinBufferSize (40 ms)
    public static android.media.AudioTrack track;
    public static volatile Thread trackWriteThread;

    // speaker timeline (what leaves the speaker, at the playback head)
    public static short[] out = new short[24000 * 90];
    public static volatile int outN = 0;
    public static volatile double mixT0Ms = Double.NaN; // NaN = mixer not started (a start time can be < 0)
    // everything written into the track, in order
    public static short[] wr = new short[24000 * 90];
    public static int wrN = 0;
    public static int flushes = 0;
    public static long flushedFrames = 0;
    public static final List<double[]> vol = Collections.synchronizedList(new ArrayList<>());

    // mic model
    public static volatile double echoGain = 0, echoDelayMs = 40, noiseRms = 120;
    public static final List<double[]> userVoice = Collections.synchronizedList(new ArrayList<>()); // {startMs,durMs,peak,f0}
    static final Random nr = new Random(7);

    public static double nowMs() { return (System.nanoTime() - android.os.SystemClock.T0) / 1e6; }

    public static void reset() {
        track = null; trackWriteThread = null; outN = 0; mixT0Ms = Double.NaN; wrN = 0; flushes = 0; flushedFrames = 0;
        vol.clear(); userVoice.clear(); echoGain = 0;
        Arrays.fill(out, (short) 0);
    }

    public static void onTrack(android.media.AudioTrack t) { track = t; }
    public static void mixT0(long nano) { mixT0Ms = (nano - android.os.SystemClock.T0) / 1e6; }
    public static void out(short s) { if (outN < out.length) out[outN++] = s; }
    public static void written(short s) { if (wrN < wr.length) wr[wrN++] = s; }
    public static void volEvent(float v) { vol.add(new double[]{nowMs(), v}); }

    public static double timeOf(int idx) { return mixT0Ms + idx / 24.0; }
    public static int idxAt(double t) { return (int) Math.round((t - mixT0Ms) * 24.0); }

    public static short mic(double t) {
        double v = 0;
        if (echoGain > 0 && !Double.isNaN(mixT0Ms)) {
            int i = idxAt(t - echoDelayMs);
            if (i >= 0 && i < outN) v += out[i] * echoGain;
        }
        synchronized (userVoice) {
            for (double[] u : userVoice) {
                double dt = (t - u[0]) / 1000.0;
                if (dt >= 0 && dt * 1000 < u[1]) {
                    double env = Math.min(1, Math.min(dt / 0.03, (u[1] / 1000.0 - dt) / 0.03)) * (0.6 + 0.4 * Math.sin(2 * Math.PI * 4 * dt));
                    double s = 0;
                    for (int h = 1; h <= 8; h++) s += Math.sin(2 * Math.PI * u[3] * h * dt) / h;
                    v += s * env * u[2] / 2.7;
                }
            }
        }
        v += nr.nextGaussian() * noiseRms;
        return (short) Math.max(-32768, Math.min(32767, Math.round(v)));
    }
}
