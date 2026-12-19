package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;
import org.nobody.multitts.tts.engine.Engine;

/**
 * 三方共用 AI 服务配置（云端引擎 + AI 多音字词库 + AI 书籍人物分析）：
 * 1. 支持直接「引用」已配云端引擎（自动同步其全部多 Key 列表并轮换，保存时不丢失引用关系）
 * 2. 按服务商域名分桶记忆独立 Key，切换预设自动回填或清空，绝不串 Key
 * 3. 测试连接使用临时表单参数，不提前覆写已保存配置
 * 4. 原生兼容 Google Gemini AQ. Key（x-goog-api-key + :generateContent）
 */
public final class AiConfigHelper {

    public static final String PREFS_NAME = "cloud_tts_prefs";
    public static final String KEY_BASE_URL = "ai_shared_base_url";
    public static final String KEY_API_KEY = "ai_shared_api_key";
    public static final String KEY_MODEL = "ai_shared_model";
    public static final String KEY_REF_ENGINE_CODE = "ai_ref_engine_code";
    private static final String KEY_BUCKET_PREFIX = "ai_key_bucket_";

    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com/v1";
    private static final String DEFAULT_MODEL = "deepseek-chat";
    private static final AtomicInteger KEY_CURSOR = new AtomicInteger(0);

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

    private AiConfigHelper() {}

    private static String hostBucket(String url) {
        if (TextUtils.isEmpty(url)) return "";
        try {
            String host = new URL(url.trim()).getHost();
            return host == null ? "" : host.toLowerCase();
        } catch (Throwable t) {
            String s = url.trim().toLowerCase();
            if (s.contains("googleapis.com")) return "generativelanguage.googleapis.com";
            if (s.contains("bigmodel.cn")) return "open.bigmodel.cn";
            if (s.contains("deepseek.com")) return "api.deepseek.com";
            if (s.contains("aliyuncs.com")) return "dashscope.aliyuncs.com";
            if (s.contains("siliconflow.cn")) return "api.siliconflow.cn";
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

    public static String getActiveSourceLabel(Context ctx) {
        DetectedCloudLlm ref = findReferencedEngine(ctx);
        if (ref != null) {
            return "引用引擎: " + ref.label + " [" + getModel(ctx) + "]";
        }
        List<String> manual = splitKeys(getManualRawKey(ctx));
        if (!manual.isEmpty()) {
            return "独立配置 (" + getModel(ctx) + " · " + manual.size() + " Key 轮换)";
        }
        List<DetectedCloudLlm> detected = detectCloudLlmEngines();
        if (!detected.isEmpty()) {
            return "自动复用引擎: " + detected.get(0).label;
        }
        return "";
    }

    public static String getBaseUrl(Context ctx) {
        DetectedCloudLlm ref = findReferencedEngine(ctx);
        if (ref != null) return ref.baseUrl;
        if (ctx != null) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String v = sp.getString(KEY_BASE_URL, "");
            if (!TextUtils.isEmpty(v)) return v.trim();
            if (!TextUtils.isEmpty(getManualRawKey(ctx))) return DEFAULT_BASE_URL;
        }
        List<DetectedCloudLlm> detected = detectCloudLlmEngines();
        if (!detected.isEmpty()) return detected.get(0).baseUrl;
        return DEFAULT_BASE_URL;
    }

    public static List<String> getApiKeyList(Context ctx) {
        DetectedCloudLlm ref = findReferencedEngine(ctx);
        if (ref != null && !ref.apiKeys.isEmpty()) return ref.apiKeys;
        List<String> manual = splitKeys(getManualRawKey(ctx));
        if (!manual.isEmpty()) return manual;
        List<DetectedCloudLlm> detected = detectCloudLlmEngines();
        if (!detected.isEmpty()) return detected.get(0).apiKeys;
        return new ArrayList<>();
    }

    public static String getApiKey(Context ctx) {
        List<String> list = getApiKeyList(ctx);
        return list.isEmpty() ? "" : TextUtils.join("\n", list);
    }

    public static String getModel(Context ctx) {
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
        return !getApiKeyList(ctx).isEmpty() && !TextUtils.isEmpty(getBaseUrl(ctx));
    }

    public static void setReferencedEngine(Context ctx, DetectedCloudLlm item) {
        if (ctx == null || item == null) return;
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_REF_ENGINE_CODE, item.engineCode)
                .putString(KEY_BASE_URL, item.baseUrl)
                .putString(KEY_MODEL, item.model)
                .apply();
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

        // 若当前仍与已绑定的云端引擎一致，保留动态引用关系不降级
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

    public static String chatCompletion(Context ctx, String systemPrompt, String userPrompt, int maxTokens) throws Exception {
        return chatCompletionDirect(getBaseUrl(ctx), getApiKeyList(ctx), getModel(ctx), systemPrompt, userPrompt, maxTokens);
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
            if (!TextUtils.isEmpty(saved)) return saved.trim();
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


    public static final class SwitchProfile {
        public final String label;
        public final String baseUrl;
        public final String model;
        public final String apiKeysRaw;
        public final String refEngineCode;
        SwitchProfile(String label, String baseUrl, String model, String apiKeysRaw, String refEngineCode) {
            this.label = label;
            this.baseUrl = baseUrl;
            this.model = model;
            this.apiKeysRaw = apiKeysRaw;
            this.refEngineCode = refEngineCode;
        }
    }

    public static List<SwitchProfile> getSwitchableProfiles(Context ctx) {
        List<SwitchProfile> out = new ArrayList<>();
        if (ctx == null) return out;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        java.util.Set<String> seenKeys = new java.util.LinkedHashSet<>();

        String[][] presets = {
                {"智谱 AI (glm-4.7-flash)", "https://open.bigmodel.cn/api/paas/v4", "glm-4.7-flash"},
                {"Google Gemini (gemini-3.5-flash-lite)", "https://generativelanguage.googleapis.com/v1beta", "gemini-3.5-flash-lite"},
                {"DeepSeek (deepseek-chat)", "https://api.deepseek.com/v1", "deepseek-chat"},
                {"通义千问 (qwen-turbo)", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-turbo"},
                {"硅基流动 (Qwen2.5-7B)", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct"}
        };
        for (String[] p : presets) {
            String bucket = hostBucket(p[1]);
            String savedKey = CloudPrefs.getSecret(sp, KEY_BUCKET_PREFIX + bucket, "");
            if (!TextUtils.isEmpty(savedKey)) {
                out.add(new SwitchProfile(p[0] + " · 已存独立 Key", p[1], p[2], savedKey, ""));
                seenKeys.add(bucket);
            }
        }
        for (DetectedCloudLlm d : detectCloudLlmEngines()) {
            String tag = d.baseUrl + "|" + d.engineCode;
            if (!seenKeys.contains(tag)) {
                out.add(new SwitchProfile("引用云端: " + d.label + " [" + d.model + "]", d.baseUrl, d.model, TextUtils.join("\n", d.apiKeys), d.engineCode));
                seenKeys.add(tag);
            }
        }
        return out;
    }

    public static void applySwitchProfile(Context ctx, SwitchProfile p) {
        if (ctx == null || p == null) return;
        if (!TextUtils.isEmpty(p.refEngineCode)) {
            for (DetectedCloudLlm d : detectCloudLlmEngines()) {
                if (p.refEngineCode.equals(d.engineCode)) {
                    setReferencedEngine(ctx, d);
                    return;
                }
            }
        }
        save(ctx, p.baseUrl, p.apiKeysRaw, p.model);
    }

    public static void showConfigDialog(final Activity activity, final Runnable onSaved) {
        if (activity == null || activity.isFinishing()) return;

        Button testBtn = CloudThemeHelper.createPillButton(activity, "测试连接", false);
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "AI 模型与服务配置", testBtn);

        ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 卡片 1：快速绑定（引用云端引擎 / 预设服务商）
        LinearLayout quickCard = CloudThemeHelper.createCard(activity);
        quickCard.addView(CloudThemeHelper.createSectionTitle(activity, "1. 一键绑定（人物分析 / 多音字 / 云端三方共用）"));

        TextView tip = new TextView(activity);
        tip.setText("支持直接引用已配云端引擎（同步全部多 Key 自动轮换），或选用常用预设：");
        tip.setTextSize(12.5f);
        tip.setTextColor(CloudThemeHelper.textSecondary(activity));
        tip.setPadding(0, 0, 0, CloudThemeHelper.dp(activity, 8));
        quickCard.addView(tip);

        final EditText etUrl = CloudThemeHelper.createInput(activity, "API Base URL (如 https://api.deepseek.com/v1)", getBaseUrl(activity), 1);
        final EditText etModel = CloudThemeHelper.createInput(activity, "模型名称 (如 glm-4.7-flash / gemini-3.5-flash-lite)", getModel(activity), 1);
        final EditText etKey = CloudThemeHelper.createInput(activity, "API Key（支持每行一个 Key 自动轮换）", getApiKey(activity), 2);
        etKey.setMaxLines(4);

        final List<DetectedCloudLlm> cloudLlms = detectCloudLlmEngines();
        if (!cloudLlms.isEmpty()) {
            Button refCloudBtn = CloudThemeHelper.createPillButton(
                    activity, "引用已配云端引擎（" + cloudLlms.size() + " 个，自动多 Key 轮换）", false);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = CloudThemeHelper.dp(activity, 8);
            refCloudBtn.setOnClickListener(v -> {
                String[] labels = new String[cloudLlms.size()];
                for (int i = 0; i < cloudLlms.size(); i++) labels[i] = cloudLlms.get(i).label;
                new AlertDialog.Builder(activity)
                        .setTitle("选择要引用的云端引擎")
                        .setItems(labels, (d, idxItem) -> {
                            DetectedCloudLlm item = cloudLlms.get(idxItem);
                            setReferencedEngine(activity, item);
                            etUrl.setText(item.baseUrl);
                            etModel.setText(item.model);
                            etKey.setText(TextUtils.join("\n", item.apiKeys));
                            Toast.makeText(activity, "已绑定引用: " + item.label, Toast.LENGTH_SHORT).show();
                        })
                        .show();
            });
            quickCard.addView(refCloudBtn, rLp);
        }

        Button presetBtn = CloudThemeHelper.createPillButton(activity, "选择常用服务商预设（含免费模型）", false);
        presetBtn.setOnClickListener(v -> {
            final String[] names = {
                    "智谱 AI · glm-4.7-flash【完全免费 · 200K 上下文】",
                    "Google Gemini · gemini-3.5-flash-lite【免费额度 · 长文本最准】",
                    "DeepSeek · deepseek-chat【中文小说理解最强 · 极低价】",
                    "通义千问 · qwen-turbo【阿里云 · 与 qwen-tts 共用 Key】",
                    "硅基流动 · Qwen2.5-7B【免费/低价多模型聚合】"
            };
            final String[] urls = {
                    "https://open.bigmodel.cn/api/paas/v4",
                    "https://generativelanguage.googleapis.com/v1beta",
                    "https://api.deepseek.com/v1",
                    "https://dashscope.aliyuncs.com/compatible-mode/v1",
                    "https://api.siliconflow.cn/v1"
            };
            final String[] models = {
                    "glm-4.7-flash",
                    "gemini-3.5-flash-lite",
                    "deepseek-chat",
                    "qwen-turbo",
                    "Qwen/Qwen2.5-7B-Instruct"
            };
            new AlertDialog.Builder(activity)
                    .setTitle("选择文本分析 AI 预设")
                    .setItems(names, (d, idxItem) -> {
                        etUrl.setText(urls[idxItem]);
                        etModel.setText(models[idxItem]);
                        String matchedKey = resolveKeyForPresetUrl(activity, urls[idxItem], cloudLlms);
                        etKey.setText(matchedKey);
                        if (TextUtils.isEmpty(matchedKey)) {
                            Toast.makeText(activity, "已切换服务商，请填写对应的 API Key", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(activity, "已自动匹配该服务商 Key", Toast.LENGTH_SHORT).show();
                        }
                    })
                    .show();
        });
        quickCard.addView(presetBtn);
        body.addView(quickCard);

        // 卡片 2：接口参数与多 Key
        LinearLayout paramCard = CloudThemeHelper.createCard(activity);
        paramCard.addView(CloudThemeHelper.createSectionTitle(activity, "2. 接口参数与多 Key 轮换"));
        paramCard.addView(etUrl);
        paramCard.addView(etModel);
        paramCard.addView(etKey);

        final TextView tvStatus = new TextView(activity);
        tvStatus.setTextSize(12f);
        tvStatus.setTextColor(CloudThemeHelper.textSecondary(activity));
        tvStatus.setText("提示：多行 Key 会在触发 429/401/超时时自动顺延轮换。");
        paramCard.addView(tvStatus);
        body.addView(paramCard);

        // 底部操作栏
        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = CloudThemeHelper.dp(activity, 6);
        btnRow.setLayoutParams(brLp);

        Button btnCancel = CloudThemeHelper.createPillButton(activity, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = CloudThemeHelper.dp(activity, 8);
        btnRow.addView(btnCancel, cLp);

        Button btnSave = CloudThemeHelper.createPillButton(activity, "保存配置", true);
        btnRow.addView(btnSave, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        outer.addView(btnRow);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        testBtn.setOnClickListener(v -> {
            final String tmpUrl = etUrl.getText().toString();
            final String tmpModel = etModel.getText().toString();
            final List<String> tmpKeys = splitKeys(etKey.getText().toString());
            if (tmpKeys.isEmpty()) {
                tvStatus.setTextColor(CloudThemeHelper.onErrorContainer(activity));
                tvStatus.setText("请先填写至少一个 API Key 再测试连接");
                return;
            }
            tvStatus.setTextColor(CloudThemeHelper.primary(activity));
            tvStatus.setText("正在逐条检测 " + tmpKeys.size() + " 条 Key（不覆盖已保存配置）...");
            SynthesisLimiter.runBackground(() -> {
                int okCount = 0;
                StringBuilder report = new StringBuilder();
                for (int i = 0; i < tmpKeys.size(); i++) {
                    long kt0 = System.currentTimeMillis();
                    try {
                        chatCompletionDirect(tmpUrl, java.util.Collections.singletonList(tmpKeys.get(i)),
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
                final int fFail = tmpKeys.size() - okCount;
                final String finalMsg = "检测完成：可用 " + fOk + " / 失败 " + fFail
                        + "（共 " + tmpKeys.size() + " 条）" + report;
                CloudThemeHelper.safeRunOnUi(activity, () -> {
                    tvStatus.setTextColor(fOk > 0 ? CloudThemeHelper.primary(activity) : CloudThemeHelper.onErrorContainer(activity));
                    tvStatus.setText(finalMsg);
                });
            });
        });
        btnCancel.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        btnSave.setOnClickListener(v -> {
            save(activity, etUrl.getText().toString(), etKey.getText().toString(), etModel.getText().toString());
            Toast.makeText(activity, "AI 配置已保存（三方共用 · 支持多 Key 轮换）", Toast.LENGTH_SHORT).show();
            CloudThemeHelper.safeDismissDialog(dialog);
            if (onSaved != null) onSaved.run();
        });
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }
}
