package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.text.TextUtils;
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
import org.json.JSONArray;
import org.json.JSONObject;
import org.nobody.multitts.tts.engine.Engine;

/**
 * 三方共用 AI 服务配置（云端引擎 + AI 多音字词库 + AI 书籍人物分析）：
 * - 若已在「朗读引擎与音色」配置过 Gemini / 通义千问 / Xiaomi MiMo / OpenAI 兼容引擎，
 *   未单独填写 Key 时将自动复用其 Key 与兼容接口，零重复配置；也支持随时一键导入或独立覆盖。
 */
public final class AiConfigHelper {

    public static final String PREFS_NAME = "cloud_tts_prefs";
    public static final String KEY_BASE_URL = "ai_shared_base_url";
    public static final String KEY_API_KEY = "ai_shared_api_key";
    public static final String KEY_MODEL = "ai_shared_model";

    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com/v1";
    private static final String DEFAULT_MODEL = "deepseek-chat";

    public static final class DetectedCloudLlm {
        public final String label;
        public final String baseUrl;
        public final String apiKey;
        public final String model;
        DetectedCloudLlm(String label, String baseUrl, String apiKey, String model) {
            this.label = label;
            this.baseUrl = baseUrl;
            this.apiKey = apiKey;
            this.model = model;
        }
    }

    private AiConfigHelper() {}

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
                String key = keys.get(0);
                String name = !TextUtils.isEmpty(e.name) ? e.name : cfg.providerType.displayName;
                if (cfg.providerType == CloudTtsProviderType.ALIBABA) {
                    out.add(new DetectedCloudLlm(name + " (通义文本)", "https://dashscope.aliyuncs.com/compatible-mode/v1", key, "qwen-turbo"));
                } else if (cfg.providerType == CloudTtsProviderType.GEMINI) {
                    out.add(new DetectedCloudLlm(name + " (Gemini)", "https://generativelanguage.googleapis.com/v1beta/openai", key, "gemini-2.5-flash"));
                } else if (cfg.providerType == CloudTtsProviderType.MIMO) {
                    out.add(new DetectedCloudLlm(name + " (MiMo)", "https://api.xiaomimimo.com/v1", key, "mimo-v2-flash"));
                } else if (cfg.providerType == CloudTtsProviderType.OPENAI || cfg.providerType == CloudTtsProviderType.OPENAI_COMPAT) {
                    String u = cfg.effectiveBaseUrl();
                    if (u.endsWith("/audio/speech")) u = u.substring(0, u.length() - "/audio/speech".length());
                    if (!TextUtils.isEmpty(u)) {
                        out.add(new DetectedCloudLlm(name + " (OpenAI兼容)", u, key, "gpt-4o-mini"));
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static String getManualKey(Context ctx) {
        if (ctx == null) return "";
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String v = sp.getString(KEY_API_KEY, "");
        if (TextUtils.isEmpty(v)) v = sp.getString("polyphonic_ai_key", "");
        if (TextUtils.isEmpty(v)) {
            v = ctx.getSharedPreferences("cloud_poly_ai", Context.MODE_PRIVATE).getString("api_key", "");
        }
        return v == null ? "" : v.trim();
    }

    public static String getActiveSourceLabel(Context ctx) {
        if (!TextUtils.isEmpty(getManualKey(ctx))) {
            return "独立配置 (" + getModel(ctx) + ")";
        }
        List<DetectedCloudLlm> detected = detectCloudLlmEngines();
        if (!detected.isEmpty()) {
            return "已自动复用云端引擎: " + detected.get(0).label;
        }
        return "";
    }

    public static String getBaseUrl(Context ctx) {
        if (ctx != null) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String v = sp.getString(KEY_BASE_URL, "");
            if (!TextUtils.isEmpty(v)) return v.trim();
            if (!TextUtils.isEmpty(getManualKey(ctx))) return DEFAULT_BASE_URL;
        }
        List<DetectedCloudLlm> detected = detectCloudLlmEngines();
        if (!detected.isEmpty()) return detected.get(0).baseUrl;
        return DEFAULT_BASE_URL;
    }

    public static String getApiKey(Context ctx) {
        String manual = getManualKey(ctx);
        if (!TextUtils.isEmpty(manual)) return manual;
        List<DetectedCloudLlm> detected = detectCloudLlmEngines();
        if (!detected.isEmpty()) return detected.get(0).apiKey;
        return "";
    }

    public static String getModel(Context ctx) {
        if (ctx != null) {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String v = sp.getString(KEY_MODEL, "");
            if (!TextUtils.isEmpty(v)) return v.trim();
            if (!TextUtils.isEmpty(getManualKey(ctx))) return DEFAULT_MODEL;
        }
        List<DetectedCloudLlm> detected = detectCloudLlmEngines();
        if (!detected.isEmpty()) return detected.get(0).model;
        return DEFAULT_MODEL;
    }

    public static boolean isConfigured(Context ctx) {
        return !TextUtils.isEmpty(getApiKey(ctx)) && !TextUtils.isEmpty(getBaseUrl(ctx));
    }

    public static void save(Context ctx, String baseUrl, String apiKey, String model) {
        if (ctx == null) return;
        String u = baseUrl == null ? "" : baseUrl.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        String k = apiKey == null ? "" : apiKey.trim();
        String m = model == null ? "" : model.trim();
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_BASE_URL, u)
                .putString(KEY_API_KEY, k)
                .putString(KEY_MODEL, m)
                .apply();
        String chatUrl = u.endsWith("/chat/completions") ? u : (u + "/chat/completions");
        ctx.getSharedPreferences("cloud_poly_ai", Context.MODE_PRIVATE).edit()
                .putString("api_url", chatUrl)
                .putString("api_key", k)
                .putString("model", m)
                .apply();
    }

    public static String chatCompletion(Context ctx, String systemPrompt, String userPrompt, int maxTokens) throws Exception {
        String baseUrl = getBaseUrl(ctx);
        String apiKey = getApiKey(ctx);
        String model = getModel(ctx);
        if (TextUtils.isEmpty(apiKey)) {
            throw new IllegalStateException("未配置 AI API Key");
        }
        String endpoint = baseUrl.endsWith("/chat/completions") ? baseUrl : (baseUrl + "/chat/completions");
        JSONObject req = new JSONObject();
        req.put("model", model);
        req.put("temperature", 0.2);
        if (maxTokens > 0) req.put("max_tokens", maxTokens);
        JSONArray msgs = new JSONArray();
        if (!TextUtils.isEmpty(systemPrompt)) {
            msgs.put(new JSONObject().put("role", "system").put("content", systemPrompt));
        }
        msgs.put(new JSONObject().put("role", "user").put("content", userPrompt));
        req.put("messages", msgs);

        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(45000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Authorization", "Bearer " + apiKey);

        byte[] body = req.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body);
        }
        int code = conn.getResponseCode();
        BufferedReader br = new BufferedReader(new InputStreamReader(
                code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(),
                StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line).append('\n');
        br.close();
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("HTTP " + code + ": " + sb.toString().trim());
        }
        JSONObject resp = new JSONObject(sb.toString());
        return resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
    }

    public static void showConfigDialog(final Activity activity, final Runnable onSaved) {
        if (activity == null) return;
        int pad = Math.round(16 * activity.getResources().getDisplayMetrics().density);
        ScrollView sv = new ScrollView(activity);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad / 2, pad, pad / 2);
        sv.addView(root);

        TextView tip = new TextView(activity);
        tip.setText("小提示：此处模型只用于「分析小说人物」与「提取多音字词库」（不合成语音），推荐选免费或高速文本模型（如智谱 glm-4-flash / Gemini / DeepSeek）。若已在云端引擎填过通义/Gemini/MiMo，可直接一键导入或自动复用同一个 Key：");
        tip.setTextSize(12.5f);
        tip.setPadding(0, 0, 0, pad / 2);
        root.addView(tip);

        final EditText etUrl = new EditText(activity);
        etUrl.setHint("API Base URL (如 https://api.deepseek.com/v1)");
        etUrl.setText(getBaseUrl(activity));
        etUrl.setSingleLine(true);

        final EditText etModel = new EditText(activity);
        etModel.setHint("模型名称 (如 deepseek-chat / qwen-turbo)");
        etModel.setText(getModel(activity));
        etModel.setSingleLine(true);

        final EditText etKey = new EditText(activity);
        etKey.setHint("API Key (sk-...)");
        etKey.setText(getApiKey(activity));
        etKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        etKey.setSingleLine(true);

        final List<DetectedCloudLlm> cloudLlms = detectCloudLlmEngines();
        if (!cloudLlms.isEmpty()) {
            Button importCloudBtn = new Button(activity);
            importCloudBtn.setText("从已配云端引擎一键导入 (" + cloudLlms.size() + " 个可用)");
            importCloudBtn.setOnClickListener(v -> {
                String[] labels = new String[cloudLlms.size()];
                for (int i = 0; i < cloudLlms.size(); i++) labels[i] = cloudLlms.get(i).label;
                new AlertDialog.Builder(activity)
                        .setTitle("选择要复用的云端引擎")
                        .setItems(labels, (d, idx) -> {
                            DetectedCloudLlm item = cloudLlms.get(idx);
                            etUrl.setText(item.baseUrl);
                            etModel.setText(item.model);
                            etKey.setText(item.apiKey);
                        })
                        .show();
            });
            root.addView(importCloudBtn);
        }

        Button presetBtn = new Button(activity);
        presetBtn.setText("选择常用服务商预设（含免费模型与用途说明）");
        presetBtn.setOnClickListener(v -> {
            final String[] names = {
                    "智谱 AI · glm-4-flash【完全免费 · 人物/多音字够用】",
                    "Google Gemini · gemini-2.5-flash【免费额度 · 长文本最准】",
                    "DeepSeek · deepseek-chat【中文小说理解最强 · 极低价】",
                    "通义千问 · qwen-turbo【阿里云 · 与 qwen-tts 共用 Key】",
                    "硅基流动 · Qwen2.5-7B【免费/低价多模型聚合】"
            };
            final String[] urls = {
                    "https://open.bigmodel.cn/api/paas/v4",
                    "https://generativelanguage.googleapis.com/v1beta/openai",
                    "https://api.deepseek.com/v1",
                    "https://dashscope.aliyuncs.com/compatible-mode/v1",
                    "https://api.siliconflow.cn/v1"
            };
            final String[] models = {
                    "glm-4-flash",
                    "gemini-2.5-flash",
                    "deepseek-chat",
                    "qwen-turbo",
                    "Qwen/Qwen2.5-7B-Instruct"
            };
            new AlertDialog.Builder(activity)
                    .setTitle("选择文本分析 AI 预设")
                    .setItems(names, (d, idx) -> {
                        etUrl.setText(urls[idx]);
                        etModel.setText(models[idx]);
                    })
                    .show();
        });
        root.addView(presetBtn);
        root.addView(etUrl);
        root.addView(etModel);
        root.addView(etKey);

        final TextView tvStatus = new TextView(activity);
        tvStatus.setTextSize(12f);
        tvStatus.setPadding(0, pad / 3, 0, 0);

        Button testBtn = new Button(activity);
        testBtn.setText("测试连通性");
        testBtn.setOnClickListener(v -> {
            save(activity, etUrl.getText().toString(), etKey.getText().toString(), etModel.getText().toString());
            tvStatus.setText("正在测试连接...");
            new Thread(() -> {
                long t0 = System.currentTimeMillis();
                try {
                    String out = chatCompletion(activity, "Reply OK only.", "ping", 16);
                    long ms = System.currentTimeMillis() - t0;
                    activity.runOnUiThread(() -> tvStatus.setText("连接成功 (" + ms + "ms): " + out.trim()));
                } catch (Throwable e) {
                    activity.runOnUiThread(() -> tvStatus.setText("连接失败: " + e.getMessage()));
                }
            }).start();
        });
        root.addView(testBtn);
        root.addView(tvStatus);

        new AlertDialog.Builder(activity)
                .setTitle("AI 模型与服务配置")
                .setView(sv)
                .setPositiveButton("保存", (d, w) -> {
                    save(activity, etUrl.getText().toString(), etKey.getText().toString(), etModel.getText().toString());
                    Toast.makeText(activity, "AI 配置已保存（三方共用）", Toast.LENGTH_SHORT).show();
                    if (onSaved != null) onSaved.run();
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
