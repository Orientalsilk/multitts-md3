package org.nobody.multitts.cloud;

import android.text.TextUtils;
import java.util.Locale;
import org.json.JSONObject;
import org.nobody.multitts.tts.engine.Engine;

public class CloudTtsConfig {

    public CloudTtsProviderType providerType = CloudTtsProviderType.OPENAI;
    public String name = "";
    public String baseUrl = "";
    public String apiKey = "";
    public String secretKey = "";
    public String region = "";
    public String appId = "";
    public String model = "";
    public String voice = "";
    public String style = "";
    public String instructions = "";
    public String referenceAudioBase64 = "";
    public String referenceAudioName = "";
    public int maxConcurrency = 2;
    public int timeoutSeconds = 25;

    public java.util.List<String> getApiKeyList() {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (apiKey == null || apiKey.trim().isEmpty()) return out;
        for (String line : apiKey.split("\\r?\\n")) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    public String effectiveBaseUrl() {
        String raw = !TextUtils.isEmpty(baseUrl) ? baseUrl.trim() : providerType.defaultBaseUrl;
        int commaIdx = raw.indexOf(",={");
        if (commaIdx > 0) {
            raw = raw.substring(0, commaIdx).trim();
        }
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        return raw;
    }

    private static CloudTtsProviderType inferFromUrlOrName(String url, String name) {
        String combined = ((url != null ? url : "") + " " + (name != null ? name : "")).toLowerCase(Locale.US);
        if (combined.contains("fish.audio") || combined.contains("fish audio") || combined.contains("fishaudio")) {
            return CloudTtsProviderType.FISHAUDIO;
        }
        if (combined.contains("xiaomimimo") || combined.contains("mimo")) {
            return CloudTtsProviderType.MIMO;
        }
        if (combined.contains("generativelanguage") || combined.contains("gemini")) {
            return CloudTtsProviderType.GEMINI;
        }
        if (combined.contains("speech.microsoft.com") || combined.contains("azure")) {
            return CloudTtsProviderType.AZURE;
        }
        if (combined.contains("dashscope") || combined.contains("aliyuncs") || combined.contains("qwen") || combined.contains("alibaba")) {
            return CloudTtsProviderType.ALIBABA;
        }
        if (combined.contains("polly") || combined.contains("amazonaws")) {
            return CloudTtsProviderType.POLLY;
        }
        if (combined.contains("openspeech.bytedance") || combined.contains("volcengine") || combined.contains("volcano")) {
            return CloudTtsProviderType.VOLCENGINE;
        }
        if (combined.contains("bigmodel.cn") || combined.contains("zhipu") || combined.contains("glm-tts") || combined.contains("智谱")) {
            return CloudTtsProviderType.ZHIPU;
        }
        return null;
    }

    private static final java.util.Map<Engine, EngineConfigCacheEntry> ENGINE_CONFIG_CACHE =
            new java.util.WeakHashMap<>();

    private static final class EngineConfigCacheEntry {
        final String type;
        final String name;
        final String url;
        final String param;
        final CloudTtsConfig config;

        EngineConfigCacheEntry(Engine engine, CloudTtsConfig config) {
            this.type = engine.type;
            this.name = engine.name;
            this.url = engine.url;
            this.param = engine.param;
            this.config = config.copy();
        }

        boolean matches(Engine engine) {
            return java.util.Objects.equals(type, engine.type)
                    && java.util.Objects.equals(name, engine.name)
                    && java.util.Objects.equals(url, engine.url)
                    && java.util.Objects.equals(param, engine.param);
        }
    }

    private CloudTtsConfig copy() {
        CloudTtsConfig out = new CloudTtsConfig();
        out.providerType = providerType;
        out.name = name;
        out.baseUrl = baseUrl;
        out.apiKey = apiKey;
        out.secretKey = secretKey;
        out.region = region;
        out.appId = appId;
        out.model = model;
        out.voice = voice;
        out.style = style;
        out.instructions = instructions;
        out.referenceAudioBase64 = referenceAudioBase64;
        out.referenceAudioName = referenceAudioName;
        out.maxConcurrency = maxConcurrency;
        out.timeoutSeconds = timeoutSeconds;
        return out;
    }

    public static CloudTtsConfig fromEngine(Engine engine) {
        if (engine == null) return new CloudTtsConfig();
        synchronized (ENGINE_CONFIG_CACHE) {
            EngineConfigCacheEntry cached = ENGINE_CONFIG_CACHE.get(engine);
            if (cached != null && cached.matches(engine)) {
                return cached.config.copy();
            }
            CloudTtsConfig parsed = parseEngine(engine);
            ENGINE_CONFIG_CACHE.put(engine, new EngineConfigCacheEntry(engine, parsed));
            return parsed;
        }
    }

    private static CloudTtsConfig parseEngine(Engine engine) {
        CloudTtsConfig cfg = new CloudTtsConfig();
        if (engine == null) {
            return cfg;
        }
        CloudTtsProviderType matched = CloudTtsProviderType.fromEngineType(engine.type);
        if (matched == null && !"http".equalsIgnoreCase(engine.type)) {
            matched = inferFromUrlOrName(engine.url, engine.name);
        }
        if (matched != null) {
            cfg.providerType = matched;
            cfg.model = matched.defaultModel;
            cfg.voice = matched.defaultVoice;
        }
        if (!isBlank(engine.name)) {
            cfg.name = engine.name;
        }
        if (!isBlank(engine.url)) {
            String clean = engine.url.trim();
            int commaIdx = clean.indexOf(",={");
            if (commaIdx > 0) {
                clean = clean.substring(0, commaIdx).trim();
            }
            cfg.baseUrl = clean;
        }
        if (!isBlank(engine.param)) {
            try {
                JSONObject json = new JSONObject(engine.param);
                String pType = json.optString("providerType", "");
                CloudTtsProviderType pMatched = CloudTtsProviderType.fromEngineType(pType);
                if (pMatched != null) {
                    cfg.providerType = pMatched;
                }
                if (json.has("baseUrl") && isBlank(cfg.baseUrl)) {
                    cfg.baseUrl = json.optString("baseUrl", "");
                }
                cfg.apiKey = json.optString("apiKey", "");
                cfg.secretKey = json.optString("secretKey", "");
                cfg.region = json.optString("region", "");
                cfg.appId = json.optString("appId", "");
                boolean hasKnownProvider = (matched != null || pMatched != null);
                String m = json.optString("model", "");
                cfg.model = !isBlank(m) ? m : (hasKnownProvider ? cfg.providerType.defaultModel : "");
                String v = json.optString("voice", "");
                cfg.voice = !isBlank(v) ? v : (hasKnownProvider ? cfg.providerType.defaultVoice : "");
                cfg.style = json.optString("style", "");
                cfg.instructions = json.optString("instructions", "");
                cfg.referenceAudioBase64 = json.optString("referenceAudioBase64", "");
                cfg.referenceAudioName = json.optString("referenceAudioName", "");
                cfg.maxConcurrency = json.optInt("maxConcurrency", 2);
                cfg.timeoutSeconds = json.optInt("timeoutSeconds", 25);
            } catch (Throwable t) {
                TtsDiagnostics.recordRuntimeWarning("CloudTtsConfig.parseEngine",
                        t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }
        if (cfg.apiKey == null) cfg.apiKey = "";
        if (cfg.secretKey == null) cfg.secretKey = "";
        if (cfg.apiKey.isEmpty() && cfg.secretKey.isEmpty()
                && engine.code != null && !engine.code.trim().isEmpty()) {
            EngineSecretStore.Secret sec = EngineSecretStore.load(ReloadSafety.appContext(), engine.code);
            cfg.apiKey = sec.apiKey;
            cfg.secretKey = sec.secretKey;
        }
        if ((!cfg.apiKey.isEmpty() || !cfg.secretKey.isEmpty())
                && engine.code != null && !engine.code.trim().isEmpty()) {
            EngineSecretStore.save(ReloadSafety.appContext(), engine.code, cfg.apiKey, cfg.secretKey);
        }
        if (cfg.providerType == CloudTtsProviderType.GEMINI) {
            cfg.model = migrateRetiredGeminiModel(cfg.model);
        }
        return cfg;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    public static String migrateRetiredGeminiModel(String model) {
        if (model == null) return "gemini-3.8-flash-tts";
        String m = model.trim();
        if (m.startsWith("models/")) m = m.substring(7);
        if (m.isEmpty()
                || "gemini-2.5-flash-preview-tts".equalsIgnoreCase(m)
                || "gemini-2.5-pro-preview-tts".equalsIgnoreCase(m)
                || "gemini-3.1-flash-tts-preview".equalsIgnoreCase(m)) {
            return "gemini-3.8-flash-tts";
        }
        return model.trim();
    }

    public static void prepareStoredEngine(android.content.Context ctx, Engine engine, CloudTtsConfig cfg) {
        if (engine == null || cfg == null) return;
        if (engine.code != null && !engine.code.trim().isEmpty()
                && ((cfg.apiKey != null && !cfg.apiKey.isEmpty())
                || (cfg.secretKey != null && !cfg.secretKey.isEmpty()))) {
            EngineSecretStore.save(ctx, engine.code, cfg.apiKey, cfg.secretKey);
        }
        engine.param = cfg.toParamJsonForStorage();
    }

    public String toParamJson() {
        return toParamJsonInternal(true);
    }

    /** 落库/备份用：密钥不写进 Engine.param，由 EngineSecretStore 加密保管。 */
    public String toParamJsonForStorage() {
        return toParamJsonInternal(false);
    }

    private String toParamJsonInternal(boolean includeSecrets) {
        try {
            JSONObject json = new JSONObject();
            json.put("providerType", providerType.engineType);
            json.put("baseUrl", baseUrl != null ? baseUrl : "");
            json.put("apiKey", includeSecrets && apiKey != null ? apiKey : "");
            json.put("secretKey", includeSecrets && secretKey != null ? secretKey : "");
            json.put("region", region != null ? region : "");
            json.put("appId", appId != null ? appId : "");
            json.put("model", model != null ? model : "");
            json.put("voice", voice != null ? voice : "");
            json.put("style", style != null ? style : "");
            json.put("instructions", instructions != null ? instructions : "");
            json.put("referenceAudioBase64", referenceAudioBase64 != null ? referenceAudioBase64 : "");
            json.put("referenceAudioName", referenceAudioName != null ? referenceAudioName : "");
            json.put("maxConcurrency", maxConcurrency);
            json.put("timeoutSeconds", timeoutSeconds);
            return json.toString();
        } catch (Throwable e) {
            return "{}";
        }
    }

    public static volatile boolean NEEDS_MAIN_RELOAD = false;

    public static boolean consumeMainReloadFlag() {
        boolean val = NEEDS_MAIN_RELOAD;
        NEEDS_MAIN_RELOAD = false;
        return val;
    }

    public static void restoreEngines(java.util.List<Engine> saved) {
        if (saved == null || saved.isEmpty()) return;
        try {
            Class<?> helper = Class.forName("K6.d");
            java.lang.reflect.Method lMethod = helper.getMethod("l", Engine.class);
            Class<?> bfClass = Class.forName("B6.f");
            Class<?> rqClass = Class.forName("r2.q");
            Class<?> roomC = Class.forName("androidx.room.C");
            Class<?> fnIf = Class.forName("A5.l");

            for (Engine e : saved) {
                if (e == null || TextUtils.isEmpty(e.code)) continue;
                try {
                    CloudTtsConfig preparedCfg = fromEngine(e);
                    prepareStoredEngine(ReloadSafety.appContext(), e, preparedCfg);
                } catch (Throwable ignored) {}
                boolean exists = false;
                try {
                    Object db = helper.getMethod("a").invoke(null);
                    try {
                        Object dao = db.getClass().getMethod("engineDao").invoke(db);
                        Object found = dao.getClass().getMethod("e", String.class).invoke(dao, e.code);
                        exists = (found != null);
                        if (!exists) {
                            Object fn = bfClass.getConstructor(dao.getClass(), Engine.class, int.class).newInstance(dao, e, 1);
                            rqClass.getMethod("C", roomC, boolean.class, boolean.class, fnIf).invoke(null, db, false, true, fn);
                        }
                    } finally {
                        try { db.getClass().getMethod("close").invoke(db); } catch (Throwable ignored) {}
                    }
                } catch (Throwable ignored) {}
                if (exists) {
                    try {
                        lMethod.invoke(null, e);
                    } catch (Throwable ignored) {}
                }
            }
            try {
                helper.getMethod("k").invoke(null);
            } catch (Throwable ignored) {}
            invalidateRuntimeEngineCache();
        } catch (Throwable t) {
            TtsDiagnostics.recordRuntimeWarning("CloudTtsConfig.restoreEngines",
                    t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    public static void invalidateRuntimeEngineCache() {
        NEEDS_MAIN_RELOAD = true;
        // fix117：自有引擎目录同步重载；宿主 R6.q 只作为过渡镜像清理。
        try {
            org.nobody.multitts.cloud.core.CoreKernel own =
                    org.nobody.multitts.cloud.core.CoreKernel.get();
            if (own != null) own.catalog().reload();
        } catch (Throwable ignored) {}
        try {
            Class<?> qClass = Class.forName("R6.q");
            java.lang.reflect.Field f = qClass.getField("d");
            Object cache = f.get(null);
            if (cache != null) {
                cache.getClass().getMethod("invalidateAll").invoke(cache);
            }
        } catch (Throwable t) {
            TtsDiagnostics.recordRuntimeWarning("CloudTtsConfig.invalidateRuntimeEngineCache",
                    t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private static android.content.Context resolveAppContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof android.content.Context) return (android.content.Context) app;
        } catch (Throwable ignored) {}
        return null;
    }

    public static java.util.List<String> getTopBarOrder(android.content.Context ctx) {
        java.util.List<String> out = new java.util.ArrayList<>();
        android.content.Context app = ctx != null ? ctx.getApplicationContext() : resolveAppContext();
        if (app == null) return out;
        try {
            String raw = app.getSharedPreferences("cloud_tts_ui", android.content.Context.MODE_PRIVATE)
                    .getString("top_bar_engine_order", "");
            if (!TextUtils.isEmpty(raw)) {
                org.json.JSONArray arr = new org.json.JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "").trim();
                    if (!s.isEmpty()) out.add(s);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static void saveTopBarOrder(android.content.Context ctx, java.util.List<String> codes) {
        android.content.Context app = ctx != null ? ctx.getApplicationContext() : resolveAppContext();
        if (app == null) return;
        android.content.SharedPreferences.Editor ed = app.getSharedPreferences("cloud_tts_ui", android.content.Context.MODE_PRIVATE).edit();
        if (codes == null || codes.isEmpty()) {
            // 用户手动排序不是热路径：同步提交，确保调完顺序立刻强杀进程也不会回退。
            ed.remove("top_bar_engine_order").commit();
        } else {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String c : codes) {
                if (!TextUtils.isEmpty(c)) arr.put(c);
            }
            ed.putString("top_bar_engine_order", arr.toString()).commit();
        }
    }

    public static void applyTopBarSort(java.util.List<Engine> list) {
        if (list == null || list.size() <= 1) return;
        java.util.List<String> order = getTopBarOrder(null);
        if (order.isEmpty()) return;
        final java.util.Map<String, Integer> rank = new java.util.HashMap<>();
        for (int i = 0; i < order.size(); i++) {
            String c = order.get(i);
            if (c != null && !rank.containsKey(c)) rank.put(c, i);
        }
        java.util.Collections.sort(list, (a, b) -> {
            Integer ra = (a != null && a.code != null) ? rank.get(a.code) : null;
            Integer rb = (b != null && b.code != null) ? rank.get(b.code) : null;
            if (ra != null && rb != null) return Integer.compare(ra, rb);
            if (ra != null) return -1;
            if (rb != null) return 1;
            return 0;
        });
    }
}
