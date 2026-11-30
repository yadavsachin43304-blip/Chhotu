package qa;

import com.priya.ai.AudioEngine;
import com.priya.ai.CallControl;
import java.util.*;
import java.util.concurrent.*;

/**
 * v37-duplex offline QA (real time, plain JVM, fake AudioTrack / AudioRecord / AudioManager).
 *
 * Model:
 *  - Speaker: the fake AudioTrack mixer (World.out). Mic: World.mic() = residual echo of what left the speaker
 *    (World.echoGain = what the phone's AEC lets through; 1.0 = no AEC at all) + owner/stranger voice + room noise.
 *  - "Server": the MicSink is Gemini. A simple server VAD looks at the audio the engine STREAMS: 3 consecutive
 *    40 ms chunks above RMS vadThr while she is speaking -> after serverLatency ms it sends "interrupted"
 *    (driver does what PriyaService.onInterrupted does). Energy VAD = pessimistic: a neural VAD also fires on
 *    loud echo of speech, so echo leaking through a bad AEC is modelled as able to interrupt her.
 *
 * Usage: java qa.DuplexQA <scenario|all>
 */
public class DuplexQA {

    static class Cfg {
        String name, note = "";
        boolean duplex = true, lock = false, server = true, legacy = false;
        float lockF0 = 125f;
        double echo = 0.15, echoDelay = 40, vadThr = 900, serverLatency = 150;
        int replyMs = 6000; int bargeLevel = 2; double replyAt = 0;
        double userAt = -1, userDur = 1500, userPeak = 9000, userF0 = 125;
        double muteAt = -1, unmuteAt = -1, user2At = -1, user2Dur = 1200;
        double tapAt = -1;
        Cfg(String n) { name = n; }
    }

    // recorded by the fake server / sink
    static final List<double[]> chunks = Collections.synchronizedList(new ArrayList<>()); // {t, bytes, rms}
    static final List<double[]> events = Collections.synchronizedList(new ArrayList<>()); // {t, type} 1=start 2=end 3=pause
    static volatile double serverCutAt = -1;
    static volatile boolean replyCut = false;

    static double rms(byte[] b, int len) {
        double s = 0; int n = len / 2;
        for (int i = 0; i < n; i++) { int v = (short) ((b[2 * i] & 0xff) | (b[2 * i + 1] << 8)); s += (double) v * v; }
        return n == 0 ? 0 : Math.sqrt(s / n);
    }

    static String run(Cfg c) throws Exception {
        World.reset();
        chunks.clear(); events.clear(); serverCutAt = -1; replyCut = false;
        android.media.AudioManager.CALLS.clear();
        android.media.AudioManager.mode = 0; android.media.AudioManager.speaker = false;
        android.media.audiofx.AcousticEchoCanceler.avail = c.duplex;
        AudioEngine.localBarges = 0; AudioEngine.serverInterrupts = 0;
        final AudioEngine eng = new AudioEngine(new android.content.Context());
        final ScheduledExecutorService ses = Executors.newSingleThreadScheduledExecutor();
        final int[] loudRun = {0};
        final boolean[] fired = {false};
        AudioEngine.MicSink sink = new AudioEngine.MicSink() {
            public void onSpeechStart() { events.add(new double[]{World.nowMs(), 1}); }
            public void onSpeechChunk(byte[] p, int l) {
                double r = rms(p, l);
                chunks.add(new double[]{World.nowMs(), l, r});
                if (!c.server) return;
                if (eng.isSpeaking() && !fired[0]) {
                    loudRun[0] = r > c.vadThr ? loudRun[0] + 1 : 0;
                    if (loudRun[0] >= 3) {
                        fired[0] = true;
                        ses.schedule(() -> {
                            if (replyCut) return;
                            serverCutAt = World.nowMs();
                            replyCut = true;
                            eng.noteServerInterrupt();      // PriyaService.onInterrupted (v37)
                            eng.interruptPlayback();
                            eng.setGenerating(false);
                        }, (long) c.serverLatency, TimeUnit.MILLISECONDS);
                    }
                }
            }
            public void onSpeechEnd() { events.add(new double[]{World.nowMs(), 2}); }
            public void onStreamPause() { events.add(new double[]{World.nowMs(), 3}); }
        };
        String info = c.legacy ? eng.start(sink, true, 5, true, true) : eng.start(sink, true, 5, true, true, c.duplex);
        if (c.lock) eng.setVoiceLock(c.lockF0);
        eng.setBargeLevel(c.bargeLevel);
        World.echoGain = c.echo; World.echoDelayMs = c.echoDelay;
        int modeDuring = android.media.AudioManager.mode; boolean spkDuring = android.media.AudioManager.speaker;
        Object devDuring = android.media.AudioManager.commDev;
        Thread.sleep(400); // room-noise floor settles

        // Gemini reply: chunks 40-200 ms, server 1.5x real time
        AudioQA.Sc sc = new AudioQA.Sc(c.name);
        AudioQA.Reply rp = sc.reply(c.replyAt, c.replyMs, 1.5, 15, 77, 0, 0, 0, false);
        List<AudioQA.Ev> ev = new ArrayList<>(sc.ev);
        if (c.userAt >= 0) ev.add(mk(c.userAt, "user"));
        if (c.user2At >= 0) ev.add(mk(c.user2At, "user2"));
        if (c.muteAt >= 0) ev.add(mk(c.muteAt, "mute"));
        if (c.unmuteAt >= 0) ev.add(mk(c.unmuteAt, "unmute"));
        if (c.tapAt >= 0) ev.add(mk(c.tapAt, "tap"));
        Collections.sort(ev);
        double T0 = World.nowMs() + 50;
        double muteT = -1, unmuteT = -1, userT = -1, user2T = -1, tapT = -1;
        for (AudioQA.Ev e : ev) {
            double w = T0 + e.t - World.nowMs();
            if (w > 0) Thread.sleep((long) w, (int) ((w % 1) * 1e6));
            double now = World.nowMs();
            switch (e.kind) {
                case "chunk":
                    if (replyCut) break;             // server stopped this turn
                    eng.setGenerating(true); eng.playChunk(e.data); break;
                case "user": userT = now; World.userVoice.add(new double[]{now, c.userDur, c.userPeak, c.userF0}); break;
                case "user2": user2T = now; World.userVoice.add(new double[]{now, c.user2Dur, c.userPeak, c.userF0}); break;
                case "mute": muteT = now; eng.setMuted(true); break;
                case "unmute": unmuteT = now; eng.setMuted(false); break;
                case "tap": tapT = now; eng.userStop(); break;
            }
        }
        if (!replyCut) eng.setGenerating(false);
        double endAt = Math.max(c.replyAt + c.replyMs / 1.5 + 2500, Math.max(c.userAt + c.userDur, c.user2At + c.user2Dur) + 1500);
        double w = T0 + endAt - World.nowMs();
        if (w > 0) Thread.sleep((long) w);
        long waitEnd = System.currentTimeMillis() + 8000;
        while (eng.isSpeaking() && System.currentTimeMillis() < waitEnd) Thread.sleep(20);
        Thread.sleep(200);
        android.media.AudioTrack tr = World.track;
        int usage = tr.usage;
        eng.stop();
        ses.shutdownNow();

        // ---------------------------------------------------------------- analysis
        StringBuilder o = new StringBuilder();
        o.append("== ").append(c.name).append(" (").append(c.note).append(")\n");
        o.append("  engine: ").append(info).append(" | mic source ").append(android.media.AudioRecord.lastSource)
                .append(" | track usage ").append(usage).append(" | mode during ").append(modeDuring)
                .append(" speaker ").append(spkDuring).append(" commDev ").append(devDuring == null ? "-" : ((android.media.AudioDeviceInfo) devDuring).getType())
                .append(" | after stop: mode ").append(android.media.AudioManager.mode).append(" speaker ").append(android.media.AudioManager.speaker)
                .append(" commDev ").append(android.media.AudioManager.commDev == null ? "cleared" : "SET").append('\n');
        short[] out = World.out; int N = World.outN;
        // her output level
        double hr = 0; for (short x : rp.src) hr += (double) x * x; hr = Math.sqrt(hr / rp.src.length);
        // when did her voice actually stop?
        int lastLoud = -1; for (int z = 0; z < N; z++) if (Math.abs(out[z]) > 150) lastLoud = z;
        double stopT = lastLoud < 0 ? -1 : World.timeOf(lastLoud);
        double natEnd = -1; // natural end if nobody stopped her
        o.append(String.format(Locale.ROOT, "  her output RMS %.0f | echo residual gain %.2f (%.0f RMS at mic) | owner peak %.0f f0 %.0f%n",
                hr, c.echo, hr * c.echo, c.userPeak, c.userF0));
        o.append(String.format(Locale.ROOT, "  local barge-ins %d | server interrupts %d%s | echo fallback %s%n",
                AudioEngine.localBarges, AudioEngine.serverInterrupts,
                serverCutAt > 0 ? String.format(Locale.ROOT, " (at %.0f ms)", serverCutAt - T0) : "", eng.echoFallback()));
        double playedMs = (lastLoud - World.idxAt(T0)) / 24.0;
        o.append(String.format(Locale.ROOT, "  she played until %.0f ms (reply is %d ms)%n", stopT - T0, c.replyMs));
        if (userT > 0 && c.userAt >= c.replyAt && (c.muteAt < 0 || c.muteAt > c.userAt)) {
            double lat = stopT - userT;
            boolean stopped = stopT < T0 + c.replyMs / 1.0 + 200 && lat < c.userDur + 600 && lat > -50;
            o.append(String.format(Locale.ROOT, "  RESULT owner->silence: %s%n", stopped ? String.format(Locale.ROOT, "%.0f ms after he started", lat) : "NOT interrupted"));
        }
        if (tapT > 0) o.append(String.format(Locale.ROOT, "  RESULT tap->silence: %.0f ms%n", stopT - tapT));
        // streaming stats
        int duringSpeech = 0, afterMute = 0, total = chunks.size(); double firstAfterUnmute = -1, firstAfterUser2 = -1;
        synchronized (chunks) {
            for (double[] k : chunks) {
                if (muteT > 0 && k[0] > muteT + 25 && (unmuteT < 0 || k[0] < unmuteT)) afterMute++;
                if (unmuteT > 0 && k[0] >= unmuteT && firstAfterUnmute < 0) firstAfterUnmute = k[0];
                if (user2T > 0 && k[0] >= user2T && firstAfterUser2 < 0) firstAfterUser2 = k[0];
            }
        }
        if (Boolean.getBoolean("evlog")) synchronized (events) { for (double[] e : events) o.append(String.format(Locale.ROOT, "  ev %s at %.0f ms%n", e[1] == 1 ? "speechStart" : e[1] == 2 ? "speechEnd" : "streamPause", e[0] - T0)); }
        if (Boolean.getBoolean("evlog")) synchronized (chunks) { StringBuilder cs = new StringBuilder("  chunks@"); for (double[] k : chunks) cs.append(Math.round(k[0] - T0)).append('/').append(Math.round(k[2])).append(' '); o.append(cs).append('\n'); }
        int pauses = 0, starts = 0, ends = 0;
        synchronized (events) { for (double[] e : events) { if (e[1] == 3) pauses++; else if (e[1] == 1) starts++; else ends++; } }
        o.append(String.format(Locale.ROOT, "  mic chunks streamed %d (%.1f s of audio) | speechStart %d, speechEnd(owner order) %d, streamPause %d%n",
                total, total * 0.04, starts, ends, pauses));
        if (muteT > 0) {
            o.append(String.format(Locale.ROOT, "  RESULT mute: chunks after mute (+25 ms) = %d | she kept talking: %s%n",
                    afterMute, stopT - T0 > c.replyMs / 1.0 - 300 ? "yes (played to end)" : "NO (cut at " + Math.round(stopT - T0) + " ms)"));
        }
        if (unmuteT > 0) {
            o.append(String.format(Locale.ROOT, "  RESULT unmute: first chunk %s after unmute; his next utterance streamed %s after he started%n",
                    firstAfterUnmute < 0 ? "NEVER" : Math.round(firstAfterUnmute - unmuteT) + " ms",
                    firstAfterUser2 < 0 ? "NEVER" : Math.round(firstAfterUser2 - user2T) + " ms"));
        }
        return o.toString();
    }

    static AudioQA.Ev mk(double t, String k) { return new AudioQA.Ev(t, k); }

    static Map<String, Cfg> scenarios() {
        Map<String, Cfg> m = new LinkedHashMap<>();
        Cfg c;
        // ---- interrupt by the owner's voice
        c = new Cfg("ownerServer"); c.note = "duplex, lock OFF, AEC residual 0.15, owner normal voice at 2.0 s; server VAD + local";
        c.userAt = 2000; m.put(c.name, c);
        c = new Cfg("ownerServerPath"); c.note = "same as ownerServer but local barge-in at Dheere (0.7 s) so the SERVER VAD path (3x40 ms over thr + 150 ms) is what stops her";
        c.userAt = 2000; c.bargeLevel = 0; m.put(c.name, c);
        c = new Cfg("ownerLocalOnly"); c.note = "same, server VAD disabled -> local barge-in alone";
        c.userAt = 2000; c.server = false; m.put(c.name, c);
        c = new Cfg("ownerQuiet"); c.note = "duplex, lock OFF, server off, owner quieter (peak 5000)";
        c.userAt = 2000; c.server = false; c.userPeak = 5000; m.put(c.name, c);
        c = new Cfg("ownerNoAec"); c.note = "duplex but AEC useless (echo 1.0), server off, owner peak 25000";
        c.userAt = 2000; c.server = false; c.echo = 1.0; c.userPeak = 25000; m.put(c.name, c);
        c = new Cfg("ownerLock"); c.note = "duplex, Voice Lock ON (owner f0 125), owner speaks at 2.0 s (nothing streamed during her speech)";
        c.userAt = 2000; c.lock = true; m.put(c.name, c);
        c = new Cfg("strangerLock"); c.note = "Voice Lock ON, STRANGER (f0 200) speaks loudly at 2.0 s -> must NOT interrupt";
        c.userAt = 2000; c.lock = true; c.userF0 = 200; c.userPeak = 12000; m.put(c.name, c);
        c = new Cfg("legacyOwner"); c.note = "OLD mode (HD + echo guard, v36), no AEC echo 0.5, same owner voice -> baseline";
        c.userAt = 2000; c.legacy = true; c.echo = 0.5; c.server = false; m.put(c.name, c);
        c = new Cfg("legacyOwnerLoud"); c.note = "OLD mode, echo 0.5, owner peak 25000";
        c.userAt = 2000; c.legacy = true; c.echo = 0.5; c.server = false; c.userPeak = 25000; m.put(c.name, c);
        // ---- echo alone
        for (double g : new double[]{0.1, 0.3, 0.5, 1.0}) {
            c = new Cfg("echoLocal" + g); c.note = "duplex, lock OFF, echo residual " + g + ", NOBODY talks, server VAD off (local barge-in only)";
            c.echo = g; c.server = false; m.put(c.name, c);
        }
        for (double g : new double[]{0.1, 0.3}) {
            c = new Cfg("echoServer" + g); c.note = "duplex, lock OFF, echo residual " + g + ", nobody talks, energy server VAD ON";
            c.echo = g; m.put(c.name, c);
        }
        c = new Cfg("echoLeakFallback"); c.note = "AEC broken (echo 1.0), server VAD ON, 3 replies: watchdog must switch to local-only";
        c.echo = 1.0; m.put(c.name, c);
        c = new Cfg("echoLeakFallbackVad"); c.note = "AEC residual 0.1 (low, so it IS streamed) but a hair-trigger server VAD (thr 250) hears it: watchdog must switch to local-only";
        c.echo = 0.1; c.vadThr = 250; m.put(c.name, c);
        c = new Cfg("ownerEcho0.3"); c.note = "AEC residual 0.3 (too loud to stream), server VAD ON, owner normal voice at 2.0 s -> local barge-in";
        c.userAt = 2000; c.echo = 0.3; m.put(c.name, c);
        c = new Cfg("echoLock1.0"); c.note = "Voice Lock ON, echo 1.0, nobody talks";
        c.echo = 1.0; c.lock = true; m.put(c.name, c);
        // ---- mute / unmute / tap
        c = new Cfg("mute"); c.note = "mute at 1.0 s; owner shouts (peak 20000) at 2.0 s for 1.5 s while muted";
        c.muteAt = 1000; c.userAt = 2000; c.userPeak = 20000; m.put(c.name, c);
        c = new Cfg("muteMidUtterance"); c.note = "owner talking (she silent, her reply only at 2.5 s) and mute 400 ms into his utterance: must close with streamPause, never speechEnd";
        c.userAt = 0; c.userDur = 1500; c.muteAt = 400; c.replyMs = 600; c.replyAt = 2500; m.put(c.name, c);
        c = new Cfg("unmute"); c.note = "mute 0.5 s, unmute 6.0 s (after her reply), he speaks at 6.3 s";
        c.muteAt = 500; c.unmuteAt = 6000; c.user2At = 6300; c.replyMs = 3000; m.put(c.name, c);
        c = new Cfg("tap"); c.note = "tap on avatar at 2.0 s";
        c.tapAt = 2000; c.server = false; m.put(c.name, c);
        return m;
    }

    /** Owner onset swept across her syllables (echo level at his first words differs): "sweepLocal" / "sweepServer". */
    static Map<String, Cfg> sweep(boolean server, double peak) {
        Map<String, Cfg> m = new LinkedHashMap<>();
        double st = Double.parseDouble(System.getProperty("sweepStep", "150")), a0 = Double.parseDouble(System.getProperty("sweepFrom", "1500"));
        for (double at = a0; at <= 3300; at += st) {
            Cfg c = new Cfg((server ? "sweepServer" : "sweepLocal") + (int) at + (peak != 9000 ? "p" + (int) peak : ""));
            c.note = "owner peak " + (int) peak + " at " + (int) at + " ms, server VAD " + (server ? "ON" : "off");
            c.userAt = at; c.server = server; c.userPeak = peak; m.put(c.name, c);
        }
        return m;
    }

    public static void main(String[] a) throws Exception {
        String which = a.length > 0 ? a[0] : "all";
        Map<String, Cfg> m = scenarios();
        if (which.startsWith("sweep")) {
            m = sweep(which.startsWith("sweepServer"), which.endsWith("Quiet") ? 5000 : 9000);
            which = "all";
            List<Double> lat = new ArrayList<>();
            for (Cfg c : m.values()) {
                String r = run(c);
                java.util.regex.Matcher mm = java.util.regex.Pattern.compile("owner->silence: (\\d+) ms").matcher(r);
                double v = mm.find() ? Double.parseDouble(mm.group(1)) : -1;
                lat.add(v);
                System.out.println("  " + c.name + ": " + (v < 0 ? "NOT interrupted" : (int) v + " ms"));
            }
            List<Double> ok = new ArrayList<>(); int miss = 0;
            for (double v : lat) if (v < 0) miss++; else ok.add(v);
            Collections.sort(ok);
            if (!ok.isEmpty()) System.out.printf(Locale.ROOT, "  SWEEP owner->silence: min %.0f | median %.0f | max %.0f ms | missed %d of %d%n",
                    ok.get(0), ok.get(ok.size() / 2), ok.get(ok.size() - 1), miss, lat.size());
            System.exit(0);
        }
        for (Map.Entry<String, Cfg> e : m.entrySet()) {
            if (!which.equals("all") && !Arrays.asList(which.split(",")).contains(e.getKey())) continue;
            if (e.getKey().startsWith("echoLeakFallback")) { System.out.print(runFallback(e.getValue())); continue; }
            System.out.print(run(e.getValue()));
            System.out.flush();
        }
        for (String l : android.util.Log.LINES) if (l.contains("echo") || l.contains("interrupt")) System.out.println("  log: " + l);
        System.exit(0);
    }

    /** Three replies in ONE session with a leaking AEC: the first two get cut by the (echo-fooled) server VAD,
     *  then the engine must stop streaming during her speech and the third reply plays to the end. */
    static String runFallback(Cfg c) throws Exception {
        World.reset(); chunks.clear(); events.clear();
        android.media.audiofx.AcousticEchoCanceler.avail = true;
        AudioEngine.localBarges = 0; AudioEngine.serverInterrupts = 0;
        final AudioEngine eng = new AudioEngine(new android.content.Context());
        final ScheduledExecutorService ses = Executors.newSingleThreadScheduledExecutor();
        final int[] loudRun = {0}; final int[] cutReply = {-1}; final int[] cur = {0};
        AudioEngine.MicSink sink = new AudioEngine.MicSink() {
            public void onSpeechStart() { }
            public void onSpeechChunk(byte[] p, int l) {
                double r = rms(p, l);
                if (!eng.isSpeaking() || cutReply[0] == cur[0]) { loudRun[0] = 0; return; }
                loudRun[0] = r > c.vadThr ? loudRun[0] + 1 : 0;
                if (loudRun[0] >= 3) {
                    cutReply[0] = cur[0];
                    ses.schedule(() -> { eng.noteServerInterrupt(); eng.interruptPlayback(); eng.setGenerating(false); }, 150, TimeUnit.MILLISECONDS);
                }
            }
            public void onSpeechEnd() { }
        };
        eng.start(sink, true, 5, true, true, true);
        eng.setBargeLevel(2);
        World.echoGain = c.echo;
        Thread.sleep(400);
        StringBuilder o = new StringBuilder("== " + c.name + " (" + c.note + ")\n");
        for (int k = 0; k < 3; k++) {
            cur[0] = k;
            AudioQA.Sc sc = new AudioQA.Sc("r" + k);
            sc.reply(0, 3000, 1.5, 15, 90 + k, 0, 0, 0, false);
            double T0 = World.nowMs() + 20; int startIdx = World.outN;
            for (AudioQA.Ev e : sc.ev) {
                double w = T0 + e.t - World.nowMs();
                if (w > 0) Thread.sleep((long) w, (int) ((w % 1) * 1e6));
                if (cutReply[0] == k) break;
                eng.setGenerating(true); eng.playChunk(e.data);
            }
            eng.setGenerating(false);
            Thread.sleep(3500);
            int last = -1; for (int z = startIdx; z < World.outN; z++) if (Math.abs(World.out[z]) > 150) last = z;
            o.append(String.format(Locale.ROOT, "  reply %d: played %.0f of 3000 ms | %s | echo fallback now %s%n", k,
                    last < 0 ? 0 : World.timeOf(last) - T0, cutReply[0] == k ? "CUT by server (echo)" : "not cut", eng.echoFallback()));
        }
        eng.stop(); ses.shutdownNow();
        return o.toString();
    }
}
