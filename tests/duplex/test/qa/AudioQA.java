package qa;

import com.priya.ai.AudioEngine;
import java.util.*;

/**
 * Real-time JVM QA of AudioEngine playback / speaking-state / barge-in.
 * Usage: java qa.AudioQA <scenario|all>
 */
public class AudioQA {

    // ------------------------------------------------------------ synthetic Gemini voice (24 kHz PCM16)
    static short[] voice(int ms, long seed) {
        Random r = new Random(seed);
        int n = ms * 24;
        short[] s = new short[n];
        double[] ph = new double[13];
        double sylPh = r.nextDouble() * 6;
        double nextPause = 600 + r.nextInt(500), pauseLeft = 0;
        for (int i = 0; i < n; i++) {
            double t = i / 24000.0;
            double f0 = 215 + 18 * Math.sin(2 * Math.PI * 3.1 * t) + 10 * Math.sin(2 * Math.PI * 0.7 * t);
            double v = 0;
            for (int h = 1; h <= 12; h++) { ph[h] += 2 * Math.PI * f0 * h / 24000.0; v += Math.sin(ph[h]) / h; }
            double env = 0.25 + 0.75 * (0.5 + 0.5 * Math.sin(2 * Math.PI * 4.3 * t + sylPh));
            double ms_ = i / 24.0;
            if (ms_ >= nextPause && pauseLeft <= 0) { pauseLeft = 120 + r.nextInt(120); nextPause = ms_ + 500 + r.nextInt(700); }
            if (pauseLeft > 0) { env = Math.max(0.04, env * Math.min(1, Math.abs(pauseLeft - 60) / 60.0) * 0.3); pauseLeft -= 1 / 24.0; }
            double fadeEdge = Math.min(1, Math.min(i / 240.0, (n - i) / 240.0)) * 0.97 + 0.03; // speech starts/ends soft, never exact 0
            s[i] = (short) Math.round(v * env * fadeEdge * 11000 / 1.9);
        }
        return s;
    }

    static byte[] bytes(short[] s, int from, int to) {
        byte[] b = new byte[(to - from) * 2];
        for (int i = from; i < to; i++) { b[2 * (i - from)] = (byte) s[i]; b[2 * (i - from) + 1] = (byte) (s[i] >> 8); }
        return b;
    }

    // ------------------------------------------------------------ scenario model
    static class Ev implements Comparable<Ev> {
        double t; String kind; byte[] data; int reply; double[] uv;
        Ev(double t, String k) { this.t = t; kind = k; }
        public int compareTo(Ev o) { return Double.compare(t, o.t); }
    }

    static class Reply {
        int id; short[] src; double firstArrival = -1, lastArrival; int chunks; boolean interrupted;
        int outStart = -1, outEnd = -1;
    }

    static class Sc {
        String name; List<Ev> ev = new ArrayList<>(); List<Reply> replies = new ArrayList<>();
        double echoGain = 0, echoDelay = 40; float lockF0 = 0; double endPad = 1500; String note = "";
        List<Double> interrupts = new ArrayList<>();
        List<double[]> users = new ArrayList<>();
        Sc(String n) { name = n; }

        /** Gemini reply: ms of audio, server speed (x real time), first-byte delay, jitter (ms sd), chunk sizes 40..200 ms. */
        Reply reply(double start, int ms, double speed, double jitterSd, long seed) {
            return reply(start, ms, speed, jitterSd, seed, 0, 0, 0, true);
        }

        Reply reply(double start, int ms, double speed, double jitterSd, long seed, double stallAt, double stallMs, double burstMs, boolean turnComplete) {
            Reply rp = new Reply(); rp.id = replies.size(); rp.src = voice(ms, seed); replies.add(rp);
            Random r = new Random(seed * 31 + 5);
            int pos = 0; double prevArr = start;
            while (pos < rp.src.length) {
                int len = (40 + r.nextInt(161)) * 24 + r.nextInt(24); // not aligned to 20 ms slices
                int end = Math.min(rp.src.length, pos + len);
                double genEnd = start + (end / 24.0) / speed;
                double arr = genEnd + Math.abs(r.nextGaussian() * jitterSd);
                if (jitterSd > 30 && r.nextDouble() < 0.05) arr += 80 + r.nextInt(80); // heavy tail
                if (stallMs > 0 && genEnd >= start + stallAt && genEnd < start + stallAt + stallMs) arr = Math.max(arr, start + stallAt + stallMs);
                if (burstMs > 0) arr = start + Math.ceil((arr - start) / burstMs) * burstMs;
                arr = Math.max(arr, prevArr); prevArr = arr;
                Ev e = new Ev(arr, "chunk"); e.data = bytes(rp.src, pos, end); e.reply = rp.id; ev.add(e);
                pos = end; rp.chunks++;
            }
            rp.lastArrival = prevArr;
            if (turnComplete) ev.add(new Ev(prevArr + 25, "turnComplete"));
            return rp;
        }

        void interrupt(double t) {
            // the server stops sending that turn: chunks of the playing reply after t never arrive
            ev.removeIf(e -> e.kind.equals("chunk") && e.t >= t && e.reply == replies.size() - 1);
            ev.add(new Ev(t, "interrupted")); interrupts.add(t);
        }
        void closedAfterSetup(double t) { ev.add(new Ev(t, "closedAfterSetup")); }
        void user(double t, double dur, double peak, double f0) { Ev e = new Ev(t, "user"); e.uv = new double[]{t, dur, peak, f0}; ev.add(e); users.add(e.uv); }
    }

    // ------------------------------------------------------------ runner
    static final List<double[]> speakingLog = Collections.synchronizedList(new ArrayList<>()); // {t, 0/1}
    static final List<Double> speechStarts = Collections.synchronizedList(new ArrayList<>());

    static final boolean DUPLEX = Boolean.getBoolean("duplex");
    static int notSpeakingAfterChunk = 0;
    static String run(Sc sc) throws Exception {
        notSpeakingAfterChunk = 0;
        World.reset();
        speakingLog.clear(); speechStarts.clear();
        AudioEngine.underruns = 0; AudioEngine.trackUnderruns = 0;
        AudioEngine eng = new AudioEngine(new android.content.Context());
        AudioEngine.MicSink sink = new AudioEngine.MicSink() {
            public void onSpeechStart() { speechStarts.add(World.nowMs()); }
            public void onSpeechChunk(byte[] p, int l) { }
            public void onSpeechEnd() { }
        };
        String info = DUPLEX ? eng.start(sink, true, 5, true, true, true) : eng.start(sink, true, 5, true, true); // v37: -Dduplex=true = call mode
        if (sc.lockF0 > 0) eng.setVoiceLock(sc.lockF0);
        World.echoGain = sc.echoGain; World.echoDelayMs = sc.echoDelay;
        Thread play = null;
        for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().equals("priya-play")) play = t;
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        Thread.sleep(300); // let mic floor settle
        long alloc0 = play != null ? mx.getThreadAllocatedBytes(play.getId()) : -1;
        final boolean[] mon = {true};
        Thread m = new Thread(() -> {
            int last = -1;
            while (mon[0]) {
                int s = eng.isSpeaking() ? 1 : 0;
                if (s != last) { speakingLog.add(new double[]{World.nowMs(), s}); last = s; }
                try { Thread.sleep(1); } catch (InterruptedException e) { return; }
            }
        });
        m.setDaemon(true); m.start();

        Collections.sort(sc.ev);
        double T0 = World.nowMs() + 50;
        double lastT = 0;
        for (Ev e : sc.ev) {
            double due = T0 + e.t;
            double w = due - World.nowMs();
            if (w > 0) Thread.sleep((long) w, (int) ((w % 1) * 1e6));
            double now = World.nowMs();
            switch (e.kind) {
                case "chunk":
                    Reply rp = sc.replies.get(e.reply);
                    if (rp.firstArrival < 0) rp.firstArrival = now;
                    eng.setGenerating(true);           // PriyaService.onAudio
                    eng.playChunk(e.data);
                    if (!eng.isSpeaking()) notSpeakingAfterChunk++;
                    break;
                case "turnComplete": eng.setGenerating(false); break;   // onTurnComplete
                case "interrupted": eng.interruptPlayback(); eng.setGenerating(false); break; // onInterrupted
                case "closedAfterSetup": eng.setGenerating(false); break; // onClosed(afterSetup=true)
                case "user": World.userVoice.add(new double[]{now, e.uv[1], e.uv[2], e.uv[3]}); break;
            }
            lastT = e.t;
        }
        // record actual interrupt times
        Thread.sleep((long) sc.endPad);
        // wait for drain
        long waitEnd = System.currentTimeMillis() + 8000;
        while (eng.isSpeaking() && System.currentTimeMillis() < waitEnd) Thread.sleep(20);
        Thread.sleep(200);
        long alloc1 = play != null ? mx.getThreadAllocatedBytes(play.getId()) : -1;
        int cushion = -1;
        try { java.lang.reflect.Field f = AudioEngine.class.getDeclaredField("cushionMs"); f.setAccessible(true); cushion = f.getInt(eng); } catch (Exception ignored) { }
        mon[0] = false;
        Thread.sleep(5);
        android.media.AudioTrack tr = World.track;
        String fmt = "track " + tr.rate + " Hz enc=" + tr.enc + " mask=" + tr.mask + " usage=" + tr.usage + " perf=" + tr.perf + " buf=" + tr.bufBytes + "B(" + tr.bufBytes / 48 + " ms)";
        int trUnder = tr.getUnderrunCount();
        eng.stop();
        return analyze(sc, T0, fmt, alloc1 - alloc0, cushion, trUnder, info);
    }

    // ------------------------------------------------------------ analysis
    static double naturalMaxDelta(Sc sc) {
        int d = 0;
        for (Reply r : sc.replies) for (int i = 1; i < r.src.length; i++) d = Math.max(d, Math.abs(r.src[i] - r.src[i - 1]));
        return d;
    }

    static String f1(double v) { return String.format(Locale.ROOT, "%.0f", v); }

    static String analyze(Sc sc, double T0, String fmt, long alloc, int cushion, int trUnder, String info) {
        StringBuilder o = new StringBuilder();
        short[] out = World.out; int N = World.outN;
        double D = naturalMaxDelta(sc);
        // output span per reply
        List<Integer> starts = new ArrayList<>();
        for (Reply r : sc.replies) {
            int i0 = Math.max(0, World.idxAt(r.firstArrival));
            int i = i0; while (i < N && Math.abs(out[i]) == 0) i++;
            r.outStart = i < N ? i : -1;
        }
        for (int k = 0; k < sc.replies.size(); k++) {
            Reply r = sc.replies.get(k);
            if (r.outStart < 0) continue;
            int lim = N;
            for (int j = k + 1; j < sc.replies.size(); j++) if (sc.replies.get(j).outStart > 0) { lim = sc.replies.get(j).outStart; break; }
            int e = lim - 1; while (e > r.outStart && out[e] == 0) e--;
            r.outEnd = e;
        }
        o.append("== ").append(sc.name).append(sc.note.isEmpty() ? "" : " (" + sc.note + ")").append('\n');
        int totalGaps = 0; double gapMs = 0, maxGap = 0; int clicks = 0; double maxD = 0; int onsetSteps = 0; double maxOnset = 0;
        for (Reply r : sc.replies) {
            if (r.outStart < 0) { o.append("  reply ").append(r.id).append(": NO AUDIO OUT\n"); continue; }
            double ttfa = World.timeOf(r.outStart) - r.firstArrival;
            // gaps inside the reply's output span
            List<String> gl = new ArrayList<>();
            int i = r.outStart;
            while (i <= r.outEnd) {
                if (out[i] == 0) {
                    int j = i; while (j <= r.outEnd && out[j] == 0) j++;
                    if (j - i >= 48) {
                        double g = (j - i) / 24.0; totalGaps++; gapMs += g; maxGap = Math.max(maxGap, g);
                        gl.add(f1(World.timeOf(i) - r.firstArrival) + "ms:" + f1(g) + "ms");
                        int step = Math.abs(out[i - 1]); onsetSteps++; maxOnset = Math.max(maxOnset, step);
                    }
                    i = j;
                } else i++;
            }
            for (int q = r.outStart + 1; q <= r.outEnd + 1 && q < N; q++) {
                int d = Math.abs(out[q] - out[q - 1]); maxD = Math.max(maxD, d);
                if (d > D * 1.25) clicks++;
            }
            // speaking state vs playback end
            double playEnd = World.timeOf(r.outEnd + 1);
            double firstOffAfterEnd = Double.NaN, micOpenMid = 0; int midOpens = 0;
            synchronized (speakingLog) {
                for (int q = 0; q < speakingLog.size(); q++) {
                    double[] s = speakingLog.get(q);
                    double tEnd = q + 1 < speakingLog.size() ? speakingLog.get(q + 1)[0] : 1e18;
                    if (s[1] == 0) {
                        double a = Math.max(s[0], r.firstArrival + 5), b = Math.min(tEnd, playEnd);
                        if (b > a + 0.5) { micOpenMid += b - a; midOpens++; }
                        if (s[0] >= playEnd - 0.5 && Double.isNaN(firstOffAfterEnd)) firstOffAfterEnd = s[0];
                        else if (s[0] < playEnd && tEnd > playEnd && Double.isNaN(firstOffAfterEnd)) firstOffAfterEnd = s[0];
                    }
                }
            }
            o.append(String.format(Locale.ROOT, "  reply %d: %d ms audio, %d chunks | TTFA %.0f ms | played %.0f ms | gaps %d %s | speaking-off %s ms after last sample | mic open while she still plays: %s\n",
                    r.id, r.src.length / 24, r.chunks, ttfa, (r.outEnd - r.outStart) / 24.0, gl.size(), gl.isEmpty() ? "" : gl.toString(),
                    Double.isNaN(firstOffAfterEnd) ? "?" : f1(firstOffAfterEnd - playEnd), midOpens == 0 ? "never" : (midOpens + "x / " + f1(micOpenMid) + " ms")));
        }
        o.append(String.format(Locale.ROOT, "  gaps total %d (%.0f ms, max %.0f ms) | engine underruns %d, track underrun ticks %d | cushion now %d ms\n",
                totalGaps, gapMs, maxGap, AudioEngine.underruns, trUnder, cushion));
        o.append(String.format(Locale.ROOT, "  clicks |d|>1.25x natural(%.0f): %d, max |d| %.0f | step into gap: %d, max %.0f\n", D, clicks, maxD, onsetSteps, maxOnset));
        // integrity (writer side) for non-interrupted scenarios
        if (sc.interrupts.isEmpty() && sc.users.isEmpty()) {
            int pos = 0, mism = 0, regions = 0; boolean inReg = false; int maxReg = 0, reg = 0;
            for (Reply r : sc.replies) {
                for (int q = 0; q < r.src.length; q++, pos++) {
                    boolean bad = pos >= World.wrN || World.wr[pos] != r.src[q];
                    if (bad) { mism++; if (!inReg) { regions++; inReg = true; reg = 0; } reg++; maxReg = Math.max(maxReg, reg); }
                    else inReg = false;
                }
            }
            int srcTotal = 0; for (Reply r : sc.replies) srcTotal += r.src.length;
            o.append(String.format(Locale.ROOT, "  integrity: written %d / source %d samples, differing %d in %d regions (max %d samples = fades)\n", World.wrN, srcTotal, mism, regions, maxReg));
        }
        // interrupt analysis
        for (int k = 0; k < sc.interrupts.size(); k++) {
            double ti = T0 + sc.interrupts.get(k);
            int ii = World.idxAt(ti);
            int nextStart = N;
            for (Reply r : sc.replies) if (r.outStart > ii + 24 * 30) { nextStart = Math.min(nextStart, r.outStart); }
            int q = Math.max(0, ii); int lastLoud = -1;
            for (int z = q; z < nextStart; z++) if (Math.abs(out[z]) > 150) lastLoud = z;
            double toSilence = lastLoud < 0 ? 0 : (lastLoud - ii) / 24.0;
            double mdi = 0; for (int z = Math.max(1, ii); z < Math.min(nextStart, ii + 24 * 200); z++) mdi = Math.max(mdi, Math.abs(out[z] - out[z - 1]));
            StringBuilder env = new StringBuilder();
            for (int w = 0; w < 24; w++) { double mx = 0; for (int z = ii + w * 72; z < ii + (w + 1) * 72 && z < N; z++) mx = Math.max(mx, Math.abs(out[Math.max(0, z)])); env.append(f1(mx)).append(' '); }
            o.append(String.format(Locale.ROOT, "  interrupt@%.0f: audible for %.0f ms after, max |d| %.0f, peak per 3 ms: %s| old audio after +60 ms: %s\n",
                    sc.interrupts.get(k), toSilence, mdi, env, toSilence > 60 ? "YES" : "no"));
        }
        if (!sc.users.isEmpty() || sc.echoGain > 0) {
            List<String> ss = new ArrayList<>();
            for (double s : speechStarts) ss.add(f1(s - T0));
            if (!sc.users.isEmpty()) { double[] u = sc.users.get(0); double ss2 = 0; int cnt = 0; for (double t = 0; t < u[1]; t += 0.0625) { double v = 0; double dt = t / 1000.0; double env = Math.min(1, Math.min(dt / 0.03, (u[1] / 1000.0 - dt) / 0.03)) * (0.6 + 0.4 * Math.sin(2 * Math.PI * 4 * dt)); for (int h = 1; h <= 8; h++) v += Math.sin(2 * Math.PI * u[3] * h * dt) / h; v = Math.max(-32768, Math.min(32767, v * env * u[2] / 2.7)); ss2 += v * v; cnt++; }
                double hr = 0; int hc = 0; for (Reply r : sc.replies) for (short x : r.src) { hr += (double) x * x; hc++; }
                o.append(String.format(Locale.ROOT, "  owner voice RMS %.0f vs her output RMS %.0f (%.2fx)\n", Math.sqrt(ss2 / cnt), Math.sqrt(hr / hc), Math.sqrt(ss2 / cnt) / Math.sqrt(hr / hc))); }
            o.append("  echo gain ").append(sc.echoGain).append(" | barge-in/speech starts at ").append(ss).append('\n');
        }
        o.append("  isSpeaking() false right after playChunk: ").append(notSpeakingAfterChunk).append('\n');
        double audioSec = 0; for (Reply r : sc.replies) audioSec += r.src.length / 24000.0;
        o.append(String.format(Locale.ROOT, "  play-thread alloc %d B (%.0f B per s of audio) | flushes %d | %s\n", alloc, alloc / Math.max(0.1, audioSec), World.flushes, fmt));
        return o.toString();
    }

    // ------------------------------------------------------------ scenarios
    static Map<String, Sc> scenarios() {
        Map<String, Sc> m = new LinkedHashMap<>();
        Sc s;
        s = new Sc("normal"); s.note = "server 1.5x real time, jitter sd 20 ms"; s.reply(0, 5000, 1.5, 20, 1); m.put(s.name, s);
        s = new Sc("realtime"); s.note = "server exactly real time, jitter sd 40 ms + 5% 80-160 ms late"; s.reply(0, 6000, 1.0, 40, 2); m.put(s.name, s);
        s = new Sc("bursty"); s.note = "real time, delivered in 500 ms bursts"; s.reply(0, 6000, 1.0, 10, 3, 0, 0, 500, true); m.put(s.name, s);
        s = new Sc("stall300"); s.note = "real time, 300 ms network stall at 2 s"; s.reply(0, 6000, 1.0, 15, 4, 2000, 300, 0, true); m.put(s.name, s);
        s = new Sc("stall300fast"); s.note = "1.5x, 300 ms stall at 1.2 s"; s.reply(0, 6000, 1.5, 15, 5, 1200, 300, 0, true); m.put(s.name, s);
        s = new Sc("slow095"); s.note = "server 0.95x real time (falls behind)"; s.reply(0, 6000, 0.95, 20, 6); m.put(s.name, s);
        s = new Sc("reconnect"); s.note = "session closed (afterSetup) at 2 s, 1.2 s reconnect, reply continues as new turn";
        s.reply(0, 2000, 1.0, 15, 7, 0, 0, 0, false); s.closedAfterSetup(2030); s.reply(3250, 3000, 1.5, 15, 8); m.put(s.name, s);
        s = new Sc("short"); s.note = "0.4 s reply, arrives in one burst"; s.reply(0, 400, 20, 0, 9); m.put(s.name, s);
        s = new Sc("multi"); s.note = "5 replies: 2 with stalls then 3 clean (adaptive cushion)";
        s.reply(0, 3000, 1.0, 15, 10, 1000, 300, 0, true); s.reply(5000, 3000, 1.0, 15, 11, 1000, 400, 0, true);
        s.reply(10000, 3000, 1.5, 15, 12); s.reply(14000, 3000, 1.5, 15, 13); s.reply(18000, 3000, 1.5, 15, 14); m.put(s.name, s);
        s = new Sc("interrupt"); s.note = "server 'interrupted' at 1.5 s into a 5 s reply"; s.reply(0, 5000, 1.5, 15, 15, 0, 0, 0, false); s.interrupt(1500); m.put(s.name, s);
        s = new Sc("interruptCushion"); s.note = "interrupted 100 ms after first chunk (cushion building)"; s.reply(0, 4000, 1.0, 10, 16, 0, 0, 0, false); s.interrupt(150); m.put(s.name, s);
        s = new Sc("interruptThenNew"); s.note = "interrupted at 1.5 s, new reply 300 ms later";
        s.reply(0, 4000, 1.5, 15, 17, 0, 0, 0, false); s.interrupt(1500); s.reply(1800, 2500, 1.5, 15, 18); m.put(s.name, s);
        for (double g : new double[]{0.5, 1.0, 1.5, 2.0}) {
            s = new Sc("echo" + g); s.note = "no AEC, echo of her own voice at " + g + "x her level, 40 ms delay, voice lock OFF";
            s.echoGain = g; s.reply(0, 6000, 1.0, 30, 19, 2500, 300, 0, true); m.put(s.name, s);
        }
        for (double g : new double[]{2.0, 2.5, 3.0}) {
            s = new Sc("echoLate" + g); s.note = "echo " + g + "x, 150 ms delay (HAL latency), bursty+stall, lock OFF";
            s.echoGain = g; s.echoDelay = 150; s.reply(0, 6000, 1.0, 30, 22, 2500, 400, 300, true); m.put(s.name, s);
        }
        s = new Sc("long"); s.note = "20 s reply, server real time, jitter sd 40 + 5% 80-160 ms late"; s.reply(0, 20000, 1.0, 40, 30); m.put(s.name, s);
        s = new Sc("toolGap"); s.note = "same turn: 1.5 s audio, 450 ms silence from server (tool call), 2 s more";
        s.reply(0, 1500, 1.5, 15, 31, 0, 0, 0, false); s.reply(1500 / 1.5 + 450, 2000, 1.5, 15, 32); m.put(s.name, s);
        s = new Sc("bargeTrue"); s.note = "echo 1.0x + owner speaks at 3x her level for 1.5 s from 2.0 s (lock OFF)";
        s.echoGain = 1.0; s.reply(0, 6000, 1.5, 15, 20, 0, 0, 0, false); s.user(2000, 1500, 25000, 125); m.put(s.name, s);
        for (int pk : new int[]{40000, 60000}) {
            s = new Sc("bargeLoud" + pk); s.note = "echo 1.0x + owner at peak " + pk + " (clipped at 32767) for 1.5 s from 2.0 s, lock OFF";
            s.echoGain = 1.0; s.reply(0, 6000, 1.5, 15, 23, 0, 0, 0, false); s.user(2000, 1500, pk, 125); m.put(s.name, s);
            s = new Sc("bargeLoudNoEcho" + pk); s.note = "AEC perfect (echo 0) + owner at peak " + pk + " from 2.0 s, lock OFF";
            s.reply(0, 6000, 1.5, 15, 23, 0, 0, 0, false); s.user(2000, 1500, pk, 125); m.put(s.name, s);
        }
        s = new Sc("bargeSoft"); s.note = "echo 1.0x + owner speaks at her level for 1.5 s (should NOT need to cut; documents threshold)";
        s.echoGain = 1.0; s.reply(0, 6000, 1.5, 15, 21); s.user(2000, 1500, 9000, 125); m.put(s.name, s);
        return m;
    }

    public static void main(String[] a) throws Exception {
        String which = a.length > 0 ? a[0] : "all";
        if (a.length > 1) World.mixMs = Integer.parseInt(a[1]);
        if (a.length > 2) World.minBufBytes = Integer.parseInt(a[2]);
        Map<String, Sc> m = scenarios();
        for (Map.Entry<String, Sc> e : m.entrySet()) {
            if (!which.equals("all") && !Arrays.asList(which.split(",")).contains(e.getKey())) continue;
            System.out.print(run(e.getValue()));
            System.out.flush();
        }
        for (String l : android.util.Log.LINES) if (l.contains("underrun")) System.out.println("  log: " + l);
        System.exit(0);
    }
}
