package org.nobody.multitts.cloud.ui;

import org.nobody.multitts.cloud.AppUpdateChecker;
import org.nobody.multitts.cloud.EngineHealthMonitor;
import org.nobody.multitts.cloud.SynthesisLimiter;
import org.nobody.multitts.cloud.TtsDiagnostics;
import org.nobody.multitts.cloud.HostBridge;
import org.nobody.multitts.cloud.NativeAlignChecker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.nobody.multitts.cloud.AiConfigHelper;
import org.nobody.multitts.cloud.CloudAiTtsEngine;
import org.nobody.multitts.cloud.CloudTtsConfig;
import org.nobody.multitts.cloud.DialogueContextTracker;
import org.nobody.multitts.cloud.CloudTtsProviderType;
import org.nobody.multitts.cloud.SecretRedactor;
import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

public class CloudEngineActivity extends Activity {

    private LinearLayout listContainer;
    private TextView tabVoice;
    private TextView tabEngine;
    private TextView tabAi;
    private TextView sortBtn;
    private TextView fab;
    private boolean showingVoices = false;
    private boolean showingAi = false;
    private final Object trackLock = new Object();
    private final java.util.concurrent.atomic.AtomicInteger trackSession = new java.util.concurrent.atomic.AtomicInteger(0);
    private AudioTrack activeTrack;
    private boolean isNight = false;

    public static final String EXTRA_PICK_VOICE_DICT = "extra_pick_voice_dict";
    public static final String EXTRA_PICK_BOOK_FILE = "extra_pick_book_file";
    public static final String EXTRA_PICK_BOOK_ROLES = "extra_pick_book_roles";
    private static final int REQ_PICK_VOICE_DICT = 9531;
    private static final int REQ_PICK_BOOK_FILE = 9532;
    private static final int REQ_PICK_BOOK_ROLES = 9533;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 只在首次创建时拉选择器：否则旋转屏幕会用同一个 Intent 再拉一次，看起来像闪退；
        // 重建时直接收掉，避免留一个没有布局的空白窗口
        boolean pickMode = getIntent() != null
                && (getIntent().getBooleanExtra(EXTRA_PICK_VOICE_DICT, false)
                || getIntent().getBooleanExtra(EXTRA_PICK_BOOK_FILE, false)
                || getIntent().getBooleanExtra(EXTRA_PICK_BOOK_ROLES, false));
        if (pickMode && savedInstanceState != null) {
            finish();
            return;
        }
        if (pickMode) {
            int req = REQ_PICK_VOICE_DICT;
            if (getIntent().getBooleanExtra(EXTRA_PICK_BOOK_FILE, false)) req = REQ_PICK_BOOK_FILE;
            else if (getIntent().getBooleanExtra(EXTRA_PICK_BOOK_ROLES, false)) req = REQ_PICK_BOOK_ROLES;
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            try {
                startActivityForResult(pick, req);
            } catch (Throwable t) {
                Toast.makeText(this, "无法打开文件选择器：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                finish();
            }
            return;
        }
        isNight = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;

        Window win = getWindow();
        if (win != null) {
            win.setStatusBarColor(CloudThemeHelper.topBar(this));
            win.setNavigationBarColor(cSurface());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                View decor = win.getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (!isNight) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                } else {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                }
                decor.setSystemUiVisibility(flags);
            }
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(cSurface());
        root.setFitsSystemWindows(true);

        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.VERTICAL);

        // Top App Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(10), dp(16), dp(8));

        TextView back = new TextView(this);
        back.setText("←");
        back.setTextSize(20);
        back.setGravity(Gravity.CENTER);
        back.setTextColor(CloudThemeHelper.onTopBar(this));
        GradientDrawable backBg = new GradientDrawable();
        backBg.setShape(GradientDrawable.OVAL);
        backBg.setColor(CloudThemeHelper.topBarActionBg(this));
        back.setBackground(backBg);
        back.setElevation(dp(2));
        back.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        backLp.rightMargin = dp(12);
        topBar.addView(back, backLp);

        TextView title = new TextView(this);
        title.setText("朗读引擎与音色");
        title.setTextSize(18);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setTextColor(CloudThemeHelper.onTopBar(this));
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView moreBtn = new TextView(this);
        moreBtn.setText("⋮");
        moreBtn.setTextSize(20);
        moreBtn.setGravity(Gravity.CENTER);
        moreBtn.setTextColor(CloudThemeHelper.onTopBar(this));
        GradientDrawable moreBg = new GradientDrawable();
        moreBg.setShape(GradientDrawable.OVAL);
        moreBg.setColor(CloudThemeHelper.topBarActionBg(this));
        moreBtn.setBackground(moreBg);
        moreBtn.setElevation(dp(2));
        sortBtn = new TextView(this);
        sortBtn.setText("排序");
        sortBtn.setTextSize(12);
        sortBtn.setTextColor(CloudThemeHelper.onTopBar(this));
        sortBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        sortBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable sortBg = new GradientDrawable();
        sortBg.setColor(CloudThemeHelper.topBarActionBg(this));
        sortBg.setCornerRadius(dp(14));
        sortBtn.setBackground(sortBg);
        sortBtn.setElevation(dp(2));
        sortBtn.setOnClickListener(v -> showTopBarSortDialog());
        LinearLayout.LayoutParams sortLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topBar.addView(sortBtn, sortLp);

        main.addView(topBar);

        // Segmented Pill Tab Bar
        LinearLayout tabWrap = new LinearLayout(this);
        tabWrap.setOrientation(LinearLayout.HORIZONTAL);
        tabWrap.setPadding(dp(4), dp(4), dp(4), dp(4));
        GradientDrawable tabTrackBg = new GradientDrawable();
        tabTrackBg.setColor(cCard());
        tabTrackBg.setCornerRadius(dp(16));
        tabWrap.setBackground(tabTrackBg);

        tabVoice = makeTab("音色", false);
        tabEngine = makeTab("语音引擎", true);
        tabAi = makeTab("文本分析 AI", false);
        tabVoice.setOnClickListener(v -> {
            if (!showingVoices || showingAi) {
                showingVoices = true;
                showingAi = false;
                updateTabStyles();
                reloadContent();
                org.nobody.multitts.cloud.AppUpdateChecker.silentCheckIfNeeded(this);
            }
        });
        tabEngine.setOnClickListener(v -> {
            if (showingVoices || showingAi) {
                showingVoices = false;
                showingAi = false;
                updateTabStyles();
                reloadContent();
            }
        });
        tabAi.setOnClickListener(v -> {
            if (!showingAi) {
                showingVoices = false;
                showingAi = true;
                updateTabStyles();
                reloadContent();
            }
        });
        tabWrap.addView(tabVoice, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));
        tabWrap.addView(tabEngine, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));
        tabWrap.addView(tabAi, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));

        LinearLayout.LayoutParams tabWrapLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabWrapLp.setMargins(dp(16), dp(4), dp(16), dp(10));
        main.addView(tabWrap, tabWrapLp);

        View divider = new View(this);
        divider.setBackgroundColor(cDivider());
        main.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(dp(16), dp(10), dp(16), dp(88));
        scroll.addView(listContainer);
        main.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(main);

        fab = new TextView(this);
        fab.setText("+ 添加引擎");
        fab.setTextSize(13);
        fab.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        fab.setTextColor(cOnPrimaryContainer());
        fab.setGravity(Gravity.CENTER);
        fab.setPadding(dp(18), dp(14), dp(18), dp(14));
        GradientDrawable fabBg = new GradientDrawable();
        fabBg.setColor(cPrimaryContainer());
        fabBg.setCornerRadius(dp(16));
        fab.setBackground(fabBg);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            fab.setElevation(dp(4));
        }
        fab.setOnClickListener(v -> {
            if (showingAi) {
                AiConfigHelper.showAddPlatformPresetDialog(this, this::reloadContent);
                return;
            }
            // 统一走 CloudThemeHelper.showActionList，禁止再用 PopupMenu（系统列表样式会把 MD3 割裂）
            CloudTtsProviderType[] values = CloudTtsProviderType.values();
            List<CloudThemeHelper.Item> items = new ArrayList<>();
            for (CloudTtsProviderType t : values) {
                String sub = !TextUtils.isEmpty(t.defaultModel) ? t.defaultModel : "模型自填";
                items.add(new CloudThemeHelper.Item(t.displayName, sub,
                        t.usesInstruction ? "支持指令" : null, false, "＋ 添加"));
            }
            items.add(new CloudThemeHelper.Item("自定义 HTTP 协议 TTS", "脚本 / 任意 HTTP 接口",
                    "自建服务", true, "＋ 添加"));
            CloudThemeHelper.showActionList(this, "添加语音引擎",
                    "选一个平台，接口地址与默认模型会自动填好", null, items, idx -> {
                        if (idx < 0) return;
                        if (idx < values.length) {
                            AddCloudEngineBottomSheet.show(this, values[idx], e -> reloadContent());
                        } else {
                            AddCloudEngineBottomSheet.showCustomHttpDialog(this, null, e -> reloadContent());
                        }
                    });
        });

        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fabLp.gravity = Gravity.BOTTOM | Gravity.END;
        fabLp.rightMargin = dp(20);
        fabLp.bottomMargin = dp(24);
        root.addView(fab, fabLp);

        setContentView(root);
        CloudThemeHelper.applyEdgeToEdgeInsets(this, root, topBar);
        CloudThemeHelper.ensureNotificationPermission(this);
        reloadContent();
        migrateLegacyHugeAudioAsync();
    }

    private void migrateLegacyHugeAudioAsync() {
        SynthesisLimiter.runBackground(() -> {
            try {
                java.io.File dir = new java.io.File(getFilesDir(), "cloud_clone_audio");
                List<Engine> all = loadEnginesViaReflection();
                boolean changedAny = false;
                for (Engine e : all) {
                    if (!CloudTtsProviderType.isCloudType(e.type)) continue;
                    CloudTtsConfig cfg = CloudTtsConfig.fromEngine(e);
                    if (!TextUtils.isEmpty(cfg.referenceAudioBase64)
                            && !cfg.referenceAudioBase64.startsWith("cloud_file:")
                            && (cfg.referenceAudioBase64.startsWith("data:audio/") || cfg.referenceAudioBase64.length() > 512)) {
                        if (!dir.exists()) dir.mkdirs();
                        String fname = "mig_eng_" + java.util.UUID.randomUUID().toString().substring(0, 8) + ".txt";
                        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(new java.io.File(dir, fname))) {
                            fos.write(cfg.referenceAudioBase64.getBytes("UTF-8"));
                        }
                        cfg.referenceAudioBase64 = "cloud_file:" + fname;
                        CloudTtsConfig.prepareStoredEngine(getApplicationContext(), e, cfg);
                        try {
                            Class.forName("K6.d").getMethod("l", Engine.class).invoke(null, e);
                            changedAny = true;
                        } catch (Throwable ignored) {}
                    }
                    List<Speaker> spList = loadSpeakersForGroupViaReflection(e.code);
                    boolean spChanged = false;
                    List<Speaker> updatedList = new ArrayList<>();
                    for (Speaker sp : spList) {
                        if (!TextUtils.isEmpty(sp.param)
                                && !sp.param.startsWith("cloud_file:")
                                && (sp.param.startsWith("data:audio/") || sp.param.length() > 512)) {
                            if (!dir.exists()) dir.mkdirs();
                            String fname = "mig_sp_" + java.util.UUID.randomUUID().toString().substring(0, 8) + ".txt";
                            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(new java.io.File(dir, fname))) {
                                fos.write(sp.param.getBytes("UTF-8"));
                            }
                            sp.param = "cloud_file:" + fname;
                            spChanged = true;
                        }
                        if (TextUtils.isEmpty(sp.code) || !sp.code.matches("^[a-zA-Z0-9_]+$")) {
                            if (TextUtils.isEmpty(sp.param) && !TextUtils.isEmpty(sp.code)) {
                                sp.param = sp.code;
                            }
                            sp.code = AddCloudEngineBottomSheet.sanitizeSpeakerCode(sp.code, e.code + "_sp");
                            spChanged = true;
                        }
                        updatedList.add(sp);
                    }
                    if (spChanged) {
                        try {
                            Class<?> qc = Class.forName("Q6.c");
                            qc.getMethod("a0", String.class, List.class).invoke(null, e.code, updatedList);
                            qc.getMethod("Z").invoke(null);
                            changedAny = true;
                        } catch (Throwable ignored) {}
                    }
                }
                if (changedAny) {
                    HostBridge.reloadHostCaches();
                    CloudThemeHelper.safeRunOnUi(this, this::reloadContent);
                }
            } catch (Throwable ignored) {}
        });
    }

    public static void showCloudBackupDialog(final Activity act, final Runnable onImported) {
        if (act == null || act.isFinishing()) return;
        CloudThemeHelper.showMessage(act, "云端配置导入/导出",
                "可将当前云端 AI 引擎配置复制到剪贴板，或从剪贴板恢复。",
                new CloudThemeHelper.MsgAction("复制到剪贴板", true, () -> exportCloudBackupToClipboard(act)),
                new CloudThemeHelper.MsgAction("从剪贴板恢复", false, () -> importCloudBackupFromClipboard(act, onImported)),
                new CloudThemeHelper.MsgAction("取消", false, null));
    }

    public static void showStatsAndCacheDialog(final Activity act) {
        if (act == null || act.isFinishing()) return;
        String summary = CloudAiTtsEngine.getStatsSummary(act);
        CloudThemeHelper.showMessage(act, "运行监控与缓存", summary,
                new CloudThemeHelper.MsgAction("清空音频缓存", true, () -> {
                    int n = CloudAiTtsEngine.clearAudioCache(act);
                    Toast.makeText(act, "已清理 " + n + " 条缓存音频", Toast.LENGTH_SHORT).show();
                }),
                new CloudThemeHelper.MsgAction("清理孤立克隆文件", false, () -> cleanOrphanedCloneFilesAsync(act)),
                new CloudThemeHelper.MsgAction("关闭", false, null));
    }

    private static void cleanOrphanedCloneFilesAsync(final Activity act) {
        SynthesisLimiter.runBackground(() -> {
            int deleted = 0;
            try {
                java.util.HashSet<String> activeFiles = new java.util.HashSet<>();
                for (Engine e : loadEnginesViaReflection()) {
                    CloudTtsConfig cfg = CloudTtsConfig.fromEngine(e);
                    if (cfg.referenceAudioBase64 != null && cfg.referenceAudioBase64.startsWith("cloud_file:")) {
                        activeFiles.add(cfg.referenceAudioBase64.substring("cloud_file:".length()));
                    }
                    for (Speaker sp : loadSpeakersForGroupViaReflection(e.code)) {
                        if (sp.param != null && sp.param.startsWith("cloud_file:")) {
                            activeFiles.add(sp.param.substring("cloud_file:".length()));
                        }
                    }
                }
                java.io.File dir = new java.io.File(act.getFilesDir(), "cloud_clone_audio");
                java.io.File[] files = dir.listFiles();
                if (files != null) {
                    for (java.io.File f : files) {
                        if (!activeFiles.contains(f.getName()) && f.delete()) {
                            deleted++;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            final int dCount = deleted;
            CloudThemeHelper.safeRunOnUi(act, () -> CloudThemeHelper.safeToast(act, "已清理 " + dCount + " 个孤立克隆音频文件", Toast.LENGTH_SHORT));
        });
    }

    private void showCustomAuditionDialog() {
        String cur = getSharedPreferences("cloud_tts_ui", MODE_PRIVATE)
                .getString("audition_text", "你好，这是云端音色试听测试。");
        CloudThemeHelper.showInput(this, "自定义试听文本", "支持长段落，用于并发测试整段合成", "试听文本", cur, 4, "保存",
                text -> {
                    String val = text == null ? "" : text.trim();
                    if (TextUtils.isEmpty(val)) val = "你好，这是云端音色试听测试。";
                    getSharedPreferences("cloud_tts_ui", MODE_PRIVATE).edit()
                            .putString("audition_text", val).apply();
                    Toast.makeText(this, "已更新试听文本", Toast.LENGTH_SHORT).show();
                }, null);
    }

    private static void exportCloudBackupToClipboard(final Activity act) {
        CloudThemeHelper.showMessage(act, "导出配置到剪贴板",
                "如果仅用于分享给他人，建议选择「脱敏分享」以自动隐藏 API Key。",
                new CloudThemeHelper.MsgAction("脱敏分享（隐藏密钥）", true, () -> performExportBackup(act, true)),
                new CloudThemeHelper.MsgAction("完整备份（含密钥）", false, () -> performExportBackup(act, false)),
                new CloudThemeHelper.MsgAction("取消", false, null));
    }

    private static void performExportBackup(final Activity act, final boolean redactSecrets) {
        SynthesisLimiter.runBackground(() -> {
            try {
                List<Engine> list = loadEnginesViaReflection();
                org.json.JSONArray arr = new org.json.JSONArray();
                for (Engine e : list) {
                    if (e != null && (CloudTtsProviderType.isCloudType(e.type) || isHttpEngine(e))) {
                        org.json.JSONObject obj = new org.json.JSONObject();
                        obj.put("code", e.code != null ? e.code : "");
                        obj.put("name", e.name != null ? e.name : "");
                        obj.put("type", e.type != null ? e.type : "");
                        String fullParam;
                        try {
                            fullParam = CloudTtsConfig.fromEngine(e).toParamJson();
                        } catch (Throwable ignored) {
                            fullParam = e.param != null ? e.param : "";
                        }
                        String param = redactSecrets ? SecretRedactor.redactJsonSecrets(fullParam) : fullParam;
                        String url = e.url != null ? e.url : "";
                        String hdr = e.header != null ? e.header : "";
                        String note = e.note != null ? e.note : "";
                        if (redactSecrets) {
                            url = SecretRedactor.redactUrl(url);
                            hdr = redactHeaderJson(hdr);
                            note = redactNoteJson(note);
                        }
                        obj.put("param", param);
                        obj.put("url", url);
                        obj.put("header", hdr);
                        obj.put("note", note);
                        org.json.JSONArray spArr = new org.json.JSONArray();
                        for (Speaker sp : loadSpeakersForGroupViaReflection(e.code)) {
                            org.json.JSONObject so = new org.json.JSONObject();
                            so.put("id", sp.id != null ? sp.id : "");
                            so.put("code", sp.code != null ? sp.code : "");
                            so.put("name", sp.name != null ? sp.name : "");
                            so.put("locale", sp.locale != null ? sp.locale : "zh-CN");
                            so.put("type", sp.type);
                            so.put("gender", sp.gender);
                            so.put("sampleRate", sp.sampleRate);
                            so.put("speed", (double) sp.speed);
                            so.put("pitch", (double) sp.pitch);
                            so.put("volume", (double) sp.volume);
                            so.put("param", sp.param != null ? sp.param : "");
                            spArr.put(so);
                        }
                        obj.put("speakers", spArr);
                        arr.put(obj);
                    }
                }
                org.json.JSONObject root = new org.json.JSONObject();
                root.put("version", 3);
                root.put("engines", arr);
                List<String> order = CloudTtsConfig.getTopBarOrder(act);
                if (!order.isEmpty()) {
                    root.put("topBarOrder", new org.json.JSONArray(order));
                }
                final String json = root.toString(2);
                final int cnt = arr.length();
                CloudThemeHelper.safeRunOnUi(act, () -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) act.getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("multitts_cloud_backup", json));
                    }
                    String modeLabel = redactSecrets ? "（已脱敏，不含密钥）" : "（含密钥）";
                    Toast.makeText(act, "已导出 " + cnt + " 个引擎配置到剪贴板" + modeLabel, Toast.LENGTH_SHORT).show();
                });
            } catch (Throwable t) {
                CloudThemeHelper.safeRunOnUi(act, () -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    Toast.makeText(act, "备份失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private static String redactNoteJson(String note) {
        if (note == null || note.trim().isEmpty()) return "";
        return SecretRedactor.redactJsonSecrets(note);
    }

    private static String redactNoteJsonLegacy(String note) {
        if (TextUtils.isEmpty(note)) return "";
        try {
            org.json.JSONObject obj = new org.json.JSONObject(note);
            for (String k : new String[] { "apiKey", "secretKey", "appId", "token" }) {
                if (obj.has(k) && !TextUtils.isEmpty(obj.optString(k, ""))) {
                    obj.put(k, "");
                }
            }
            return obj.toString();
        } catch (Throwable ignored) {
            return note;
        }
    }

    private static String redactHeaderJson(String header) {
        if (TextUtils.isEmpty(header)) return "";
        return SecretRedactor.redactJsonSecrets(header);
    }

    private static String redactHeaderJsonLegacy(String header) {
        if (TextUtils.isEmpty(header)) return "";
        try {
            org.json.JSONObject obj = new org.json.JSONObject(header);
            java.util.Iterator<String> it = obj.keys();
            List<String> toClear = new ArrayList<>();
            while (it.hasNext()) {
                String k = it.next();
                String low = k.toLowerCase(java.util.Locale.US);
                if (low.contains("auth") || low.contains("key") || low.contains("token") || low.contains("secret")) {
                    toClear.add(k);
                }
            }
            for (String k : toClear) obj.put(k, "");
            return obj.toString();
        } catch (Throwable ignored) {
            return header;
        }
    }

    private static void importCloudBackupFromClipboard(final Activity act, final Runnable onImported) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) act.getSystemService(CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip().getItemCount() == 0) {
            Toast.makeText(act, "剪贴板为空", Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(act);
        final String raw = cs != null ? cs.toString().trim() : "";
        if (!raw.startsWith("[") && !raw.startsWith("{")) {
            Toast.makeText(act, "剪贴板内容不是有效的云配置 JSON", Toast.LENGTH_SHORT).show();
            return;
        }
        SynthesisLimiter.runBackground(() -> {
            try {
                final org.json.JSONObject root = raw.startsWith("{") ? new org.json.JSONObject(raw) : null;
                org.json.JSONArray arr = root != null ? root.getJSONArray("engines") : new org.json.JSONArray(raw);
                Class<?> qc = Class.forName("Q6.c");
                int imported = 0;
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject eo = arr.getJSONObject(i);
                    Engine e = new Engine();
                    e.code = eo.optString("code");
                    e.name = eo.optString("name");
                    e.type = eo.optString("type");
                    e.url = eo.optString("url");
                    e.param = eo.optString("param");
                    e.header = eo.optString("header", "");
                    e.note = eo.optString("note", "");
                    if (TextUtils.isEmpty(e.code) || (!CloudTtsProviderType.isCloudType(e.type) && !isHttpEngine(e))) continue;
                    CloudTtsConfig.restoreEngines(java.util.Collections.singletonList(e));
                    org.json.JSONArray sps = eo.optJSONArray("speakers");
                    if (sps != null && sps.length() > 0) {
                        List<Speaker> spList = new ArrayList<>();
                        for (int j = 0; j < sps.length(); j++) {
                            org.json.JSONObject so = sps.getJSONObject(j);
                            Speaker sp = new Speaker();
                            sp.group = e.code;
                            sp.id = so.optString("id");
                            sp.code = so.optString("code");
                            sp.name = so.optString("name");
                            sp.param = so.optString("param");
                            sp.locale = so.optString("locale", "zh-CN");
                            sp.desc = so.optString("desc", "");
                            sp.note = "";
                            sp.extendUI = "";
                            sp.avatar = "";
                            sp.sampleRate = so.optInt("sampleRate", 24000);
                            sp.type = (short) so.optInt("type", 1);
                            sp.gender = (short) so.optInt("gender", 0);
                            sp.speed = (float) so.optDouble("speed", 1.0);
                            sp.pitch = (float) so.optDouble("pitch", 1.0);
                            sp.volume = (float) so.optDouble("volume", 1.0);
                            spList.add(sp);
                        }
                        qc.getMethod("a0", String.class, List.class).invoke(null, e.code, spList);
                    }
                    imported++;
                }
                org.json.JSONArray ordArr = root != null ? root.optJSONArray("topBarOrder") : null;
                if (ordArr != null && ordArr.length() > 0) {
                    List<String> ord = new ArrayList<>();
                    for (int i = 0; i < ordArr.length(); i++) {
                        String c = ordArr.optString(i, "").trim();
                        if (!c.isEmpty()) ord.add(c);
                    }
                    if (!ord.isEmpty()) CloudTtsConfig.saveTopBarOrder(act, ord);
                }
                CloudTtsConfig.invalidateRuntimeEngineCache();
                qc.getMethod("Z").invoke(null);
                HostBridge.reloadHostCaches();
                final int count = imported;
                CloudThemeHelper.safeRunOnUi(act, () -> {
                    Toast.makeText(act, "已恢复 " + count + " 个云引擎配置", Toast.LENGTH_LONG).show();
                    if (onImported != null) onImported.run();
                });
            } catch (Throwable t) {
                CloudThemeHelper.safeRunOnUi(act, () -> CloudThemeHelper.safeToast(act, "恢复失败：" + t.getMessage(), Toast.LENGTH_LONG));
            }
        });
    }

    @Override
    protected void onDestroy() {
        stopActiveTrack();
        super.onDestroy();
    }

    private void stopActiveTrack() {
        trackSession.incrementAndGet();
        AudioTrack old;
        synchronized (trackLock) {
            old = activeTrack;
            activeTrack = null;
        }
        if (old != null) {
            try { old.stop(); } catch (Throwable ignored) {}
            try { old.release(); } catch (Throwable ignored) {}
        }
    }

    private void updateTabStyles() {
        applyTabStyle(tabVoice, showingVoices && !showingAi);
        applyTabStyle(tabEngine, !showingVoices && !showingAi);
        if (tabAi != null) {
            applyTabStyle(tabAi, showingAi);
        }
        if (sortBtn != null) {
            sortBtn.setVisibility(showingAi ? View.GONE : View.VISIBLE);
        }
        if (fab != null) {
            if (showingVoices && !showingAi) {
                fab.setVisibility(View.GONE);
            } else {
                fab.setVisibility(View.VISIBLE);
                fab.setText(showingAi ? "+ 添加平台" : "+ 添加引擎");
            }
        }
    }

    private void applyTabStyle(TextView tv, boolean active) {
        tv.setTextColor(active ? cOnPrimaryContainer() : cTextSecondary());
        tv.setTypeface(active ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
        if (active) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(cPrimaryContainer());
            bg.setCornerRadius(dp(12));
            tv.setBackground(bg);
        } else {
            tv.setBackground(null);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_VOICE_DICT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                final android.net.Uri uri = data.getData();
                org.nobody.multitts.cloud.SynthesisLimiter.runBackground(() -> {
                    // fix50：只读文件 + 算数，不落盘；冲突与否交给弹窗（两个按钮，不列条目）
                    org.nobody.multitts.cloud.CustomVoiceDictStore.Picked p =
                            org.nobody.multitts.cloud.CustomVoiceDictStore.readFromUri(this, uri);
                    if (p.error != null) {
                        runOnUiThread(() -> {
                            Toast.makeText(this, p.error, Toast.LENGTH_LONG).show();
                            finish();
                        });
                        return;
                    }
                    org.nobody.multitts.cloud.CustomVoiceDictStore.ImportPlan plan =
                            org.nobody.multitts.cloud.CustomVoiceDictStore.planImport(this, p.yaml, p.name);
                    runOnUiThread(() -> {
                        try {
                            org.nobody.multitts.cloud.VoiceDictImportPrompt.show(this, plan, res -> finish());
                        } catch (Throwable t) {
                            Toast.makeText(this, "导入失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                            finish();
                        }
                    });
                });
            } else {
                finish();
            }
            return;
        }
        if (requestCode == REQ_PICK_BOOK_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                org.nobody.multitts.cloud.BookRoleScanner.runScanWithDialog(this, data.getData());
            } else {
                finish();
            }
            return;
        }
        if (requestCode == REQ_PICK_BOOK_ROLES) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                // 先问清楚"写到哪本书"，默认只写本书分配表，不再往全局角色管理里堆
                org.nobody.multitts.cloud.BookRoleScanner.promptImportBookRoles(this, data.getData());
            } else {
                finish();
            }
            return;
        }
        AddCloudEngineBottomSheet.handleActivityResult(this, requestCode, resultCode, data);
    }

    private void reloadContent() {
        if (showingAi) {
            AiConfigHelper.renderAiManagerList(this, listContainer, this::reloadContent);
            return;
        }
        if (showingVoices) {
            reloadVoices();
        } else {
            reloadEngines();
        }
    }

    private void reloadVoices() {
        listContainer.removeAllViews();
        addHint("正在加载云端音色...");
        SynthesisLimiter.runBackground(() -> {
            final List<Engine> all = loadEnginesViaReflection();
            final List<Engine> cloudEngines = new ArrayList<>();
            final List<List<Speaker>> groups = new ArrayList<>();
            for (Engine e : all) {
                if (!CloudTtsProviderType.isCloudType(e.type) && !isHttpEngine(e)) {
                    continue;
                }
                cloudEngines.add(e);
                groups.add(loadSpeakersForGroupViaReflection(e.code));
            }
            CloudThemeHelper.safeRunOnUi(this, () -> {
                if (!showingVoices || isFinishing()) return;
                listContainer.removeAllViews();
                addBannerHint("点引擎右侧「+ 添加音色」可挂载多个音色；回到主界面下拉列表或重启即可同步顶栏。");
                int totalSpeakers = 0;
                for (int i = 0; i < cloudEngines.size(); i++) {
                    Engine e = cloudEngines.get(i);
                    List<Speaker> speakers = groups.get(i);
                    CloudTtsProviderType pt = CloudTtsProviderType.fromEngineType(e.type);
                    String typeLabel = pt != null ? pt.displayName : (isHttpEngine(e) ? "HTTP TTS" : e.type);
                    String title = (!TextUtils.isEmpty(e.name) ? e.name : e.code)
                            + " · " + typeLabel
                            + " (" + speakers.size() + ")";
                    addVoiceGroupHeader(e, title);
                    if (speakers.isEmpty()) {
                        addHint("暂无音色，点右上角「+ 添加音色」即可添加");
                    } else {
                        for (Speaker sp : speakers) {
                            totalSpeakers++;
                            addSpeakerCard(e, sp);
                        }
                    }
                }
                if (totalSpeakers == 0) {
                    addHint("暂无已生成的云端音色，请先切换到「引擎」标签添加并保存云引擎。");
                }
            });
        });
    }

    private void addSpeakerCard(Engine engine, Speaker sp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cCard());
        bg.setCornerRadius(dp(16));
        card.setBackground(bg);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView nameTv = new TextView(this);
        nameTv.setText(!TextUtils.isEmpty(sp.name) ? sp.name : sp.id);
        nameTv.setTextSize(14);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        nameTv.setTextColor(cTextPrimary());
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);

        TextView subTv = new TextView(this);
        if (isHttpEngine(engine)) {
            String httpLabel = (!TextUtils.isEmpty(engine.url) && engine.url.contains("<js>")) ? "HTTP JS" : "HTTP";
            String rawCode = !TextUtils.isEmpty(sp.param)
                    ? sp.param
                    : (!TextUtils.isEmpty(sp.code) && !sp.code.equals(engine.code) && !sp.code.endsWith("_default") ? sp.code : "");
            subTv.setText(httpLabel + " · " + (!TextUtils.isEmpty(rawCode) ? rawCode : sp.id));
        } else {
            CloudTtsConfig cfg = CloudTtsConfig.fromEngine(engine);
            String effModel = (cfg.providerType == CloudTtsProviderType.MIMO)
                    ? CloudAiTtsEngine.resolveMimoEffectiveModel(cfg.model, sp.param, cfg.referenceAudioBase64)
                    : cfg.model;
            boolean isCloneCard = cfg.providerType == CloudTtsProviderType.MIMO
                    && "mimo-v2.5-tts-voiceclone".equalsIgnoreCase(effModel != null ? effModel.trim() : "");
            boolean isDesignCard = cfg.providerType == CloudTtsProviderType.MIMO
                    && "mimo-v2.5-tts-voicedesign".equalsIgnoreCase(effModel != null ? effModel.trim() : "");
            String voiceInfo;
            if (isCloneCard) {
                String cloneLabel = (!TextUtils.isEmpty(sp.code) && !sp.code.equals(engine.code))
                        ? sp.code
                        : (!TextUtils.isEmpty(cfg.referenceAudioName) ? cfg.referenceAudioName : "已配置参考音频");
                voiceInfo = "克隆 · " + cloneLabel;
            } else if (isDesignCard) {
                String dText = !TextUtils.isEmpty(sp.param) ? sp.param.trim() : "";
                if (dText.startsWith("design:")) dText = dText.substring("design:".length()).trim();
                voiceInfo = "音色设计" + (!TextUtils.isEmpty(dText) ? " · " + dText : "");
            } else {
                String rawCode = !TextUtils.isEmpty(sp.param)
                        ? sp.param
                        : (!TextUtils.isEmpty(sp.code) && !sp.code.equals(engine.code) ? sp.code : "");
                voiceInfo = !TextUtils.isEmpty(rawCode) ? rawCode : effModel;
            }
            subTv.setText(effModel + " · " + voiceInfo);
        }
        subTv.setTextSize(11.5f);
        subTv.setTextColor(cTextSecondary());
        subTv.setSingleLine(true);
        subTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        subTv.setPadding(0, dp(2), 0, 0);

        textCol.addView(nameTv);
        textCol.addView(subTv);
        topRow.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView playBtn = makeChip("试听", cPrimaryContainer(), cOnPrimaryContainer());
        playBtn.setOnClickListener(v -> auditionSpeaker(engine, sp, playBtn));
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        playLp.leftMargin = dp(8);
        topRow.addView(playBtn, playLp);

        card.addView(topRow);

        // Action row aligned cleanly at bottom right
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.END);
        actionRow.setPadding(0, dp(10), 0, 0);

        TextView editSpBtn = makeChip("编辑", cCardHigh(), cTextPrimary());
        editSpBtn.setOnClickListener(v -> AddCloudEngineBottomSheet.showSpeakerDialog(this, engine, sp, this::reloadVoices));
        actionRow.addView(editSpBtn);

        TextView delSpBtn = makeChip("删除", cErrorContainer(), cOnErrorContainer());
        delSpBtn.setOnClickListener(v -> confirmDelete(
                "删除音色",
                "确定要删除音色「" + (!TextUtils.isEmpty(sp.name) ? sp.name : sp.id) + "」吗？",
                () -> {
                    deleteSingleSpeakerViaReflection(engine, sp);
                    reloadVoices();
                }));
        LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        delLp.leftMargin = dp(8);
        actionRow.addView(delSpBtn, delLp);

        card.addView(actionRow);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        listContainer.addView(card, lp);
    }

    private void auditionSpeaker(Engine engine, Speaker sp, TextView btn) {
        btn.setEnabled(false);
        btn.setText("合成中...");
        SynthesisLimiter.runBackground(() -> {
            DialogueContextTracker.reset();
            try {
                String customTxt = getSharedPreferences("cloud_tts_ui", MODE_PRIVATE)
                        .getString("audition_text", "你好，这是云端音色试听测试。");
                byte[] raw;
                if (CloudAiTtsEngine.shouldUseCloudEngine(engine)) {
                    CloudAiTtsEngine tts = new CloudAiTtsEngine(this, engine, sp);
                    Method m = CloudAiTtsEngine.class.getDeclaredMethod("synthesizeInternal", float.class, float.class, String.class);
                    m.setAccessible(true);
                    raw = (byte[]) m.invoke(tts, 1.0f, 1.0f, customTxt);
                } else {
                    raw = auditionHttpUrl(engine, sp, customTxt);
                }
                byte[] wav = CloudAiTtsEngine.ensureWavForPreview(this, raw);
                int realRate = parseWavSampleRate(wav);
                if (realRate > 0 && sp.sampleRate != realRate) {
                    sp.sampleRate = realRate;
                    try {
                        Class<?> qc = Class.forName("Q6.c");
                        List<Speaker> cur = loadSpeakersForGroupViaReflection(engine.code);
                        List<Speaker> updated = new ArrayList<>();
                        for (Speaker s : cur) {
                            if (sp.id.equals(s.id)) s.sampleRate = realRate;
                            updated.add(s);
                        }
                        qc.getMethod("a0", String.class, List.class).invoke(null, engine.code, updated);
                        qc.getMethod("Z").invoke(null);
                        HostBridge.reloadHostCaches();
                        CloudTtsConfig.invalidateRuntimeEngineCache();
                    } catch (Throwable ignored) {}
                }
                playWavBytes(wav);
                CloudThemeHelper.safeRunOnUi(this, () -> {
                    if (isFinishing() || isDestroyed()) return;
                    btn.setEnabled(true);
                    btn.setText("试听");
                });
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                CloudThemeHelper.safeRunOnUi(this, () -> {
                    if (isFinishing() || isDestroyed()) return;
                    btn.setEnabled(true);
                    btn.setText("试听");
                    Toast.makeText(this, "试听失败：" + cause.getMessage(), Toast.LENGTH_LONG).show();
                });
            } finally {
                DialogueContextTracker.reset();
            }
        });
    }

    private static int parseWavSampleRate(byte[] wav) {
        if (wav == null || wav.length < 44) return -1;
        if (wav[0] != 'R' || wav[1] != 'I' || wav[2] != 'F' || wav[3] != 'F') return -1;
        ByteBuffer bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        int r = bb.getInt(24);
        return (r >= 8000 && r <= 96000) ? r : -1;
    }

    private void playWavBytes(byte[] wav) {
        CloudAiTtsEngine.WavData wd = CloudAiTtsEngine.tryParseWavToPcm16Mono(wav);
        if (wd == null || wd.pcm.length == 0) {
            return;
        }
        stopActiveTrack();
        byte[] pcm = wd.pcm;
        int sampleRate = wd.sampleRate;
        int channels = 1;
        int channelMask = (channels == 2) ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
        int minBuf = AudioTrack.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
        int bufSize = Math.max(minBuf * 2, 16384);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelMask)
                        .build())
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        final int mySession;
        synchronized (trackLock) {
            if (isFinishing() || isDestroyed()) {
                try { track.release(); } catch (Throwable ignored) {}
                return;
            }
            activeTrack = track;
            mySession = trackSession.get();
        }
        try {
            track.play();
            int off = 0;
            while (off < pcm.length && trackSession.get() == mySession && !isFinishing() && !isDestroyed()) {
                int len = Math.min(8192, pcm.length - off);
                int written = track.write(pcm, off, len);
                if (written <= 0) break;
                off += written;
            }
        } catch (IllegalStateException ignored) {
        } finally {
            boolean cleared = false;
            synchronized (trackLock) {
                if (activeTrack == track) {
                    activeTrack = null;
                    cleared = true;
                }
            }
            if (cleared) {
                try { track.stop(); } catch (Throwable ignored) {}
                try { track.release(); } catch (Throwable ignored) {}
            }
        }
    }


    private static String escapeJsonContent(String s) {
        if (s == null) return "";
        String quoted = org.json.JSONObject.quote(s);
        return quoted.length() >= 2 ? quoted.substring(1, quoted.length() - 1) : quoted;
    }

    private byte[] auditionHttpUrl(Engine engine, Speaker sp, String text) throws Exception {
        String tpl = engine.url != null ? engine.url.trim() : "";
        if (TextUtils.isEmpty(tpl) || tpl.contains("<js>") || tpl.contains("@js:")) {
            throw new IllegalStateException("JS 脚本规则请在主界面点击试听");
        }
        int readTimeoutMs = 25000;
        String method = "GET";
        String bodyTpl = null;
        org.json.JSONObject optHeaders = null;
        int optIdx = tpl.indexOf(",{");
        if (optIdx > 0) {
            String optJson = tpl.substring(optIdx + 1).trim();
            tpl = tpl.substring(0, optIdx).trim();
            try {
                org.json.JSONObject obj = new org.json.JSONObject(optJson);
                long t = obj.optLong("timeout", 25000L);
                if (t > 0) readTimeoutMs = (int) Math.max(10000L, Math.min(120000L, t));
                String m = obj.optString("method", "GET").trim().toUpperCase(java.util.Locale.US);
                if (!m.isEmpty()) method = m;
                if (obj.has("body") && !obj.isNull("body")) {
                    Object bObj = obj.opt("body");
                    bodyTpl = bObj != null ? String.valueOf(bObj) : null;
                }
                optHeaders = obj.optJSONObject("headers");
            } catch (Throwable ignored) {}
        }
        String encoded = java.net.URLEncoder.encode(text, "UTF-8").replace("+", "%20");
        String voiceCode = "";
        if (sp != null) {
            if (!TextUtils.isEmpty(sp.param)) {
                voiceCode = sp.param.trim();
            } else if (!TextUtils.isEmpty(sp.code) && !sp.code.equals(engine.code) && !sp.code.endsWith("_default")) {
                voiceCode = sp.code.trim();
            }
        }
        String encodedVoice = java.net.URLEncoder.encode(voiceCode, "UTF-8");
        float normSpeed = CloudAiTtsEngine.normalizeHttpSpeed(sp != null && sp.speed > 0 ? sp.speed : 50.0f);
        float normPitch = CloudAiTtsEngine.normalizePitchRatio(sp != null && sp.pitch > 0 ? sp.pitch : 50.0f);
        String speedStr = String.format(java.util.Locale.US, "%.2f", normSpeed);
        String pitchStr = String.format(java.util.Locale.US, "%.2f", normPitch);
        boolean hasVoicePlaceholder = tpl.contains("{{voiceCode}}") || tpl.contains("{{voice}}")
                || (bodyTpl != null && (bodyTpl.contains("{{voiceCode}}") || bodyTpl.contains("{{voice}}")));
        String finalUrl = tpl
                .replace("{{java.encodeURI(speakText)}}", encoded)
                .replace("{{speakText}}", encoded)
                .replace("{{(speakSpeed/50).toFixed(2)}}", speedStr)
                .replace("{{speakSpeed}}", speedStr)
                .replace("{{(speakPitch/50).toFixed(2)}}", pitchStr)
                .replace("{{speakPitch}}", pitchStr)
                .replace("{{pitch}}", pitchStr)
                .replace("{{voiceCode}}", encodedVoice)
                .replace("{{voice}}", encodedVoice);
        if (!hasVoicePlaceholder && !finalUrl.contains("voice=") && !TextUtils.isEmpty(voiceCode)) {
            finalUrl += (finalUrl.contains("?") ? "&" : "?") + "voice=" + encodedVoice;
        }
        org.nobody.multitts.cloud.CleartextPolicy.requireAllowed(finalUrl);
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(finalUrl).openConnection();
        org.nobody.multitts.cloud.CleartextPolicy.disableAutoRedirects(conn);
        conn.setRequestMethod(method);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(readTimeoutMs);
        boolean hasContentType = false;
        if (!TextUtils.isEmpty(engine.header)) {
            try {
                org.json.JSONObject hObj = new org.json.JSONObject(engine.header);
                java.util.Iterator<String> keys = hObj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if ("content-type".equalsIgnoreCase(k)) hasContentType = true;
                    conn.setRequestProperty(k, hObj.optString(k));
                }
            } catch (Throwable ignored) {}
        }
        if (optHeaders != null) {
            java.util.Iterator<String> keys = optHeaders.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if ("content-type".equalsIgnoreCase(k)) hasContentType = true;
                conn.setRequestProperty(k, optHeaders.optString(k));
            }
        }
        try {
            if (bodyTpl != null && ("POST".equals(method) || "PUT".equals(method))) {
                String trimmedBody = bodyTpl.trim();
                boolean isJsonBody = trimmedBody.startsWith("{") || trimmedBody.startsWith("[");
                String txtVal = isJsonBody ? escapeJsonContent(text) : encoded;
                String voiceVal = isJsonBody ? escapeJsonContent(voiceCode) : encodedVoice;
                String finalBody = bodyTpl
                        .replace("{{java.encodeURI(speakText)}}", encoded)
                        .replace("{{speakText}}", txtVal)
                        .replace("{{(speakSpeed/50).toFixed(2)}}", speedStr)
                        .replace("{{speakSpeed}}", speedStr)
                        .replace("{{(speakPitch/50).toFixed(2)}}", pitchStr)
                        .replace("{{speakPitch}}", pitchStr)
                        .replace("{{pitch}}", pitchStr)
                        .replace("{{voiceCode}}", voiceVal)
                        .replace("{{voice}}", voiceVal);
                if (!hasContentType) {
                    conn.setRequestProperty("Content-Type", isJsonBody
                            ? "application/json; charset=UTF-8"
                            : "application/x-www-form-urlencoded; charset=UTF-8");
                }
                byte[] bodyBytes = finalBody.getBytes("UTF-8");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bodyBytes.length);
                try (java.io.OutputStream os = conn.getOutputStream()) {
                    os.write(bodyBytes);
                }
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            try (java.io.InputStream is = conn.getInputStream();
                 java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > 16 * 1024 * 1024) {
                        throw new IllegalStateException("试听音频响应超过 16 MiB 上限");
                    }
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    private String guessVoicesEndpoint(Engine engine) {
        String raw = engine.url != null ? engine.url.trim() : "";
        if (TextUtils.isEmpty(raw)) {
            CloudTtsConfig cfg = CloudTtsConfig.fromEngine(engine);
            raw = cfg.effectiveBaseUrl();
        }
        int optIdx = raw.indexOf(",{");
        if (optIdx > 0) {
            raw = raw.substring(0, optIdx).trim();
        }
        int qIdx = raw.indexOf('?');
        if (qIdx > 0) {
            raw = raw.substring(0, qIdx).trim();
        }
        CloudTtsConfig guessCfg = CloudTtsConfig.fromEngine(engine);
        if (raw.contains("api.fish.audio")) {
            int fishIdx = raw.indexOf("api.fish.audio");
            String base = raw.substring(0, fishIdx + "api.fish.audio".length());
            return base + "/model?page_size=50&sort_by=score";
        }
        if (guessCfg.providerType == CloudTtsProviderType.FISHAUDIO && !TextUtils.isEmpty(raw)) {
            String base = raw.replaceAll("/+$", "");
            if (base.endsWith("/v1")) base = base.substring(0, base.length() - 3);
            return base + "/model?page_size=50&sort_by=score";
        }
        int lastProto = raw.lastIndexOf("http://");
        int lastHttps = raw.lastIndexOf("https://");
        int protoStart = Math.max(lastProto, lastHttps);
        if (protoStart >= 0) {
            int schemeEnd = raw.indexOf("://", protoStart) + 3;
            int slash = raw.indexOf('/', schemeEnd);
            String origin = slash > 0 ? raw.substring(0, slash) : raw;
            if (raw.contains("/v1/")) {
                return origin + "/v1/voices";
            }
            return origin + "/api/voices";
        }
        return raw;
    }

    private void showFetchVoicesDialog(final Engine engine) {
        CloudThemeHelper.showInput(this, "从服务端批量拉取音色",
                "输入音色列表 JSON 接口地址（兼容 /api/voices、/v1/voices 或 Fish Audio /model）：",
                "接口地址", guessVoicesEndpoint(engine), 2, "拉取", text -> {
                    final String ep = text == null ? "" : text.trim();
                    if (TextUtils.isEmpty(ep)) return;
                    Toast.makeText(this, "正在拉取服务端音色...", Toast.LENGTH_SHORT).show();
                    fetchVoicesAsync(engine, ep);
                }, null);
    }

    private void fetchVoicesAsync(final Engine engine, final String endpointUrl) {
        SynthesisLimiter.runBackground(() -> {
            try {
                org.nobody.multitts.cloud.CleartextPolicy.requireAllowed(endpointUrl);
                java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(endpointUrl).openConnection();
                org.nobody.multitts.cloud.CleartextPolicy.disableAutoRedirects(conn);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                if (CloudTtsProviderType.isCloudType(engine.type)) {
                    CloudTtsConfig cfg = CloudTtsConfig.fromEngine(engine);
                    java.util.List<String> keys = cfg.getApiKeyList();
                    String authKey = !keys.isEmpty() ? keys.get(0) : (cfg.apiKey != null ? cfg.apiKey.trim() : "");
                    if (!TextUtils.isEmpty(authKey)) {
                        conn.setRequestProperty("Authorization", "Bearer " + authKey);
                    }
                } else {
                    if (!TextUtils.isEmpty(engine.header)) {
                        try {
                            org.json.JSONObject hObj = new org.json.JSONObject(engine.header);
                            java.util.Iterator<String> keys = hObj.keys();
                            while (keys.hasNext()) {
                                String k = keys.next();
                                conn.setRequestProperty(k, hObj.optString(k));
                            }
                        } catch (Throwable ignored) {}
                    }
                    String rawUrl = engine.url != null ? engine.url.trim() : "";
                    int optIdx = rawUrl.indexOf(",{");
                    if (optIdx > 0) {
                        try {
                            org.json.JSONObject obj = new org.json.JSONObject(rawUrl.substring(optIdx + 1).trim());
                            org.json.JSONObject optHeaders = obj.optJSONObject("headers");
                            if (optHeaders != null) {
                                java.util.Iterator<String> keys = optHeaders.keys();
                                while (keys.hasNext()) {
                                    String k = keys.next();
                                    conn.setRequestProperty(k, optHeaders.optString(k));
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                }
                String jsonStr;
                try {
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) {
                        throw new IllegalStateException("HTTP " + code);
                    }
                    try (java.io.InputStream is = conn.getInputStream();
                         java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                        jsonStr = new String(bos.toByteArray(), "UTF-8").trim();
                    }
                } finally {
                    conn.disconnect();
                }

                if (!jsonStr.startsWith("{") && !jsonStr.startsWith("[")) {
                    throw new IllegalStateException("接口返回的不是 JSON，请确认音色列表地址（如 /api/voices）");
                }
                final List<String> codes = new ArrayList<>();
                final List<String> names = new ArrayList<>();
                final List<Integer> genders = new ArrayList<>();
                org.json.JSONArray arr = null;
                if (jsonStr.startsWith("[")) {
                    arr = new org.json.JSONArray(jsonStr);
                } else {
                    org.json.JSONObject rootObj = new org.json.JSONObject(jsonStr);
                    for (String k : new String[] { "voices", "data", "items", "speakers", "list" }) {
                        if (rootObj.has(k) && rootObj.optJSONArray(k) != null) {
                            arr = rootObj.optJSONArray(k);
                            break;
                        }
                    }
                    if (arr == null && rootObj.has("voices") && rootObj.optJSONObject("voices") != null) {
                        org.json.JSONObject vo = rootObj.optJSONObject("voices");
                        java.util.Iterator<String> it = vo.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            codes.add(k);
                            names.add(vo.optString(k, k));
                            genders.add(0);
                        }
                    }
                }
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        Object item = arr.get(i);
                        if (item instanceof String) {
                            String s = ((String) item).trim();
                            if (!s.isEmpty()) {
                                codes.add(s);
                                names.add(s);
                                genders.add(0);
                            }
                        } else if (item instanceof org.json.JSONObject) {
                            org.json.JSONObject obj = (org.json.JSONObject) item;
                            String c = firstNonEmpty(obj, "alias", "voice", "_id", "id", "code", "voice_id", "speaker", "name");
                            String n = firstNonEmpty(obj, "name", "display_name", "title", "label", "alias", "id");
                            if (!TextUtils.isEmpty(c)) {
                                codes.add(c);
                                names.add(!TextUtils.isEmpty(n) ? n : c);
                                String gStr = obj.optString("gender", "").toLowerCase(java.util.Locale.US);
                                int g = (gStr.contains("male") && !gStr.contains("female")) || "1".equals(gStr) || "男".equals(gStr) ? 1 : 0;
                                genders.add(g);
                            }
                        }
                    }
                }
                if (codes.isEmpty()) {
                    throw new IllegalStateException("接口返回了空音色列表（若地址带 self=true，请去掉后再拉取公共音色）");
                }
                CloudThemeHelper.safeRunOnUi(this, () -> {
                    if (isFinishing() || isDestroyed()) return;
                    showBatchImportDialog(engine, codes, names, genders);
                });
            } catch (Throwable t) {
                CloudThemeHelper.safeRunOnUi(this, () -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, "拉取音色失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private static String firstNonEmpty(org.json.JSONObject obj, String... keys) {
        for (String k : keys) {
            String v = obj.optString(k, "").trim();
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) return v;
        }
        return "";
    }

    private void showBatchImportDialog(final Engine engine, final List<String> codes, final List<String> names, final List<Integer> genders) {
        final String[] labels = new String[codes.size()];
        final boolean[] checked = new boolean[codes.size()];
        for (int i = 0; i < codes.size(); i++) {
            labels[i] = names.get(i).equals(codes.get(i)) ? codes.get(i) : (names.get(i) + " (" + codes.get(i) + ")");
            checked[i] = true;
        }
        // 多选统一走 CloudThemeHelper.showMultiChoice（勾选状态写回 checked[]）
        Runnable importAction = () -> {
                    try {
                        Class<?> qc = Class.forName("Q6.c");
                        List<Speaker> list = new ArrayList<>();
                        Object existing = qc.getMethod("z", String.class).invoke(null, engine.code);
                        if (existing instanceof List<?>) {
                            for (Object o : (List<?>) existing) {
                                if (o instanceof Speaker) {
                                    Speaker s = (Speaker) o;
                                    if (s.code != null && s.code.endsWith("_default")) continue;
                                    list.add(s);
                                }
                            }
                        }
                        int added = 0;
                        for (int i = 0; i < codes.size(); i++) {
                            if (!checked[i]) continue;
                            String rawCode = codes.get(i);
                            String safeCode = AddCloudEngineBottomSheet.sanitizeSpeakerCode(rawCode, engine.code + "_sp");
                            boolean exists = false;
                            for (Speaker s : list) {
                                if (safeCode.equals(s.code) || rawCode.equals(s.param)) {
                                    exists = true;
                                    break;
                                }
                            }
                            if (exists) continue;
                            Speaker sp = new Speaker();
                            sp.group = engine.code;
                            sp.code = safeCode;
                            sp.name = names.get(i);
                            sp.param = rawCode;
                            sp.locale = "zh-CN";
                            sp.desc = "";
                            sp.note = "";
                            sp.extendUI = "";
                            sp.avatar = "";
                            CloudTtsConfig importCfg = CloudTtsConfig.fromEngine(engine);
                            boolean isFish = importCfg.providerType == CloudTtsProviderType.FISHAUDIO
                                    || (engine.url != null && engine.url.toLowerCase(java.util.Locale.US).contains("fish.audio"));
                            sp.sampleRate = (importCfg.providerType == CloudTtsProviderType.POLLY) ? 16000
                                    : (isFish ? 44100 : 24000);
                            sp.type = 1;
                            sp.gender = genders.get(i).shortValue();
                            sp.speed = 1.0f;
                            sp.pitch = 1.0f;
                            sp.volume = 1.0f;
                            try {
                                Object cid = qc.getMethod("B", Speaker.class).invoke(null, sp);
                                if (cid instanceof String && !TextUtils.isEmpty((String) cid)) sp.id = (String) cid;
                            } catch (Throwable ignored) {}
                            if (TextUtils.isEmpty(sp.id)) sp.id = engine.code + "_" + safeCode;
                            list.add(sp);
                            added++;
                        }
                        if (isHttpEngine(engine) && !TextUtils.isEmpty(engine.url) && !engine.url.contains("<js>") && !engine.url.contains("@js:")) {
                            engine.url = AddCloudEngineBottomSheet.ensureHttpVoicePlaceholder(engine.url);
                        }
                        CloudTtsConfig.restoreEngines(java.util.Collections.singletonList(engine));
                        qc.getMethod("a0", String.class, List.class).invoke(null, engine.code, list);
                        try { qc.getMethod("Z").invoke(null); } catch (Throwable ignored) {}
                        HostBridge.reloadHostCaches();
                        CloudTtsConfig.invalidateRuntimeEngineCache();
                        Toast.makeText(this, "已导入 " + added + " 个音色（共 " + list.size() + " 个）", Toast.LENGTH_SHORT).show();
                        reloadVoices();
                    } catch (Throwable t) {
                        Toast.makeText(this, "导入失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                    }
        };
        CloudThemeHelper.showMultiChoice(this, "发现 " + codes.size() + " 个服务端音色",
                "勾选要导入的音色，已存在的会自动跳过", labels, checked, "一键导入", importAction);
    }

    private static boolean isHttpEngine(Engine e) {
        if (e == null) return false;
        if ("http".equalsIgnoreCase(e.type)) return true;
        return e.code != null && e.code.startsWith("http_");
    }

    private void reloadEngines() {
        listContainer.removeAllViews();
        List<Engine> all = loadEnginesViaReflection();
        List<Engine> cloudList = new ArrayList<>();
        List<Engine> httpList = new ArrayList<>();
        List<Engine> innerList = new ArrayList<>();
        for (Engine e : all) {
            if (CloudTtsProviderType.isCloudType(e.type)) {
                cloudList.add(e);
            } else if (isHttpEngine(e)) {
                httpList.add(e);
            } else {
                innerList.add(e);
            }
        }

        addQuickProviderCard(cloudList);

        addHeader("云端 AI TTS (" + cloudList.size() + ")");
        if (cloudList.isEmpty()) {
            addHint("暂无云端 AI 引擎，点击右下角「+ 添加引擎」开始配置");
        } else {
            for (Engine e : cloudList) {
                CloudTtsProviderType pt = CloudTtsProviderType.fromEngineType(e.type);
                CloudTtsConfig cfg = CloudTtsConfig.fromEngine(e);
                String tail = !TextUtils.isEmpty(cfg.model) ? cfg.model : (!TextUtils.isEmpty(cfg.baseUrl) ? cfg.baseUrl : "OpenAI 兼容");
                String sub = (pt != null ? pt.displayName : e.type) + " · " + tail;
                addEngineCard(e, sub, true, true);
            }
        }

        java.util.LinkedHashMap<String, List<Engine>> httpGroups = new java.util.LinkedHashMap<>();
        for (Engine e : httpList) {
            String key = httpFamilyKey(e);
            List<Engine> grp = httpGroups.get(key);
            if (grp == null) {
                grp = new ArrayList<>();
                httpGroups.put(key, grp);
            }
            grp.add(e);
        }
        addHeader("HTTP 协议 TTS (" + httpGroups.size() + " 组 / " + httpList.size() + " 项)");
        if (httpGroups.isEmpty()) {
            addHint("暂无 HTTP TTS 引擎");
        } else {
            for (java.util.Map.Entry<String, List<Engine>> entry : httpGroups.entrySet()) {
                List<Engine> grp = entry.getValue();
                if (grp.size() == 1) {
                    Engine e = grp.get(0);
                    String urlHost = !TextUtils.isEmpty(e.url) ? e.url : ("HTTP 引擎 · " + e.code);
                    addEngineCard(e, urlHost, false, true);
                } else {
                    addHttpGroupCard(entry.getKey(), grp);
                }
            }
        }

        if (!innerList.isEmpty()) {
            addHeader("内置 / 离线引擎 (" + innerList.size() + ")");
            for (Engine e : innerList) {
                String sub = (!TextUtils.isEmpty(e.type) ? e.type : "inner") + " · " + e.code;
                addEngineCard(e, sub, false, false);
            }
        }

        addNativeLibAuditCard();
    }

    /**
     * 「原生库对齐自检」卡：替换 .so 之后不用电脑、不用 readelf，当场确认新库能否在 16KB 页设备加载。
     * 16KB 页设备上 4KB 对齐的 .so 是 dlopen 直接失败，Java 层补不了，只能换库，所以必须给一个能自查的入口。
     */
    private void addNativeLibAuditCard() {
        LinearLayout card = CloudThemeHelper.createCard(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView nameTv = new TextView(this);
        nameTv.setText("原生库对齐自检（.so）");
        nameTv.setTextSize(13.5f);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        nameTv.setTextColor(cTextPrimary());

        int page = NativeAlignChecker.devicePageSize();
        TextView subTv = new TextView(this);
        if (page >= NativeAlignChecker.ALIGN_16K) {
            subTv.setText("本机内核页 16KB · 点「检测」看哪些离线 .so 会加载失败");
            subTv.setTextColor(CloudThemeHelper.onErrorContainer(this));
        } else if (page > 0) {
            subTv.setText("本机内核页 " + NativeAlignChecker.humanAlign(page) + " · 换新机前先确认 16KB 兼容");
            subTv.setTextColor(cTextSecondary());
        } else {
            subTv.setText("检测离线 .so 能否在 16KB 页设备加载");
            subTv.setTextColor(cTextSecondary());
        }
        subTv.setTextSize(11.5f);
        subTv.setPadding(0, dp(3), 0, 0);
        subTv.setMaxLines(3);
        textCol.addView(nameTv);
        textCol.addView(subTv);
        card.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btn = makeChip("检测", cPrimaryContainer(), cOnPrimaryContainer());
        btn.setOnClickListener(v -> runNativeLibAudit());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.leftMargin = dp(10);
        card.addView(btn, btnLp);
        listContainer.addView(card);
    }

    private void runNativeLibAudit() {
        java.io.File dir = NativeAlignChecker.nativeLibDir(this);
        if (dir == null || !dir.isDirectory()) {
            Toast.makeText(this, "取不到原生库目录（安装包可能未解压 .so）", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "正在检测原生库…", Toast.LENGTH_SHORT).show();
        SynthesisLimiter.runBackground(() -> {
            final List<NativeAlignChecker.Lib> libs = NativeAlignChecker.scanInstalled(this);
            final String report = NativeAlignChecker.buildReport(this, libs);
            CloudThemeHelper.safeRunOnUi(this, () -> showNativeLibAuditDialog(libs, report));
        });
    }

    private void showNativeLibAuditDialog(final List<NativeAlignChecker.Lib> libs, final String report) {
        final int page = NativeAlignChecker.devicePageSize();
        final int bad = NativeAlignChecker.countBad(libs);

        LinearLayout outer = CloudThemeHelper.createDialogShell(this, "原生库对齐自检", null);

        TextView sub = new TextView(this);
        StringBuilder sb = new StringBuilder();
        sb.append("内核页 ").append(page > 0 ? NativeAlignChecker.humanAlign(page) : "未知")
                .append(" · 共 ").append(libs.size()).append(" 个 .so");
        if (bad > 0) sb.append("，其中 ").append(bad).append(" 个仅 4KB 对齐");
        if (bad == 0) {
            sb.append("\n全部达标，16KB 页设备可直接加载。");
        } else if (page >= NativeAlignChecker.ALIGN_16K) {
            sb.append("\n本机就是 16KB 页：这些库加载必然失败，要换成 p_align ≥ 16KB 的版本。");
        } else {
            sb.append("\n本机 4KB 页暂不受影响；换到 Android 15/16 的 16KB 页新机会加载失败。");
        }
        sub.setText(sb.toString());
        sub.setTextSize(12.5f);
        sub.setTextColor(bad > 0 ? CloudThemeHelper.onErrorContainer(this) : cTextSecondary());
        if (bad > 0) {
            GradientDrawable warnBg = new GradientDrawable();
            warnBg.setColor(CloudThemeHelper.errorContainer(this));
            warnBg.setCornerRadius(dp(12));
            sub.setBackground(warnBg);
        }
        sub.setPadding(dp(12), dp(10), dp(12), dp(10));
        outer.addView(sub);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(8), 0, 0);

        if (libs.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("原生库目录里没有 .so 文件");
            empty.setTextSize(12.5f);
            empty.setTextColor(cTextSecondary());
            empty.setPadding(dp(4), dp(8), dp(4), dp(8));
            body.addView(empty);
        }

        for (NativeAlignChecker.Lib lib : libs) {
            if (lib == null) continue;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(7), dp(4), dp(7));

            TextView nameTv = new TextView(this);
            nameTv.setText(lib.name != null ? lib.name : "?");
            nameTv.setTextSize(12);
            nameTv.setTextColor(cTextPrimary());
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView alignTv = new TextView(this);
            alignTv.setTextSize(11);
            alignTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            if (lib.error != null) {
                alignTv.setText(lib.error);
                alignTv.setTextColor(CloudThemeHelper.onErrorContainer(this));
            } else if (lib.isOk()) {
                alignTv.setText(NativeAlignChecker.humanAlign(lib.minAlign) + " 达标");
                alignTv.setTextColor(CloudThemeHelper.onPrimaryContainer(this));
            } else {
                alignTv.setText(NativeAlignChecker.humanAlign(lib.minAlign) + " 不达标");
                alignTv.setTextColor(CloudThemeHelper.onErrorContainer(this));
            }
            GradientDrawable chipBg = new GradientDrawable();
            chipBg.setColor(lib.isOk() ? CloudThemeHelper.primaryContainer(this)
                    : CloudThemeHelper.errorContainer(this));
            chipBg.setCornerRadius(dp(10));
            alignTv.setBackground(chipBg);
            alignTv.setPadding(dp(9), dp(4), dp(9), dp(4));
            LinearLayout.LayoutParams alignLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alignLp.leftMargin = dp(8);
            row.addView(alignTv, alignLp);

            body.addView(row);
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(body);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.52f);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxH);
        svLp.topMargin = dp(4);
        outer.addView(sv, svLp);

        final android.app.Dialog dialog = CloudThemeHelper.createMd3Dialog(this, outer);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnRowLp.topMargin = dp(12);

        Button copyBtn = CloudThemeHelper.createPillButton(this, "复制报告", false);
        copyBtn.setOnClickListener(v -> {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("MultiTTS 原生库自检", report));
                    Toast.makeText(this, "已复制，可直接粘贴给我", Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable t) {
                Toast.makeText(this, "复制失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });
        btnRow.addView(copyBtn);

        Button closeBtn = CloudThemeHelper.createPillButton(this, "关闭", true);
        closeBtn.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.leftMargin = dp(8);
        btnRow.addView(closeBtn, closeLp);

        outer.addView(btnRow, btnRowLp);

        CloudThemeHelper.safeShowDialog(this, dialog);
    }

    private static String httpFamilyKey(Engine e) {
        String raw = !TextUtils.isEmpty(e.name) ? e.name.trim() : (e.code != null ? e.code : "HTTP");
        String cleaned = raw
                .replaceAll("(?i)\\s*\\([^)]*\\)", "")
                .replaceAll("(?i)\\s+v?\\d+(?:\\.\\d+)*(?:\\s+(?:Flash-Lite|Flash|Pro|Lite|TTS|Preview|Turbo))*", "")
                .replaceAll("(?i)\\s+(?:Flash-Lite|Flash|Pro|Lite|TTS)$", "")
                .trim();
        return TextUtils.isEmpty(cleaned) ? raw : cleaned;
    }

    private void addHttpGroupCard(String familyTitle, final List<Engine> versions) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cCard());
        bg.setCornerRadius(dp(16));
        card.setBackground(bg);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView nameTv = new TextView(this);
        nameTv.setText(familyTitle);
        nameTv.setTextSize(14);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        nameTv.setTextColor(cTextPrimary());
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);

        StringBuilder sb = new StringBuilder("已合并 " + versions.size() + " 个版本：");
        for (int i = 0; i < versions.size(); i++) {
            if (i > 0) sb.append(" · ");
            Engine ve = versions.get(i);
            sb.append(!TextUtils.isEmpty(ve.name) ? ve.name : ve.code);
        }
        TextView subTv = new TextView(this);
        subTv.setText(sb.toString());
        subTv.setTextSize(11.5f);
        subTv.setTextColor(cTextSecondary());
        subTv.setSingleLine(true);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        subTv.setPadding(0, dp(2), 0, 0);

        textCol.addView(nameTv);
        textCol.addView(subTv);
        card.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView listBtn = makeChip("版本 (" + versions.size() + ")", cCardHigh(), cTextPrimary());
        listBtn.setOnClickListener(v -> {
            List<CloudThemeHelper.Item> items = new ArrayList<>();
            for (Engine ve : versions) {
                String sub = (!TextUtils.isEmpty(ve.type) ? ve.type : "http")
                        + (!TextUtils.isEmpty(ve.url) ? " · " + ve.url : " · (脚本)");
                items.add(new CloudThemeHelper.Item(
                        !TextUtils.isEmpty(ve.name) ? ve.name : ve.code, sub, null, false, "详情"));
            }
            CloudThemeHelper.showActionList(this, "选择版本", "共 " + versions.size() + " 个", null, items, idx -> {
                if (idx < 0 || idx >= versions.size()) return;
                Engine chosen = versions.get(idx);
                CloudThemeHelper.showMessage(this,
                        !TextUtils.isEmpty(chosen.name) ? chosen.name : chosen.code,
                        "类型：" + chosen.type + "\n代号：" + chosen.code + "\n接口：" + (!TextUtils.isEmpty(chosen.url) ? chosen.url : "(脚本)"),
                        new CloudThemeHelper.MsgAction("编辑此版本", true,
                                () -> AddCloudEngineBottomSheet.showCustomHttpDialog(this, chosen, saved -> reloadContent())),
                        new CloudThemeHelper.MsgAction("删除此版本", false, () -> {
                            deleteEngineViaReflection(chosen);
                            CloudTtsConfig.invalidateRuntimeEngineCache();
                            reloadContent();
                        }),
                        new CloudThemeHelper.MsgAction("关闭", false, null));
            });
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.leftMargin = dp(8);
        card.addView(listBtn, btnLp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        listContainer.addView(card, lp);
    }

    private void addVoiceGroupHeader(final Engine engine, String titleText) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(14), dp(2), dp(8));

        TextView tv = new TextView(this);
        tv.setText(titleText);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(cTextSecondary());
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        CloudTtsProviderType pt = CloudTtsProviderType.fromEngineType(engine.type);
        if (isHttpEngine(engine) || pt == CloudTtsProviderType.OPENAI_COMPAT || pt == CloudTtsProviderType.FISHAUDIO) {
            TextView fetchBtn = makeChip("拉取音色", cCardHigh(), cTextPrimary());
            fetchBtn.setOnClickListener(v -> showFetchVoicesDialog(engine));
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.leftMargin = dp(6);
            row.addView(fetchBtn, fLp);
        }

        TextView addBtn = makeChip("+ 添加音色", cPrimaryContainer(), cOnPrimaryContainer());
        addBtn.setOnClickListener(v -> AddCloudEngineBottomSheet.showSpeakerDialog(this, engine, null, this::reloadVoices));
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addLp.leftMargin = dp(6);
        row.addView(addBtn, addLp);

        listContainer.addView(row);
    }

    private void deleteSingleSpeakerViaReflection(Engine engine, Speaker targetSp) {
        try {
            Class<?> qc = Class.forName("Q6.c");
            List<Speaker> list = new ArrayList<>();
            Object existingList = qc.getMethod("z", String.class).invoke(null, engine.code);
            if (existingList instanceof List<?>) {
                for (Object o : (List<?>) existingList) {
                    if (o instanceof Speaker) {
                        Speaker s = (Speaker) o;
                        if (!targetSp.id.equals(s.id)) {
                            list.add(s);
                        }
                    }
                }
            }
            qc.getMethod("a0", String.class, List.class).invoke(null, engine.code, list);
            CloudTtsConfig.invalidateRuntimeEngineCache();
            try { qc.getMethod("Z").invoke(null); } catch (Throwable ignored) {}
            HostBridge.reloadHostCaches();
            Toast.makeText(this, "已删除音色：" + targetSp.name, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "删除音色失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void addQuickProviderCard(List<Engine> cloudList) {
        CloudTtsProviderType[] presets = new CloudTtsProviderType[]{
                CloudTtsProviderType.MIMO,
                CloudTtsProviderType.GEMINI,
                CloudTtsProviderType.ALIBABA,
                CloudTtsProviderType.AZURE,
                CloudTtsProviderType.FISHAUDIO,
                CloudTtsProviderType.VOLCENGINE
        };
        String[] labels = new String[]{"MiMo", "Gemini", "百炼", "Azure", "Fish", "火山"};

        addHeader("主流平台一键接入");
        LinearLayout card = CloudThemeHelper.createCard(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(10);
        card.setPadding(pad, pad, pad, pad);

        TextView hint = new TextView(this);
        hint.setText("点平台 → 填 Key；模型/音色可从预置下拉里选（已配置的带 ✓，点开可改）");
        hint.setTextSize(11.5f);
        hint.setTextColor(CloudThemeHelper.textSecondary(this));
        card.addView(hint);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(8);

        for (int i = 0; i < presets.length; i++) {
            final CloudTtsProviderType pt = presets[i];
            Engine matched = null;
            if (cloudList != null) {
                for (Engine e : cloudList) {
                    if (e != null && pt.engineType.equals(e.type)) {
                        matched = e;
                        break;
                    }
                }
            }
            final Engine existing = matched;
            String btnText = (existing != null ? "✓ " : "+ ") + labels[i];
            Button btn = CloudThemeHelper.createPillButton(this, btnText, existing != null);
            btn.setTextSize(11.5f);
            btn.setSingleLine(true);
            btn.setOnClickListener(v -> {
                if (existing != null) {
                    AddCloudEngineBottomSheet.show(this, existing, saved -> reloadContent());
                } else {
                    AddCloudEngineBottomSheet.show(this, pt, saved -> reloadContent());
                }
            });
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 3 != 2) bLp.rightMargin = dp(6);
            (i < 3 ? row1 : row2).addView(btn, bLp);
        }
        LinearLayout.LayoutParams rLp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp2.topMargin = dp(8);
        card.addView(row1, rLp);
        card.addView(row2, rLp2);
        listContainer.addView(card);
    }

    private void addHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(cTextSecondary());
        tv.setPadding(dp(2), dp(14), dp(2), dp(8));
        listContainer.addView(tv);
    }

    private void addBannerHint(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTextColor(cOnPrimaryContainer());
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cPrimaryContainer());
        bg.setAlpha(isNight ? 180 : 140);
        bg.setCornerRadius(dp(12));
        tv.setBackground(bg);
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        listContainer.addView(tv, lp);
    }

    private void addHint(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTextColor(cTextSecondary());
        tv.setPadding(dp(4), dp(6), dp(4), dp(8));
        listContainer.addView(tv);
    }

    private void addEngineCard(Engine e, String subtitle, boolean isCloud, boolean allowDelete) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cCard());
        bg.setCornerRadius(dp(16));
        card.setBackground(bg);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView nameTv = new TextView(this);
        nameTv.setText(!TextUtils.isEmpty(e.name) ? e.name : e.code);
        nameTv.setTextSize(14);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        nameTv.setTextColor(cTextPrimary());
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);

        TextView subTv = new TextView(this);
        subTv.setText(subtitle);
        subTv.setTextSize(11.5f);
        subTv.setTextColor(cTextSecondary());
        subTv.setSingleLine(true);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        subTv.setPadding(0, dp(2), 0, 0);

        textCol.addView(nameTv);
        textCol.addView(subTv);
        card.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        boolean isHttp = isHttpEngine(e);
        TextView editBtn = makeChip((isCloud || isHttp) ? "编辑" : "详情", cCardHigh(), cTextPrimary());
        editBtn.setOnClickListener(v -> {
            if (isCloud) {
                AddCloudEngineBottomSheet.show(this, e, saved -> reloadContent());
            } else if (isHttp) {
                AddCloudEngineBottomSheet.showCustomHttpDialog(this, e, saved -> reloadContent());
            } else {
                showHttpEngineInfo(e);
            }
        });
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        editLp.leftMargin = dp(8);
        card.addView(editBtn, editLp);

        if (allowDelete) {
            TextView delBtn = makeChip("删除", cErrorContainer(), cOnErrorContainer());
            delBtn.setOnClickListener(v -> confirmDelete(
                    "删除引擎",
                    "确定要删除「" + (!TextUtils.isEmpty(e.name) ? e.name : e.code) + "」及其关联音色吗？",
                    () -> {
                        deleteEngineViaReflection(e);
                        CloudTtsConfig.invalidateRuntimeEngineCache();
                        reloadContent();
                    }));
            LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            delLp.leftMargin = dp(6);
            card.addView(delBtn, delLp);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        listContainer.addView(card, lp);
    }

    private void showHttpEngineInfo(Engine e) {
        boolean isHttp = isHttpEngine(e);
        String msg = "名称：" + (!TextUtils.isEmpty(e.name) ? e.name : e.code)
                + "\n类型：" + (!TextUtils.isEmpty(e.type) ? e.type : "inner")
                + "\n代号：" + e.code
                + (isHttp ? "\n接口：" + (!TextUtils.isEmpty(e.url) ? e.url : "(HTTP 脚本)") : "");
        CloudThemeHelper.alert(this, isHttp ? "HTTP 协议 TTS 详情" : "内置 / 离线引擎详情", msg);
    }

    private void confirmDelete(String title, String message, Runnable onConfirm) {
        CloudThemeHelper.confirm(this, title, message, "删除", onConfirm);
    }

    private TextView makeChip(String text, int bgColor, int fgColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(fgColor);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(11));
        tv.setBackground(bg);
        tv.setPadding(dp(11), dp(6), dp(11), dp(6));
        return tv;
    }

    private TextView makeTab(String text, boolean active) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(9), 0, dp(9));
        applyTabStyle(tv, active);
        return tv;
    }

    @SuppressWarnings("unchecked")
    private static List<Speaker> loadSpeakersForGroupViaReflection(String group) {
        try {
            Class<?> qc = Class.forName("Q6.c");
            Object res = qc.getMethod("z", String.class).invoke(null, group);
            if (res instanceof List<?>) {
                return (List<Speaker>) res;
            }
        } catch (Throwable ignored) {
        }
        return Collections.emptyList();
    }

    @SuppressWarnings("unchecked")
    private static List<Engine> loadEnginesViaReflection() {
        try {
            Class<?> helper = Class.forName("K6.d");
            Object db = helper.getMethod("a").invoke(null);
            try {
                Object dao = db.getClass().getMethod("engineDao").invoke(db);
                Object res = dao.getClass().getMethod("d").invoke(dao);
                if (res instanceof List<?>) {
                    return (List<Engine>) res;
                }
            } finally {
                try { db.getClass().getMethod("close").invoke(db); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> helper = Class.forName("K6.d");
            Object res = helper.getMethod("c").invoke(null);
            if (res instanceof List<?>) {
                return (List<Engine>) res;
            }
        } catch (Throwable ignored) {
        }
        return Collections.emptyList();
    }

    @SuppressWarnings("unchecked")
    private void deleteEngineViaReflection(Engine e) {
        try {
            Class<?> helper = Class.forName("K6.d");
            Object db = helper.getMethod("a").invoke(null);
            boolean stillInDb = false;
            try {
                Object dao = db.getClass().getMethod("engineDao").invoke(db);
                try {
                    Class<?> bfClass = Class.forName("B6.f");
                    Object fn = bfClass.getConstructor(dao.getClass(), Engine.class, int.class)
                            .newInstance(dao, e, 0);
                    Class<?> rqClass = Class.forName("r2.q");
                    rqClass.getMethod("C",
                            Class.forName("androidx.room.C"),
                            boolean.class,
                            boolean.class,
                            Class.forName("A5.l"))
                            .invoke(null, db, false, true, fn);
                } catch (Throwable ignored) {}
                try {
                    Object found = dao.getClass().getMethod("e", String.class).invoke(dao, e.code);
                    stillInDb = (found != null);
                } catch (Throwable ignored) {}
            } finally {
                try { db.getClass().getMethod("close").invoke(db); } catch (Throwable ignored) {}
            }
            if (stillInDb) {
                List<Engine> remaining = new ArrayList<>();
                for (Engine item : loadEnginesViaReflection()) {
                    if (item != null && !e.code.equals(item.code)) {
                        remaining.add(item);
                    }
                }
                helper.getMethod("m", List.class).invoke(null, remaining);
            }
            try {
                Object mapObj = helper.getField("a").get(null);
                if (mapObj instanceof java.util.Map<?, ?>) {
                    ((java.util.Map<?, ?>) mapObj).remove(e.code);
                }
            } catch (Throwable ignored) {}
            try {
                helper.getMethod("k").invoke(null);
            } catch (Throwable ignored) {}
            HostBridge.saveEngineSpeakers(e.code, Collections.emptyList());
            HostBridge.reloadHostCaches();
            // 顺带清理角色绑定表中引用该已删除引擎的失效音色
            try {
                String[] dbNames = databaseList();
                if (dbNames != null) {
                    for (String dbName : dbNames) {
                        if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
                        java.io.File dbFile = getDatabasePath(dbName);
                        if (dbFile == null || !dbFile.exists()) continue;
                        try (android.database.sqlite.SQLiteDatabase sdb = android.database.sqlite.SQLiteDatabase.openDatabase(
                                dbFile.getAbsolutePath(), null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
                            try (android.database.Cursor c = sdb.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
                                while (c.moveToNext()) {
                                    String t = c.getString(0);
                                    if (t == null || t.startsWith("sqlite_") || t.startsWith("android_")) continue;
                                    boolean hasRole = false, hasVoice = false;
                                    try (android.database.Cursor cols = sdb.rawQuery("PRAGMA table_info(`" + t + "`)", null)) {
                                        while (cols.moveToNext()) {
                                            String col = cols.getString(1);
                                            if ("role".equals(col)) hasRole = true;
                                            else if ("voice".equals(col)) hasVoice = true;
                                        }
                                    } catch (Throwable ignored) {}
                                    if (hasRole && hasVoice) {
                                        sdb.execSQL("DELETE FROM `" + t + "` WHERE `voice` LIKE ? OR `voice` = ?",
                                                new Object[]{e.code + "_%", e.code});
                                    }
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                }
                HostBridge.invalidateRoleMemoryCache();
            } catch (Throwable ignored) {}
            try {
                java.io.File[] roots = new java.io.File[]{ getExternalFilesDir(null), getFilesDir() };
                for (java.io.File root : roots) {
                    if (root == null) continue;
                    new java.io.File(root, "config.yaml.mtbak").delete();
                    new java.io.File(root, "config.yml.mtbak").delete();
                    java.io.File vbak = new java.io.File(root, "voice/.mtbak_yamls");
                    new java.io.File(vbak, "config.yaml").delete();
                    new java.io.File(vbak, "config.yml").delete();
                }
            } catch (Throwable ignored) {}
            CloudTtsConfig.invalidateRuntimeEngineCache();
            Toast.makeText(this, "已删除：" + e.name, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "删除失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }


    private void showTopBarSortDialog() {
        SynthesisLimiter.runBackground(() -> {
            List<Engine> all = loadEnginesViaReflection();
            final List<Engine> sortable = new ArrayList<>();
            for (Engine e : all) {
                if (e != null && !loadSpeakersForGroupViaReflection(e.code).isEmpty()) {
                    sortable.add(e);
                }
            }
            CloudTtsConfig.applyTopBarSort(sortable);
            CloudThemeHelper.safeRunOnUi(this, () -> {
                if (isFinishing() || isDestroyed()) return;
                if (sortable.isEmpty()) {
                    Toast.makeText(this, "暂无可排序的已挂载音色引擎", Toast.LENGTH_SHORT).show();
                    return;
                }
                ScrollView sv = new ScrollView(this);
                final LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(dp(16), dp(8), dp(16), dp(8));
                sv.addView(box);

                final Runnable[] renderRef = new Runnable[1];
                renderRef[0] = () -> {
                    box.removeAllViews();
                    for (int i = 0; i < sortable.size(); i++) {
                        final int idx = i;
                        Engine e = sortable.get(i);
                        LinearLayout row = new LinearLayout(this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(dp(10), dp(8), dp(10), dp(8));
                        GradientDrawable rowBg = new GradientDrawable();
                        rowBg.setColor(cCard());
                        rowBg.setCornerRadius(dp(10));
                        rowBg.setStroke(dp(1), cDivider());
                        row.setBackground(rowBg);

                        TextView nameTv = new TextView(this);
                        String title = !TextUtils.isEmpty(e.name) ? e.name : e.code;
                        nameTv.setText((idx + 1) + ". " + title);
                        nameTv.setTextSize(14);
                        nameTv.setTextColor(cTextPrimary());
                        nameTv.setSingleLine(true);
                        nameTv.setEllipsize(TextUtils.TruncateAt.END);
                        row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                        if (idx > 0) {
                            TextView topBtn = makeChip("置顶", cPrimaryContainer(), cOnPrimaryContainer());
                            topBtn.setOnClickListener(v -> {
                                Engine item = sortable.remove(idx);
                                sortable.add(0, item);
                                renderRef[0].run();
                            });
                            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            lp.leftMargin = dp(4);
                            row.addView(topBtn, lp);

                            TextView upBtn = makeChip("↑", cCardHigh(), cTextPrimary());
                            upBtn.setOnClickListener(v -> {
                                java.util.Collections.swap(sortable, idx, idx - 1);
                                renderRef[0].run();
                            });
                            LinearLayout.LayoutParams lpUp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            lpUp.leftMargin = dp(4);
                            row.addView(upBtn, lpUp);
                        }
                        if (idx < sortable.size() - 1) {
                            TextView downBtn = makeChip("↓", cCardHigh(), cTextPrimary());
                            downBtn.setOnClickListener(v -> {
                                java.util.Collections.swap(sortable, idx, idx + 1);
                                renderRef[0].run();
                            });
                            LinearLayout.LayoutParams lpDn = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            lpDn.leftMargin = dp(4);
                            row.addView(downBtn, lpDn);
                        }

                        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        rowLp.bottomMargin = dp(6);
                        box.addView(row, rowLp);
                    }
                };
                renderRef[0].run();

                LinearLayout outer = CloudThemeHelper.createDialogShell(this, "顶栏引擎排序", null);
                outer.addView(sv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                LinearLayout dlgBtnRow = new LinearLayout(this);
                dlgBtnRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams dbrLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                dbrLp.topMargin = dp(8);
                dlgBtnRow.setLayoutParams(dbrLp);

                Button btnResetOrder = CloudThemeHelper.createPillButton(this, "恢复默认", false);
                btnResetOrder.setTextSize(12.5f);
                btnResetOrder.setSingleLine(true);
                LinearLayout.LayoutParams roLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                roLp.rightMargin = dp(6);
                dlgBtnRow.addView(btnResetOrder, roLp);

                Button btnCancelOrder = CloudThemeHelper.createPillButton(this, "取消", false);
                btnCancelOrder.setTextSize(12.5f);
                btnCancelOrder.setSingleLine(true);
                LinearLayout.LayoutParams coLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f);
                coLp.rightMargin = dp(6);
                dlgBtnRow.addView(btnCancelOrder, coLp);

                Button btnSaveOrder = CloudThemeHelper.createPillButton(this, "保存", true);
                btnSaveOrder.setTextSize(12.5f);
                btnSaveOrder.setSingleLine(true);
                dlgBtnRow.addView(btnSaveOrder, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                outer.addView(dlgBtnRow);

                final android.app.Dialog orderDlg = CloudThemeHelper.createMd3Dialog(this, outer);
                btnResetOrder.setOnClickListener(v2 -> {
                    CloudTtsConfig.saveTopBarOrder(this, null);
                    HostBridge.reloadHostCaches();
                    CloudThemeHelper.safeDismissDialog(orderDlg);
                    Toast.makeText(this, "已恢复默认排序", Toast.LENGTH_SHORT).show();
                });
                btnCancelOrder.setOnClickListener(v2 -> CloudThemeHelper.safeDismissDialog(orderDlg));
                btnSaveOrder.setOnClickListener(v2 -> {
                    List<String> codes = new ArrayList<>();
                    for (Engine e : sortable) {
                        if (e != null && !TextUtils.isEmpty(e.code)) codes.add(e.code);
                    }
                    CloudTtsConfig.saveTopBarOrder(this, codes);
                    HostBridge.reloadHostCaches();
                    CloudThemeHelper.safeDismissDialog(orderDlg);
                    Toast.makeText(this, "已更新顶栏引擎顺序", Toast.LENGTH_SHORT).show();
                });
                CloudThemeHelper.safeShowDialog(this, orderDlg);
            });
        });
    }

    private int cSurface() { return CloudThemeHelper.surface(this); }
    private int cCard() { return CloudThemeHelper.card(this); }
    private int cCardHigh() { return CloudThemeHelper.cardHigh(this); }
    private int cPrimaryContainer() { return CloudThemeHelper.primaryContainer(this); }
    private int cOnPrimaryContainer() { return CloudThemeHelper.onPrimaryContainer(this); }
    private int cErrorContainer() { return CloudThemeHelper.errorContainer(this); }
    private int cOnErrorContainer() { return CloudThemeHelper.onErrorContainer(this); }
    private int cTextPrimary() { return CloudThemeHelper.textPrimary(this); }
    private int cTextSecondary() { return CloudThemeHelper.textSecondary(this); }
    private int cDivider() { return CloudThemeHelper.divider(this); }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    public static void showEngineHealthDialog(final Activity act, final Runnable onReset) {
        if (act == null || act.isFinishing()) return;
        Button btnDiag = CloudThemeHelper.createPillButton(act, "实时诊断日志", false);
        LinearLayout outer = CloudThemeHelper.createDialogShell(act, "引擎健康度与熔断状态", btnDiag);
        ScrollView sv = new ScrollView(act);
        LinearLayout card = CloudThemeHelper.createCard(act);
        TextView tv = new TextView(act);
        tv.setText(org.nobody.multitts.cloud.EngineHealthMonitor.buildSummaryReport());
        tv.setTextSize(13f);
        tv.setTextColor(CloudThemeHelper.textPrimary(act));
        card.addView(tv);
        sv.addView(card);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button btnClose = CloudThemeHelper.createPillButton(act, "关闭", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = CloudThemeHelper.dp(act, 8);
        row.addView(btnClose, cLp);
        Button btnReset = CloudThemeHelper.createPillButton(act, "恢复被停用的引擎", true);
        row.addView(btnReset, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        outer.addView(row);

        final android.app.Dialog dlg = CloudThemeHelper.createMd3Dialog(act, outer);
        btnDiag.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dlg);
            org.nobody.multitts.cloud.TtsDiagnostics.showDialog(act);
        });
        btnReset.setOnClickListener(v -> {
            org.nobody.multitts.cloud.EngineHealthMonitor.resetAll();
            if (onReset != null) onReset.run();
            CloudThemeHelper.safeDismissDialog(dlg);
            Toast.makeText(act, "已重置所有引擎熔断状态", Toast.LENGTH_SHORT).show();
        });
        btnClose.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dlg));
        CloudThemeHelper.safeShowDialog(act, dlg);
    }
}
