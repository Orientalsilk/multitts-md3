package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Base64;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;
import org.nobody.multitts.tts.engine.Engine;

/**
 * 全量备份与恢复工具（支持「本地文件 / 剪贴板」与「WebDAV 云端同步」双模式）：
 * 打包云端引擎配置、Key、替换规则 replaces.yaml、界面排序与试听文本。
 */
public final class CloudBackupManager {
    private static volatile int lastVoicePoolRestoreCount = -1;
    private static volatile String lastVoicePoolRestoreError = "";
    private static volatile int lastVoicePoolExportCount = 0;
    private static volatile String lastVoicePoolExportError = "";

    private static final String PREF_WEBDAV = "cloud_webdav_prefs";
    private static final String KEY_URL = "webdav_url";
    private static final String KEY_USER = "webdav_user";
    private static final String KEY_PASS = "webdav_pass";

    private CloudBackupManager() {}

    public static void showDialog(final Activity activity, final Runnable onRestored) {
        if (activity == null || activity.isFinishing()) return;
        SharedPreferences sp = activity.getSharedPreferences(PREF_WEBDAV, Context.MODE_PRIVATE);

        Button btnClip = CloudThemeHelper.createPillButton(activity, "剪贴板导出", false);
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "全量备份与恢复", btnClip);

        ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 卡片 1：本地备份与恢复
        LinearLayout localCard = CloudThemeHelper.createCard(activity);
        localCard.addView(CloudThemeHelper.createSectionTitle(activity, "1. 备份到本地（Download/MultiTTS）"));
        TextView localTip = new TextView(activity);
        localTip.setText("备份包含：云端引擎/Key/音色、顶栏排序、试听文本及 replaces.yaml 替换规则。");
        localTip.setTextSize(12.5f);
        localTip.setTextColor(CloudThemeHelper.textSecondary(activity));
        localTip.setPadding(0, 0, 0, CloudThemeHelper.dp(activity, 8));
        localCard.addView(localTip);

        LinearLayout localRow = new LinearLayout(activity);
        localRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnLocalRestore = CloudThemeHelper.createPillButton(activity, "从本地/剪贴板恢复", false);
        LinearLayout.LayoutParams lrLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lrLp.rightMargin = CloudThemeHelper.dp(activity, 8);
        localRow.addView(btnLocalRestore, lrLp);

        Button btnLocalSave = CloudThemeHelper.createPillButton(activity, "备份到本地文件", true);
        localRow.addView(btnLocalSave, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        localCard.addView(localRow);
        body.addView(localCard);

        // 卡片 2：云端同步（WebDAV）
        LinearLayout cloudCard = CloudThemeHelper.createCard(activity);
        cloudCard.addView(CloudThemeHelper.createSectionTitle(activity, "2. 备份到云端（WebDAV · 坚果云 / Alist 等）"));
        TextView webdavTip = new TextView(activity);
        webdavTip.setText("说明：坚果云须使用「应用专用密码」，先在网盘建好子文件夹（如 MultiTTS），地址须以 /backup.json 结尾。点此可一键填入坚果云示例地址。");
        webdavTip.setTextSize(12f);
        webdavTip.setTextColor(CloudThemeHelper.textSecondary(activity));
        webdavTip.setPadding(0, 0, 0, CloudThemeHelper.dp(activity, 6));
        cloudCard.addView(webdavTip);

        final EditText etUrl = CloudThemeHelper.createInput(activity, "https://dav.jianguoyun.com/dav/MultiTTS/backup.json", sp.getString(KEY_URL, ""), 1);
        webdavTip.setOnClickListener(v -> {
            etUrl.setText("https://dav.jianguoyun.com/dav/MultiTTS/backup.json");
            Toast.makeText(activity, "已填入坚果云示例地址，请先在网盘建好 MultiTTS 文件夹", Toast.LENGTH_SHORT).show();
        });
        final EditText etUser = CloudThemeHelper.createInput(activity, "WebDAV 账号", sp.getString(KEY_USER, ""), 1);
        final EditText etPass = CloudThemeHelper.createInput(activity, "WebDAV 应用密码", CloudPrefs.getSecret(sp, KEY_PASS, ""), 1);
        etPass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        cloudCard.addView(etUrl);
        cloudCard.addView(etUser);
        cloudCard.addView(etPass);

        LinearLayout cloudRow = new LinearLayout(activity);
        cloudRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCloudRestore = CloudThemeHelper.createPillButton(activity, "从云端恢复", false);
        LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        crLp.rightMargin = CloudThemeHelper.dp(activity, 8);
        cloudRow.addView(btnCloudRestore, crLp);

        Button btnUpload = CloudThemeHelper.createPillButton(activity, "上传到云端", true);
        cloudRow.addView(btnUpload, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cloudCard.addView(cloudRow);
        body.addView(cloudCard);

        Button btnClose = CloudThemeHelper.createPillButton(activity, "关闭", false);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.topMargin = CloudThemeHelper.dp(activity, 4);
        outer.addView(btnClose, closeLp);

        final Dialog dlg = CloudThemeHelper.createMd3Dialog(activity, outer);
        btnClip.setOnClickListener(v -> exportToClipboard(activity));
        btnClose.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dlg));
        btnLocalSave.setOnClickListener(v -> exportToLocalFile(activity));
        btnLocalRestore.setOnClickListener(v -> showLocalRestorePicker(activity, dlg, onRestored));
        btnCloudRestore.setOnClickListener(v -> {
            saveWebDavPrefs(activity, etUrl, etUser, etPass);
            CloudThemeHelper.safeDismissDialog(dlg);
            restoreWebDav(activity, etUrl.getText().toString().trim(),
                    etUser.getText().toString().trim(), etPass.getText().toString().trim(), onRestored);
        });
        btnUpload.setOnClickListener(v -> {
            saveWebDavPrefs(activity, etUrl, etUser, etPass);
            CloudThemeHelper.safeDismissDialog(dlg);
            uploadWebDav(activity, etUrl.getText().toString().trim(),
                    etUser.getText().toString().trim(), etPass.getText().toString().trim());
        });
        CloudThemeHelper.safeShowDialog(activity, dlg);
    }

    private static void exportToLocalFile(Activity activity) {
        try {
            String json = exportFullBackupJson(activity, false);
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            String fileName = "MultiTTS_Backup_" + ts + ".json";
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MultiTTS");
                Uri uri = activity.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new IllegalStateException("无法创建下载目录文件");
                try (OutputStream os = activity.getContentResolver().openOutputStream(uri)) {
                    if (os == null) throw new IllegalStateException("无法打开输出流");
                    os.write(json.getBytes(StandardCharsets.UTF_8));
                }
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MultiTTS");
                if (!dir.exists()) dir.mkdirs();
                writeUtf8(new File(dir, fileName), json);
            }
            Toast.makeText(activity, "已备份至 Download/MultiTTS/" + fileName, Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(activity, "本地备份失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static final class LocalBackupItem {
        final String label;
        final Uri uri;
        final File file;
        LocalBackupItem(String label, Uri uri, File file) {
            this.label = label;
            this.uri = uri;
            this.file = file;
        }
    }

    private static void showLocalRestorePicker(final Activity activity, final Dialog parentDlg, final Runnable onRestored) {
        List<LocalBackupItem> found = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 29) {
            try (Cursor c = activity.getContentResolver().query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME},
                    MediaStore.Downloads.DISPLAY_NAME + " LIKE ?",
                    new String[]{"MultiTTS_Backup_%.json"},
                    MediaStore.Downloads.DATE_MODIFIED + " DESC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        long id = c.getLong(0);
                        String name = c.getString(1);
                        Uri uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, String.valueOf(id));
                        found.add(new LocalBackupItem("文件: " + name, uri, null));
                    }
                }
            } catch (Throwable ignored) {}
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MultiTTS");
            File[] files = dir.listFiles((d, name) -> name.startsWith("MultiTTS_Backup_") && name.endsWith(".json"));
            if (files != null) {
                for (File f : files) {
                    found.add(new LocalBackupItem("文件: " + f.getName(), null, f));
                }
            }
        }

        String[] labels = new String[found.size() + 1];
        for (int i = 0; i < found.size(); i++) labels[i] = found.get(i).label;
        labels[found.size()] = "从剪贴板恢复备份 JSON";

        new AlertDialog.Builder(activity)
                .setTitle("选择要恢复的本地备份")
                .setItems(labels, (d, idx) -> {
                    String raw = null;
                    try {
                        if (idx < found.size()) {
                            LocalBackupItem item = found.get(idx);
                            if (item.uri != null) {
                                try (InputStream is = activity.getContentResolver().openInputStream(item.uri);
                                     ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                                    byte[] buf = new byte[4096];
                                    int n;
                                    while (is != null && (n = is.read(buf)) != -1) bos.write(buf, 0, n);
                                    raw = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                                }
                            } else if (item.file != null) {
                                raw = readUtf8(item.file);
                            }
                        } else {
                            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(activity);
                                if (cs != null) raw = cs.toString();
                            }
                        }
                    } catch (Throwable t) {
                        Toast.makeText(activity, "读取备份失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (TextUtils.isEmpty(raw)) {
                        Toast.makeText(activity, "未读取到有效的备份内容", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    final String finalRaw = raw;
                    if (!SynthesisLimiter.runCriticalBackground(() -> {
                        final boolean ok = importFullBackupJson(activity, finalRaw);
                        final boolean hasVoicePool = finalRaw.contains("\"voicePoolYaml\"") && !finalRaw.contains("\"voicePoolYaml\": \"\"");
                        final int vpRestored = lastVoicePoolRestoreCount;
                        final String vpErr = lastVoicePoolRestoreError;
                        CloudThemeHelper.safeRunOnUi(activity, () -> {
                            String msg;
                            if (!ok) {
                                msg = "备份格式无效";
                            } else if (!hasVoicePool) {
                                msg = "本地备份已恢复（注意：该备份不含声音池）";
                            } else if (vpRestored > 0) {
                                msg = "本地备份已恢复（声音池 " + vpRestored + " 条）";
                            } else if (vpErr != null && !vpErr.isEmpty()) {
                                msg = "本地备份已恢复，但声音池写入失败：" + vpErr;
                            } else {
                                msg = "本地备份已恢复（声音池解析 0 条）";
                            }
                            CloudThemeHelper.safeToast(activity, msg, Toast.LENGTH_SHORT);
                            if (ok) {
                                CloudThemeHelper.safeDismissDialog(parentDlg);
                                if (onRestored != null) onRestored.run();
                            }
                        });
                    })) {
                        CloudThemeHelper.safeToast(activity, "后台任务队列繁忙，请稍后重试", Toast.LENGTH_SHORT);
                    }
                })
                .show();
    }

    private static void saveWebDavPrefs(Context ctx, EditText url, EditText user, EditText pass) {
        SharedPreferences sp = CloudPrefs.webdav(ctx);
        sp.edit()
                .putString(KEY_URL, url.getText().toString().trim())
                .putString(KEY_USER, user.getText().toString().trim())
                .apply();
        CloudPrefs.putSecret(sp, KEY_PASS, pass.getText().toString().trim());
    }

    public static String exportFullBackupJson(Context ctx) {
        return exportFullBackupJson(ctx, true);
    }

    public static String exportFullBackupJson(Context ctx, boolean includeSecrets) {
        try {
            JSONObject root = new JSONObject();
            root.put("format", "multitts-md3-full-backup-v1");
            root.put("timestamp", System.currentTimeMillis());

            JSONArray enginesArr = new JSONArray();
            JSONArray speakersArr = new JSONArray();
            try {
                Class<?> kd = Class.forName("K6.d");
                Object listObj = kd.getMethod("c").invoke(null);
                Class<?> qc = null;
                try { qc = Class.forName("Q6.c"); } catch (Throwable ignored) {}
                if (listObj instanceof List) {
                    for (Object eo : (List<?>) listObj) {
                        if (!(eo instanceof Engine)) continue;
                        Engine e = (Engine) eo;
                        if (!CloudAiTtsEngine.shouldUseCloudEngine(e)) continue;
                        JSONObject item = new JSONObject();
                        item.put("code", e.code != null ? e.code : "");
                        item.put("name", e.name != null ? e.name : "");
                        item.put("type", e.type != null ? e.type : "");
                        item.put("param", (includeSecrets && e.param != null) ? e.param : "");
                        String rawUrl = e.url != null ? e.url : "";
                        if (!includeSecrets && !rawUrl.isEmpty()) {
                            rawUrl = rawUrl.replaceAll("([?&](?:api_?key|key|token|secret|auth|password)=)[^&]*", "$1***");
                        }
                        item.put("url", rawUrl);
                        item.put("header", (includeSecrets && e.header != null) ? e.header : "");
                        item.put("note", e.note != null ? e.note : "");
                        enginesArr.put(item);

                        if (qc != null && !TextUtils.isEmpty(e.code)) {
                            try {
                                Object spList = qc.getMethod("z", String.class).invoke(null, e.code);
                                if (spList instanceof List) {
                                    for (Object so : (List<?>) spList) {
                                        if (!(so instanceof org.nobody.multitts.tts.speaker.Speaker)) continue;
                                        org.nobody.multitts.tts.speaker.Speaker sp = (org.nobody.multitts.tts.speaker.Speaker) so;
                                        JSONObject sjo = new JSONObject();
                                        sjo.put("id", sp.id);
                                        sjo.put("code", sp.code);
                                        sjo.put("group", sp.group);
                                        sjo.put("param", sp.param);
                                        sjo.put("name", sp.name);
                                        sjo.put("locale", sp.locale);
                                        sjo.put("desc", sp.desc);
                                        sjo.put("note", sp.note);
                                        sjo.put("sampleRate", sp.sampleRate);
                                        sjo.put("type", sp.type);
                                        sjo.put("gender", sp.gender);
                                        speakersArr.put(sjo);
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            } catch (Throwable ignored) {}
            root.put("cloudEngines", enginesArr);
            root.put("cloudSpeakers", speakersArr);

            JSONObject aiPrefsObj = new JSONObject();
            SharedPreferences cloudSp = ctx.getSharedPreferences("cloud_tts_prefs", Context.MODE_PRIVATE);
            for (java.util.Map.Entry<String, ?> entry : cloudSp.getAll().entrySet()) {
                String k = entry.getKey();
                if ("ai_auto_book_prefix".equals(k)) continue;
                if (!includeSecrets && k != null && (k.contains("key") || k.contains("Key") || k.contains("pass") || k.contains("token") || k.contains("secret"))) continue;
                if (entry.getValue() != null) aiPrefsObj.put(k, entry.getValue());
            }
            root.put("cloudPrefs", aiPrefsObj);

            SharedPreferences uiSp = ctx.getSharedPreferences("cloud_tts_ui", Context.MODE_PRIVATE);
            root.put("auditionText", uiSp.getString("audition_text", ""));
            root.put("engineSortOrder", uiSp.getString("engine_sort_order", ""));

            String[][] yamlFiles = {
                    {"replacesYaml", "replaces.yaml"},
                    {"rolesYaml", "roles.yaml"}
            };
            for (String[] yf : yamlFiles) {
                File f = new File(ctx.getFilesDir(), yf[1]);
                if (f.isFile() && f.length() > 0 && f.length() < 2 * 1024 * 1024) {
                    root.put(yf[0], readUtf8(f));
                }
            }
            lastVoicePoolExportCount = 0;
            lastVoicePoolExportError = "";
            int[] memCnt = new int[1];
            int[] dbCnt = new int[1];
            String[] memErr = new String[1];
            String[] dbErr = new String[1];
            String memYaml = exportLiveVoicePoolYaml(memCnt, memErr);
            String dbYaml = exportVoicePoolFromHostDb(ctx, dbCnt, dbErr);
            if (dbCnt[0] > memCnt[0] && !TextUtils.isEmpty(dbYaml)) {
                root.put("voicePoolYaml", dbYaml);
                lastVoicePoolExportCount = dbCnt[0];
            } else if (memCnt[0] > 0 && !TextUtils.isEmpty(memYaml)) {
                root.put("voicePoolYaml", memYaml);
                lastVoicePoolExportCount = memCnt[0];
            } else {
                String err = (memErr[0] != null ? memErr[0] : "") + (dbErr[0] != null ? (" | " + dbErr[0]) : "");
                lastVoicePoolExportError = err;
                File vpFile = new File(ctx.getFilesDir(), "voice_pool.yaml");
                if (vpFile.isFile() && vpFile.length() > 0 && vpFile.length() < 2 * 1024 * 1024) {
                    root.put("voicePoolYaml", readUtf8(vpFile));
                }
            }

            JSONArray vpArr = new JSONArray();
            try {
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                Object res = vpCls.getMethod("load").invoke(null);
                if (res instanceof List) {
                    for (Object item : (List<?>) res) {
                        if (item == null) continue;
                        String person = (String) vpCls.getField("person").get(item);
                        String voice = (String) vpCls.getField("voice").get(item);
                        if (!TextUtils.isEmpty(person) && !TextUtils.isEmpty(voice)) {
                            vpArr.put(new JSONObject().put("person", person).put("voice", voice));
                        }
                    }
                }
            } catch (Throwable ignored) {}
            root.put("voicePairs", vpArr);
            return root.toString(2);
        } catch (Throwable t) {
            return "{}";
        }
    }

    public static boolean importFullBackupJson(Context ctx, String rawJson) {
        if (ctx == null || TextUtils.isEmpty(rawJson)) return false;
        try {
            JSONObject root = new JSONObject(rawJson);
            if (!"multitts-md3-full-backup-v1".equals(root.optString("format"))
                    && !root.has("cloudEngines")
                    && !root.has("cloudPrefs")
                    && !root.has("replacesYaml")
                    && !root.has("rolesYaml")
                    && !root.has("voicePoolYaml")
                    && !root.has("voicePairs")) {
                return false;
            }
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
                        try { kd.getMethod("l", Engine.class).invoke(null, e); } catch (Throwable ignored) {}
                    }
                }
            }

            JSONArray spArr = root.optJSONArray("cloudSpeakers");
            if (spArr != null && spArr.length() > 0) {
                try {
                    Class<?> qc = Class.forName("Q6.c");
                    java.util.Map<String, List<org.nobody.multitts.tts.speaker.Speaker>> byGrp = new java.util.LinkedHashMap<>();
                    for (int i = 0; i < spArr.length(); i++) {
                        JSONObject o = spArr.optJSONObject(i);
                        if (o == null) continue;
                        org.nobody.multitts.tts.speaker.Speaker sp = new org.nobody.multitts.tts.speaker.Speaker();
                        sp.id = o.optString("id", "");
                        sp.code = o.optString("code", "");
                        sp.group = o.optString("group", "");
                        sp.param = o.optString("param", "");
                        sp.name = o.optString("name", "");
                        sp.locale = o.optString("locale", "zh-CN");
                        sp.desc = o.optString("desc", "");
                        sp.note = o.optString("note", "");
                        sp.sampleRate = o.optInt("sampleRate", 24000);
                        sp.type = (short) o.optInt("type", 1);
                        sp.gender = (short) o.optInt("gender", 0);
                        if (!TextUtils.isEmpty(sp.group) && !TextUtils.isEmpty(sp.id)) {
                            byGrp.computeIfAbsent(sp.group, k -> new ArrayList<>()).add(sp);
                        }
                    }
                    for (java.util.Map.Entry<String, List<org.nobody.multitts.tts.speaker.Speaker>> e : byGrp.entrySet()) {
                        qc.getMethod("a0", String.class, List.class).invoke(null, e.getKey(), e.getValue());
                    }
                    qc.getMethod("Z").invoke(null);
                } catch (Throwable ignored) {}
            }

            JSONObject aiPrefsObj = root.optJSONObject("cloudPrefs");
            if (aiPrefsObj != null) {
                SharedPreferences.Editor ced = ctx.getSharedPreferences("cloud_tts_prefs", Context.MODE_PRIVATE).edit();
                java.util.Iterator<String> keys = aiPrefsObj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if ("ai_auto_book_prefix".equals(k)) continue;
                    Object v = aiPrefsObj.opt(k);
                    if (v instanceof Boolean) ced.putBoolean(k, (Boolean) v);
                    else if (v instanceof Integer) ced.putInt(k, (Integer) v);
                    else if (v instanceof Long) ced.putLong(k, (Long) v);
                    else if (v instanceof Double) ced.putFloat(k, ((Double) v).floatValue());
                    else if (v instanceof String) ced.putString(k, (String) v);
                }
                ced.apply();
            }

            SharedPreferences.Editor ed = ctx.getSharedPreferences("cloud_tts_ui", Context.MODE_PRIVATE).edit();
            String aud = root.optString("auditionText", "");
            if (!TextUtils.isEmpty(aud)) ed.putString("audition_text", aud);
            String sort = root.optString("engineSortOrder", "");
            if (!TextUtils.isEmpty(sort)) ed.putString("engine_sort_order", sort);
            ed.apply();

            String[][] yamlFiles = {
                    {"replacesYaml", "replaces.yaml"},
                    {"rolesYaml", "roles.yaml"},
                    {"voicePoolYaml", "voice_pool.yaml"}
            };
            for (String[] yf : yamlFiles) {
                String content = root.optString(yf[0], "");
                if (!TextUtils.isEmpty(content)) {
                    writeUtf8(new File(ctx.getFilesDir(), yf[1]), content);
                }
            }
            lastVoicePoolRestoreCount = -1;
            lastVoicePoolRestoreError = "";
            String vpYaml = root.optString("voicePoolYaml", "");
            if (!TextUtils.isEmpty(vpYaml)) {
                String[] errOut = new String[1];
                lastVoicePoolRestoreCount = restoreVoicePoolIntoHostDb(ctx, vpYaml, errOut);
                lastVoicePoolRestoreError = errOut[0] == null ? "" : errOut[0];
            }

            JSONArray vpArr = root.optJSONArray("voicePairs");
            if (vpArr != null && vpArr.length() > 0) {
                try {
                    Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                    java.lang.reflect.Constructor<?> ctor = vpCls.getConstructor(String.class, String.class);
                    java.lang.reflect.Method addMethod = vpCls.getMethod("add", vpCls);
                    for (int i = 0; i < vpArr.length(); i++) {
                        JSONObject o = vpArr.optJSONObject(i);
                        if (o == null) continue;
                        String person = o.optString("person", "");
                        String voice = o.optString("voice", "");
                        if (!TextUtils.isEmpty(person) && !TextUtils.isEmpty(voice)) {
                            addMethod.invoke(null, ctor.newInstance(person, voice));
                        }
                    }
                    DialogueContextTracker.invalidateVoicePairCache();
                } catch (Throwable ignored) {}
            }
            HostBridge.ensureRoleCacheCapacity(ctx, 500);
            DialogueContextTracker.invalidateVoicePairCache();
            CloudTtsConfig.invalidateRuntimeEngineCache();
            HostBridge.reloadHostCaches();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 解析 voicePoolYaml 并写回宿主 Room 数据库的 VoiceItem 表（按列名动态探测表名），
     * 再配合 HostBridge.reloadVoicePoolCaches() 立即刷入内存与 UI。
     */
    static int restoreVoicePoolIntoHostDb(Context ctx, String yaml) {
        return restoreVoicePoolIntoHostDb(ctx, yaml, null);
    }

    static int restoreVoicePoolIntoHostDb(Context ctx, String yaml, String[] outError) {
        if (ctx == null || TextUtils.isEmpty(yaml)) return 0;
        java.util.List<String[]> items = new java.util.ArrayList<>();
        String curGroup = "";
        String curName = "";
        String curValue = "";
        boolean curActive = true;
        boolean inItem = false;
        for (String rawLine : yaml.split("\r?\n")) {
            String t = rawLine.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            if (!rawLine.startsWith(" ") && !rawLine.startsWith("\t") && !t.startsWith("-") && t.endsWith(":")) {
                if (inItem && !curGroup.isEmpty() && !curValue.isEmpty()) {
                    items.add(new String[]{curGroup, curName, curValue, curActive ? "1" : "0"});
                }
                curGroup = stripYamlQuotes(t.substring(0, t.length() - 1).trim());
                inItem = false;
                curName = ""; curValue = ""; curActive = true;
                continue;
            }
            if (t.startsWith("-")) {
                if (inItem && !curGroup.isEmpty() && !curValue.isEmpty()) {
                    items.add(new String[]{curGroup, curName, curValue, curActive ? "1" : "0"});
                }
                inItem = true;
                curName = ""; curValue = ""; curActive = true;
                t = t.substring(1).trim();
                if (t.isEmpty()) continue;
            }
            int colon = t.indexOf(':');
            if (inItem && colon > 0) {
                String k = t.substring(0, colon).trim();
                String v = stripYamlQuotes(t.substring(colon + 1).trim());
                if ("group".equals(k) && !v.isEmpty()) curGroup = v;
                else if ("name".equals(k)) curName = v;
                else if ("value".equals(k)) curValue = v;
                else if ("activate".equals(k)) curActive = !"false".equalsIgnoreCase(v) && !"0".equals(v);
            }
        }
        if (inItem && !curGroup.isEmpty() && !curValue.isEmpty()) {
            items.add(new String[]{curGroup, curName, curValue, curActive ? "1" : "0"});
        }
        if (items.isEmpty()) return 0;

        int restored = 0;
        String[] dbNames = ctx.databaseList();
        if (dbNames == null) return 0;
        Class<?> viCls = null;
        try { viCls = Class.forName("org.nobody.multitts.tts.role.VoiceItem"); } catch (Throwable ignored) {}
        for (String dbName : dbNames) {
            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
            File dbFile = ctx.getDatabasePath(dbName);
            if (dbFile == null || !dbFile.exists()) continue;
            android.database.sqlite.SQLiteDatabase db = null;
            try {
                db = android.database.sqlite.SQLiteDatabase.openDatabase(
                        dbFile.getAbsolutePath(), null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE);
                String targetTbl = findVoiceItemTable(db);
                if (targetTbl == null) continue;
                db.beginTransaction();
                try {
                    for (String[] row : items) {
                        String grp = row[0];
                        String nm = row[1];
                        String val = row[2];
                        boolean act = "1".equals(row[3]);
                        String id = grp + "_" + val;
                        if (viCls != null) {
                            try {
                                Object vi = viCls.getConstructor(String.class, String.class, String.class)
                                        .newInstance(grp, nm, val);
                                viCls.getField("activate").setBoolean(vi, act);
                                viCls.getMethod("fillId").invoke(vi);
                                Object realId = viCls.getField("id").get(vi);
                                if (realId instanceof String && !((String) realId).isEmpty()) {
                                    id = (String) realId;
                                }
                            } catch (Throwable ignored) {}
                        }
                        String sql = "INSERT OR REPLACE INTO `" + targetTbl
                                + "` (`id`,`group`,`activate`,`name`,`value`) VALUES (?,?,?,?,?)";
                        db.execSQL(sql, new Object[]{id, grp, act ? 1 : 0, nm, val});
                        restored++;
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                try {
                    android.database.Cursor wc = db.rawQuery("PRAGMA wal_checkpoint(PASSIVE)", null);
                    if (wc != null) wc.close();
                } catch (Throwable ignored) {}
                if (restored > 0) break;
            } catch (Throwable t) {
                if (outError != null && (outError[0] == null || outError[0].isEmpty())) {
                    String m = t.getMessage();
                    outError[0] = t.getClass().getSimpleName() + (m == null ? "" : ": " + m);
                }
            } finally {
                if (db != null) try { db.close(); } catch (Throwable ignored) {}
            }
        }
        if (restored > 0) {
            mergeVoiceItemsIntoHostMemory(items);
        }
        if (restored == 0 && outError != null && (outError[0] == null || outError[0].isEmpty())) {
            outError[0] = "未找到宿主声音池数据表";
        }
        return restored;
    }

    @SuppressWarnings("unchecked")
    private static void mergeVoiceItemsIntoHostMemory(java.util.List<String[]> items) {
        if (items == null || items.isEmpty()) return;
        try {
            Class<?> o6j = Class.forName("O6.j");
            Class<?> viCls = Class.forName("org.nobody.multitts.tts.role.VoiceItem");
            java.lang.reflect.Field fField = o6j.getField("f");
            Object mapObj = fField.get(null);
            java.util.Map<String, java.util.List<Object>> map;
            if (mapObj instanceof java.util.Map) {
                map = (java.util.Map<String, java.util.List<Object>>) mapObj;
            } else {
                map = new java.util.LinkedHashMap<>();
                fField.set(null, map);
            }
            java.lang.reflect.Constructor<?> ctor = viCls.getConstructor(String.class, String.class, String.class);
            java.lang.reflect.Field actField = viCls.getField("activate");
            java.lang.reflect.Field idField = viCls.getField("id");
            java.lang.reflect.Method fillId = viCls.getMethod("fillId");
            for (String[] row : items) {
                String grp = row[0];
                String nm = row[1];
                String val = row[2];
                boolean act = "1".equals(row[3]);
                Object vi = ctor.newInstance(grp, nm, val);
                actField.setBoolean(vi, act);
                fillId.invoke(vi);
                Object newIdObj = idField.get(vi);
                String newId = (newIdObj instanceof String) ? (String) newIdObj : (grp + "_" + val);

                java.util.List<Object> list = map.get(grp);
                if (list == null) {
                    list = new java.util.ArrayList<>();
                    map.put(grp, list);
                }
                boolean replaced = false;
                for (int i = 0; i < list.size(); i++) {
                    Object cur = list.get(i);
                    if (cur == null) continue;
                    Object curIdObj = idField.get(cur);
                    if (newId.equals(curIdObj)) {
                        list.set(i, vi);
                        replaced = true;
                        break;
                    }
                }
                if (!replaced) {
                    list.add(vi);
                }
            }
            try { o6j.getMethod("c").invoke(null); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {
        }
    }

    private static String findVoiceItemTable(android.database.sqlite.SQLiteDatabase db) {
        android.database.Cursor c = null;
        try {
            c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null);
            while (c.moveToNext()) {
                String tbl = c.getString(0);
                if (tbl == null || tbl.startsWith("sqlite_") || tbl.startsWith("android_") || tbl.startsWith("room_")) continue;
                java.util.Set<String> cols = new java.util.HashSet<>();
                android.database.Cursor tc = null;
                try {
                    tc = db.rawQuery("PRAGMA table_info(`" + tbl + "`)", null);
                    while (tc.moveToNext()) cols.add(tc.getString(1));
                } catch (Throwable ignored) {
                } finally {
                    if (tc != null) tc.close();
                }
                if (cols.contains("id") && cols.contains("group") && cols.contains("name")
                        && cols.contains("value") && cols.contains("activate")) {
                    return tbl;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }


    @SuppressWarnings("unchecked")
    private static String exportLiveVoicePoolYaml(int[] outCount, String[] outErr) {
        try {
            Class<?> o6j = Class.forName("O6.j");
            Object mapObj = o6j.getField("f").get(null);
            if (!(mapObj instanceof java.util.Map)) {
                if (outErr != null) outErr[0] = "O6.j.f 不是 Map";
                return "";
            }
            java.util.Map<?, ?> map = (java.util.Map<?, ?>) mapObj;
            if (map.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            int count = 0;
            Class<?> viCls = Class.forName("org.nobody.multitts.tts.role.VoiceItem");
            java.lang.reflect.Field actField = viCls.getField("activate");
            java.lang.reflect.Field grpField = viCls.getField("group");
            java.lang.reflect.Field nameField = viCls.getField("name");
            java.lang.reflect.Field valField = viCls.getField("value");
            for (java.util.Map.Entry<?, ?> entry : map.entrySet()) {
                Object k = entry.getKey();
                Object v = entry.getValue();
                if (!(v instanceof java.util.List)) continue;
                java.util.List<?> list = (java.util.List<?>) v;
                if (list.isEmpty()) continue;
                String grp = k == null ? "" : String.valueOf(k);
                sb.append(quoteYamlKeyOrVal(grp)).append(":\n");
                for (Object item : list) {
                    if (item == null) continue;
                    boolean act = actField.getBoolean(item);
                    Object go = grpField.get(item);
                    Object no = nameField.get(item);
                    Object vo = valField.get(item);
                    String ig = go == null ? grp : String.valueOf(go);
                    String nm = no == null ? "" : String.valueOf(no);
                    String val = vo == null ? "" : String.valueOf(vo);
                    if (val.isEmpty()) continue;
                    sb.append("  - activate: ").append(act ? "true" : "false").append("\n")
                            .append("    group: ").append(quoteYamlKeyOrVal(ig)).append("\n")
                            .append("    name: ").append(quoteYamlKeyOrVal(nm)).append("\n")
                            .append("    value: ").append(quoteYamlKeyOrVal(val)).append("\n");
                    count++;
                }
            }
            if (outCount != null) outCount[0] = count;
            return sb.toString();
        } catch (Throwable t) {
            if (outErr != null) outErr[0] = "O6.j.f:" + t.getClass().getSimpleName() + ":" + t.getMessage();
            return "";
        }
    }

    private static String exportVoicePoolFromHostDb(Context ctx, int[] outCount, String[] outErr) {
        if (ctx == null) return "";
        String[] dbNames = ctx.databaseList();
        if (dbNames == null) return "";
        for (String dbName : dbNames) {
            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
            File dbFile = ctx.getDatabasePath(dbName);
            if (dbFile == null || !dbFile.exists()) continue;
            android.database.sqlite.SQLiteDatabase db = null;
            android.database.Cursor c = null;
            try {
                db = android.database.sqlite.SQLiteDatabase.openDatabase(
                        dbFile.getAbsolutePath(), null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                String targetTbl = findVoiceItemTable(db);
                if (targetTbl == null) continue;
                java.util.LinkedHashMap<String, java.util.List<String[]>> grouped = new java.util.LinkedHashMap<>();
                c = db.rawQuery("SELECT `group`,`name`,`value`,`activate` FROM `" + targetTbl + "`", null);
                int count = 0;
                while (c.moveToNext()) {
                    String grp = c.getString(0);
                    String nm = c.getString(1);
                    String val = c.getString(2);
                    int act = c.getInt(3);
                    if (val == null || val.isEmpty()) continue;
                    if (grp == null) grp = "通用";
                    if (nm == null) nm = "";
                    java.util.List<String[]> list = grouped.get(grp);
                    if (list == null) {
                        list = new java.util.ArrayList<>();
                        grouped.put(grp, list);
                    }
                    list.add(new String[]{grp, nm, val, act != 0 ? "true" : "false"});
                    count++;
                }
                if (count > 0) {
                    StringBuilder sb = new StringBuilder();
                    for (java.util.Map.Entry<String, java.util.List<String[]>> e : grouped.entrySet()) {
                        sb.append(quoteYamlKeyOrVal(e.getKey())).append(":\n");
                        for (String[] row : e.getValue()) {
                            sb.append("  - activate: ").append(row[3]).append("\n")
                                    .append("    group: ").append(quoteYamlKeyOrVal(row[0])).append("\n")
                                    .append("    name: ").append(quoteYamlKeyOrVal(row[1])).append("\n")
                                    .append("    value: ").append(quoteYamlKeyOrVal(row[2])).append("\n");
                        }
                    }
                    if (outCount != null) outCount[0] = count;
                    return sb.toString();
                }
            } catch (Throwable t) {
                if (outErr != null) outErr[0] = "DB:" + t.getClass().getSimpleName() + ":" + t.getMessage();
            } finally {
                if (c != null) try { c.close(); } catch (Throwable ignored) {}
                if (db != null) try { db.close(); } catch (Throwable ignored) {}
            }
        }
        return "";
    }

    private static String quoteYamlKeyOrVal(String s) {
        if (s == null) return "''";
        if (s.isEmpty() || s.contains(":") || s.contains("#") || s.contains("'") || s.contains("\"")
                || s.startsWith(" ") || s.endsWith(" ")) {
            return "'" + s.replace("'", "''") + "'";
        }
        return s;
    }

    private static String stripYamlQuotes(String s) {
        if (s == null || s.length() < 2) return s == null ? "" : s;
        if ((s.startsWith("'") && s.endsWith("'")) || (s.startsWith("\"") && s.endsWith("\""))) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static void exportToClipboard(Activity activity) {
        String json = exportFullBackupJson(activity, false);
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("MultiTTS_Backup", json));
            Toast.makeText(activity, "已复制全量备份 JSON 到剪贴板", Toast.LENGTH_SHORT).show();
        }
    }

    private static boolean tryMkcolParent(String fileUrlStr, String user, String pass) {
        try {
            int lastSlash = fileUrlStr.lastIndexOf('/');
            if (lastSlash <= 8) return false;
            String parentUrl = fileUrlStr.substring(0, lastSlash + 1);
            HttpURLConnection mk = (HttpURLConnection) new URL(parentUrl).openConnection();
            try {
                mk.setRequestMethod("MKCOL");
                mk.setConnectTimeout(8000);
                mk.setReadTimeout(8000);
                if (!TextUtils.isEmpty(user)) {
                    String auth = Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                    mk.setRequestProperty("Authorization", "Basic " + auth);
                }
                int c = mk.getResponseCode();
                return (c >= 200 && c < 300) || c == 405;
            } finally {
                try { mk.disconnect(); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void uploadWebDav(final Activity act, final String urlStr, final String user, final String pass) {
        if (TextUtils.isEmpty(urlStr)) {
            Toast.makeText(act, "请填写 WebDAV 地址", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!SynthesisLimiter.runCriticalBackground(() -> {
            HttpURLConnection conn = null;
            try {
                final String payload = exportFullBackupJson(act);
                byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setRequestMethod("PUT");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bytes.length);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                if (!TextUtils.isEmpty(user)) {
                    String auth = Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                    conn.setRequestProperty("Authorization", "Basic " + auth);
                }
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
                int code = conn.getResponseCode();
                try (InputStream drain = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream()) {
                    if (drain != null) {
                        byte[] tmp = new byte[1024];
                        while (drain.read(tmp) != -1) {}
                    }
                } catch (Throwable ignored) {}
                if (code == 409) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                    conn = null;
                    if (tryMkcolParent(urlStr, user, pass)) {
                        conn = (HttpURLConnection) new URL(urlStr).openConnection();
                        conn.setRequestMethod("PUT");
                        conn.setDoOutput(true);
                        conn.setFixedLengthStreamingMode(bytes.length);
                        conn.setConnectTimeout(10000);
                        conn.setReadTimeout(15000);
                        if (!TextUtils.isEmpty(user)) {
                            String auth = Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                            conn.setRequestProperty("Authorization", "Basic " + auth);
                        }
                        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(bytes);
                        }
                        code = conn.getResponseCode();
                        try (InputStream drain2 = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream()) {
                            if (drain2 != null) {
                                byte[] tmp = new byte[1024];
                                while (drain2.read(tmp) != -1) {}
                            }
                        } catch (Throwable ignored) {}
                    }
                }
                final boolean ok = (code >= 200 && code < 300);
                final String msg;
                if (ok) {
                    msg = "WebDAV 备份上传成功";
                } else if (code == 401) {
                    msg = "WebDAV 鉴权失败 (401)：请检查邮箱账号与应用专用密码";
                } else if (code == 403) {
                    msg = "WebDAV 无权写入 (403)：不能放根目录，须先建子目录且以 /backup.json 结尾";
                } else if (code == 409) {
                    msg = "WebDAV 目录不存在 (409)：请先在网盘新建对应子文件夹";
                } else {
                    msg = "WebDAV 上传失败 (HTTP " + code + ")";
                }
                CloudThemeHelper.safeRunOnUi(act, () -> CloudThemeHelper.safeToast(act, msg, Toast.LENGTH_LONG));
            } catch (final Throwable t) {
                CloudThemeHelper.safeRunOnUi(act, () -> CloudThemeHelper.safeToast(act, "WebDAV 上传异常: " + t.getMessage(), Toast.LENGTH_SHORT));
            } finally {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }
        })) {
            CloudThemeHelper.safeToast(act, "后台任务队列繁忙，请稍后重试", Toast.LENGTH_SHORT);
        } else {
            Toast.makeText(act, "正在上传备份…", Toast.LENGTH_SHORT).show();
        }
    }

    private static void restoreWebDav(final Activity act, final String urlStr, final String user, final String pass, final Runnable onRestored) {
        if (TextUtils.isEmpty(urlStr)) {
            Toast.makeText(act, "请填写 WebDAV 地址", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!SynthesisLimiter.runCriticalBackground(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                if (!TextUtils.isEmpty(user)) {
                    String auth = Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                    conn.setRequestProperty("Authorization", "Basic " + auth);
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    CloudThemeHelper.safeRunOnUi(act, () -> CloudThemeHelper.safeToast(act, "拉取失败 (HTTP " + code + ")", Toast.LENGTH_SHORT));
                    return;
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (InputStream is = conn.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    int total = 0;
                    final int maxBytes = 16 * 1024 * 1024;
                    while ((n = is.read(buf)) != -1) {
                        total += n;
                        if (total > maxBytes) throw new java.io.IOException("WebDAV 备份文件超过 16MB 上限");
                        bos.write(buf, 0, n);
                    }
                }
                final boolean ok = importFullBackupJson(act, new String(bos.toByteArray(), StandardCharsets.UTF_8));
                CloudThemeHelper.safeRunOnUi(act, () -> {
                    CloudThemeHelper.safeToast(act, ok ? "WebDAV 备份已恢复" : "备份格式无效", Toast.LENGTH_SHORT);
                    if (ok && onRestored != null) onRestored.run();
                });
            } catch (final Throwable t) {
                CloudThemeHelper.safeRunOnUi(act, () -> CloudThemeHelper.safeToast(act, "WebDAV 恢复异常: " + t.getMessage(), Toast.LENGTH_SHORT));
            } finally {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }
        })) {
            CloudThemeHelper.safeToast(act, "后台任务队列繁忙，请稍后重试", Toast.LENGTH_SHORT);
        } else {
            Toast.makeText(act, "正在拉取 WebDAV 备份…", Toast.LENGTH_SHORT).show();
        }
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
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, f.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(txt.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (Exception e) {
            try { tmp.delete(); } catch (Throwable ignored) {}
            throw e;
        }
        if (!tmp.renameTo(f)) {
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(txt.getBytes(StandardCharsets.UTF_8));
            } finally {
                try { tmp.delete(); } catch (Throwable ignored) {}
            }
        }
    }
}
