package com.priya.ai;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * v38-call: the visible call screen (Sachin's rule 7: every step must be visible on his screen).
 *
 * Plain views only (no AppCompat). Shows:
 *  - status line  = CallFlow.statusLine() of the active call
 *  - live transcript = CallPersona.Transcript.render(), polled every 500 ms
 *  - buttons: "Main baat karunga" (CallFlow.onTakeover), End (onEndRequested), Speaker (onSpeaker), Mute (CallControl)
 *
 * The active call is published by whoever runs it (service side) through {@link #publish}. Effects (Fx) returned by
 * CallFlow events are handed to {@link #fxSink}; the service installs it and performs ANSWER / HANGUP / STOP_AGENT /
 * SUMMARIZE etc. there.
 *
 * NOTE (v38-call, honest status): there is NO audio bridge yet. This screen only drives the CallFlow state machine and
 * shows the transcript; nothing routes call audio to/from the Live session in this step. If no fxSink is installed the
 * effects are only written to the flow log, nothing happens to the real call.
 */
public class CallScreenActivity extends Activity {

    /** Executes CallFlow effects (installed by the service that owns the call). */
    public interface FxSink { void run(CallFlow flow, List<CallFlow.Fx> fx); }

    public static volatile CallFlow flow;
    public static volatile CallPersona.Transcript transcript;
    public static volatile String callerLabel;
    public static volatile FxSink fxSink;

    /** Service side: make this call the one the screen shows. */
    public static void publish(CallFlow f, CallPersona.Transcript t, String label) {
        flow = f; transcript = t; callerLabel = label;
    }

    static final long POLL_MS = 500;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView status, transcriptView;
    private ScrollView scroll;
    private Button takeover, end, speaker, mute;
    private String lastText = null;
    private boolean speakerOn = false;

    private final Runnable poll = new Runnable() {
        @Override public void run() { refresh(); ui.postDelayed(this, POLL_MS); }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        } catch (Throwable ignored) { }
        int pad = dp(16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(16, 18, 28));
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Maya call");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        status = new TextView(this);
        status.setTextColor(Color.rgb(140, 220, 180));
        status.setTextSize(16);
        status.setPadding(0, dp(8), 0, dp(8));
        root.addView(status);

        scroll = new ScrollView(this);
        transcriptView = new TextView(this);
        transcriptView.setTextColor(Color.rgb(230, 230, 240));
        transcriptView.setTextSize(15);
        transcriptView.setLineSpacing(dp(3), 1f);
        scroll.addView(transcriptView);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        takeover = button("Main baat karunga", Color.rgb(60, 110, 220));
        root.addView(takeover, full());

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        speaker = button("Speaker", Color.rgb(70, 70, 90));
        mute = button("Mute", Color.rgb(70, 70, 90));
        end = button("End", Color.rgb(200, 50, 50));
        row.addView(speaker, third());
        row.addView(mute, third());
        row.addView(end, third());
        root.addView(row, full());

        setContentView(root);

        takeover.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                CallFlow f = flow;
                if (f == null) return;
                List<CallFlow.Fx> fx;
                synchronized (f) { fx = f.onTakeover(System.currentTimeMillis()); }
                dispatch(f, fx);
            }
        });
        end.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                CallFlow f = flow;
                if (f == null) { finish(); return; }
                List<CallFlow.Fx> fx;
                synchronized (f) { fx = f.onEndRequested(System.currentTimeMillis()); }
                dispatch(f, fx);
            }
        });
        speaker.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                speakerOn = !speakerOn;
                // Visible, user-tapped speaker toggle on Sachin's own phone (not a background action).
                try {
                    AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) am.setSpeakerphoneOn(speakerOn);
                } catch (Throwable ignored) { }
                CallFlow f = flow;
                if (f != null) {
                    List<CallFlow.Fx> fx;
                    synchronized (f) { fx = f.onSpeaker(speakerOn, System.currentTimeMillis()); }
                    dispatch(f, fx);
                }
                refresh();
            }
        });
        mute.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // Privacy mute only; never touches the owner-order window (see CallControl).
                CallControl.toggleMute(CallScreenActivity.this);
                refresh();
            }
        });
    }

    private void dispatch(CallFlow f, List<CallFlow.Fx> fx) {
        if (fx != null && !fx.isEmpty()) {
            FxSink s = fxSink;
            if (s != null) {
                try { s.run(f, fx); } catch (Throwable ignored) { }
            } else {
                synchronized (f) { f.log().add("no fxSink (no audio bridge yet): " + fx); }
            }
        }
        refresh();
    }

    private void refresh() {
        CallFlow f = flow;
        String st;
        boolean over;
        if (f == null) { st = "Koi call chal nahi rahi"; over = true; }
        else synchronized (f) { st = f.statusLine(); over = f.isOver(); }
        status.setText(st);

        CallPersona.Transcript t = transcript;
        String text = t == null ? "" : t.render(callerLabel);
        if (text.isEmpty()) text = "(abhi tak koi baat nahi hui)";
        if (!text.equals(lastText)) {
            lastText = text;
            transcriptView.setText(text);
            scroll.post(new Runnable() { @Override public void run() { scroll.fullScroll(View.FOCUS_DOWN); } });
        }

        boolean m = CallControl.isMuted(this);
        mute.setText(m ? "Unmute" : "Mute");
        speaker.setText(speakerOn ? "Speaker ON" : "Speaker");
        takeover.setEnabled(!over);
        takeover.setAlpha(over ? 0.4f : 1f);
        end.setText(f != null && f.phase() == CallFlow.Phase.HANDED_OVER ? "Call kaato" : (over ? "Band karo" : "End"));
        if (f != null && (f.phase() == CallFlow.Phase.ENDED || f.phase() == CallFlow.Phase.FAILED)) {
            end.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { finish(); }
            });
        }
    }

    @Override protected void onResume() { super.onResume(); ui.removeCallbacks(poll); ui.post(poll); }
    @Override protected void onPause() { ui.removeCallbacks(poll); super.onPause(); }

    private Button button(String label, int color) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(16);
        b.setBackgroundColor(color);
        return b;
    }

    private LinearLayout.LayoutParams full() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        lp.topMargin = dp(10);
        return lp;
    }

    private LinearLayout.LayoutParams third() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(56), 1f);
        lp.leftMargin = dp(4); lp.rightMargin = dp(4);
        return lp;
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
