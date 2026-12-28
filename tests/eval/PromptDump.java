package com.priya.ai;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * v38-brain: dumps EXACTLY what the app sends to Gemini Live at session start (the full "setup" JSON:
 * generationConfig, systemInstruction = PriyaService.buildSystemPrompt(), tools/functionDeclarations), built by the
 * real app code on a plain JVM (stub Context first on the classpath, see tests/eval/dump_prompt.sh).
 * Works on any version of src/ (used to measure v37 vs v38). Fresh install state: no memory, default skills.
 * usage: PromptDump <outDir> [model]
 */
public class PromptDump {
    public static void main(String[] a) throws Exception {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Kolkata"));
        File out = new File(a.length > 0 ? a[0] : "/tmp/maya-prompt");
        String model = a.length > 1 ? a[1] : "gemini-3.8-live";
        out.mkdirs();
        android.content.Context ctx = new android.content.Context();
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object U = uf.get(null);
        PriyaService svc = (PriyaService) U.getClass().getMethod("allocateInstance", Class.class).invoke(U, PriyaService.class);
        Field fs = PriyaService.class.getDeclaredField("skills"); fs.setAccessible(true); fs.set(svc, new SkillStore(ctx));
        Field fm = PriyaService.class.getDeclaredField("memory"); fm.setAccessible(true); fm.set(svc, new MemoryStore(ctx));
        Method b = PriyaService.class.getDeclaredMethod("buildSystemPrompt"); b.setAccessible(true);
        String sys = (String) b.invoke(svc);

        Constructor<GeminiLiveClient> k = GeminiLiveClient.class.getDeclaredConstructor(String.class, String.class, String.class,
                String.class, boolean.class, String.class, GeminiLiveClient.Callback.class);
        GeminiLiveClient c = k.newInstance("KEY", model, Prefs.voice(ctx), sys, true, "", null);
        Method bs = GeminiLiveClient.class.getDeclaredMethod("buildSetup"); bs.setAccessible(true);
        String setup = (String) bs.invoke(c);
        JSONObject s = new JSONObject(setup).getJSONObject("setup");
        JSONArray decl = s.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations");
        String sysSent = s.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text");

        StringBuilder tools = new StringBuilder();
        int descChars = 0;
        for (int i = 0; i < decl.length(); i++) {
            JSONObject f = decl.getJSONObject(i);
            descChars += f.optString("description").length();
            tools.append("### ").append(f.getString("name")).append(f.has("behavior") ? "  [" + f.getString("behavior") + "]" : "").append('\n')
                    .append(f.optString("description")).append('\n');
            JSONObject p = f.optJSONObject("parameters");
            if (p != null) tools.append("params: ").append(p.getJSONObject("properties").toString()).append('\n');
            tools.append('\n');
        }
        JSONObject cfg = new JSONObject(s.toString());
        cfg.remove("systemInstruction");
        cfg.getJSONArray("tools").getJSONObject(0).put("functionDeclarations", "<" + decl.length() + " declarations, see tools.md>");

        write(new File(out, "system_prompt.txt"), sysSent);
        write(new File(out, "tools.md"), tools.toString());
        write(new File(out, "setup_full.json"), new JSONObject(setup).toString(1));
        write(new File(out, "setup_config.json"), cfg.toString(1));
        String stats = "model=" + model + "\nsystem_prompt_chars=" + sysSent.length() + "\nsystem_prompt_tokens_est=" + (sysSent.length() / 4)
                + "\ntool_count=" + decl.length() + "\ntool_description_chars=" + descChars
                + "\nsetup_json_chars=" + setup.length() + "\nsetup_tokens_est=" + (setup.length() / 4) + "\n";
        write(new File(out, "stats.txt"), stats);
        System.out.print(stats);
    }

    static void write(File f, String s) throws Exception {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
    }
}
