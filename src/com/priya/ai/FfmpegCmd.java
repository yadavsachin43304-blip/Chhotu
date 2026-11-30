package com.priya.ai;

import java.util.List;
import java.util.Locale;

/**
 * v37-video: builds the Termux ffmpeg commands of the pipeline (pure, tested in tests/VideoPipelineCheck.java):
 * one Ken-Burns segment per scene (frame-exact, no drift), concat + audio (+ trim to the planned length), and
 * burning the ASS captions. Paths are shell-quoted here, so the command strings can go straight to TermuxBridge.bash.
 */
final class FfmpegCmd {

    private FfmpegCmd() {}

    static final int FPS = 25;

    static String q(String s) { return "'" + (s == null ? "" : s).replace("'", "'\\''") + "'"; }

    /** Output size for an aspect; hd = 1080p (1080x1920 for 9:16), else 720p. */
    static int[] dims(String aspect, boolean hd) {
        String a = aspect == null ? "9:16" : aspect.trim();
        int s = hd ? 1080 : 720;
        switch (a) {
            case "16:9": return new int[]{s * 16 / 9, s};
            case "1:1": return new int[]{s, s};
            case "4:5": return new int[]{s, s * 5 / 4};
            default: return new int[]{s, s * 16 / 9};
        }
    }

    /**
     * Frames per scene from rounded scene boundaries: the sum always equals round(total*fps), so the video never
     * drifts away from the audio (rounding each duration separately can lose a frame per scene).
     */
    static int[] frames(List<VideoPlan.Scene> scenes, int fps) {
        int[] f = new int[scenes.size()];
        for (int i = 0; i < f.length; i++) {
            long a = Math.round(scenes.get(i).start * fps), b = Math.round(scenes.get(i).end * fps);
            f[i] = (int) Math.max(1, b - a);
        }
        return f;
    }

    /** Video filter for one still: cover-crop, slow zoom in (even scenes) / out (odd), fades for the transition. */
    static String segmentFilter(int w, int h, int frames, int idx, String transition, boolean nextFades, boolean kenBurns) {
        StringBuilder vf = new StringBuilder();
        String t = transition == null ? "cut" : transition;
        if (kenBurns) {
            int bw = even(w * 3 / 2), bh = even(h * 3 / 2);
            double maxZ = t.equals("zoom") || t.equals("whoosh") ? 1.22 : 1.12;
            double inc = (maxZ - 1.0) / Math.max(1, frames);
            String z = (idx % 2 == 0 || t.equals("zoom") || t.equals("whoosh"))
                    ? String.format(Locale.ROOT, "min(1+%.6f*on,%.3f)", inc, maxZ)
                    : String.format(Locale.ROOT, "max(%.3f-%.6f*on,1.0)", maxZ, inc);
            vf.append("scale=").append(bw).append(':').append(bh).append(":force_original_aspect_ratio=increase,crop=")
                    .append(bw).append(':').append(bh).append(",zoompan=z='").append(z)
                    .append("':x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':d=").append(frames).append(":s=").append(w).append('x').append(h)
                    .append(":fps=").append(FPS);
        } else {
            vf.append("scale=").append(w).append(':').append(h).append(":force_original_aspect_ratio=increase,crop=")
                    .append(w).append(':').append(h).append(",fps=").append(FPS);
        }
        double d = frames / (double) FPS;
        double fd = Math.min(0.3, d / 4);
        if (t.equals("fade") || t.equals("slide")) vf.append(String.format(Locale.ROOT, ",fade=t=in:st=0:d=%.2f", fd));
        else if (t.equals("flash") || t.equals("glitch")) vf.append(String.format(Locale.ROOT, ",fade=t=in:st=0:d=%.2f:color=white", Math.min(0.15, fd)));
        if (nextFades) vf.append(String.format(Locale.ROOT, ",fade=t=out:st=%.3f:d=%.2f", Math.max(0, d - fd), fd));
        vf.append(",setsar=1,format=yuv420p");
        return vf.toString();
    }

    /** One scene segment (silent mp4, exactly `frames` frames). */
    static String segment(String img, String out, int w, int h, int frames, int idx, String transition, boolean nextFades, boolean kenBurns) {
        String vf = segmentFilter(w, h, frames, idx, transition, nextFades, kenBurns);
        return "ffmpeg -y -v error " + (kenBurns ? "" : "-loop 1 -framerate " + FPS + " ") + "-i " + q(img)
                + " -vf " + q(vf) + " -frames:v " + frames + " -r " + FPS
                + " -c:v libx264 -preset veryfast -crf 20 -pix_fmt yuv420p -an " + q(out) + " && echo SEG_OK";
    }

    /** concat list file text for the segments. */
    static String concatList(List<String> segs) {
        StringBuilder sb = new StringBuilder();
        for (String s : segs) sb.append("file ").append(q(s)).append('\n');
        return sb.toString();
    }

    /** Joins segments (copy) + the voice track (AAC), cut to `seconds` (planned length). */
    static String concatWithAudio(String listFile, String audio, double seconds, String out) {
        return "ffmpeg -y -v error -f concat -safe 0 -i " + q(listFile) + " -i " + q(audio)
                + " -map 0:v:0 -map 1:a:0 -c:v copy -c:a aac -b:a 192k -ar 44100"
                + String.format(Locale.ROOT, " -t %.3f", seconds) + " -movflags +faststart " + q(out) + " && echo FINAL_OK";
    }

    /** Burns ASS captions (fonts from /system/fonts so Devanagari has a font). */
    static String burnCaptions(String in, String ass, String out) {
        String f = "subtitles=" + filterPath(ass) + ":fontsdir=/system/fonts";
        return "ffmpeg -y -v error -i " + q(in) + " -vf " + q(f) + " -c:v libx264 -preset veryfast -crf 20 -pix_fmt yuv420p -c:a copy "
                + "-movflags +faststart " + q(out) + " && echo BURN_OK";
    }

    /** size, duration, width, height of a file (one per line). */
    static String probe(String file) {
        return "[ -s " + q(file) + " ] && stat -c %s " + q(file) + " && ffprobe -v error -show_entries format=duration -of csv=p=0 " + q(file)
                + " && ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0:s=x " + q(file);
    }

    /** Escapes a path for use inside a filtergraph option (':' '\'' ',' '[' ']' backslash). */
    static String filterPath(String p) {
        return p.replace("\\", "\\\\").replace(":", "\\:").replace("'", "\\'").replace(",", "\\,").replace("[", "\\[").replace("]", "\\]");
    }

    private static int even(int v) { return v % 2 == 0 ? v : v + 1; }
    /** What {@link #probe} printed: size (bytes), duration (s), width, height; size −1 = file missing/unreadable. */
    static final class Probe {
        long size = -1;
        double duration = -1;
        int width, height;
    }

    static Probe parseProbe(String stdout) {
        Probe p = new Probe();
        if (stdout == null) return p;
        for (String raw : stdout.split("\n")) {
            String l = raw.trim();
            if (l.isEmpty()) continue;
            try {
                if (l.matches("\\d+x\\d+.*")) {
                    String[] wh = l.split("x");
                    p.width = Integer.parseInt(wh[0].trim());
                    p.height = Integer.parseInt(wh[1].replaceAll("[^0-9].*$", "").trim());
                } else if (p.size < 0 && l.matches("\\d+")) {
                    p.size = Long.parseLong(l);
                } else if (p.duration < 0 && l.matches("[0-9.]+")) {
                    p.duration = Double.parseDouble(l);
                }
            } catch (Exception ignored) { }
        }
        return p;
    }

    /**
     * Export check: real size, a video stream, and a length that fits the plan (CapCut may add a short outro, so up
     * to +4 s is accepted; shorter than plan − 1.5 s means the audio/scenes were cut). Returns null when OK, else why.
     */
    static String checkExport(Probe p, double planned) {
        if (p == null || p.size < 0) return "file nahi mili ya khaali hai";
        if (p.size < 200 * 1024) return "file bahut chhoti hai (" + p.size / 1024 + " KB)";
        if (p.width <= 0 || p.height <= 0) return "file mein video stream nahi mila";
        if (p.duration <= 0) return "duration nahi padh payi";
        if (planned > 0 && p.duration < planned - 1.5) return String.format(Locale.ROOT, "video chhota hai (%.1fs, plan %.1fs)", p.duration, planned);
        if (planned > 0 && p.duration > planned + 4.0) return String.format(Locale.ROOT, "video lamba hai (%.1fs, plan %.1fs)", p.duration, planned);
        return null;
    }
}
