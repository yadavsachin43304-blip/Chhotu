package com.priya.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v38-call: the state machine of ONE call that Maya handles (pure Java, no android.* imports, so it is tested on the
 * plain JVM by tests/CallFlowCheck.java). The Android glue (CallMayaService) feeds it phone events and carries out
 * the effects it returns; the machine itself never touches the phone.
 *
 * Phases:
 *   ARMED        incoming: Maya was told to take it (order / tap / auto-answer list) and waits to answer;
 *                outgoing: about to dial.
 *   ANSWERING    answer sent, waiting for the call to go off-hook / active.
 *   DIALING      outgoing call placed, waiting for it to connect (dialer-role path knows when it is ACTIVE;
 *                without the role Android only says OFFHOOK as soon as dialing starts).
 *   SPEAKER_WAIT call connected, loudspeaker requested; Maya only starts once the speaker is really on
 *                (without speaker the caller can never hear her).
 *   BRIDGE       Maya is talking with the caller (mic hears the speaker, her voice goes out of the speaker).
 *   HANDED_OVER  Sachin took the call (button / he answered himself / Maya's mic was blocked): call stays, Maya quiet.
 *   ENDED        call over; summary is written.
 *   FAILED       Maya could not take the call (reason says why); the call itself is never cut because of this.
 */
public final class CallFlow {

    public enum Phase { ARMED, ANSWERING, DIALING, SPEAKER_WAIT, BRIDGE, HANDED_OVER, ENDED, FAILED }

    /** Effects for the Android side to perform, in order. */
    public enum Fx { ANSWER, PLACE_CALL, SPEAKER_ON, START_AGENT, KICKOFF, STOP_AGENT, HANGUP, SUMMARIZE, RESTORE_MAYA }

    public static final long ANSWER_TIMEOUT_MS = 9000;
    public static final long SPEAKER_TIMEOUT_MS = 15000;
    public static final long DIAL_TIMEOUT_MS = 75000;
    /** Auto-answer waits this long after the ring starts, so Sachin can pick up himself first. Min/max for settings. */
    public static final long AUTO_DELAY_MIN_MS = 3000, AUTO_DELAY_MAX_MS = 25000;

    public final boolean incoming;
    public final boolean auto;          // auto-answer from the chosen-contacts list (not a live order)
    public final boolean rolePath;      // Maya is the default Phone app: exact ACTIVE / DISCONNECTED states
    public final String who;            // caller / callee as shown to Sachin
    public final long autoDelayMs;

    private Phase phase;
    private String reason = "";
    private long phaseSince;
    private long ringStart = -1;
    private boolean answerSent = false;
    private boolean speakerOn = false;
    private long lastSpeakerTry = 0;
    static final long SPEAKER_RETRY_MS = 4000;
    private boolean agentStarted = false;
    private boolean kicked = false;
    private boolean remoteActive = false;   // role path: Call.STATE_ACTIVE seen
    private boolean summarized = false;
    private final List<String> log = new ArrayList<>();

    private CallFlow(boolean incoming, boolean auto, boolean rolePath, String who, long autoDelayMs, long now) {
        this.incoming = incoming;
        this.auto = auto;
        this.rolePath = rolePath;
        this.who = who == null || who.trim().isEmpty() ? "Unknown" : who.trim();
        this.autoDelayMs = clamp(autoDelayMs, AUTO_DELAY_MIN_MS, AUTO_DELAY_MAX_MS);
        this.phase = Phase.ARMED;
        this.phaseSince = now;
        note(now, "armed " + (incoming ? (auto ? "incoming-auto" : "incoming") : "outgoing") + (rolePath ? " role" : " no-role"));
    }

    /** Incoming call Maya should take. alreadyRinging: the phone rings right now (order given during the ring). */
    public static CallFlow incoming(String who, boolean auto, boolean rolePath, long autoDelayMs, boolean alreadyRinging, long now) {
        CallFlow f = new CallFlow(true, auto, rolePath, who, autoDelayMs, now);
        if (alreadyRinging) f.ringStart = now;
        return f;
    }

    /** A call that is already connected (Sachin hands an ongoing call to Maya with the button). */
    public static CallFlow takeOver(String who, boolean rolePath, long now) {
        CallFlow f = new CallFlow(true, false, rolePath, who, 0, now);
        f.answerSent = true;
        f.go(Phase.SPEAKER_WAIT, now, "handed an active call");
        return f;
    }

    public static CallFlow outgoing(String who, boolean rolePath, long now) {
        return new CallFlow(false, false, rolePath, who, 0, now);
    }

    public Phase phase() { return phase; }
    public String reason() { return reason; }
    public boolean isOver() { return phase == Phase.ENDED || phase == Phase.FAILED || phase == Phase.HANDED_OVER; }
    public boolean mayaTalking() { return phase == Phase.BRIDGE; }
    public List<String> log() { return log; }

    // ------------------------------------------------------------------ events

    /** Start: what to do right away. */
    public List<Fx> begin(long now) {
        List<Fx> fx = new ArrayList<>();
        if (phase == Phase.SPEAKER_WAIT) { lastSpeakerTry = now; fx.add(Fx.SPEAKER_ON); return fx; }
        if (!incoming) { go(Phase.DIALING, now, "dial"); fx.add(Fx.PLACE_CALL); return fx; }
        if (!auto && ringStart >= 0) answer(now, fx); // live order during the ring: answer now
        return fx;
    }

    /** The phone started ringing (or the ring for our armed call was seen). */
    public List<Fx> onRinging(long now) {
        List<Fx> fx = new ArrayList<>();
        if (phase != Phase.ARMED || !incoming) return fx;
        if (ringStart < 0) ringStart = now;
        if (!auto) answer(now, fx);
        return fx;
    }

    /**
     * OFFHOOK (no-role path) or the call went ACTIVE (role path, active=true). Without the role, OFFHOOK for an
     * outgoing call only means "dialing started": Maya starts but waits for a human "hello" (persona rule).
     */
    public List<Fx> onConnected(boolean active, long now) {
        List<Fx> fx = new ArrayList<>();
        if (active) remoteActive = true;
        switch (phase) {
            case ARMED:
                if (incoming) {
                    // off-hook before Maya answered = Sachin picked up himself: it is his call now
                    go(Phase.HANDED_OVER, now, "Sachin ne khud call utha li");
                    fx.add(Fx.RESTORE_MAYA);
                }
                break;
            case ANSWERING:
                go(Phase.SPEAKER_WAIT, now, "answered");
                lastSpeakerTry = now;
                fx.add(Fx.SPEAKER_ON);
                break;
            case DIALING:
                if (!rolePath || active) {
                    go(Phase.SPEAKER_WAIT, now, active ? "callee picked up" : "dialing (offhook)");
                    lastSpeakerTry = now;
                    fx.add(Fx.SPEAKER_ON);
                }
                break;
            case BRIDGE:
                if (active && !kicked) { kicked = true; fx.add(Fx.KICKOFF); }
                break;
            default:
                break;
        }
        return fx;
    }

    public List<Fx> onSpeaker(boolean on, long now) {
        List<Fx> fx = new ArrayList<>();
        speakerOn = on;
        if (on && phase == Phase.SPEAKER_WAIT) {
            go(Phase.BRIDGE, now, "speaker on");
            agentStarted = true;
            fx.add(Fx.START_AGENT);
        }
        return fx;
    }

    /** The Live session is ready: greet now for incoming / connected outgoing; wait for ACTIVE on role outgoing. */
    public List<Fx> onAgentReady(long now) {
        List<Fx> fx = new ArrayList<>();
        if (phase != Phase.BRIDGE || kicked) return fx;
        if (incoming || !rolePath || remoteActive) { kicked = true; fx.add(Fx.KICKOFF); }
        return fx;
    }

    /** Android silences an ordinary app's mic during a call: Maya cannot hear the caller, so she must not talk. */
    public List<Fx> onMicSilenced(long now) {
        List<Fx> fx = new ArrayList<>();
        if (phase == Phase.BRIDGE || phase == Phase.SPEAKER_WAIT) {
            stopAgent(fx);
            go(Phase.FAILED, now, "MIC_BLOCKED");
            fx.add(Fx.SUMMARIZE);
            summarized = true;
            fx.add(Fx.RESTORE_MAYA);
        }
        return fx;
    }

    /** Sachin taps "Main baat karunga": Maya goes quiet, the call continues. */
    public List<Fx> onTakeover(long now) {
        List<Fx> fx = new ArrayList<>();
        if (isOver()) return fx;
        stopAgent(fx);
        go(Phase.HANDED_OVER, now, "Sachin ne call le li");
        if (!summarized) { summarized = true; fx.add(Fx.SUMMARIZE); }
        fx.add(Fx.RESTORE_MAYA);
        return fx;
    }

    /** Maya (end_call tool, after her goodbye) or Sachin (End button) ends the call. */
    public List<Fx> onEndRequested(long now) {
        List<Fx> fx = new ArrayList<>();
        if (phase == Phase.ENDED || phase == Phase.FAILED) return fx;
        if (phase == Phase.HANDED_OVER) { fx.add(Fx.HANGUP); return fx; }
        stopAgent(fx);
        fx.add(Fx.HANGUP);
        return fx; // ENDED comes with onIdle
    }

    /** Phone back to IDLE / call DISCONNECTED. */
    public List<Fx> onIdle(long now) {
        List<Fx> fx = new ArrayList<>();
        if (phase == Phase.ENDED || phase == Phase.FAILED) return fx;
        boolean missed = phase == Phase.ARMED || phase == Phase.ANSWERING;
        boolean noAnswer = phase == Phase.DIALING;
        stopAgent(fx);
        go(missed ? Phase.FAILED : Phase.ENDED, now,
                missed ? "call answer hone se pehle kat gayi" : noAnswer ? "call connect nahi hui" : "call khatam");
        if (!summarized && (agentStarted || phase == Phase.ENDED)) { summarized = true; fx.add(Fx.SUMMARIZE); }
        fx.add(Fx.RESTORE_MAYA);
        return fx;
    }

    /** Called about every second. Handles the auto-answer delay and every timeout. */
    public List<Fx> tick(long now) {
        List<Fx> fx = new ArrayList<>();
        long in = now - phaseSince;
        switch (phase) {
            case ARMED:
                if (incoming && auto && ringStart >= 0 && now - ringStart >= autoDelayMs) answer(now, fx);
                break;
            case ANSWERING:
                if (in > ANSWER_TIMEOUT_MS) { go(Phase.FAILED, now, "ANSWER_FAILED"); fx.add(Fx.RESTORE_MAYA); }
                break;
            case DIALING:
                if (in > DIAL_TIMEOUT_MS) { go(Phase.FAILED, now, "call connect nahi hui"); fx.add(Fx.HANGUP); fx.add(Fx.RESTORE_MAYA); }
                break;
            case SPEAKER_WAIT:
                if (in > SPEAKER_TIMEOUT_MS) {
                    go(Phase.FAILED, now, "SPEAKER_FAILED");
                    fx.add(Fx.RESTORE_MAYA);
                } else if (!speakerOn && now - lastSpeakerTry >= SPEAKER_RETRY_MS) {
                    // retry the speaker every ~4 s while waiting (the dialer UI may not have been ready)
                    lastSpeakerTry = now;
                    fx.add(Fx.SPEAKER_ON);
                }
                break;
            default:
                break;
        }
        return fx;
    }

    // ------------------------------------------------------------------ helpers

    private void answer(long now, List<Fx> fx) {
        if (answerSent) return;
        answerSent = true;
        go(Phase.ANSWERING, now, auto ? "auto-answer" : "answer (order)");
        fx.add(Fx.ANSWER);
    }

    private void stopAgent(List<Fx> fx) {
        if (agentStarted) { agentStarted = false; fx.add(Fx.STOP_AGENT); }
    }

    private void go(Phase p, long now, String why) {
        phase = p;
        phaseSince = now;
        if (p == Phase.FAILED || p == Phase.HANDED_OVER || p == Phase.ENDED) reason = why;
        note(now, p + " (" + why + ")");
    }

    private void note(long now, String s) {
        if (log.size() < 60) log.add(now + " " + s);
    }

    static long clamp(long v, long lo, long hi) { return Math.max(lo, Math.min(hi, v)); }

    /** What Sachin sees on the call screen for the current phase (Hinglish). */
    public String statusLine() {
        switch (phase) {
            case ARMED: return incoming ? (auto ? "Maya " + (autoDelayMs / 1000) + " sec mein " + who + " ki call uthayegi (aap pehle utha sakte ho)"
                    : "Maya " + who + " ki call uthane wali hai…") : "Maya " + who + " ko call laga rahi hai…";
            case ANSWERING: return "Call utha rahi hoon…";
            case DIALING: return who + " ko call ja rahi hai… (ring ho rahi hai)";
            case SPEAKER_WAIT: return "Speaker on kar rahi hoon… (na ho to aap Speaker dabao)";
            case BRIDGE: return "Maya " + who + " se baat kar rahi hai (speaker par)";
            case HANDED_OVER: return "Call aapki hai — Maya chup hai";
            case ENDED: return "Call khatam. Summary neeche hai.";
            case FAILED: return failText(reason);
            default: return "";
        }
    }

    /** Plain-language reason for Sachin, with what to do. */
    public static String failText(String reason) {
        String r = reason == null ? "" : reason;
        switch (r) {
            case "MIC_BLOCKED": return "Phone ne call ke dauraan Maya ka mic band kar diya, isliye Maya caller ko sun nahi sakti. "
                    + "Settings > Accessibility mein 'Maya AI' ON karo (Android sirf accessibility wale app ko call mein mic deta hai). Call aap sambhalo.";
            case "SPEAKER_FAILED": return "Speaker on nahi ho paya — bina speaker caller Maya ko nahi sun sakta. Aap Speaker button dabao ya call khud sambhalo.";
            case "ANSWER_FAILED": return "Call utha nahi paayi (Phone calls / answer permission ya phone ne rok diya). Aap khud utha lo.";
            default: return r.isEmpty() ? "Maya ye call nahi sambhal paayi." : "Maya ye call nahi sambhal paayi: " + r;
        }
    }

    // ================================================================== phone numbers + auto-answer list

    /** Digits only; Indian numbers reduced to their last 10 digits (+91 98…, 091…, 098…, 98… are the same). */
    public static String normNumber(String raw) {
        if (raw == null) return "";
        StringBuilder d = new StringBuilder();
        for (char ch : raw.toCharArray()) if (ch >= '0' && ch <= '9') d.append(ch);
        String s = d.toString();
        if (s.length() > 10) s = s.substring(s.length() - 10);
        else if (s.length() == 11 && s.startsWith("0")) s = s.substring(1);
        return s;
    }

    public static boolean sameNumber(String a, String b) {
        String x = normNumber(a), y = normNumber(b);
        if (x.length() < 5 || y.length() < 5) return false;
        return x.equals(y);
    }

    /** Auto-answer list: entries separated by comma / newline / semicolon. */
    public static List<String> parseList(String csv) {
        List<String> out = new ArrayList<>();
        if (csv == null) return out;
        for (String p : csv.split("[,;\\n]+")) {
            String t = p.trim();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    /**
     * True when the caller is on Sachin's auto-answer list. An entry with digits matches the number; a name entry
     * matches the saved contact name (whole word, case-insensitive). Unknown/hidden numbers never match.
     */
    public static boolean onList(String csv, String number, String contactName) {
        String num = normNumber(number);
        String name = contactName == null ? "" : contactName.trim().toLowerCase(Locale.ROOT);
        for (String e : parseList(csv)) {
            if (normNumber(e).length() >= 5) {
                if (num.length() >= 5 && sameNumber(e, number)) return true;
            } else if (!name.isEmpty()) {
                String en = e.toLowerCase(Locale.ROOT);
                if (name.equals(en) || (" " + name + " ").contains(" " + en + " ")) return true;
            }
        }
        return false;
    }

    /** Should Maya auto-answer this ringing call? */
    public static boolean shouldAutoAnswer(boolean modeOn, boolean autoOn, String csv, String number, String contactName,
                                           boolean anotherCallActive) {
        if (!modeOn || !autoOn || anotherCallActive) return false;
        return onList(csv, number, contactName);
    }
}
