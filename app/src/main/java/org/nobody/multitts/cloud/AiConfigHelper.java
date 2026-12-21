package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;
import org.nobody.multitts.tts.engine.Engine;

/**
 * 三方共用 AI 服务配置（云端引擎 + AI 多音字词库 + AI 书籍人物分析）：
 * 1. 支持「单平台内多 Key 轮换 + 系统内多平台自动故障转移」
 * 2. 已配云端 TTS 引擎（阿里 / 智谱 / Gemini / OpenAI 兼容）可直接勾选引用，动态同步全部多 Key
 * 3. 独立平台使用逐条多 Key 管理，预设自动填充 Base URL（折叠于「高级」内）
 * 4. 原生兼容 Google Gemini AQ. Key（x-goog-api-key + :generateContent）及 Xiaomi MiMo（api-key）
 */
public final class AiConfigHelper {

    public static final String PREFS_NAME = "cloud_tts_prefs";
    public static final String KEY_BASE_URL = "ai_shared_base_url";
    public static final String KEY_API_KEY = "ai_shared_api_key";
    public static final String KEY_MODEL = "ai_shared_model";
    public static final String KEY_REF_ENGINE_CODE = "ai_ref_engine_code";
    private static final String KEY_BUCKET_PREFIX = "ai_key_bucket_";

    // 多平台轮换池存储键
    private static final String KEY_POOL_CUSTOM_JSON = "ai_pool_custom_json_v1";
    private static final String KEY_POOL_ORDER_JSON = "ai_pool_order_json_v1";
    private static final String KEY_POOL_CLOUD_DISABLED_JSON = "ai_pool_cloud_disabled_json_v1";
    private static final String KEY_POOL_CLOUD_MODELS_JSON = "ai_pool_cloud_models_json_v1";
    private static final String KEY_POOL_MIGRATED = "ai_pool_migrated_v1";

    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com/v1";
    private static final String DEFAULT_MODEL = "deepseek-chat";
    private static final AtomicInteger KEY_CURSOR = new AtomicInteger(0);

    // 文本分析预设列表（仅保留有免费额度或极适合小说人物/对白分析的平台；不含 Fish Audio 与旧版百度千帆免费预设）
    private static final String[][] PRESETS = {
            {"智谱 AI", "glm-4.7-flash", "https://open.bigmodel.cn/api/paas/v4", "免费 · 200K 上下文 · 稳定"},
            {"Google Gemini", "gemini-3.5-flash-lite", "https://generativelanguage.googleapis.com/v1beta", "免费额度 · 长文本最准"},
            {"Groq", "qwen/qwen3.8-27b", "https://api.groq.com/openai/v1", "免绑卡免费额度 · 极速"},
            {"智谱国际 Z.ai", "glm-4.7-flash", "https://api.z.ai/api/paas/v4", "同款免费 · 海外免实名"},
            {"硅基流动", "Qwen/Qwen3-8B", "https://api.siliconflow.cn/v1", "免费 · 128K 上下文 · 兜底备选"},
            {"通义千问", "qwen-turbo", "https://dashscope.aliyuncs.com/compatible-mode/v1", "阿里云 · 与 TTS 共用 Key"},
            {"OpenRouter", "z-ai/glm-4.7-flash:free", "https://openrouter.ai/api/v1", "免费额度 20次/分 · 50次/天"},
            {"DeepSeek", "deepseek-chat", "https://api.deepseek.com/v1", "极低价 · 中文小说理解最强"}
    };

    private static final Map<String, String> LAST_PLATFORM_STATUS =
            Collections.synchronizedMap(new HashMap<String, String>());

    public static final class DetectedCloudLlm {
        public final String engineCode;
        public final String label;
        public final String baseUrl;
        public final List<String> apiKeys;
        public final String model;
        DetectedCloudLlm(String engineCode, String label, String baseUrl, List<String> apiKeys, String model) {
            this.engineCode = engineCode;
            this.label = label;
            this.baseUrl = baseUrl;
            this.apiKeys = apiKeys;
            this.model = model;
        }
    }

    public static final class LlmPoolItem {
        public final String id;            // "cloud:<engineCode>" 或自定义 UUID
        public final String cloudCode;     // 非空表示动态引用云端 TTS 引擎
        public String name;
        public String baseUrl;
        public String model;
        public List<String> apiKeys;
        public boolean enabled;

        LlmPoolItem(String id, String cloudCode, String name, String baseUrl,
                    String model, List<String> apiKeys, boolean enabled) {
            this.id = id;
            this.cloudCode = cloudCode;
            this.name = name == null ? "" : name;
            this.baseUrl = baseUrl == null ? "" : baseUrl;
            this.model = model == null ? "" : model;
            this.apiKeys = apiKeys == null ? new ArrayList<String>() : new ArrayList<>(apiKeys);
            this.enabled = enabled;
        }

        public boolean isCloudSynced() {
            return !TextUtils.isEmpty(cloudCode);
        }
    }

    private AiConfigHelper() {}

    private static String hostBucket(String url) {
        if (TextUtils.isEmpty(url)) return "";
        try {
            URL u = new URL(url.trim());
            String host = u.getHost();
            return host == null ? "" : host.toLowerCase(java.util.Locale.ROOT);
        } catch (Throwable ignored) {
            String s = url.trim().toLowerCase(java.util.Locale.ROOT);
            if (s.contains("bigmodel.cn")) return "open.bigmodel.cn";
            if (s.contains("generativelanguage.googleapis.com")) return "generativelanguage.googleapis.com";
            if (s.contains("deepseek.com")) return "api.deepseek.com";
            if (s.contains("dashscope.aliyuncs.com")) return "dashscope.aliyuncs.com";
            if (s.contains("siliconflow.cn")) return "api.siliconflow.cn";
            if (s.contains("api.groq.com")) return "api.groq.com";
            return "";
        }
    }

    public static List<DetectedCloudLlm> detectCloudLlmEngines() {
        List<DetectedCloudLlm> out = new ArrayList<>();
        try {
            Class<?> kd = Class.forName("K6.d");
            Object res = kd.getMethod("c").invoke(null);
            if (!(res instanceof List)) return out;
            for (Object item : (List<?>) res) {
                if (!(item instanceof Engine)) continue;
                Engine e = (Engine) item;
                if (!CloudAiTtsEngine.shouldUseCloudEngine(e)) continue;
                CloudTtsConfig cfg = CloudTtsConfig.fromEngine(e);
                List<String> keys = cfg.getApiKeyList();
                if (keys.isEmpty()) continue;
                String name = !TextUtils.isEmpty(e.name) ? e.name : cfg.providerType.displayName;
                String code = e.code != null ? e.code : name;
                if (cfg.providerType == CloudTtsProviderType.ALIBABA) {
                    out.add(new DetectedCloudLlm(code, name + " (通义文本·" + keys.size() + " Key)", "https://dashscope.aliyuncs.com/compatible-mode/v1", keys, "qwen-turbo"));
                } else if (cfg.providerType == CloudTtsProviderType.GEMINI) {
                    out.add(new DetectedCloudLlm(code, name + " (Gemini·" + keys.size() + " Key)", "https://generativelanguage.googleapis.com/v1beta", keys, "gemini-3.5-flash-lite"));
                } else if (cfg.providerType == CloudTtsProviderType.ZHIPU) {
                    out.add(new DetectedCloudLlm(code, name + " (智谱·" + keys.size() + " Key)", "https://open.bigmodel.cn/api/paas/v4", keys, "glm-4.7-flash"));
                } else if (cfg.providerType == CloudTtsProviderType.OPENAI || cfg.providerType == CloudTtsProviderType.OPENAI_COMPAT) {
                    String u = cfg.effectiveBaseUrl();
                    if (u.endsWith("/audio/speech")) u = u.substring(0, u.length() - "/audio/speech".length());
                    if (!TextUtils.isEmpty(u)) {
                        out.add(new DetectedCloudLlm(code, name + " (OpenAI兼容·" + keys.size() + " Key)", u, keys, "gpt-4o-mini"));
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static String inferNameFromUrl(String url) {
        String b = hostBucket(url);
        for (String[] p : PRESETS) {
            if (b.equals(hostBucket(p[2]))) return p[0];
        }
        return !TextUtils.isEmpty(b) ? b : "自定义平台";
    }

    private static List<String> loadOrderIds(SharedPreferences sp) {
        List<String> out = new ArrayList<>();
        try {
            String raw = sp.getString(KEY_POOL_ORDER_JSON, "");
            if (!TextUtils.isEmpty(raw)) {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    String id = arr.optString(i, "").trim();
                    if (!id.isEmpty() && !out.contains(id)) out.add(id);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void saveOrderIds(SharedPreferences sp, List<String> ids) {
        JSONArray arr = new JSONArray();
        for (String id : ids) {
            if (!TextUtils.isEmpty(id)) arr.put(id);
        }
        sp.edit().putString(KEY_POOL_ORDER_JSON, arr.toString()).apply();
    }

    private static Set<String> loadDisabledCloudCodes(SharedPreferences sp) {
        Set<String> out = new HashSet<>();
        try {
            String raw = sp.getString(KEY_POOL_CLOUD_DISABLED_JSON, "");
            if (!TextUtils.isEmpty(raw)) {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    String c = arr.optString(i, "").trim();
                    if (!c.isEmpty()) out.add(c);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void saveDisabledCloudCodes(SharedPreferences sp, Set<String> codes) {
        JSONArray arr = new JSONArray();
        for (String c : codes) {
            if (!TextUtils.isEmpty(c)) arr.put(c);
        }
        sp.edit().putString(KEY_POOL_CLOUD_DISABLED_JSON, arr.toString()).apply();
    }

    private static Map<String, String> loadCloudModels(SharedPreferences sp) {
        Map<String, String> out = new HashMap<>();
        try {
            String raw = sp.getString(KEY_POOL_CLOUD_MODELS_JSON, "");
            if (!TextUtils.isEmpty(raw)) {
                JSONObject obj = new JSONObject(raw);
                java.util.Iterator<String> it = obj.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = obj.optString(k, "").trim();
                    if (!v.isEmpty()) out.put(k, v);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void saveCloudModels(SharedPreferences sp, Map<String, String> map) {
        JSONObject obj = new JSONObject();
        try {
            for (Map.Entry<String, String> e : map.entrySet()) {
                if (!TextUtils.isEmpty(e.getKey()) && !TextUtils.isEmpty(e.getValue())) {
                    obj.put(e.getKey(), e.getValue().trim());
                }
            }
        } catch (Throwable ignored) {}
        sp.edit().putString(KEY_POOL_CLOUD_MODELS_JSON, obj.toString()).apply();
    }

    private static List<LlmPoolItem> loadCustomPoolItems(SharedPreferences sp) {
        List<LlmPoolItem> out = new ArrayList<>();
        try {
            String raw = CloudPrefs.getSecret(sp, KEY_POOL_CUSTOM_JSON, "");
            if (!TextUtils.isEmpty(raw)) {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id", "").trim();
                    if (id.isEmpty()) continue;
                    String name = o.optString("name", "").trim();
                    String url = o.optString("baseUrl", "").trim();
                    String model = o.optString("model", "").trim();
                    boolean enabled = o.optBoolean("enabled", true);
                    List<String> keys = new ArrayList<>();
                    JSONArray ka = o.optJSONArray("keys");
                    if (ka != null) {
                        for (int j = 0; j < ka.length(); j++) {
                            String kv = ka.optString(j, "").trim();
                            if (!kv.isEmpty()) keys.add(kv);
                        }
                    }
                    out.add(new LlmPoolItem(id, null, name, url, model, keys, enabled));
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void saveCustomPoolItems(SharedPreferences sp, List<LlmPoolItem> items) {
        JSONArray arr = new JSONArray();
        try {
            for (LlmPoolItem it : items) {
                if (it == null || it.isCloudSynced()) continue;
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("name", it.name);
                o.put("baseUrl", it.baseUrl);
                o.put("model", it.model);
                o.put("enabled", it.enabled);
                JSONArray ka = new JSONArray();
                for (String k : it.apiKeys) {
                    if (!TextUtils.isEmpty(k)) ka.put(k.trim());
                }
                o.put("keys", ka);
                arr.put(o);
            }
        } catch (Throwable ignored) {}
        CloudPrefs.putSecret(sp, KEY_POOL_CUSTOM_JSON, arr.toString());
    }

    private static void ensurePoolMigrated(Context ctx) {
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (sp.getBoolean(KEY_POOL_MIGRATED, false)) return;
        synchronized (AiConfigHelper.class) {
            if (sp.getBoolean(KEY_POOL_MIGRATED, false)) return;
            String refCode = sp.getString(KEY_REF_ENGINE_CODE, "");
            String manualKey = getManualRawKey(ctx);
            String savedUrl = sp.getString(KEY_BASE_URL, "");
            String savedModel = sp.getString(KEY_MODEL, "");
            List<LlmPoolItem> custom = loadCustomPoolItems(sp);
            List<String> order = loadOrderIds(sp);
            // 若旧配置是手动独立填写的平台（且不是动态引用），无缝迁入独立池首位
            if (TextUtils.isEmpty(refCode) && !TextUtils.isEmpty(manualKey) && !TextUtils.isEmpty(savedUrl)) {
                List<String> keys = splitKeys(manualKey);
                if (!keys.isEmpty()) {
                    String id = "custom_" + UUID.randomUUID().toString().substring(0, 8);
                    String name = inferNameFromUrl(savedUrl);
                    String model = TextUtils.isEmpty(savedModel) ? DEFAULT_MODEL : savedModel.trim();
                    custom.add(new LlmPoolItem(id, null, name, savedUrl.trim(), model, keys, true));
                    order.add(0, id);
                    saveCustomPoolItems(sp, custom);
                    saveOrderIds(sp, order);
                }
            } else if (!TextUtils.isEmpty(refCode)) {
                String cid = "cloud:" + refCode;
                if (!order.contains(cid)) order.add(0, cid);
                saveOrderIds(sp, order);
            }
            sp.edit().putBoolean(KEY_POOL_MIGRATED, true).apply();
        }
    }

    /**
     * 获取完整的多平台轮换池（含动态同步的云端引擎 + 独立添加的平台，按优先级排序）。
     */
    public static List<LlmPoolItem> getEffectivePool(Context ctx) {
        List<LlmPoolItem> result = new ArrayList<>();
        if (ctx == null) return result;
        ensurePoolMigrated(ctx);
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Set<String> disabledCloud = loadDisabledCloudCodes(sp);
        Map<String, String> cloudModels = loadCloudModels(sp);
        List<String> order = loadOrderIds(sp);

        Map<String, LlmPoolItem> byId = new HashMap<>();
        List<String> naturalOrder = new ArrayList<>();

        // 1. 独立添加的平台
        for (LlmPoolItem c : loadCustomPoolItems(sp)) {
            byId.put(c.id, c);
            naturalOrder.add(c.id);
        }
        // 2. 动态同步的云端 TTS 引擎
        for (DetectedCloudLlm d : detectCloudLlmEngines()) {
            String cid = "cloud:" + d.engineCode;
            String shortName = d.label;
            int paren = shortName.indexOf(" (");
            if (paren > 0) shortName = shortName.substring(0, paren);
            String m = cloudModels.containsKey(d.engineCode) ? cloudModels.get(d.engineCode) : d.model;
            boolean enabled = !disabledCloud.contains(d.engineCode);
            byId.put(cid, new LlmPoolItem(cid, d.engineCode, shortName, d.baseUrl, m, d.apiKeys, enabled));
            naturalOrder.add(cid);
        }

        Set<String> emitted = new HashSet<>();
        for (String id : order) {
            LlmPoolItem it = byId.get(id);
            if (it != null && emitted.add(id)) {
                result.add(it);
            }
        }
        for (String id : naturalOrder) {
            LlmPoolItem it = byId.get(id);
            if (it != null && emitted.add(id)) {
                result.add(it);
            }
        }
        return result;
    }

    public static List<LlmPoolItem> getEnabledPool(Context ctx) {
        List<LlmPoolItem> out = new ArrayList<>();
        for (LlmPoolItem it : getEffectivePool(ctx)) {
            if (it.enabled && !it.apiKeys.isEmpty() && !TextUtils.isEmpty(it.baseUrl)) {
                out.add(it);
            }
        }
        return out;
    }

    private static void syncLegacyFromPool(Context ctx) {
        if (ctx == null) return;
        List<LlmPoolItem> enabled = getEnabledPool(ctx);
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (enabled.isEmpty()) return;
        LlmPoolItem first = enabled.get(0);
        SharedPreferences.Editor ed = sp.edit()
                .putString(KEY_BASE_URL, first.baseUrl)
                .putString(KEY_MODEL, first.model);
        if (first.isCloudSynced()) {
            ed.putString(KEY_REF_ENGINE_CODE, first.cloudCode);
        } else {
            ed.remove(KEY_REF_ENGINE_CODE);
            CloudPrefs.putSecret(sp, KEY_API_KEY, TextUtils.join("\n", first.apiKeys));
        }
        ed.apply();
        String chatUrl = first.baseUrl.endsWith("/chat/completions") ? first.baseUrl : (first.baseUrl + "/chat/completions");
        SharedPreferences polySp = CloudPrefs.poly(ctx);
        polySp.edit().putString("api_url", chatUrl).putString("model", first.model).apply();
        CloudPrefs.putSecret(polySp, "api_key", first.apiKeys.get(0));
        AudioPostProcessCallback.syncHostAutoAssignPrefs(ctx);
    }

    private static void setCloudItemEnabled(Context ctx, String cloudCode, boolean enabled) {
        if (ctx == null || TextUtils.isEmpty(cloudCode)) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Set<String> disabled = loadDisabledCloudCodes(sp);
        if (enabled) disabled.remove(cloudCode); else disabled.add(cloudCode);
        saveDisabledCloudCodes(sp, disabled);
        syncLegacyFromPool(ctx);
    }

    private static void setCloudItemModel(Context ctx, String cloudCode, String model) {
        if (ctx == null || TextUtils.isEmpty(cloudCode)) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Map<String, String> models = loadCloudModels(sp);
        if (TextUtils.isEmpty(model)) models.remove(cloudCode); else models.put(cloudCode, model.trim());
        saveCloudModels(sp, models);
        syncLegacyFromPool(ctx);
    }

    private static void upsertCustomItem(Context ctx, LlmPoolItem item) {
        if (ctx == null || item == null) return;
        ensurePoolMigrated(ctx);
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        List<LlmPoolItem> custom = loadCustomPoolItems(sp);
        boolean found = false;
        for (int i = 0; i < custom.size(); i++) {
            if (custom.get(i).id.equals(item.id)) {
                custom.set(i, item);
                found = true;
                break;
            }
        }
        if (!found) {
            custom.add(item);
            List<String> order = loadOrderIds(sp);
            if (!order.contains(item.id)) {
                order.add(item.id);
                saveOrderIds(sp, order);
            }
        }
        saveCustomPoolItems(sp, custom);
        syncLegacyFromPool(ctx);
    }

    private static void deleteCustomItem(Context ctx, String id) {
        if (ctx == null || TextUtils.isEmpty(id)) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        List<LlmPoolItem> custom = loadCustomPoolItems(sp);
        List<LlmPoolItem> keep = new ArrayList<>();
        for (LlmPoolItem it : custom) {
            if (!it.id.equals(id)) keep.add(it);
        }
        saveCustomPoolItems(sp, keep);
        List<String> order = loadOrderIds(sp);
        order.remove(id);
        saveOrderIds(sp, order);
        LAST_PLATFORM_STATUS.remove(id);
        syncLegacyFromPool(ctx);
    }

    private static void movePoolItem(Context ctx, String id, int delta) {
        if (ctx == null || TextUtils.isEmpty(id) || delta == 0) return;
        List<LlmPoolItem> pool = getEffectivePool(ctx);
        List<String> ids = new ArrayList<>();
        int idx = -1;
        for (int i = 0; i < pool.size(); i++) {
            ids.add(pool.get(i).id);
            if (pool.get(i).id.equals(id)) idx = i;
        }
        if (idx < 0) return;
        int target = idx + delta;
        if (target < 0 || target >= ids.size()) return;
        String tmp = ids.get(idx);
        ids.set(idx, ids.get(target));
        ids.set(target, tmp);
        saveOrderIds(ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE), ids);
        syncLegacyFromPool(ctx);
    }

    private static DetectedCloudLlm findReferencedEngine(Context ctx) {
        List<DetectedCloudLlm> list = detectCloudLlmEngines();
        if (list.isEmpty()) return null;
        String refCode = ctx != null ? ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_REF_ENGINE_CODE, "") : "";
        if (!TextUtils.isEmpty(refCode)) {
            for (DetectedCloudLlm d : list) {
                if (refCode.equals(d.engineCode)) return d;
            }
        }
        return null;
    }

    private static List<String> splitKeys(String raw) {
        List<String> out = new ArrayList<>();
        if (TextUtils.isEmpty(raw)) return out;
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static String getManualRawKey(Context ctx) {
        if (ctx == null) return "";
        SharedPreferences sp = CloudPrefs.core(ctx);
        String v = CloudPrefs.getSecret(sp, KEY_API_KEY, "");
        if (TextUtils.isEmpty(v)) v = CloudPrefs.getSecret(sp, "polyphonic_ai_key", "");
        if (TextUtils.isEmpty(v)) {
            v = CloudPrefs.getSecret(CloudPrefs.poly(ctx), "api_key", "");
        }
        return v == null ? "" : v.trim();
    }

    public static String getBaseUrl(Context ctx) {
        List<LlmPoolItem> enabled = getEnabledPool(ctx);
        if (!enabled.isEmpty()) return enabled.get(0).baseUrl;
        if (ctx != null) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String v = sp.getString(KEY_BASE_URL, "");
            if (!TextUtils.isEmpty(v)) return v.trim();
        }
        DetectedCloudLlm ref = findReferencedEngine(ctx);
        if (ref != null) return ref.baseUrl;
        if (ctx != null && !TextUtils.isEmpty(getManualRawKey(ctx))) return DEFAULT_BASE_URL;
        List<DetectedCloudLlm> detected = detectCloudLlmEngines();
        if (!detected.isEmpty()) return detected.get(0).baseUrl;
        return DEFAULT_BASE_URL;
    }

    public static List<String> getApiKeyList(Context ctx) {
        List<LlmPoolItem> enabled = getEnabledPool(ctx);
        if (!enabled.isEmpty()) return new ArrayList<>(enabled.get(0).apiKeys);
        DetectedCloudLlm ref = findReferencedEngine(ctx);
        if (ref != null && !ref.apiKeys.isEmpty()) {
            return new ArrayList<>(ref.apiKeys);
        }
        if (ctx != null) {
            List<String> manual = splitKeys(getManualRawKey(ctx));
            if (!manual.isEmpty()) return manual;
        }
        List<DetectedCloudLlm> detected = detectCloudLlmEngines();
        if (!detected.isEmpty()) return new ArrayList<>(detected.get(0).apiKeys);
        return new ArrayList<>();
    }

    public static String getApiKey(Context ctx) {
        List<String> list = getApiKeyList(ctx);
        return list.isEmpty() ? "" : TextUtils.join("\n", list);
    }

    public static String getModel(Context ctx) {
        List<LlmPoolItem> enabled = getEnabledPool(ctx);
        if (!enabled.isEmpty()) return enabled.get(0).model;
        if (ctx != null) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String v = sp.getString(KEY_MODEL, "");
            if (!TextUtils.isEmpty(v)) return v.trim();
        }
        DetectedCloudLlm ref = findReferencedEngine(ctx);
        if (ref != null) return ref.model;
        if (ctx != null && !TextUtils.isEmpty(getManualRawKey(ctx))) return DEFAULT_MODEL;
        List<DetectedCloudLlm> detected = detectCloudLlmEngines();
        if (!detected.isEmpty()) return detected.get(0).model;
        return DEFAULT_MODEL;
    }

    public static boolean isConfigured(Context ctx) {
        return !getEnabledPool(ctx).isEmpty()
                || (!getApiKeyList(ctx).isEmpty() && !TextUtils.isEmpty(getBaseUrl(ctx)));
    }

    public static void setReferencedEngine(Context ctx, DetectedCloudLlm item) {
        if (ctx == null || item == null) return;
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_REF_ENGINE_CODE, item.engineCode)
                .putString(KEY_BASE_URL, item.baseUrl)
                .putString(KEY_MODEL, item.model)
                .apply();
        setCloudItemEnabled(ctx, item.engineCode, true);
        AudioPostProcessCallback.syncHostAutoAssignPrefs(ctx);
    }

    public static void save(Context ctx, String baseUrl, String apiKey, String model) {
        if (ctx == null) return;
        String u = baseUrl == null ? "" : baseUrl.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        String k = apiKey == null ? "" : apiKey.trim();
        String m = model == null ? "" : model.trim();

        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit();
        DetectedCloudLlm ref = findReferencedEngine(ctx);
        boolean keepRef = ref != null
                && u.equals(ref.baseUrl)
                && k.equals(TextUtils.join("\n", ref.apiKeys));
        if (!keepRef) {
            ed.remove(KEY_REF_ENGINE_CODE);
        }
        ed.putString(KEY_BASE_URL, u)
                .putString(KEY_MODEL, m)
                .apply();
        CloudPrefs.putSecret(sp, KEY_API_KEY, k);
        String bucket = hostBucket(u);
        if (!TextUtils.isEmpty(bucket) && !TextUtils.isEmpty(k)) {
            CloudPrefs.putSecret(sp, KEY_BUCKET_PREFIX + bucket, k);
        }

        String chatUrl = u.endsWith("/chat/completions") ? u : (u + "/chat/completions");
        List<String> keys = splitKeys(k);
        SharedPreferences polySp = CloudPrefs.poly(ctx);
        polySp.edit()
                .putString("api_url", chatUrl)
                .putString("model", m)
                .apply();
        CloudPrefs.putSecret(polySp, "api_key", keys.isEmpty() ? "" : keys.get(0));
        AudioPostProcessCallback.syncHostAutoAssignPrefs(ctx);
    }

    /**
     * 系统内多平台轮换 + 单平台内多 Key 轮换：
     * 按启用列表优先级逐个平台尝试，单个平台所有 Key 全失败/429 后无缝切入下一个平台。
     */
    public static String chatCompletion(Context ctx, String systemPrompt, String userPrompt, int maxTokens) throws Exception {
        List<LlmPoolItem> pool = getEnabledPool(ctx);
        if (pool.isEmpty()) {
            return chatCompletionDirect(getBaseUrl(ctx), getApiKeyList(ctx), getModel(ctx), systemPrompt, userPrompt, maxTokens);
        }
        Throwable lastErr = null;
        StringBuilder platformFails = new StringBuilder();
        for (int p = 0; p < pool.size(); p++) {
            LlmPoolItem item = pool.get(p);
            try {
                String resp = chatCompletionDirect(item.baseUrl, item.apiKeys, item.model, systemPrompt, userPrompt, maxTokens);
                LAST_PLATFORM_STATUS.put(item.id, "正常");
                return resp;
            } catch (Throwable t) {
                lastErr = t;
                String em = t.getMessage() != null ? t.getMessage().replace('\n', ' ').trim() : t.getClass().getSimpleName();
                if (em.length() > 36) em = em.substring(0, 36) + "…";
                LAST_PLATFORM_STATUS.put(item.id, "失败:" + em);
                if (platformFails.length() > 0) platformFails.append(" → ");
                platformFails.append(item.name).append("(").append(em).append(")");
            }
        }
        if (pool.size() > 1 && platformFails.length() > 0) {
            throw new IllegalStateException("全部 " + pool.size() + " 个平台均失败 [" + platformFails + "]");
        }
        throw (lastErr instanceof Exception) ? (Exception) lastErr : new RuntimeException(lastErr);
    }

    private static String chatCompletionDirect(String baseUrl, List<String> keys, String model,
                                               String systemPrompt, String userPrompt, int maxTokens) throws Exception {
        if (keys == null || keys.isEmpty()) {
            throw new IllegalStateException("未配置 AI API Key");
        }
        String u = baseUrl == null ? "" : baseUrl.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (TextUtils.isEmpty(u)) u = DEFAULT_BASE_URL;
        String m = TextUtils.isEmpty(model) ? DEFAULT_MODEL : model.trim();

        boolean isGeminiNative = u.contains("generativelanguage.googleapis.com");
        boolean isMimo = u.contains("api.xiaomimimo.com");
        String endpoint;
        byte[] body;
        if (isGeminiNative) {
            endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" + m + ":generateContent";
            JSONObject req = new JSONObject();
            if (!TextUtils.isEmpty(systemPrompt)) {
                JSONObject sysObj = new JSONObject();
                sysObj.put("parts", new JSONArray().put(new JSONObject().put("text", systemPrompt)));
                req.put("systemInstruction", sysObj);
            }
            JSONArray contents = new JSONArray();
            contents.put(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", userPrompt))));
            req.put("contents", contents);
            JSONObject genCfg = new JSONObject().put("temperature", 0.0)
                    .put("responseMimeType", "application/json");
            if (maxTokens > 0) genCfg.put("maxOutputTokens", maxTokens);
            req.put("generationConfig", genCfg);
            body = req.toString().getBytes(StandardCharsets.UTF_8);
        } else {
            endpoint = u.endsWith("/chat/completions") ? u : (u + "/chat/completions");
            JSONObject req = new JSONObject();
            req.put("model", m);
            req.put("temperature", 0.0);
            if (maxTokens > 0) req.put("max_tokens", maxTokens);
            JSONArray msgs = new JSONArray();
            if (!TextUtils.isEmpty(systemPrompt)) {
                msgs.put(new JSONObject().put("role", "system").put("content", systemPrompt));
            }
            msgs.put(new JSONObject().put("role", "user").put("content", userPrompt));
            req.put("messages", msgs);
            body = req.toString().getBytes(StandardCharsets.UTF_8);
        }

        int startIdx = Math.abs(KEY_CURSOR.getAndIncrement()) % keys.size();
        Throwable lastErr = null;
        StringBuilder failSummary = new StringBuilder();
        for (int attempt = 0; attempt < keys.size(); attempt++) {
            String key = keys.get((startIdx + attempt) % keys.size());
            HttpURLConnection conn = null;
            boolean transportOk = false;
            try {
                conn = (HttpURLConnection) new URL(endpoint).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                if (isGeminiNative) {
                    conn.setRequestProperty("x-goog-api-key", key);
                } else if (isMimo) {
                    conn.setRequestProperty("api-key", key);
                } else {
                    conn.setRequestProperty("Authorization", "Bearer " + key);
                }
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }
                int code = conn.getResponseCode();
                java.io.InputStream respStream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
                StringBuilder sb = new StringBuilder();
                if (respStream != null) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(respStream, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line).append('\n');
                    }
                }
                transportOk = true;
                if (code >= 200 && code < 300) {
                    JSONObject resp = new JSONObject(sb.toString());
                    if (isGeminiNative) {
                        return resp.getJSONArray("candidates").getJSONObject(0)
                                .getJSONObject("content").getJSONArray("parts")
                                .getJSONObject(0).getString("text");
                    }
                    return resp.getJSONArray("choices").getJSONObject(0)
                            .getJSONObject("message").getString("content");
                }
                int keyNum = (startIdx + attempt) % keys.size() + 1;
                if (failSummary.length() > 0) failSummary.append(" | ");
                failSummary.append("Key#").append(keyNum).append(":HTTP ").append(code);
                lastErr = new IllegalStateException("Key#" + keyNum + " HTTP " + code + ": " + sb.toString().trim());
            } catch (Throwable t) {
                int keyNum = (startIdx + attempt) % keys.size() + 1;
                if (failSummary.length() > 0) failSummary.append(" | ");
                failSummary.append("Key#").append(keyNum).append(":").append(t.getClass().getSimpleName());
                lastErr = t;
            } finally {
                if (conn != null && !transportOk) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }
        }
        if (keys.size() > 1 && failSummary.length() > 0) {
            throw new IllegalStateException("全部 " + keys.size() + " 条 Key 均失败 [" + failSummary + "]");
        }
        throw (lastErr instanceof Exception) ? (Exception) lastErr : new RuntimeException(lastErr);
    }

    private static String resolveKeyForPresetUrl(Context ctx, String targetUrl, List<DetectedCloudLlm> cloudLlms) {
        String bucket = hostBucket(targetUrl);
        if (!TextUtils.isEmpty(bucket) && ctx != null) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String saved = CloudPrefs.getSecret(sp, KEY_BUCKET_PREFIX + bucket, "");
            if (!TextUtils.isEmpty(saved)) return saved;
        }
        if (cloudLlms != null && !TextUtils.isEmpty(bucket)) {
            for (DetectedCloudLlm d : cloudLlms) {
                if (bucket.equals(hostBucket(d.baseUrl)) && !d.apiKeys.isEmpty()) {
                    return TextUtils.join("\n", d.apiKeys);
                }
            }
        }
        return "";
    }

    public static String getActiveSourceLabel(Context ctx) {
        List<LlmPoolItem> enabled = getEnabledPool(ctx);
        if (enabled.isEmpty()) return "未配置 AI";
        if (enabled.size() == 1) {
            LlmPoolItem it = enabled.get(0);
            return it.name + " [" + it.model + " · " + it.apiKeys.size() + " Key]";
        }
        return getCurrentProviderLabel(ctx) + "（多平台轮换）";
    }

    public static final class SwitchProfile {
        public final String label;
        public final String baseUrl;
        public final String model;
        public final String apiKeysRaw;
        public final String refEngineCode;
        public final String poolId;

        SwitchProfile(String label, String baseUrl, String model, String apiKeysRaw, String refEngineCode, String poolId) {
            this.label = label;
            this.baseUrl = baseUrl;
            this.model = model;
            this.apiKeysRaw = apiKeysRaw;
            this.refEngineCode = refEngineCode;
            this.poolId = poolId;
        }
    }

    public static List<SwitchProfile> getSwitchableProfiles(Context ctx) {
        List<SwitchProfile> out = new ArrayList<>();
        if (ctx == null) return out;
        for (LlmPoolItem it : getEffectivePool(ctx)) {
            if (it.apiKeys.isEmpty()) continue;
            String tag = it.isCloudSynced() ? "引用云端: " : "独立配置: ";
            out.add(new SwitchProfile(
                    tag + it.name + " [" + it.model + " · " + it.apiKeys.size() + " Key]",
                    it.baseUrl, it.model, TextUtils.join("\n", it.apiKeys),
                    it.isCloudSynced() ? it.cloudCode : "",
                    it.id));
        }
        return out;
    }

    public static void applySwitchProfile(Context ctx, SwitchProfile p) {
        if (ctx == null || p == null) return;
        if (!TextUtils.isEmpty(p.poolId)) {
            if (p.poolId.startsWith("cloud:") && !TextUtils.isEmpty(p.refEngineCode)) {
                setCloudItemEnabled(ctx, p.refEngineCode, true);
            }
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            List<String> order = loadOrderIds(sp);
            order.remove(p.poolId);
            order.add(0, p.poolId);
            saveOrderIds(sp, order);
            syncLegacyFromPool(ctx);
            return;
        }
        save(ctx, p.baseUrl, p.apiKeysRaw, p.model);
    }

    public static String getCurrentProviderLabel(Context ctx) {
        List<LlmPoolItem> enabled = getEnabledPool(ctx);
        if (enabled.isEmpty()) return "未配置";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < enabled.size(); i++) {
            if (i > 0) sb.append(" → ");
            sb.append(enabled.get(i).name);
            if (i >= 2 && enabled.size() > 3) {
                sb.append(" 等").append(enabled.size()).append("个");
                break;
            }
        }
        return sb.toString();
    }

    public static void showQuickSwitchDialog(final Activity activity, final Runnable onChanged) {
        showAddPlatformPresetDialog(activity, onChanged);
    }

    /**
     * 在「云端引擎」页面的「文本 AI」标签页中渲染多平台轮换卡片列表。
     */
    public static void renderAiManagerList(final Activity activity, final LinearLayout container, final Runnable onRefresh) {
        if (activity == null || container == null) return;
        container.removeAllViews();
        final List<LlmPoolItem> pool = getEffectivePool(activity);
        final List<LlmPoolItem> enabled = new ArrayList<>();
        for (LlmPoolItem it : pool) {
            if (it.enabled && !it.apiKeys.isEmpty() && !TextUtils.isEmpty(it.baseUrl)) enabled.add(it);
        }

        // 顶部轮换总览卡
        LinearLayout summaryCard = CloudThemeHelper.createCard(activity);
        summaryCard.addView(CloudThemeHelper.createSectionTitle(activity, "多平台自动轮换链路"));
        TextView tvChain = new TextView(activity);
        tvChain.setTextSize(13f);
        tvChain.setTextColor(enabled.isEmpty() ? CloudThemeHelper.onErrorContainer(activity) : CloudThemeHelper.primary(activity));
        if (enabled.isEmpty()) {
            tvChain.setText("当前未启用任何分析平台，请开启下方云端平台或点击右下角「+ 添加平台」。");
        } else {
            StringBuilder chain = new StringBuilder();
            for (int i = 0; i < enabled.size(); i++) {
                if (i > 0) chain.append("  →  ");
                LlmPoolItem it = enabled.get(i);
                chain.append(i + 1).append(". ").append(it.name).append(" (").append(it.apiKeys.size()).append(" Key)");
            }
            tvChain.setText(chain.toString());
        }
        tvChain.setPadding(0, 0, 0, CloudThemeHelper.dp(activity, 8));
        summaryCard.addView(tvChain);

        TextView tvSub = new TextView(activity);
        tvSub.setTextSize(11.5f);
        tvSub.setTextColor(CloudThemeHelper.textSecondary(activity));
        tvSub.setText("单平台内多 Key 轮换；当前平台全部失败/429 后自动切入下一个启用平台。人物分析、多音字、滑窗归因共用此池。");
        tvSub.setPadding(0, 0, 0, CloudThemeHelper.dp(activity, 10));
        summaryCard.addView(tvSub);

        Button btnTestAll = CloudThemeHelper.createPillButton(activity, "一键测试全部启用平台", false);
        btnTestAll.setOnClickListener(v -> {
            if (enabled.isEmpty()) {
                Toast.makeText(activity, "请先启用至少一个平台", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(activity, "正在测试 " + enabled.size() + " 个启用平台…", Toast.LENGTH_SHORT).show();
            SynthesisLimiter.runBackground(() -> {
                StringBuilder report = new StringBuilder();
                int okPlat = 0;
                for (LlmPoolItem it : enabled) {
                    int kOk = 0;
                    String lastFail = "";
                    for (int k = 0; k < it.apiKeys.size(); k++) {
                        try {
                            chatCompletionDirect(it.baseUrl, Collections.singletonList(it.apiKeys.get(k)),
                                    it.model, "Reply OK only.", "ping", 16);
                            kOk++;
                        } catch (Throwable e) {
                            String em = e.getMessage() != null ? e.getMessage().replace('\n', ' ').trim() : e.getClass().getSimpleName();
                            if (em.length() > 40) em = em.substring(0, 40) + "…";
                            lastFail = em;
                        }
                    }
                    String status = kOk > 0
                            ? ("可用 " + kOk + "/" + it.apiKeys.size() + " Key")
                            : ("失败:" + lastFail);
                    LAST_PLATFORM_STATUS.put(it.id, status);
                    if (kOk > 0) okPlat++;
                    report.append("• ").append(it.name).append(": ").append(status).append("\n");
                }
                final String finalRep = report.toString().trim();
                final int fOk = okPlat;
                CloudThemeHelper.safeRunOnUi(activity, () -> {
                    new AlertDialog.Builder(activity)
                            .setTitle("全部测试完成（可用 " + fOk + "/" + enabled.size() + "）")
                            .setMessage(finalRep)
                            .setPositiveButton("确定", null)
                            .show();
                    if (onRefresh != null) onRefresh.run();
                });
            });
        });
        summaryCard.addView(btnTestAll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        container.addView(summaryCard);

        // 平台卡片列表
        for (int i = 0; i < pool.size(); i++) {
            final LlmPoolItem item = pool.get(i);
            final boolean isFirst = (i == 0);
            final boolean isLast = (i == pool.size() - 1);

            LinearLayout card = CloudThemeHelper.createCard(activity);

            // 第一行：标题 + 来源徽标 + 启用开关
            LinearLayout headRow = new LinearLayout(activity);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout titleCol = new LinearLayout(activity);
            titleCol.setOrientation(LinearLayout.VERTICAL);

            TextView tvTitle = new TextView(activity);
            tvTitle.setText((i + 1) + ". " + item.name);
            tvTitle.setTextSize(15f);
            tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tvTitle.setTextColor(CloudThemeHelper.textPrimary(activity));
            titleCol.addView(tvTitle);

            String tag = item.isCloudSynced() ? "引用云端引擎" : "独立配置";
            String status = LAST_PLATFORM_STATUS.get(item.id);
            String meta = tag + " · " + item.model + " · " + item.apiKeys.size() + " Key";
            if (!TextUtils.isEmpty(status)) meta += " · " + status;
            TextView tvMeta = new TextView(activity);
            tvMeta.setText(meta);
            tvMeta.setTextSize(12f);
            tvMeta.setTextColor(CloudThemeHelper.textSecondary(activity));
            tvMeta.setPadding(0, CloudThemeHelper.dp(activity, 2), 0, 0);
            titleCol.addView(tvMeta);

            headRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Switch sw = new Switch(activity);
            sw.setChecked(item.enabled);
            sw.setOnCheckedChangeListener((btn, checked) -> {
                if (item.isCloudSynced()) {
                    setCloudItemEnabled(activity, item.cloudCode, checked);
                } else {
                    item.enabled = checked;
                    upsertCustomItem(activity, item);
                }
                if (onRefresh != null) onRefresh.run();
            });
            headRow.addView(sw);
            card.addView(headRow);

            // 第二行：操作按钮（上移 / 下移 / 测试 / 编辑或改模型 / 删除）
            LinearLayout actRow = new LinearLayout(activity);
            actRow.setOrientation(LinearLayout.HORIZONTAL);
            actRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            actLp.topMargin = CloudThemeHelper.dp(activity, 10);

            actRow.addView(makeSmallActionBtn(activity, "↑", !isFirst, () -> {
                movePoolItem(activity, item.id, -1);
                if (onRefresh != null) onRefresh.run();
            }));
            actRow.addView(makeSmallActionBtn(activity, "↓", !isLast, () -> {
                movePoolItem(activity, item.id, 1);
                if (onRefresh != null) onRefresh.run();
            }));
            actRow.addView(makeSmallActionBtn(activity, "测试", true, () -> testSinglePlatformWithDialog(activity, item, onRefresh)));
            if (item.isCloudSynced()) {
                actRow.addView(makeSmallActionBtn(activity, "改模型", true, () -> showCloudModelDialog(activity, item, onRefresh)));
            } else {
                actRow.addView(makeSmallActionBtn(activity, "编辑", true, () -> showStandalonePlatformEditor(activity, item, onRefresh)));
                actRow.addView(makeSmallActionBtn(activity, "删除", true, () -> {
                    new AlertDialog.Builder(activity)
                            .setTitle("删除平台")
                            .setMessage("确定移除「" + item.name + "」？")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除", (d, w) -> {
                                deleteCustomItem(activity, item.id);
                                if (onRefresh != null) onRefresh.run();
                            })
                            .show();
                }));
            }
            card.addView(actRow, actLp);
            container.addView(card);
        }

        if (pool.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText("暂无分析平台，点击右下角「+ 添加平台」即可一键配置。");
            empty.setTextSize(13f);
            empty.setGravity(Gravity.CENTER);
            empty.setTextColor(CloudThemeHelper.textSecondary(activity));
            empty.setPadding(CloudThemeHelper.dp(activity, 16), CloudThemeHelper.dp(activity, 32),
                    CloudThemeHelper.dp(activity, 16), CloudThemeHelper.dp(activity, 32));
            container.addView(empty);
        }
    }

    private static TextView makeSmallActionBtn(Activity activity, String label, boolean enabled, final Runnable onClick) {
        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextSize(12f);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(enabled ? CloudThemeHelper.primary(activity) : CloudThemeHelper.textSecondary(activity));
        tv.setAlpha(enabled ? 1f : 0.45f);
        tv.setPadding(CloudThemeHelper.dp(activity, 12), CloudThemeHelper.dp(activity, 6),
                CloudThemeHelper.dp(activity, 12), CloudThemeHelper.dp(activity, 6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CloudThemeHelper.cardHigh(activity));
        bg.setCornerRadius(CloudThemeHelper.dp(activity, 10));
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = CloudThemeHelper.dp(activity, 8);
        tv.setLayoutParams(lp);
        if (enabled) {
            tv.setOnClickListener(v -> {
                if (onClick != null) onClick.run();
            });
        }
        return tv;
    }

    private static void testSinglePlatformWithDialog(final Activity activity, final LlmPoolItem item, final Runnable onDone) {
        if (item.apiKeys.isEmpty()) {
            Toast.makeText(activity, "该平台没有可用 API Key", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(activity, "正在逐条检测 " + item.name + "（" + item.apiKeys.size() + " Key）…", Toast.LENGTH_SHORT).show();
        SynthesisLimiter.runBackground(() -> {
            int ok = 0;
            StringBuilder report = new StringBuilder();
            for (int i = 0; i < item.apiKeys.size(); i++) {
                long t0 = System.currentTimeMillis();
                try {
                    chatCompletionDirect(item.baseUrl, Collections.singletonList(item.apiKeys.get(i)),
                            item.model, "Reply OK only.", "ping", 16);
                    long ms = System.currentTimeMillis() - t0;
                    ok++;
                    report.append("• Key#").append(i + 1).append(": 可用 (").append(ms).append("ms)\n");
                } catch (Throwable e) {
                    String em = e.getMessage() != null ? e.getMessage().replace('\n', ' ').trim() : e.getClass().getSimpleName();
                    if (em.length() > 60) em = em.substring(0, 60) + "…";
                    report.append("• Key#").append(i + 1).append(": 失败 — ").append(em).append("\n");
                }
            }
            LAST_PLATFORM_STATUS.put(item.id, ok > 0 ? ("可用 " + ok + "/" + item.apiKeys.size() + " Key") : "全部失败");
            final int fOk = ok;
            final String msg = report.toString().trim();
            CloudThemeHelper.safeRunOnUi(activity, () -> {
                new AlertDialog.Builder(activity)
                        .setTitle(item.name + " · 检测完成（" + fOk + "/" + item.apiKeys.size() + " 可用）")
                        .setMessage(msg)
                        .setPositiveButton("确定", null)
                        .show();
                if (onDone != null) onDone.run();
            });
        });
    }

    private static void showCloudModelDialog(final Activity activity, final LlmPoolItem item, final Runnable onSaved) {
        final EditText etModel = CloudThemeHelper.createInput(activity, "模型名称", item.model, 1);
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, item.name + " · 修改分析模型", null);
        outer.addView(etModel);
        TextView tip = new TextView(activity);
        tip.setText("Key 直接同步自同名云端 TTS 引擎，无需重复填写。");
        tip.setTextSize(12f);
        tip.setTextColor(CloudThemeHelper.textSecondary(activity));
        tip.setPadding(0, CloudThemeHelper.dp(activity, 6), 0, CloudThemeHelper.dp(activity, 10));
        outer.addView(tip);

        Button btnSave = CloudThemeHelper.createPillButton(activity, "保存模型", true);
        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        btnSave.setOnClickListener(v -> {
            setCloudItemModel(activity, item.cloudCode, etModel.getText().toString().trim());
            CloudThemeHelper.safeDismissDialog(dialog);
            if (onSaved != null) onSaved.run();
        });
        outer.addView(btnSave);
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    /**
     * 「+ 添加平台」预设选择器：自动填好 Base URL 与推荐模型。
     */
    public static void showAddPlatformPresetDialog(final Activity activity, final Runnable onSaved) {
        if (activity == null) return;

        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "添加文本分析平台", null);

        TextView subtitle = new TextView(activity);
        subtitle.setText("点任意一行即可添加，接口地址与推荐模型已自动填好");
        subtitle.setTextSize(12.5f);
        subtitle.setTextColor(CloudThemeHelper.textSecondary(activity));
        subtitle.setPadding(0, 0, 0, CloudThemeHelper.dp(activity, 10));
        outer.addView(subtitle);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        final ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        for (int i = 0; i < PRESETS.length; i++) {
            final String[] p = PRESETS[i];
            body.addView(createPresetRow(activity, p[0], p[1], p[3], false, v -> {
                String matched = resolveKeyForPresetUrl(activity, p[2], detectCloudLlmEngines());
                LlmPoolItem draft = new LlmPoolItem(
                        "custom_" + UUID.randomUUID().toString().substring(0, 8),
                        null, p[0], p[2], p[1], splitKeys(matched), true);
                CloudThemeHelper.safeDismissDialog(dialog);
                showStandalonePlatformEditor(activity, draft, onSaved);
            }));
        }

        body.addView(createPresetRow(activity, "自定义平台", "OpenAI 兼容接口",
                "手动填写 Base URL 与模型，适配任意中转站", true, v -> {
                    LlmPoolItem draft = new LlmPoolItem(
                            "custom_" + UUID.randomUUID().toString().substring(0, 8),
                            null, "自定义平台", "", "", new ArrayList<String>(), true);
                    CloudThemeHelper.safeDismissDialog(dialog);
                    showStandalonePlatformEditor(activity, draft, onSaved);
                }));

        int maxH = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.58f);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        Button cancel = CloudThemeHelper.createPillButton(activity, "取消", false);
        cancel.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cancelLp.topMargin = CloudThemeHelper.dp(activity, 12);
        outer.addView(cancel, cancelLp);

        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    /**
     * 预设行：左「平台名 / 模型」右「＋ 添加」，整行可点且带涟漪反馈，说明文字做成一枚浅色胶囊标签。
     */
    private static View createPresetRow(final Context ctx, String name, String model, String desc,
                                        boolean outlined, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int hp = CloudThemeHelper.dp(ctx, 12);
        int vp = CloudThemeHelper.dp(ctx, 11);
        row.setPadding(hp, vp, hp, vp);
        row.setClickable(true);
        row.setFocusable(true);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CloudThemeHelper.card(ctx));
        bg.setCornerRadius(CloudThemeHelper.dp(ctx, 14));
        bg.setStroke(CloudThemeHelper.dp(ctx, 1),
                outlined ? CloudThemeHelper.primary(ctx) : CloudThemeHelper.divider(ctx));

        GradientDrawable mask = new GradientDrawable();
        mask.setColor(android.graphics.Color.WHITE);
        mask.setCornerRadius(CloudThemeHelper.dp(ctx, 14));
        row.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(
                        (CloudThemeHelper.primary(ctx) & 0x00FFFFFF) | 0x33000000),
                bg, mask));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView tvName = new TextView(ctx);
        tvName.setText(name);
        tvName.setTextSize(15f);
        tvName.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tvName.setTextColor(CloudThemeHelper.textPrimary(ctx));
        texts.addView(tvName);

        TextView tvModel = new TextView(ctx);
        tvModel.setText(model);
        tvModel.setTextSize(11.5f);
        tvModel.setTextColor(CloudThemeHelper.textSecondary(ctx));
        tvModel.setPadding(0, CloudThemeHelper.dp(ctx, 1), 0, 0);
        texts.addView(tvModel);

        if (!TextUtils.isEmpty(desc)) {
            TextView tvTag = new TextView(ctx);
            tvTag.setText(desc);
            tvTag.setTextSize(11f);
            tvTag.setTextColor(CloudThemeHelper.onPrimaryContainer(ctx));
            GradientDrawable tagBg = new GradientDrawable();
            tagBg.setColor(CloudThemeHelper.primaryContainer(ctx));
            tagBg.setCornerRadius(CloudThemeHelper.dp(ctx, 8));
            tvTag.setBackground(tagBg);
            int tx = CloudThemeHelper.dp(ctx, 7);
            int ty = CloudThemeHelper.dp(ctx, 3);
            tvTag.setPadding(tx, ty, tx, ty);
            LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tagLp.topMargin = CloudThemeHelper.dp(ctx, 6);
            tvTag.setLayoutParams(tagLp);
            texts.addView(tvTag);
        }

        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView action = new TextView(ctx);
        action.setText("＋ 添加");
        action.setTextSize(12.5f);
        action.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        action.setTextColor(CloudThemeHelper.onPrimary(ctx));
        GradientDrawable actBg = new GradientDrawable();
        actBg.setColor(CloudThemeHelper.primary(ctx));
        actBg.setCornerRadius(CloudThemeHelper.dp(ctx, 15));
        action.setBackground(actBg);
        int ax = CloudThemeHelper.dp(ctx, 10);
        int ay = CloudThemeHelper.dp(ctx, 5);
        action.setPadding(ax, ay, ax, ay);
        row.addView(action);

        row.setOnClickListener(onClick);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = CloudThemeHelper.dp(ctx, 9);
        row.setLayoutParams(lp);
        return row;
    }

    /**
     * 独立平台逐条多 Key 编辑器（同云端引擎交互：+ 添加备用 Key / 单条删除 / 显示隐藏 / Base URL 自动填好并默认折叠）。
     */
    public static void showStandalonePlatformEditor(final Activity activity, final LlmPoolItem existing, final Runnable onSaved) {
        if (activity == null || existing == null) return;
        Button testBtn = CloudThemeHelper.createPillButton(activity, "连接测试", false);
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "配置 " + existing.name, testBtn);

        ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        // 编辑区限高：输入法弹出时窗口可收缩（createMd3Dialog 设了 ADJUST_RESIZE），不会把 Key 输入框顶到屏幕外
        int editMaxH = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.5f);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, editMaxH));

        // 卡片 1：逐条多 Key 管理
        LinearLayout keyCard = CloudThemeHelper.createCard(activity);
        keyCard.addView(CloudThemeHelper.createSectionTitle(activity, "API Key（支持多 Key 额度耗尽自动轮换）"));

        final LinearLayout keyRowsContainer = new LinearLayout(activity);
        keyRowsContainer.setOrientation(LinearLayout.VERTICAL);
        keyCard.addView(keyRowsContainer);

        final List<EditText> keyInputs = new ArrayList<>();
        final boolean[] showPlain = {false};

        if (existing.apiKeys == null || existing.apiKeys.isEmpty()) {
            addStandaloneKeyRow(activity, keyRowsContainer, keyInputs, showPlain, "");
        } else {
            for (String k : existing.apiKeys) {
                addStandaloneKeyRow(activity, keyRowsContainer, keyInputs, showPlain, k);
            }
        }
        final Runnable[] addRowHolder = new Runnable[1];
        addRowHolder[0] = () -> addStandaloneKeyRow(activity, keyRowsContainer, keyInputs, showPlain, "");

        LinearLayout keyToolsRow = new LinearLayout(activity);
        keyToolsRow.setOrientation(LinearLayout.HORIZONTAL);
        keyToolsRow.setGravity(Gravity.CENTER_VERTICAL);
        keyToolsRow.setPadding(0, CloudThemeHelper.dp(activity, 4), 0, 0);

        final TextView tvTogglePlain = new TextView(activity);
        tvTogglePlain.setText("显示密钥");
        tvTogglePlain.setTextSize(12.5f);
        tvTogglePlain.setTextColor(CloudThemeHelper.primary(activity));
        tvTogglePlain.setOnClickListener(v -> {
            showPlain[0] = !showPlain[0];
            tvTogglePlain.setText(showPlain[0] ? "隐藏密钥" : "显示密钥");
            for (EditText et : keyInputs) {
                int sel = et.getSelectionEnd();
                et.setInputType(showPlain[0]
                        ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                        : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
                if (sel >= 0 && sel <= et.getText().length()) et.setSelection(sel);
            }
        });
        keyToolsRow.addView(tvTogglePlain, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvAddKey = new TextView(activity);
        tvAddKey.setText("+ 添加备用 Key");
        tvAddKey.setTextSize(12.5f);
        tvAddKey.setTextColor(CloudThemeHelper.primary(activity));
        tvAddKey.setOnClickListener(v -> addRowHolder[0].run());
        keyToolsRow.addView(tvAddKey);
        keyCard.addView(keyToolsRow);
        body.addView(keyCard);

        // 卡片 2：模型与自动填充的接口地址（默认折叠 Base URL）
        LinearLayout modelCard = CloudThemeHelper.createCard(activity);
        modelCard.addView(CloudThemeHelper.createSectionTitle(activity, "名称与模型"));
        final EditText etName = CloudThemeHelper.createInput(activity, "平台显示名称", existing.name, 1);
        final EditText etModel = CloudThemeHelper.createInput(activity, "模型名称", existing.model, 1);
        modelCard.addView(etName);
        modelCard.addView(etModel);

        final boolean urlInitiallyOpen = TextUtils.isEmpty(existing.baseUrl);
        final TextView tvAdvToggle = new TextView(activity);
        tvAdvToggle.setText(urlInitiallyOpen ? "高级：自定义接口地址 ▾" : "高级：自定义接口地址（已自动填好） ▸");
        tvAdvToggle.setTextSize(12f);
        tvAdvToggle.setTextColor(CloudThemeHelper.textSecondary(activity));
        tvAdvToggle.setPadding(0, CloudThemeHelper.dp(activity, 8), 0, CloudThemeHelper.dp(activity, 4));
        modelCard.addView(tvAdvToggle);

        final EditText etUrl = CloudThemeHelper.createInput(activity, "API Base URL (如 https://api.groq.com/openai/v1)", existing.baseUrl, 1);
        etUrl.setVisibility(urlInitiallyOpen ? View.VISIBLE : View.GONE);
        tvAdvToggle.setOnClickListener(v -> {
            boolean show = etUrl.getVisibility() != View.VISIBLE;
            etUrl.setVisibility(show ? View.VISIBLE : View.GONE);
            tvAdvToggle.setText(show ? "高级：自定义接口地址 ▾" : "高级：自定义接口地址（已自动填好） ▸");
        });
        modelCard.addView(etUrl);

        final TextView tvStatus = new TextView(activity);
        tvStatus.setTextSize(12f);
        tvStatus.setTextColor(CloudThemeHelper.textSecondary(activity));
        tvStatus.setPadding(0, CloudThemeHelper.dp(activity, 6), 0, 0);
        tvStatus.setText("点击右上角「连接测试」将逐条检测所有已填 Key。");
        modelCard.addView(tvStatus);
        body.addView(modelCard);

        // 底部按钮
        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = CloudThemeHelper.dp(activity, 6);

        Button btnCancel = CloudThemeHelper.createPillButton(activity, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = CloudThemeHelper.dp(activity, 8);
        btnRow.addView(btnCancel, cLp);

        Button btnSave = CloudThemeHelper.createPillButton(activity, "保存平台", true);
        btnRow.addView(btnSave, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        outer.addView(btnRow, brLp);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        testBtn.setOnClickListener(v -> {
            final String tmpUrl = etUrl.getText().toString().trim();
            final String tmpModel = etModel.getText().toString().trim();
            final List<String> tmpKeys = new ArrayList<>();
            for (EditText et : keyInputs) {
                String val = et.getText().toString().trim();
                if (!val.isEmpty()) tmpKeys.add(val);
            }
            if (tmpKeys.isEmpty()) {
                tvStatus.setTextColor(CloudThemeHelper.onErrorContainer(activity));
                tvStatus.setText("请先填写至少一条 API Key 再测试");
                return;
            }
            if (TextUtils.isEmpty(tmpUrl)) {
                etUrl.setVisibility(View.VISIBLE);
                tvStatus.setTextColor(CloudThemeHelper.onErrorContainer(activity));
                tvStatus.setText("请填写 API Base URL");
                return;
            }
            tvStatus.setTextColor(CloudThemeHelper.primary(activity));
            tvStatus.setText("正在逐条检测 " + tmpKeys.size() + " 条 Key…");
            SynthesisLimiter.runBackground(() -> {
                int okCount = 0;
                StringBuilder report = new StringBuilder();
                for (int i = 0; i < tmpKeys.size(); i++) {
                    long kt0 = System.currentTimeMillis();
                    try {
                        chatCompletionDirect(tmpUrl, Collections.singletonList(tmpKeys.get(i)),
                                tmpModel, "Reply OK only.", "ping", 16);
                        long ms = System.currentTimeMillis() - kt0;
                        okCount++;
                        report.append("\n• Key#").append(i + 1).append(": 可用 (").append(ms).append("ms)");
                    } catch (Throwable e) {
                        String em = e.getMessage() != null ? e.getMessage().replace('\n', ' ').trim() : e.getClass().getSimpleName();
                        if (em.length() > 60) em = em.substring(0, 60) + "…";
                        report.append("\n• Key#").append(i + 1).append(": 失败 — ").append(em);
                    }
                }
                final int fOk = okCount;
                final String finalMsg = "检测完成：可用 " + fOk + " / 失败 " + (tmpKeys.size() - fOk) + report;
                CloudThemeHelper.safeRunOnUi(activity, () -> {
                    tvStatus.setTextColor(fOk > 0 ? CloudThemeHelper.primary(activity) : CloudThemeHelper.onErrorContainer(activity));
                    tvStatus.setText(finalMsg);
                });
            });
        });
        btnCancel.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        btnSave.setOnClickListener(v -> {
            List<String> keys = new ArrayList<>();
            for (EditText et : keyInputs) {
                String val = et.getText().toString().trim();
                if (!val.isEmpty()) keys.add(val);
            }
            String u = etUrl.getText().toString().trim();
            while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
            if (TextUtils.isEmpty(u)) {
                etUrl.setVisibility(View.VISIBLE);
                Toast.makeText(activity, "请填写 API Base URL", Toast.LENGTH_SHORT).show();
                return;
            }
            if (keys.isEmpty()) {
                Toast.makeText(activity, "请填写至少一条 API Key", Toast.LENGTH_SHORT).show();
                return;
            }
            existing.name = TextUtils.isEmpty(etName.getText().toString().trim()) ? inferNameFromUrl(u) : etName.getText().toString().trim();
            existing.model = etModel.getText().toString().trim();
            existing.baseUrl = u;
            existing.apiKeys = keys;
            upsertCustomItem(activity, existing);
            Toast.makeText(activity, "已保存 " + existing.name + "（" + keys.size() + " 条 Key）", Toast.LENGTH_SHORT).show();
            CloudThemeHelper.safeDismissDialog(dialog);
            if (onSaved != null) onSaved.run();
        });
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    private static void addStandaloneKeyRow(final Activity activity, final LinearLayout container,
                                            final List<EditText> keyInputs, final boolean[] showPlain,
                                            final String initialVal) {
        final LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.bottomMargin = CloudThemeHelper.dp(activity, 6);

        final EditText et = CloudThemeHelper.createInput(activity, "填写 API Key", initialVal == null ? "" : initialVal, 1);
        et.setInputType(showPlain[0]
                ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
        keyInputs.add(et);
        row.addView(et, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView delBtn = new TextView(activity);
        delBtn.setText("×");
        delBtn.setTextSize(18f);
        delBtn.setGravity(Gravity.CENTER);
        delBtn.setTextColor(CloudThemeHelper.onErrorContainer(activity));
        delBtn.setPadding(CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 4),
                CloudThemeHelper.dp(activity, 6), CloudThemeHelper.dp(activity, 4));
        delBtn.setOnClickListener(v -> {
            if (keyInputs.size() <= 1) {
                et.setText("");
                return;
            }
            keyInputs.remove(et);
            container.removeView(row);
        });
        row.addView(delBtn);
        container.addView(row, rLp);
    }

    /**
     * 兼容旧入口（软件设置 / 角色分析页等调用）：直接展示当前多平台轮换管理弹窗。
     */
    public static void showConfigDialog(final Activity activity, final Runnable onSaved) {
        if (activity == null) return;
        Button addBtn = CloudThemeHelper.createPillButton(activity, "+ 添加平台", true);
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "文本分析 AI（多平台轮换）", addBtn);

        ScrollView sv = new ScrollView(activity);
        final LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        final Runnable[] refreshRef = new Runnable[1];
        refreshRef[0] = () -> renderAiManagerList(activity, body, () -> {
            refreshRef[0].run();
            if (onSaved != null) onSaved.run();
        });
        refreshRef[0].run();

        addBtn.setOnClickListener(v -> showAddPlatformPresetDialog(activity, () -> {
            refreshRef[0].run();
            if (onSaved != null) onSaved.run();
        }));

        Button closeBtn = CloudThemeHelper.createPillButton(activity, "完成", false);
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clLp.topMargin = CloudThemeHelper.dp(activity, 8);
        closeBtn.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        outer.addView(closeBtn, clLp);

        CloudThemeHelper.safeShowDialog(activity, dialog);
    }
}
