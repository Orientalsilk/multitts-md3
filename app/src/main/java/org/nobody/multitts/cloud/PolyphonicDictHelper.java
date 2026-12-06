package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * AI 多音字纠错词库生成器：
 * 离线预先扫描小说文本中的高风险多音词/生僻人名地名，生成同音常用字映射写入 replaces.yaml 或剪贴板，
 * 朗读时本地内存零延迟替换，不拖慢逐句合成速度。
 */
public final class PolyphonicDictHelper {

    private static final String PREF = "cloud_poly_ai";
    private static final String KEY_API = "api_url";
    private static final String KEY_KEY = "api_key";
    private static final String KEY_MODEL = "model";

    private PolyphonicDictHelper() {}

    public static void showDialog(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        SharedPreferences sp = activity.getSharedPreferences(PREF, Context.MODE_PRIVATE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = Math.round(16 * activity.getResources().getDisplayMetrics().density);
        root.setPadding(p, p / 2, p, p / 2);

        TextView hint = new TextView(activity);
        hint.setText("粘贴小说片段或生僻人名地名，由 OpenAI 兼容模型一次性提取易错多音词同音替换表（零朗读延迟）。");
        hint.setTextSize(12.5f);
        hint.setPadding(0, 0, 0, p / 2);
        root.addView(hint);

        final EditText etApi = new EditText(activity);
        etApi.setHint("Chat API URL (如 https://api.openai.com/v1/chat/completions)");
        String sharedBase = AiConfigHelper.getBaseUrl(activity);
        String sharedChat = sharedBase.endsWith("/chat/completions") ? sharedBase : (sharedBase + "/chat/completions");
        etApi.setText(sp.getString(KEY_API, sharedChat));
        root.addView(etApi);

        final EditText etKey = new EditText(activity);
        etKey.setHint("API Key (Bearer Token)");
        String savedPolyKey = sp.getString(KEY_KEY, "");
        etKey.setText(TextUtils.isEmpty(savedPolyKey) ? AiConfigHelper.getApiKey(activity) : savedPolyKey);
        root.addView(etKey);

        final EditText etModel = new EditText(activity);
        etModel.setHint("模型名 (如 gpt-4o-mini / deepseek-chat / qwen-plus)");
        String savedPolyModel = sp.getString(KEY_MODEL, "");
        etModel.setText(TextUtils.isEmpty(savedPolyModel) ? AiConfigHelper.getModel(activity) : savedPolyModel);
        root.addView(etModel);

        final EditText etSample = new EditText(activity);
        etSample.setHint("粘贴要扫描的小说片段或专有名词列表…");
        etSample.setMinLines(3);
        root.addView(etSample);

        new AlertDialog.Builder(activity)
                .setTitle("AI 多音字纠错词库")
                .setView(root)
                .setPositiveButton("生成并写入词库", (d, w) -> {
                    String api = etApi.getText().toString().trim();
                    String key = etKey.getText().toString().trim();
                    String model = etModel.getText().toString().trim();
                    String sample = etSample.getText().toString().trim();
                    sp.edit().putString(KEY_API, api).putString(KEY_KEY, key).putString(KEY_MODEL, model).apply();
                    String normBase = api.endsWith("/chat/completions") ? api.substring(0, api.length() - "/chat/completions".length()) : api;
                    AiConfigHelper.save(activity, normBase, key, model);
                    if (TextUtils.isEmpty(key) || TextUtils.isEmpty(sample)) {
                        Toast.makeText(activity, "请填写 API Key 和待扫描文本", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    runExtraction(activity, api, key, model, sample);
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private static void runExtraction(final Activity act, final String apiUrl, final String key, final String model, final String sample) {
        Toast.makeText(act, "AI 正在分析易错多音词…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                JSONObject req = new JSONObject();
                req.put("model", TextUtils.isEmpty(model) ? "gpt-4o-mini" : model);
                req.put("temperature", 0.1);
                JSONArray msgs = new JSONArray();
                JSONObject sys = new JSONObject();
                sys.put("role", "system");
                sys.put("content", "你是中文语音合成校对助手。从用户提供的文本中找出TTS容易读错的多音词、古词、生僻人名地名，仅返回一个JSON对象，键为原词，值为同音常见汉字替换词（如 {\"尉迟\":\"玉迟\",\"单雄信\":\"善雄信\"}）。不要输出Markdown或多余解释。如果没有易错词返回 {}。");
                msgs.put(sys);
                JSONObject usr = new JSONObject();
                usr.put("role", "user");
                usr.put("content", sample);
                msgs.put(usr);
                req.put("messages", msgs);

                HttpURLConnection conn = (HttpURLConnection) new URL(apiUrl).openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(25000);
                conn.setRequestProperty("Authorization", "Bearer " + key);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(req.toString().getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                BufferedReader br = new BufferedReader(new InputStreamReader(
                        code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(),
                        StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                if (code < 200 || code >= 300) {
                    act.runOnUiThread(() -> Toast.makeText(act, "AI 请求失败 HTTP " + code, Toast.LENGTH_SHORT).show());
                    return;
                }

                JSONObject resp = new JSONObject(sb.toString());
                String content = resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim();
                int sIdx = content.indexOf('{');
                int eIdx = content.lastIndexOf('}');
                if (sIdx >= 0 && eIdx > sIdx) {
                    content = content.substring(sIdx, eIdx + 1);
                }
                final JSONObject dict = new JSONObject(content);
                if (dict.length() == 0) {
                    act.runOnUiThread(() -> Toast.makeText(act, "未发现高风险多音词", Toast.LENGTH_SHORT).show());
                    return;
                }

                final StringBuilder yamlAppend = new StringBuilder();
                final StringBuilder preview = new StringBuilder();
                Iterator<String> it = dict.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = dict.optString(k, "");
                    if (TextUtils.isEmpty(k) || TextUtils.isEmpty(v) || k.equals(v)) continue;
                    yamlAppend.append("\n- name: AI纠错-").append(k)
                            .append("\n  pattern: ").append(k)
                            .append("\n  replacement: ").append(v)
                            .append("\n  enable: true\n");
                    preview.append(k).append("  →  ").append(v).append("\n");
                }

                act.runOnUiThread(() -> {
                    if (act.isFinishing()) return;
                    new AlertDialog.Builder(act)
                            .setTitle("提取到 " + dict.length() + " 条纠错词")
                            .setMessage(preview.toString().trim())
                            .setPositiveButton("写入 MultiTTS 词库", (d, w) -> {
                                appendToReplacesYaml(act, yamlAppend.toString());
                                Toast.makeText(act, "已写入 replaces.yaml 并重载", Toast.LENGTH_SHORT).show();
                            })
                            .setNeutralButton("复制给 Legado", (d, w) -> {
                                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                                if (cm != null) {
                                    cm.setPrimaryClip(ClipData.newPlainText("PolyphonicDict", preview.toString()));
                                    Toast.makeText(act, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
                                }
                            })
                            .setNegativeButton("取消", null)
                            .show();
                });
            } catch (final Throwable t) {
                act.runOnUiThread(() -> Toast.makeText(act, "生成失败: " + t.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }, "MultiTTS-PolyAI").start();
    }

    private static void appendToReplacesYaml(Context ctx, String entries) {
        try {
            File f = new File(ctx.getFilesDir(), "replaces.yaml");
            String existing = "";
            if (f.isFile()) {
                byte[] buf = new byte[(int) f.length()];
                try (FileInputStream fis = new FileInputStream(f)) {
                    int n = fis.read(buf);
                    if (n > 0) existing = new String(buf, 0, n, StandardCharsets.UTF_8);
                }
            }
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write((existing + entries).getBytes(StandardCharsets.UTF_8));
            }
            try { Class.forName("Z6.o").getMethod("d").invoke(null); } catch (Throwable ignored) {}
            try { Class.forName("R6.i").getMethod("e").invoke(null); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }
}
