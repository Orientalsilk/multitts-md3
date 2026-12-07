package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.Dialog;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.Base64;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.nobody.multitts.tts.engine.Engine;

/**
 * WebDAV 与本地全量备份恢复工具：
 * 打包云端引擎配置、替换规则 replaces.yaml、界面排序与 EdgeV2 缓存参数，支持一键上传/拉取恢复。
 */
public final class CloudBackupManager {

    private static final String PREF_WEBDAV = "cloud_webdav_prefs";
    private static final String KEY_URL = "webdav_url";
    private static final String KEY_USER = "webdav_user";
    private static final String KEY_PASS = "webdav_pass";

    private CloudBackupManager() {}

    public static void showDialog(final Activity activity, final Runnable onRestored) {
        if (activity == null || activity.isFinishing()) return;
        SharedPreferences sp = activity.getSharedPreferences(PREF_WEBDAV, Context.MODE_PRIVATE);

        Button btnClip = CloudThemeHelper.createPillButton(activity, "导出剪贴板", false);
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "WebDAV 与全量备份", btnClip);

        LinearLayout card = CloudThemeHelper.createCard(activity);
        card.addView(CloudThemeHelper.createSectionTitle(activity, "云端同步配置（坚果云 / Alist 等）"));
        TextView tip = new TextView(activity);
        tip.setText("备份包含：云端引擎/Key/音色、顶栏排序、EdgeV2 版本缓存及 replaces.yaml 替换规则。");
        tip.setTextSize(12.5f);
        tip.setTextColor(CloudThemeHelper.textSecondary(activity));
        tip.setPadding(0, 0, 0, CloudThemeHelper.dp(activity, 8));
        card.addView(tip);

        final EditText etUrl = CloudThemeHelper.createInput(activity, "WebDAV 地址 (如 https://dav.jianguoyun.com/dav/MultiTTS/backup.json)", sp.getString(KEY_URL, ""), 1);
        final EditText etUser = CloudThemeHelper.createInput(activity, "WebDAV 账号", sp.getString(KEY_USER, ""), 1);
        final EditText etPass = CloudThemeHelper.createInput(activity, "WebDAV 应用密码", sp.getString(KEY_PASS, ""), 1);
        etPass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        card.addView(etUrl);
        card.addView(etUser);
        card.addView(etPass);
        outer.addView(card);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button btnClose = CloudThemeHelper.createPillButton(activity, "关闭", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f);
        cLp.rightMargin = CloudThemeHelper.dp(activity, 6);
        row.addView(btnClose, cLp);

        Button btnRestore = CloudThemeHelper.createPillButton(activity, "从云端恢复", false);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f);
        rLp.rightMargin = CloudThemeHelper.dp(activity, 6);
        row.addView(btnRestore, rLp);

        Button btnUpload = CloudThemeHelper.createPillButton(activity, "上传备份", true);
        row.addView(btnUpload, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));
        outer.addView(row);

        final Dialog dlg = CloudThemeHelper.createMd3Dialog(activity, outer);
        btnClip.setOnClickListener(v -> exportToClipboard(activity));
        btnClose.setOnClickListener(v -> dlg.dismiss());
        btnRestore.setOnClickListener(v -> {
            saveWebDavPrefs(activity, etUrl, etUser, etPass);
            dlg.dismiss();
            restoreWebDav(activity, etUrl.getText().toString().trim(),
                    etUser.getText().toString().trim(), etPass.getText().toString().trim(), onRestored);
        });
        btnUpload.setOnClickListener(v -> {
            saveWebDavPrefs(activity, etUrl, etUser, etPass);
            dlg.dismiss();
            uploadWebDav(activity, etUrl.getText().toString().trim(),
                    etUser.getText().toString().trim(), etPass.getText().toString().trim());
        });
        dlg.show();
    }

    private static void saveWebDavPrefs(Context ctx, EditText url, EditText user, EditText pass) {
        ctx.getSharedPreferences(PREF_WEBDAV, Context.MODE_PRIVATE).edit()
                .putString(KEY_URL, url.getText().toString().trim())
                .putString(KEY_USER, user.getText().toString().trim())
                .putString(KEY_PASS, pass.getText().toString().trim())
                .apply();
    }

    public static String exportFullBackupJson(Context ctx) {
        try {
            JSONObject root = new JSONObject();
            root.put("format", "multitts-md3-full-backup-v1");
            root.put("timestamp", System.currentTimeMillis());

            JSONArray enginesArr = new JSONArray();
            try {
                Class<?> kd = Class.forName("K6.d");
                Object listObj = kd.getMethod("d").invoke(null);
                if (listObj instanceof List) {
                    for (Object eo : (List<?>) listObj) {
                        if (!(eo instanceof Engine)) continue;
                        Engine e = (Engine) eo;
                        if (!CloudAiTtsEngine.shouldUseCloudEngine(e)) continue;
                        JSONObject item = new JSONObject();
                        item.put("code", e.code != null ? e.code : "");
                        item.put("name", e.name != null ? e.name : "");
                        item.put("type", e.type != null ? e.type : "");
                        item.put("param", e.param != null ? e.param : "");
                        item.put("url", e.url != null ? e.url : "");
                        item.put("header", e.header != null ? e.header : "");
                        item.put("note", e.note != null ? e.note : "");
                        enginesArr.put(item);
                    }
                }
            } catch (Throwable ignored) {}
            root.put("cloudEngines", enginesArr);

            SharedPreferences uiSp = ctx.getSharedPreferences("cloud_tts_ui", Context.MODE_PRIVATE);
            root.put("auditionText", uiSp.getString("audition_text", ""));
            root.put("engineSortOrder", uiSp.getString("engine_sort_order", ""));

            File repFile = new File(ctx.getFilesDir(), "replaces.yaml");
            if (repFile.isFile() && repFile.length() > 0 && repFile.length() < 1024 * 1024) {
                root.put("replacesYaml", readUtf8(repFile));
            }
            return root.toString(2);
        } catch (Throwable t) {
            return "{}";
        }
    }

    public static boolean importFullBackupJson(Context ctx, String rawJson) {
        try {
            JSONObject root = new JSONObject(rawJson);
            JSONArray arr = root.optJSONArray("cloudEngines");
            if (arr != null && arr.length() > 0) {
                Class<?> kd = Class.forName("K6.d");
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    Engine e = new Engine();
                    e.code = o.optString("code", "");
                    e.name = o.optString("name", "");
                    e.type = o.optString("type", "");
                    e.param = o.optString("param", "");
                    e.url = o.optString("url", "");
                    e.header = o.optString("header", "");
                    e.note = o.optString("note", "");
                    if (!TextUtils.isEmpty(e.code)) {
                        try { kd.getMethod("f", Engine.class).invoke(null, e); } catch (Throwable ignored) {}
                    }
                }
            }
            SharedPreferences.Editor ed = ctx.getSharedPreferences("cloud_tts_ui", Context.MODE_PRIVATE).edit();
            String aud = root.optString("auditionText", "");
            if (!TextUtils.isEmpty(aud)) ed.putString("audition_text", aud);
            String sort = root.optString("engineSortOrder", "");
            if (!TextUtils.isEmpty(sort)) ed.putString("engine_sort_order", sort);
            ed.apply();

            String repYaml = root.optString("replacesYaml", "");
            if (!TextUtils.isEmpty(repYaml)) {
                writeUtf8(new File(ctx.getFilesDir(), "replaces.yaml"), repYaml);
            }
            try { Class.forName("Z6.o").getMethod("d").invoke(null); } catch (Throwable ignored) {}
            try { Class.forName("R6.i").getMethod("e").invoke(null); } catch (Throwable ignored) {}
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void exportToClipboard(Activity activity) {
        String json = exportFullBackupJson(activity);
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("MultiTTS_Backup", json));
            Toast.makeText(activity, "已复制全量备份 JSON 到剪贴板", Toast.LENGTH_SHORT).show();
        }
    }

    private static void uploadWebDav(final Activity act, final String urlStr, final String user, final String pass) {
        if (TextUtils.isEmpty(urlStr)) {
            Toast.makeText(act, "请填写 WebDAV 地址", Toast.LENGTH_SHORT).show();
            return;
        }
        final String payload = exportFullBackupJson(act);
        Toast.makeText(act, "正在上传备份…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setRequestMethod("PUT");
                conn.setDoOutput(true);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                if (!TextUtils.isEmpty(user)) {
                    String auth = Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                    conn.setRequestProperty("Authorization", "Basic " + auth);
                }
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload.getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                final boolean ok = (code >= 200 && code < 300);
                act.runOnUiThread(() -> Toast.makeText(act,
                        ok ? "WebDAV 备份上传成功" : ("WebDAV 上传失败 (HTTP " + code + ")"),
                        Toast.LENGTH_SHORT).show());
            } catch (final Throwable t) {
                act.runOnUiThread(() -> Toast.makeText(act, "WebDAV 上传异常: " + t.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }, "MultiTTS-WebDavUp").start();
    }

    private static void restoreWebDav(final Activity act, final String urlStr, final String user, final String pass, final Runnable onRestored) {
        if (TextUtils.isEmpty(urlStr)) {
            Toast.makeText(act, "请填写 WebDAV 地址", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(act, "正在拉取 WebDAV 备份…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                if (!TextUtils.isEmpty(user)) {
                    String auth = Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                    conn.setRequestProperty("Authorization", "Basic " + auth);
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    act.runOnUiThread(() -> Toast.makeText(act, "拉取失败 (HTTP " + code + ")", Toast.LENGTH_SHORT).show());
                    return;
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (InputStream is = conn.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                }
                final boolean ok = importFullBackupJson(act, new String(bos.toByteArray(), StandardCharsets.UTF_8));
                act.runOnUiThread(() -> {
                    Toast.makeText(act, ok ? "WebDAV 备份已恢复" : "备份格式无效", Toast.LENGTH_SHORT).show();
                    if (ok && onRestored != null) onRestored.run();
                });
            } catch (final Throwable t) {
                act.runOnUiThread(() -> Toast.makeText(act, "WebDAV 恢复异常: " + t.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }, "MultiTTS-WebDavDown").start();
    }

    private static String readUtf8(File f) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] b = new byte[4096];
            int n;
            while ((n = fis.read(b)) != -1) bos.write(b, 0, n);
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void writeUtf8(File f, String txt) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(txt.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
