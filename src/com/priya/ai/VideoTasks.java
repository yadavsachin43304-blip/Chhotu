package com.priya.ai;

import java.util.List;
import java.util.Locale;

/**
 * v37-video: the exact orders given to the on-screen worker (HeadlessAgent, live mode, so the owner-order gate,
 * delete block and payment block of HeadlessAgent/ActionExecutor apply to every tap). Pure text, tested offline.
 * CapCut / app labels are given in English AND Hindi, plus a "look_at_screen + tap_at by position" fallback.
 */
final class VideoTasks {

    private VideoTasks() {}

    static final String CAPCUT_PKG = "com.lemon.lvoverseas";

    private static final String SAFETY =
            "SAFETY: mitane/hatane wala koi button ya trash icon kabhi mat dabana (blocked hai). Pro/Premium/Try free/Subscribe/Buy/Upgrade/Install kabhi nahi — aisa popup aaye to X / Not now / Skip / back. "
            + "Ad par tap nahi. Kisi insaan ko message/share/post nahi. ";

    /** Image prompt typed into the AI app for one scene. */
    static String appPrompt(VideoPlan.Scene sc, String style, String aspect) {
        String st = style == null || style.trim().isEmpty() ? "cinematic, realistic, high detail" : style.trim();
        return "Create an image (" + (aspect == null || aspect.isEmpty() ? "9:16" : aspect) + " vertical portrait). " + sc.imagePrompt
                + ". Style: " + st + ". Faceless: no visible human faces (silhouettes, hands, people from behind are fine). "
                + "No text, no letters, no logo, no watermark.";
    }

    /** Recipient string that limits press_send to the AI app's own chat (see HeadlessAgent.sendGuard / inRecipients). */
    static String recipientsFor(String app) {
        switch (app) {
            case "meta": return VideoFiles.META_AI_NUMBER;
            case "chatgpt": return "ChatGPT";
            default: return "Gemini";
        }
    }

    /** Order for a batch of scene images in the chosen AI app. guideSteps = AI Tools Guide steps for that app. */
    static String imageBatch(String app, List<VideoPlan.Scene> batch, int firstNo, String style, String aspect, String guideSteps) {
        StringBuilder sb = new StringBuilder();
        sb.append("Faceless video ke liye ").append(batch.size()).append(" image(s) banao ").append(VideoFiles.appLabel(app))
                .append(" mein aur har image phone mein SAVE/DOWNLOAD karo (gallery mein aani chahiye). Sirf yahi kaam, aur kuch nahi.\n");
        switch (app) {
            case "meta":
                sb.append("APP: WhatsApp ka Meta AI. whatsapp_chat(phone='").append(VideoFiles.META_AI_NUMBER)
                        .append("', text=prompt) se Meta AI ki chat kholo (sirf ye chat). Phir press_send. ")
                        .append("Image aane ka intezaar (wait_for_text / look_at_screen, 60 sec tak). Image par tap karke kholo, phir upar 3-dot menu ⋮ > 'Save' (Hindi: 'सेव करें') ")
                        .append("ya download/share-arrow icon. Agla prompt usi chat mein type_text + press_send.\n");
                break;
            case "chatgpt":
                sb.append("APP: open_app 'ChatGPT' (package ").append(VideoFiles.CHATGPT_PKG).append("). Neeche 'Message'/'Ask anything' (Hindi: 'संदेश') box mein type_text, ")
                        .append("phir press_send. Image banne ka intezaar (60-120 sec, 'Creating image' khatam hone tak). Image par tap > download icon ya long-press > 'Save'/'Save to photos' (Hindi: 'सेव करें'). ")
                        .append("Login maange ya limit khatam ho to ruk jao aur report mein likho.\n");
                break;
            default:
                sb.append("APP: open_app 'Gemini' (package ").append(VideoFiles.GEMINI_PKG).append("). 'Ask Gemini' / 'Gemini से पूछें' box mein type_text, ")
                        .append("phir press_send. Image aane ka intezaar (wait_for_text / look_at_screen, 60 sec tak). Image par tap > download icon (neeche ki taraf arrow) ")
                        .append("ya long-press > 'Download'/'Save' (Hindi: 'डाउनलोड करें' / 'सेव करें'). 'Downloaded'/'Saved' dikhe tabhi agli image.\n");
                break;
        }
        if (guideSteps != null && !guideSteps.trim().isEmpty()) sb.append("AI Tools Guide steps: ").append(clip(guideSteps.trim(), 500)).append('\n');
        sb.append("PROMPTS (isi kram mein, ek-ek karke; har image save karke hi agla prompt):\n");
        for (int i = 0; i < batch.size(); i++) {
            sb.append("Scene ").append(firstNo + i).append(": ").append(appPrompt(batch.get(i), style, aspect)).append('\n');
        }
        sb.append("Har image ke baad read_screen/look_at_screen se pakka karo ki save hua ('Saved'/'Downloaded' / 'सेव हो गया'). ")
                .append("Ek image 2 baar fail ho to use chhod kar agli par jao.\n")
                .append(SAFETY)
                .append("REPORT ke aakhir mein ek line likho: SAVED: <kitni images save hui> (sirf number).");
        return sb.toString();
    }

    /** Order to switch a VPN app on (only after Sachin allowed it). */
    static String vpnConnect(String pkg) {
        return "VPN app (package " + pkg + ") khul chuka hai / open_app se kholo. Sirf bada 'Connect' / 'Quick connect' / 'Connect now' / power button "
                + "(Hindi: 'कनेक्ट करें') dabao. Android 'Connection request' dialog aaye to 'OK'/'Allow' (ye VPN chalane ke liye zaroori hai). "
                + "Koi server/plan/premium mat chuno. wait_for_text 'Connected|कनेक्टेड' 30 sec. " + SAFETY
                + "REPORT ke aakhir mein: CONNECTED: yes/no";
    }

    /**
     * Order for CapCut. timelineVideo != null → import that one ready-made video (exact scene timings + audio already
     * inside); else import the images (scene 1 first) + the audio and set each clip's duration from durations.
     */
    static String capcut(String timelineVideo, int imageCount, String galleryAlbum, String audioName, double[] durations,
                         String language, String captionStyle, String rules) {
        boolean hindi = language != null && language.toLowerCase(Locale.ROOT).matches(".*(hi|hindi|हिन्दी|हिंदी).*");
        StringBuilder sb = new StringBuilder();
        sb.append("CapCut (package ").append(CAPCUT_PKG).append(") mein faceless video ka edit poora karo aur 1080p export karo. VPN on hai.\n");
        sb.append("1. open_app 'CapCut'. Popup/update/Pro offer aaye to dismiss_popup / X. wait_for_text 'New project|नया प्रोजेक्ट' 20 sec.\n");
        sb.append("2. click_on_screen 'New project' (Hindi: 'नया प्रोजेक्ट'; na mile to look_at_screen karke upar bade '+' button par tap_at). ")
                .append("Photos/videos permission maange to 'Allow'/'अनुमति दें'.\n");
        if (timelineVideo != null) {
            sb.append("3. Gallery mein 'Videos' (Hindi: 'वीडियो') tab. Sabse pehla (upar-baayein, sabse naya) video chuno — ye Maya ka banaya timeline video hai: ")
                    .append(timelineVideo.substring(timelineVideo.lastIndexOf('/') + 1))
                    .append(" (duration label se pakka karo). Phir 'Add' (Hindi: 'जोड़ें'). wait_for_text 'Export|एक्सपोर्ट' 30 sec. ")
                    .append("Isme scenes ki timing, zoom aur Sachin ki awaaz pehle se hai — clips mat kaatna, audio alag se mat jodna.\n");
        } else {
            sb.append("3. Gallery mein 'Photos' (Hindi: 'फ़ोटो') tab");
            if (galleryAlbum != null && !galleryAlbum.isEmpty()) sb.append(" (ya album '").append(galleryAlbum).append("')");
            sb.append(". Sabse upar ki ").append(imageCount).append(" images Maya ki scene images hain, upar-baayein se SCENE 1, phir daayein taraf scene 2, 3… ")
                    .append("Isi kram mein ek-ek par tap karo (har thumbnail par 1,2,3 number aata hai — look_at_screen se pakka karo). Phir 'Add'/'जोड़ें'.\n")
                    .append("4. Audio: timeline mein clips ke neeche 'Add audio' ya toolbar 'Audio'/'ऑडियो' > 'Sounds'/'Music' > 'From device'/'Your sounds' (Hindi: 'डिवाइस से') ")
                    .append("se '").append(audioName).append("' chuno aur '+'/'Use' dabao; audio shuru (0:00) par ho.\n")
                    .append("5. Har clip ki length (seconds, kram se): ");
            for (int i = 0; durations != null && i < durations.length; i++) {
                if (i > 0) sb.append(", ");
                sb.append(i + 1).append('=').append(String.format(Locale.ROOT, "%.1f", durations[i]));
            }
            sb.append(". Clip par tap karke select karo; right handle ko drag (swipe hold_ms=400) karke upar dikhne wali duration ko is number ke paas (±0.3 s) lao. ")
                    .append("Na ho paye to 3 koshish ke baad aage badho aur report mein likho.\n")
                    .append("6. Transitions: do clips ke beech chhote safed '|' icon par tap > 'Basic'/'बेसिक' > 'Mix'/'Dissolve' > 'Apply to all'/'सभी पर लागू करें'.\n");
        }
        sb.append(timelineVideo != null ? "4" : "7").append(". Captions: clip deselect karo, neeche toolbar 'Text'/'टेक्स्ट' > 'Auto captions'/'ऑटो कैप्शन' (kabhi 'Captions'/'कैप्शन'). ")
                .append("Language/'Spoken language' = ").append(hindi ? "Hindi (हिन्दी)" : "audio ki bhasha").append(", phir 'Generate'/'Start'/'जनरेट करें'. ")
                .append("Khatam hone tak wait_for_text (90 sec). Style: ").append(captionStyle == null || captionStyle.isEmpty()
                        ? "bold safed text, kaala outline, neeche-beech (lower third)" : clip(captionStyle, 120))
                .append(" — caption select karke 'Style'/'स्टाइल' se. Auto captions Pro/paid maange to skip karo (CAPTIONS: no).\n");
        sb.append(timelineVideo != null ? "5" : "8").append(". Export: upar-daayein '1080P' dabakar resolution 1080p, frame rate 30 (default theek). Phir 'Export'/'एक्सपोर्ट' (ya upar-arrow icon). ")
                .append("wait_for_text 'Saved|Done|saved to|100%|सेव|हो गया' 300 sec. Share/TikTok popup aaye to 'Done'/'हो गया' ya dismiss_popup — kahin share/post mat karna.\n");
        if (rules != null && !rules.trim().isEmpty()) sb.append("Sachin ke editing rules (skill 'Pro Video Editor'): ").append(clip(rules.trim(), 900)).append('\n');
        sb.append("Label na mile to look_at_screen se icon/position pehchano aur tap_at. Ek step 3 alag koshish ke baad bhi fail ho to ruk kar report do.\n")
                .append(SAFETY)
                .append("REPORT ke aakhir mein do lines: EXPORTED: yes/no  aur  CAPTIONS: yes/no");
        return sb.toString();
    }

    static String clip(String s, int n) { return s == null ? "" : (s.length() <= n ? s : s.substring(0, n - 1) + "…"); }
}
