package com.priya.ai;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * v37-avatar: realistic Maya face from neural pre-rendered video loops (LivePortrait, rendered offline from her own
 * picture). Two TextureViews, each with its own MediaPlayer, crossfade in 150 ms between an idle loop, a listening
 * loop and a few talking loops, following {@link PriyaBus#state}. The picture's own alpha (and, for the floating
 * face, a circle) masks the video so it sits exactly where the flat picture was. Any MediaPlayer error marks the
 * view failed and the caller falls back (VideoAvatarView -> Maya3DHeadView -> WebP).
 */
public class VideoAvatarView extends FrameLayout {

    /** Character file names, by theme index (0 Hologram, 1 Cyber, 2 Anime). */
    static final String[] CHAR = VideoAvatarLogic.CHAR;
    /** Set after a playback error; the app stops trying video until restart. */
    public static volatile boolean failed = false;

    static final int IDLE = VideoAvatarLogic.IDLE, LISTEN = VideoAvatarLogic.LISTEN, TALK = VideoAvatarLogic.TALK;
    private static final long FADE_MS = 150;

    private final boolean circle;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Layer[] layers = new Layer[2];
    private int front = 0;              // index of the layer currently visible
    private int style = -1;
    private String[] talk = new String[0];
    private String idle, listen;
    private int mode = -1, talkIdx = 0;
    private boolean resumed = true;
    private Runnable onFailed;
    private final RectF img = new RectF();
    private Bitmap mask;
    private final Paint maskPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private float pulse = 0f;
    private long lastSwitch = 0;   // last time she was speaking

    public VideoAvatarView(Context c, boolean circle) {
        super(c);
        this.circle = circle;
        setWillNotDraw(false);
        setLayerType(View.LAYER_TYPE_HARDWARE, null);      // so the alpha mask (DST_IN) applies to the video
        maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        for (int i = 0; i < 2; i++) {
            layers[i] = new Layer(new TextureView(c));
            layers[i].tv.setAlpha(0f);
            addView(layers[i].tv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        if (circle) {
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
            });
            setClipToOutline(true);
        }
    }

    // ------------------------------------------------------------------ static helpers

    static String assetName(int style, String kind) { return VideoAvatarLogic.assetName(style, kind); }

    /** True when the idle loop and at least one talking loop exist for this character. */
    public static boolean available(Context c, int style) {
        if (failed) return false;
        return has(c, assetName(style, "idle")) && has(c, assetName(style, "talk1"));
    }

    private static boolean has(Context c, String name) {
        try {
            String[] all = c.getAssets().list("");
            if (all != null) for (String s : all) if (name.equals(s)) return true;
        } catch (Exception ignored) { }
        return false;
    }

    /** Pick the loop kind for the current voice state (pure logic, also used by the JVM test). */
    static int modeFor(int state, boolean userTalking) { return VideoAvatarLogic.modeFor(state, userTalking); }

    // ------------------------------------------------------------------ public api

    public void setOnFailed(Runnable r) { onFailed = r; }

    /** Follow the avatar choice; reloads the loops when the character changes. */
    public void setStyle(int s) {
        if (s == style) return;
        style = s;
        idle = assetName(s, "idle");
        listen = has(getContext(), assetName(s, "listen")) ? assetName(s, "listen") : idle;
        java.util.ArrayList<String> t = new java.util.ArrayList<>();
        for (int i = 1; i <= 6; i++) if (has(getContext(), assetName(s, "talk" + i))) t.add(assetName(s, "talk" + i));
        talk = t.toArray(new String[0]);
        mask = loadMask(s);
        mode = -1;
        if (resumed) tick.run();
        invalidate();
    }

    /** The whole picture's rect in this view's pixels (video frames are the full picture). */
    public void setImageRect(float l, float t, float r, float b) {
        if (img.left == l && img.top == t && img.right == r && img.bottom == b) return;
        img.set(l, t, r, b);
        for (Layer L : layers) {
            LayoutParams lp = (LayoutParams) L.tv.getLayoutParams();
            lp.width = Math.max(1, Math.round(r - l));
            lp.height = Math.max(1, Math.round(b - t));
            L.tv.setLayoutParams(lp);
            L.tv.setTranslationX(l);
            L.tv.setTranslationY(t);
        }
        invalidate();
    }

    /** Floating face: show the picture's face circle (cx, cy, r in picture pixels, picture srcW wide) filling the view. */
    public void setFaceCircle(float cx, float cy, float r, float srcW, float srcH, int viewSize) {
        float scale = (viewSize / 2f) / r;
        float l = viewSize / 2f - cx * scale, t = viewSize / 2f - cy * scale;
        setImageRect(l, t, l + srcW * scale, t + srcH * scale);
    }

    public void onResume() {
        resumed = true;
        mode = -1;
        h.removeCallbacks(tick);
        h.post(tick);
    }

    /** Releases both players (battery); onResume starts again. */
    public void onPause() {
        resumed = false;
        h.removeCallbacks(tick);
        for (Layer L : layers) L.release();
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); if (resumed) { h.removeCallbacks(tick); h.post(tick); } }
    @Override protected void onDetachedFromWindow() { h.removeCallbacks(tick); for (Layer L : layers) L.release(); super.onDetachedFromWindow(); }

    // ------------------------------------------------------------------ state loop

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed || failed || style < 0) return;
            int want = modeFor(PriyaBus.state, PriyaBus.userTalking);
            long now = System.currentTimeMillis();
            if (want == TALK) lastSwitch = now;
            // small hysteresis so one quiet gap between her words does not flip talk -> idle -> talk
            if (VideoAvatarLogic.shouldSwitch(mode, want, now - lastSwitch, PriyaBus.userTalking)) switchTo(want);
            float target = PriyaBus.state == PriyaBus.SPEAKING ? Math.min(1f, PriyaBus.outLevel * 1.6f) : 0f;
            pulse += (target - pulse) * 0.35f;
            float s = 1f + 0.012f * pulse;                    // subtle breathing with her voice
            setScaleX(s); setScaleY(s);
            h.postDelayed(this, 80);
        }
    };

    private void switchTo(int m) {
        mode = m;
        String clip = m == TALK ? nextTalk() : m == LISTEN ? listen : idle;
        if (clip == null) return;
        Layer cur = layers[front];
        if (cur.mp != null && clip.equals(cur.clip) && cur.mp.isPlaying()) return;
        play(1 - front, clip, m != TALK);
    }

    private String nextTalk() {
        if (talk.length == 0) return idle;
        talkIdx = (talkIdx + 1) % talk.length;
        return talk[talkIdx];
    }

    /** Start {@code clip} on layer {@code i}; when its first frame renders, fade it in and stop the other one. */
    private void play(final int i, final String clip, final boolean loop) {
        final Layer L = layers[i];
        L.release();
        L.clip = clip;
        L.whenSurface(() -> {
            try {
                final MediaPlayer mp = new MediaPlayer();
                L.mp = mp;
                setSource(mp, clip);
                mp.setSurface(L.surface);
                mp.setVolume(0f, 0f);
                mp.setLooping(loop);
                mp.setOnErrorListener((p, what, extra) -> { fail(); return true; });
                mp.setOnInfoListener((p, what, extra) -> {
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && L.mp == p) crossfadeTo(i);
                    return false;
                });
                mp.setOnCompletionListener(p -> {        // a talking clip ended: next talking clip (or settle)
                    if (L.mp != p) return;
                    if (mode == TALK) play(1 - i, nextTalk(), false);
                    else switchTo(modeFor(PriyaBus.state, PriyaBus.userTalking));
                });
                mp.setOnPreparedListener(MediaPlayer::start);
                mp.prepareAsync();
            } catch (Throwable t) {
                fail();
            }
        });
    }

    private void crossfadeTo(int i) {
        final Layer in = layers[i], out = layers[1 - i];
        front = i;
        in.tv.animate().cancel();
        in.tv.bringToFront();
        in.tv.animate().alpha(1f).setDuration(FADE_MS).withEndAction(() -> {
            if (front == i) { out.tv.setAlpha(0f); out.release(); }
        }).start();
    }

    private void setSource(MediaPlayer mp, String name) throws Exception {
        try {
            AssetFileDescriptor fd = getContext().getAssets().openFd(name);   // works when the mp4 is stored uncompressed
            mp.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            fd.close();
        } catch (java.io.FileNotFoundException compressed) {
            File f = new File(getContext().getCacheDir(), name);              // compressed in the APK: copy once
            if (!f.exists() || f.length() == 0) {
                try (InputStream is = getContext().getAssets().open(name); OutputStream os = new FileOutputStream(f)) {
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = is.read(b)) > 0) os.write(b, 0, n);
                }
            }
            mp.setDataSource(f.getAbsolutePath());
        }
    }

    private void fail() {
        if (failed) return;
        failed = true;
        h.removeCallbacks(tick);
        for (Layer L : layers) L.release();
        if (onFailed != null) h.post(onFailed);
    }

    // ------------------------------------------------------------------ mask (picture's own alpha)

    private Bitmap loadMask(int s) {
        try (InputStream is = getContext().getAssets().open("av_" + s + ".webp")) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 2;
            Bitmap b = BitmapFactory.decodeStream(is, null, o);
            if (b == null) return null;
            Bitmap a = b.extractAlpha();
            b.recycle();
            return a;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        if (mask != null && img.width() > 1) c.drawBitmap(mask, null, img, maskPaint);
    }

    // ------------------------------------------------------------------ one video layer

    private final class Layer implements TextureView.SurfaceTextureListener {
        final TextureView tv;
        Surface surface;
        MediaPlayer mp;
        String clip;
        Runnable pending;

        Layer(TextureView tv) { this.tv = tv; tv.setOpaque(false); tv.setSurfaceTextureListener(this); }

        void whenSurface(Runnable r) {
            if (surface != null) r.run();
            else pending = r;
        }

        void release() {
            pending = null;
            if (mp != null) {
                MediaPlayer p = mp;
                mp = null;
                try { p.setOnCompletionListener(null); p.setOnInfoListener(null); p.setOnErrorListener(null); } catch (Throwable ignored) { }
                try { p.stop(); } catch (Throwable ignored) { }
                try { p.release(); } catch (Throwable ignored) { }
            }
        }

        @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int hh) {
            surface = new Surface(st);
            if (pending != null) { Runnable r = pending; pending = null; r.run(); }
        }
        @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int hh) { }
        @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
            release();
            if (surface != null) { surface.release(); surface = null; }
            return true;
        }
        @Override public void onSurfaceTextureUpdated(SurfaceTexture st) { }
    }
}
