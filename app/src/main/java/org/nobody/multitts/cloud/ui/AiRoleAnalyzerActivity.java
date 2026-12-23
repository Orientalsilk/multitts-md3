package org.nobody.multitts.cloud.ui;

import org.nobody.multitts.cloud.AudioPostProcessCallback;
import org.nobody.multitts.cloud.BookHealthChecker;
import org.nobody.multitts.cloud.ClipboardRoleImporter;
import org.nobody.multitts.cloud.BackgroundRoleAnalyzer;
import org.nobody.multitts.cloud.DialogueContextTracker;
import org.nobody.multitts.cloud.SynthesisLimiter;
import org.nobody.multitts.cloud.HostBridge;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.nobody.multitts.cloud.AiConfigHelper;
import org.nobody.multitts.cloud.AnchorCastEngine;
import org.nobody.multitts.cloud.AnchorCastRunner;
import org.nobody.multitts.cloud.AnchorCastStore;
import org.nobody.multitts.cloud.RoleCastingStore;

/**
 * 智能书籍/文本人物分析与自动配音页面：
 * - 支持 TXT（UTF-8 / GB18030 / UTF-16 自动识别）、EPUB（纯本地提取章节正文）、MD、剪贴板/粘贴文本
 * - 优先 AI 提取（人物 + 别名合并 + 性别/年龄段 + 定位），无 AI 时自动回退本地增强规则
 * - 面向大众的通用声音池匹配（默认从已启用声音池均衡抽取，可选优先离线/优先在线），直接写入原生 VoicePair 角色表
 */
public class AiRoleAnalyzerActivity extends Activity {

    private static final int REQ_PICK_FILE = 9063;

    private static final class AnalyzedRole {
        String name;
        List<String> aliases = new ArrayList<>();
        String gender = "unknown"; // male, female, unknown
        String age = "young";      // child, young, middle, elder
        String importance = "supporting"; // protagonist, supporting, minor
        String assignedVoice = "";
        String existingVoice = "";
        String sampleLine = "";
        boolean selected = true;
    }

    private static final class PoolVoice {
        String id;
        String displayName;
        String group;
        String gender = "unknown"; // male, female, unknown
        String ageGroup;
        String tags = "";
        boolean isNarration;
        boolean isOnline;
    }

    private LinearLayout listContainer;
    private TextView tvSourceInfo;
    private TextView tvStatus;
    private CheckBox cbBgAuto;
    private CheckBox cbAnchorMode;
    private TextView anchorStopBtn;
    private boolean syncingBgAuto = false;
    private EditText etPreviewText;
    private EditText etBookName;
    private int strategyPos = 0;
    private final List<AnalyzedRole> analyzedRoles = new ArrayList<>();
    private final List<PoolVoice> poolVoices = new ArrayList<>();
    private final Map<String, String> existingRoles = new LinkedHashMap<>();
    private int existingRoleCount = 0;
    private boolean isNight;
    private String currentBookName = "";
    /** fix110：持有监听器强引用供后台任务弱引用；页面销毁时解绑，避免拖住 Activity。 */
    private AnchorCastEngine.Listener anchorListener;

    @Override
    protected void onDestroy() {
        if (anchorListener != null) {
            AnchorCastRunner.detachListener(anchorListener);
            anchorListener = null;
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        isNight = CloudThemeHelper.isNight(this);

        Window win = getWindow();
        if (win != null) {
            win.setStatusBarColor(CloudThemeHelper.topBar(this));
            win.setNavigationBarColor(CloudThemeHelper.surface(this));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                View decor = win.getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (!isNight) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                decor.setSystemUiVisibility(flags);
            }
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(CloudThemeHelper.surface(this));
        root.setFitsSystemWindows(true);

        // Top Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(10), dp(14), dp(8));

        TextView back = makeActionBtn("←", v -> finish());
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        backLp.rightMargin = dp(10);
        topBar.addView(back, backLp);

        TextView title = new TextView(this);
        title.setText("AI 角色识别与配音");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(CloudThemeHelper.onTopBar(this));
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));


        root.addView(topBar);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(6), dp(14), dp(24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Card 1: Input source
        LinearLayout inputCard = makeCard();
        TextView h1 = makeSectionTitle("1. 选择书籍或文本（支持 TXT / EPUB / MD / 剪贴板）");
        inputCard.addView(h1);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, dp(8), 0, dp(6));

        Button pickBtn = makeTonalButton("选择文件 (TXT/EPUB)", v -> launchFilePicker());
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1Lp.rightMargin = dp(8);
        btnRow.addView(pickBtn, b1Lp);

        Button clipBtn = makeTonalButton("读取剪贴板", v -> loadFromClipboard());
        btnRow.addView(clipBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        inputCard.addView(btnRow);

        tvSourceInfo = new TextView(this);
        tvSourceInfo.setText("尚未导入文件，也可直接在下方粘贴小说前几章正文。");
        tvSourceInfo.setTextSize(12f);
        tvSourceInfo.setTextColor(CloudThemeHelper.textSecondary(this));
        tvSourceInfo.setPadding(0, dp(2), 0, dp(6));
        inputCard.addView(tvSourceInfo);

        LinearLayout bookRow = new LinearLayout(this);
        bookRow.setOrientation(LinearLayout.HORIZONTAL);
        bookRow.setGravity(Gravity.CENTER_VERTICAL);
        String initActiveBook = AudioPostProcessCallback.getActiveBookName(this);
        if (!TextUtils.isEmpty(initActiveBook)) {
            currentBookName = initActiveBook;
        }
        etBookName = CloudThemeHelper.createInput(this, "归属书名（如：楚臣；留空则为通用，避免串到别的书）", initActiveBook, 1);
        etBookName.setSingleLine(true);
        etBookName.setTextSize(13f);
        bookRow.addView(etBookName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pickBookBtn = makePillBtn("选书", v -> showQuickBookPicker());
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.leftMargin = dp(6);
        bookRow.addView(pickBookBtn, pbLp);
        LinearLayout.LayoutParams brLp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp2.bottomMargin = dp(8);
        inputCard.addView(bookRow, brLp2);

        Button pasteRolesBtn = makeTonalButton("粘贴补人名（快速补进本书）", v -> pasteRoleNames());
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.bottomMargin = dp(6);
        inputCard.addView(pasteRolesBtn, prLp);

        etPreviewText = CloudThemeHelper.createInput(this, "在此粘贴小说片段，或点击上方导入 TXT / EPUB 文件...", "", 4);
        etPreviewText.setTextSize(13f);
        etPreviewText.setMaxLines(7);
        etPreviewText.setGravity(Gravity.TOP | Gravity.START);
        inputCard.addView(etPreviewText);
        body.addView(inputCard);

        // Card 2: Strategy & Run
        LinearLayout actionCard = makeCard();
        LinearLayout h2Row = new LinearLayout(this);
        h2Row.setOrientation(LinearLayout.HORIZONTAL);
        h2Row.setGravity(Gravity.CENTER_VERTICAL);
        TextView h2 = makeSectionTitle("2. 声音池分配策略与分析");
        h2Row.addView(h2, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView switchAiBtn = makePillBtn("切换 AI 模型", v -> showQuickAiSwitcher());
        h2Row.addView(switchAiBtn);
        actionCard.addView(h2Row);

        // 统一选择器：原来这里是原生 Spinner（各 ROM 下拉样式不一致、深色模式白字），改为与全 App 一致的 MD3 行
        final String[] strategies = {
                "从已启用声音池均衡分配（默认推荐）",
                "优先本地离线音色（省流/低延迟）",
                "优先在线/云端音色（高拟真）"
        };
        strategyPos = Math.max(0, Math.min(strategies.length - 1,
                org.nobody.multitts.cloud.BackgroundRoleAnalyzer.getVoicePoolStrategy(this)));
        final TextView strategyRow = new TextView(this);
        strategyRow.setTextSize(13.5f);
        strategyRow.setTextColor(CloudThemeHelper.textPrimary(this));
        strategyRow.setGravity(Gravity.CENTER_VERTICAL);
        strategyRow.setPadding(dp(14), dp(12), dp(14), dp(12));
        strategyRow.setBackground(CloudThemeHelper.rowBackground(this, false));
        strategyRow.setMinHeight(dp(48));
        final Runnable refreshStrategyRow = () -> strategyRow.setText(strategies[strategyPos] + "    ▾");
        refreshStrategyRow.run();
        strategyRow.setOnClickListener(v -> CloudThemeHelper.showSingleChoice(this, "声音池分配策略",
                "影响混合分析时如何从声音池挑选音色", strategies, strategyPos, idx -> {
                    if (idx < 0 || idx >= strategies.length) return;
                    strategyPos = idx;
                    org.nobody.multitts.cloud.BackgroundRoleAnalyzer.setVoicePoolStrategy(this, idx);
                    refreshStrategyRow.run();
                }));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.topMargin = dp(6);
        spLp.bottomMargin = dp(8);
        actionCard.addView(strategyRow, spLp);

        LinearLayout runRow = new LinearLayout(this);
        runRow.setOrientation(LinearLayout.HORIZONTAL);
        runRow.setPadding(0, dp(8), 0, dp(4));

        Button aiRunBtn = makePrimaryButton("开始 AI 归属分析", v -> runAnalysis(true));
        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
        r1Lp.rightMargin = dp(8);
        runRow.addView(aiRunBtn, r1Lp);

        Button localRunBtn = makeTonalButton("仅本地规则", v -> runAnalysis(false));
        runRow.addView(localRunBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f));
        actionCard.addView(runRow);

        cbAnchorMode = new CheckBox(this);
        cbAnchorMode.setText("整窗锚点归属（推荐：规则先行，AI 只判断不确定台词；9000 字/窗，可续跑/重试失败窗）");
        cbAnchorMode.setTextSize(12.5f);
        cbAnchorMode.setTextColor(CloudThemeHelper.textPrimary(this));
        cbAnchorMode.setChecked(true);
        actionCard.addView(cbAnchorMode);

        cbBgAuto = new CheckBox(this);
        cbBgAuto.setText("朗读时后台边读边静默分析新人物并自动入表");
        cbBgAuto.setTextSize(12.5f);
        cbBgAuto.setTextColor(CloudThemeHelper.textPrimary(this));
        cbBgAuto.setChecked(org.nobody.multitts.cloud.AudioPostProcessCallback.shouldUseAiAutoAssign(this));
        cbBgAuto.setOnCheckedChangeListener((btn, checked) -> {
            if (syncingBgAuto) return;
            if (checked && !org.nobody.multitts.cloud.AiConfigHelper.isConfigured(this)) {
                syncingBgAuto = true;
                try {
                    btn.setChecked(false);
                } finally {
                    syncingBgAuto = false;
                }
                Toast.makeText(this, "请先在「AI 模型与服务配置」中配置可用 AI Key，再开启 AI 后台分析", Toast.LENGTH_SHORT).show();
                return;
            }
            org.nobody.multitts.cloud.AudioPostProcessCallback.applyRoleAssignMode(
                    this,
                    checked ? org.nobody.multitts.cloud.AudioPostProcessCallback.ROLE_ASSIGN_MODE_AI
                            : org.nobody.multitts.cloud.AudioPostProcessCallback.ROLE_ASSIGN_MODE_LEGACY);
            String tip = checked
                    ? "已开启 AI 静默分析（已接管并锁定宿主子开关）"
                    : "已关闭 AI 静默分析（已切回宿主自动分配）";
            Toast.makeText(this, tip, Toast.LENGTH_SHORT).show();
        });
        actionCard.addView(cbBgAuto);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        tvStatus = new TextView(this);
        tvStatus.setTextSize(12.5f);
        tvStatus.setTextColor(CloudThemeHelper.textSecondary(this));
        tvStatus.setPadding(0, dp(4), 0, 0);
        statusRow.addView(tvStatus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        anchorStopBtn = makePillBtn("停止", v -> {
            AnchorCastRunner.cancel();
            tvStatus.setText("正在停止当前窗，已完成的部分会保留，可稍后续跑");
        });
        anchorStopBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stopLp.leftMargin = dp(8);
        statusRow.addView(anchorStopBtn, stopLp);
        actionCard.addView(statusRow);
        body.addView(actionCard);

        // Card 3: Results & Apply
        LinearLayout resCard = makeCard();
        LinearLayout resHeader = new LinearLayout(this);
        resHeader.setOrientation(LinearLayout.HORIZONTAL);
        resHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView h3 = makeSectionTitle("3. 识别与配音");
        resHeader.addView(h3, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView auditBtn = makePillBtn("体检清理", v -> runRoleLibraryAudit());
        LinearLayout.LayoutParams auditLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        auditLp.rightMargin = dp(6);
        resHeader.addView(auditBtn, auditLp);

        TextView applyBtn = makePillBtn("写入角色表", v -> applyToDatabase());
        resHeader.addView(applyBtn);
        resCard.addView(resHeader);

        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(0, dp(8), 0, 0);
        resCard.addView(listContainer);
        body.addView(resCard);

        setContentView(root);
        CloudThemeHelper.applyEdgeToEdgeInsets(this, root, topBar);
        reloadPoolAndRoles();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (cbBgAuto != null) {
            syncingBgAuto = true;
            try {
                cbBgAuto.setChecked(org.nobody.multitts.cloud.AudioPostProcessCallback.shouldUseAiAutoAssign(this));
            } finally {
                syncingBgAuto = false;
            }
        }
        reloadPoolAndRoles();
    }

    private java.util.List<String> findUnresolvedVoiceEntries(String curBook) {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (!(res instanceof List)) return out;
            Class<?> qb = null;
            try { qb = Class.forName("Q6.b"); } catch (Throwable ignored) {}
            for (Object item : (List<?>) res) {
                if (item == null) continue;
                String p = (String) vpCls.getField("person").get(item);
                String v = (String) vpCls.getField("voice").get(item);
                boolean voiceExists = !TextUtils.isEmpty(v);
                if (voiceExists && qb != null) {
                    try {
                        if (qb.getMethod("b", String.class).invoke(null, v) == null) voiceExists = false;
                    } catch (Throwable ignored) {}
                }
                if (BackgroundRoleAnalyzer.isUnresolvedVoiceEntryForBook(p, v, curBook, voiceExists)) {
                    out.add(p + " -> " + (TextUtils.isEmpty(v) ? "(空音色)" : v));
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private void runRoleLibraryAudit() {
        Toast.makeText(this, "正在扫描角色库脏词条目…", Toast.LENGTH_SHORT).show();
        final String curBook = AudioPostProcessCallback.cleanBookName(resolveBookPrefix());
        org.nobody.multitts.cloud.SynthesisLimiter.runCriticalBackground(() -> {
            final java.util.List<String[]> dirty = BackgroundRoleAnalyzer.findDirtyRoleEntries(getApplicationContext());
            final java.util.List<String> simPairs = BackgroundRoleAnalyzer.findSimilarRolePairs(getApplicationContext());
            final java.util.List<String> unresolved = findUnresolvedVoiceEntries(curBook);
            CloudThemeHelper.safeRunOnUi(this, () -> {
                if (dirty.isEmpty() && simPairs.isEmpty() && unresolved.isEmpty()) {
                    Toast.makeText(this, "角色库很干净，未发现脏词、疑似重复或失效音色条目", Toast.LENGTH_LONG).show();
                    return;
                }
                if (dirty.isEmpty()) {
                    StringBuilder sbInfo = new StringBuilder();
                    if (!simPairs.isEmpty()) {
                        sbInfo.append("疑似重复（").append(simPairs.size()).append(" 组）：\n");
                        for (int i = 0; i < Math.min(simPairs.size(), 10); i++) {
                            sbInfo.append("• ").append(simPairs.get(i)).append("\n");
                        }
                    }
                    if (!unresolved.isEmpty()) {
                        if (sbInfo.length() > 0) sbInfo.append("\n");
                        sbInfo.append("音色引用失效/为空（").append(unresolved.size()).append(" 条，不会自动删除）：\n");
                        for (int i = 0; i < Math.min(unresolved.size(), 10); i++) {
                            sbInfo.append("• ").append(unresolved.get(i)).append("\n");
                        }
                    }
                    CloudThemeHelper.alert(this, "未发现脏词 · 只读核对提示",
                            "以下条目请按需在分配表手动核对（不会自动删除）：\n\n" + sbInfo);
                    return;
                }
                StringBuilder preview = new StringBuilder();
                int showCount = Math.min(dirty.size(), 15);
                for (int i = 0; i < showCount; i++) {
                    if (i > 0) preview.append("、");
                    preview.append(dirty.get(i)[2]);
                }
                if (dirty.size() > showCount) {
                    preview.append(" 等共 ").append(dirty.size()).append(" 条");
                }
                CloudThemeHelper.confirm(this, "发现 " + dirty.size() + " 条疑似脏词/粘连条目",
                        "以下条目将被安全清理（不影响正常角色）：\n\n" + preview,
                        "确认清理",
                        () -> org.nobody.multitts.cloud.SynthesisLimiter.runCriticalBackground(() -> {
                            int removed = BackgroundRoleAnalyzer.deleteDirtyRoleEntries(dirty);
                            CloudThemeHelper.safeRunOnUi(this, () -> {
                                reloadPoolAndRoles();
                                Toast.makeText(this, "已清理 " + removed + " 条脏词条目", Toast.LENGTH_LONG).show();
                            });
                        }));
            });
        });
    }

    private void reloadPoolAndRoles() {
        loadVoicePoolFromDb();
        org.nobody.multitts.cloud.DialogueContextTracker.invalidateVoicePairCache();
                    loadExistingRolesFromDb();
        if (!analyzedRoles.isEmpty()) {
            assignVoicesFromPool(analyzedRoles);
            renderRoles();
        }
        refreshStatus();
    }

    private void showQuickAiSwitcher() {
        final java.util.List<AiConfigHelper.SwitchProfile> profiles = AiConfigHelper.getSwitchableProfiles(this);
        String[] items = new String[profiles.size() + 1];
        for (int i = 0; i < profiles.size(); i++) {
            items[i] = profiles.get(i).label;
        }
        items[profiles.size()] = "打开完整 AI 服务配置...";
        CloudThemeHelper.showActionList(this, "快速切换分析用 AI 模型",
                "只影响本书/本机的文本分析，不动 TTS 引擎 Key", null, CloudThemeHelper.itemsOf(items), idx -> {
                    if (idx < profiles.size()) {
                        AiConfigHelper.applySwitchProfile(this, profiles.get(idx));
                        refreshStatus();
                        Toast.makeText(this, "已切换: " + profiles.get(idx).label, Toast.LENGTH_SHORT).show();
                    } else {
                        AiConfigHelper.showConfigDialog(this, this::refreshStatus);
                    }
                });
    }

    private void refreshStatus() {
        String srcLabel = AiConfigHelper.getActiveSourceLabel(this);
        if (!TextUtils.isEmpty(srcLabel)) {
            tvStatus.setText("当前 AI：" + srcLabel + " · 声音池 " + poolVoices.size() + " 个 · 已有角色 " + existingRoleCount + " 条");
            tvStatus.setOnClickListener(null);
        } else {
            tvStatus.setText("未配置 AI（点此前往配置，或直接用本地规则） · 声音池 " + poolVoices.size() + " 个 · 已有角色 " + existingRoleCount + " 条");
            tvStatus.setOnClickListener(v -> AiConfigHelper.showConfigDialog(this, this::refreshStatus));
        }
    }

    private void launchFilePicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/plain", "application/epub+zip", "text/markdown", "application/octet-stream"});
        try {
            startActivityForResult(i, REQ_PICK_FILE);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开文件选择器: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_FILE || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        tvStatus.setText("正在读取并解析文件...");
        SynthesisLimiter.runBackground(() -> {
            try {
                String name = queryDisplayName(uri);
                if (TextUtils.isEmpty(name)) name = uri.getLastPathSegment();
                if (TextUtils.isEmpty(name)) name = "unknown";
                String extracted;
                String lower = name.toLowerCase();
                if (lower.endsWith(".epub") || isZipUri(uri)) {
                    extracted = extractTextFromEpub(uri, 60000);
                } else {
                    extracted = extractTextFromPlain(uri, 60000);
                }
                final String finalName = name;
                final String finalText = extracted;
                CloudThemeHelper.safeRunOnUi(this, () -> {
                    currentBookName = extractBookTitleFromName(finalName);
                    if (etBookName != null) etBookName.setText(currentBookName);
                    etPreviewText.setText(finalText);
                    tvSourceInfo.setText("已导入: " + finalName + "（采样 " + finalText.length() + " 字）");
                    refreshStatus();
                });
            } catch (Throwable e) {
                CloudThemeHelper.safeRunOnUi(this, () -> {
                    tvStatus.setText("读取失败: " + e.getMessage());
                    Toast.makeText(this, "文件解析失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private String queryDisplayName(Uri uri) {
        if (uri == null) return null;
        try (android.database.Cursor c = getContentResolver().query(
                uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String dn = c.getString(idx);
                    if (!TextUtils.isEmpty(dn)) return dn;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private boolean isZipUri(Uri uri) {
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) return false;
            byte[] h = new byte[4];
            return is.read(h) >= 2 && h[0] == 'P' && h[1] == 'K';
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static byte[] trimLeadingUtf8Partial(byte[] raw) {
        if (raw == null || raw.length == 0) return raw;
        int start = 0;
        while (start < raw.length && start < 3 && (raw[start] & 0xC0) == 0x80) {
            start++;
        }
        return start > 0 ? java.util.Arrays.copyOfRange(raw, start, raw.length) : raw;
    }

    private static byte[] trimTrailingUtf8Partial(byte[] raw) {
        if (raw == null || raw.length == 0) return raw;
        int trimEnd = raw.length;
        int cont = 0;
        while (trimEnd > 0 && cont < 3 && (raw[trimEnd - 1] & 0xC0) == 0x80) {
            trimEnd--;
            cont++;
        }
        if (trimEnd > 0 && (raw[trimEnd - 1] & 0xC0) == 0xC0) {
            trimEnd--;
        }
        return (trimEnd > 0 && trimEnd < raw.length) ? java.util.Arrays.copyOf(raw, trimEnd) : raw;
    }

    private String extractTextFromPlain(Uri uri, int maxChars) throws Exception {
        final int maxBytes = 512 * 1024;
        long totalLen = -1L;
        try (android.content.res.AssetFileDescriptor afd = getContentResolver().openAssetFileDescriptor(uri, "r")) {
            if (afd != null) totalLen = afd.getLength();
        } catch (Throwable ignored) {}

        // 大文件（> 512KB）按头 / 中 / 尾三段采样，避免只读前 512KB 漏掉中后段登场的主要配角
        if (totalLen > maxBytes) {
            int headBytes = 256 * 1024;
            int midBytes = 128 * 1024;
            int tailBytes = 128 * 1024;
            long midOffset = Math.max(0L, (totalLen / 2L) - (midBytes / 2L));
            long tailOffset = Math.max(0L, totalLen - tailBytes);
            byte[] headBuf;
            byte[] midBuf;
            byte[] tailBuf;
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) throw new IllegalStateException("无法打开文件流");
                headBuf = readChunkBytes(is, headBytes);
                skipExact(is, Math.max(0L, midOffset - headBuf.length));
                midBuf = readChunkBytes(is, midBytes);
                skipExact(is, Math.max(0L, tailOffset - midOffset - midBuf.length));
                tailBuf = readChunkBytes(is, tailBytes);
            }
            String h = decodeSmartCharset(trimTrailingUtf8Partial(headBuf));
            String m = decodeSmartCharset(trimLeadingUtf8Partial(trimTrailingUtf8Partial(midBuf)));
            String t = decodeSmartCharset(trimLeadingUtf8Partial(trimTrailingUtf8Partial(tailBuf)));
            int hCap = Math.max(1000, maxChars / 2);
            int mCap = Math.max(500, maxChars / 4);
            int tCap = Math.max(500, maxChars - hCap - mCap);
            StringBuilder sb = new StringBuilder();
            sb.append(h.length() > hCap ? h.substring(0, hCap) : h);
            if (!m.isEmpty()) sb.append("\n\n").append(m.length() > mCap ? m.substring(0, mCap) : m);
            if (!t.isEmpty()) sb.append("\n\n").append(t.length() > tCap ? t.substring(Math.max(0, t.length() - tCap)) : t);
            return sb.toString();
        }

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) throw new IllegalStateException("无法打开文件流");
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0 && bos.size() < maxBytes) {
                bos.write(buf, 0, n);
            }
        }
        byte[] raw = bos.toByteArray();
        if (raw.length >= maxBytes) raw = trimTrailingUtf8Partial(raw);
        String text = decodeSmartCharset(raw);
        return text.length() > maxChars ? text.substring(0, maxChars) : text;
    }

    private static byte[] readChunkBytes(InputStream is, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int rem = maxBytes;
        while (rem > 0) {
            int n = is.read(buf, 0, Math.min(buf.length, rem));
            if (n <= 0) break;
            bos.write(buf, 0, n);
            rem -= n;
        }
        return bos.toByteArray();
    }

    private static void skipExact(InputStream is, long toSkip) throws Exception {
        long rem = toSkip;
        byte[] dump = new byte[8192];
        while (rem > 0) {
            long s = is.skip(rem);
            if (s > 0) {
                rem -= s;
            } else {
                int r = is.read(dump, 0, (int) Math.min(dump.length, rem));
                if (r <= 0) break;
                rem -= r;
            }
        }
    }

    private static String decodeSmartCharset(byte[] raw) {
        if (raw == null || raw.length == 0) return "";
        if (raw.length >= 3 && (raw[0] & 0xFF) == 0xEF && (raw[1] & 0xFF) == 0xBB && (raw[2] & 0xFF) == 0xBF) {
            return new String(raw, 3, raw.length - 3, StandardCharsets.UTF_8);
        }
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xFE) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16LE);
        }
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFE && (raw[1] & 0xFF) == 0xFF) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16BE);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException e) {
            int sampleLen = Math.min(raw.length, 16384);
            String utfSample = new String(raw, 0, sampleLen, StandardCharsets.UTF_8);
            Charset gb;
            try { gb = Charset.forName("GB18030"); } catch (Throwable t) { return new String(raw, StandardCharsets.UTF_8); }
            String gbSample = new String(raw, 0, sampleLen, gb);
            if (scoreDecodedSample(utfSample) >= scoreDecodedSample(gbSample)) {
                return new String(raw, StandardCharsets.UTF_8);
            }
            return new String(raw, gb);
        }
    }

    private static int scoreDecodedSample(String s) {
        if (s == null || s.isEmpty()) return 0;
        int score = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\uFFFD') {
                score -= 20;
            } else if (c >= '\u4E00' && c <= '\u9FA5') {
                score += 2;
            } else if (c == '€' || c == '閧' || c == '浣') {
                score -= 5;
            }
        }
        return score;
    }

    private String extractTextFromEpub(Uri uri, int maxChars) throws Exception {
        final int maxTotalBytes = 16 * 1024 * 1024;
        int totalBytes = 0;
        String containerXml = null;
        java.util.LinkedHashMap<String, byte[]> files = new java.util.LinkedHashMap<>();
        try (InputStream is = getContentResolver().openInputStream(uri);
             ZipInputStream zis = new ZipInputStream(is)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null && totalBytes < maxTotalBytes) {
                if (entry.isDirectory()) continue;
                String rawName = entry.getName();
                String n = rawName.toLowerCase();
                boolean isMeta = n.endsWith("container.xml") || n.endsWith(".opf");
                boolean isChapter = (n.endsWith(".xhtml") || n.endsWith(".html") || n.endsWith(".htm"))
                        && !n.contains("nav") && !n.contains("toc") && !n.contains("cover");
                if (!isMeta && !isChapter) continue;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int r;
                while ((r = zis.read(buf)) > 0 && totalBytes < maxTotalBytes) {
                    bos.write(buf, 0, r);
                    totalBytes += r;
                }
                byte[] data = bos.toByteArray();
                if (n.endsWith("container.xml")) {
                    containerXml = decodeSmartCharset(data);
                } else {
                    files.put(rawName, data);
                }
            }
        }

        // 按 META-INF/container.xml → content.opf <manifest>/<spine> 顺序读取章节；失败自动回退 ZIP 原序
        List<String> orderedNames = resolveEpubSpineOrder(containerXml, files);
        if (orderedNames.isEmpty()) {
            orderedNames = new ArrayList<>(files.keySet());
        }

        StringBuilder sb = new StringBuilder();
        for (String name : orderedNames) {
            if (sb.length() >= maxChars) break;
            String n = name.toLowerCase();
            if (!n.endsWith(".xhtml") && !n.endsWith(".html") && !n.endsWith(".htm")) continue;
            byte[] data = files.get(name);
            if (data == null) continue;
            String html = decodeSmartCharset(data);
            String clean = decodeHtmlEntities(
                    html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ")
                            .replaceAll("(?i)<br\\s*/?>|</p>|</div>|</h[1-6]>", "\n")
                            .replaceAll("<[^>]+>", ""))
                    .replaceAll("[ \\t\\r]+", " ")
                    .replaceAll("\\n{3,}", "\n\n")
                    .trim();
            if (clean.length() > 30) {
                sb.append(clean).append("\n\n");
            }
        }
        String out = sb.toString().trim();
        return out.length() > maxChars ? out.substring(0, maxChars) : out;
    }

    private static List<String> resolveEpubSpineOrder(String containerXml, Map<String, byte[]> files) {
        List<String> ordered = new ArrayList<>();
        try {
            String opfPath = null;
            if (containerXml != null) {
                java.util.regex.Matcher cm = java.util.regex.Pattern
                        .compile("full-path\\s*=\\s*[\"']([^\"']+)[\"']").matcher(containerXml);
                if (cm.find()) opfPath = cm.group(1).trim();
            }
            if (opfPath == null) {
                for (String k : files.keySet()) {
                    if (k.toLowerCase().endsWith(".opf")) { opfPath = k; break; }
                }
            }
            if (opfPath == null || !files.containsKey(opfPath)) return ordered;
            String opfDir = "";
            int slash = opfPath.lastIndexOf('/');
            if (slash >= 0) opfDir = opfPath.substring(0, slash + 1);
            String opf = decodeSmartCharset(files.get(opfPath));

            Map<String, String> manifest = new HashMap<>();
            java.util.regex.Matcher im = java.util.regex.Pattern
                    .compile("(?is)<item\\s+[^>]*id\\s*=\\s*[\"']([^\"']+)[\"'][^>]*href\\s*=\\s*[\"']([^\"']+)[\"']")
                    .matcher(opf);
            while (im.find()) {
                manifest.put(im.group(1).trim(), normalizeEpubPath(opfDir, im.group(2).trim()));
            }
            java.util.regex.Matcher im2 = java.util.regex.Pattern
                    .compile("(?is)<item\\s+[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*id\\s*=\\s*[\"']([^\"']+)[\"']")
                    .matcher(opf);
            while (im2.find()) {
                manifest.putIfAbsent(im2.group(2).trim(), normalizeEpubPath(opfDir, im2.group(1).trim()));
            }
            java.util.regex.Matcher sm = java.util.regex.Pattern
                    .compile("(?is)<itemref\\s+[^>]*idref\\s*=\\s*[\"']([^\"']+)[\"']")
                    .matcher(opf);
            while (sm.find()) {
                String href = manifest.get(sm.group(1).trim());
                if (href != null && files.containsKey(href)) {
                    ordered.add(href);
                }
            }
        } catch (Throwable ignored) {}
        return ordered;
    }



    private static String normalizeEpubPath(String opfDir, String rawHref) {
        String href = rawHref;
        try { href = java.net.URLDecoder.decode(rawHref.replace("+", "%2B"), "UTF-8"); } catch (Throwable ignored) {}
        String combined = (opfDir == null ? "" : opfDir) + href;
        String[] parts = combined.split("/");
        java.util.ArrayDeque<String> stack = new java.util.ArrayDeque<>();
        for (String p : parts) {
            if (p == null || p.isEmpty() || ".".equals(p)) continue;
            if ("..".equals(p)) {
                if (!stack.isEmpty()) stack.removeLast();
            } else {
                stack.addLast(p);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String p : stack) {
            if (sb.length() > 0) sb.append('/');
            sb.append(p);
        }
        return sb.toString();
    }

    private static String decodeHtmlEntities(String s) {
        if (s == null || s.indexOf('&') < 0) return s == null ? "" : s;
        String out = s.replace("&nbsp;", " ")
                .replace("&ldquo;", "“")
                .replace("&rdquo;", "”")
                .replace("&lsquo;", "‘")
                .replace("&rsquo;", "’")
                .replace("&hellip;", "…")
                .replace("&mdash;", "—")
                .replace("&ndash;", "–")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("&#(x?[0-9A-Fa-f]+);").matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String num = m.group(1);
            try {
                int cp = (num.startsWith("x") || num.startsWith("X"))
                        ? Integer.parseInt(num.substring(1), 16)
                        : Integer.parseInt(num, 10);
                if (cp > 0 && cp <= 0x10FFFF) {
                    m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(new String(Character.toChars(cp))));
                } else {
                    m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group(0)));
                }
            } catch (Throwable ignored) {
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString().replace("&amp;", "&");
    }

    private void loadFromClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData cd = cm.getPrimaryClip();
        if (cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null) {
            String txt = cd.getItemAt(0).getText().toString();
            if (txt.length() > 60000) txt = txt.substring(0, 60000);
            currentBookName = "";
            String detectedClipBook = extractBookTitleFromTextHeader(txt);
            if (etBookName != null) etBookName.setText(detectedClipBook);
            etPreviewText.setText(txt);
            tvSourceInfo.setText("已从剪贴板读取 " + txt.length() + " 字");
        }
    }

    private void runAnalysis(final boolean useAi) {
        String uiBook = etBookName != null && etBookName.getText() != null ? etBookName.getText().toString().trim() : "";
        currentBookName = AudioPostProcessCallback.cleanBookName(uiBook);
        loadExistingRolesFromDb();
        final String text = etPreviewText.getText() == null ? "" : etPreviewText.getText().toString().trim();
        if (text.length() < 20) {
            Toast.makeText(this, "请先导入文件或粘贴至少 20 字的小说正文", Toast.LENGTH_SHORT).show();
            return;
        }
        if (useAi && !AiConfigHelper.isConfigured(this)) {
            Toast.makeText(this, "尚未配置 AI Key，将先打开配置窗口（或直接点「仅本地规则」）", Toast.LENGTH_SHORT).show();
            AiConfigHelper.showConfigDialog(this, this::refreshStatus);
            return;
        }
        if (useAi && cbAnchorMode != null && cbAnchorMode.isChecked()) {
            runAnchorAnalysis(text);
            return;
        }
        tvStatus.setText(useAi ? "① 正在请求 AI 识别角色与对话特征..." : "① 正在使用本地规则识别角色...");
        SynthesisLimiter.runBackground(() -> {
            try {
                List<AnalyzedRole> roles;
                if (useAi) {
                    roles = analyzeWithAi(text);
                } else {
                    roles = analyzeLocally(text);
                }
                CloudThemeHelper.safeRunOnUi(this, () -> tvStatus.setText("② 正在匹配声音池音色并提取台词样句..."));
                assignVoicesFromPool(roles, text);
                CloudThemeHelper.safeRunOnUi(this, () -> {
                    analyzedRoles.clear();
                    analyzedRoles.addAll(roles);
                    renderRoles();
                    tvStatus.setText("分析完成：共识别 " + roles.size() + " 位角色（可取消勾选或点击重选音色）");
                });
            } catch (Throwable e) {
                List<AnalyzedRole> fallback = analyzeLocally(text);
                assignVoicesFromPool(fallback, text);
                CloudThemeHelper.safeRunOnUi(this, () -> {
                    analyzedRoles.clear();
                    analyzedRoles.addAll(fallback);
                    renderRoles();
                    tvStatus.setText("AI 失败已回退本地规则 (" + e.getMessage() + ")，识别 " + fallback.size() + " 位");
                });
            }
        });
    }

    /** fix108：整窗锚点 AI 归属，规则先行 + 只判不确定台词 + 书级记忆 + 断点续跑。 */
    private void runAnchorAnalysis(final String text) {
        String cleanBook = AudioPostProcessCallback.cleanBookName(currentBookName);
        if (TextUtils.isEmpty(cleanBook)) {
            cleanBook = AudioPostProcessCallback.cleanBookName(
                    etBookName != null && etBookName.getText() != null ? etBookName.getText().toString() : "");
        }
        if (TextUtils.isEmpty(cleanBook)) {
            Toast.makeText(this, "先在「归属书名」里填好或点「选书」，AI 批量归属才知道写到哪本书", Toast.LENGTH_LONG).show();
            return;
        }
        currentBookName = cleanBook;
        final String book = cleanBook;
        tvStatus.setText("① 准备整窗锚点归属：规则先判定明确旁白/说话人，AI 只处理不确定引号…");
        anchorStopBtn.setVisibility(View.VISIBLE);
        if (anchorListener != null) {
            AnchorCastRunner.detachListener(anchorListener);
            anchorListener = null;
        }
        final AnchorCastEngine.Listener listener = new AnchorCastEngine.Listener() {
            @Override public void onProgress(int done, int total, String message) {
                if (isFinishing() || isDestroyed()) return;
                tvStatus.setText("锚点归属 " + done + "/" + total + " 窗 · " + (message == null ? "" : message));
            }

            @Override public void onFinished(AnchorCastEngine.Job result) {
                if (anchorListener == this) anchorListener = null;
                if (isFinishing() || isDestroyed()) return;
                anchorStopBtn.setVisibility(View.GONE);
                applyAnchorJob(result, book, text);
            }

            @Override public void onError(String message) {
                if (anchorListener == this) anchorListener = null;
                if (isFinishing() || isDestroyed()) return;
                anchorStopBtn.setVisibility(View.GONE);
                AnchorCastEngine.Job partial = AnchorCastStore.loadJob(AiRoleAnalyzerActivity.this, book);
                if (partial != null && partial.assignedAnchors() > 0) {
                    tvStatus.setText("已停止/部分完成：" + (message == null ? "" : message)
                            + " · 已保留 " + partial.assignedAnchors() + " 句，可到「角色与配音 → AI 批量」继续或重试失败窗");
                    applyAnchorJob(partial, book, text);
                } else {
                    tvStatus.setText("锚点归属未完成：" + (message == null ? "" : message));
                    Toast.makeText(AiRoleAnalyzerActivity.this,
                            (message == null ? "AI 批量归属失败" : message), Toast.LENGTH_LONG).show();
                }
            }
        };
        anchorListener = listener;
        boolean started = AnchorCastRunner.start(this, book, text, AnchorCastRunner.MODE_NEW, listener);
        if (!started) {
            if (anchorListener == listener) anchorListener = null;
            AnchorCastRunner.detachListener(listener);
            anchorStopBtn.setVisibility(View.GONE);
        }
    }

    private void applyAnchorJob(final AnchorCastEngine.Job job, final String book, final String sourceText) {
        if (job == null) return;
        tvStatus.setText("② 正在汇总锚点归属结果并匹配声音池…");
        SynthesisLimiter.runBackground(() -> {
            List<AnalyzedRole> roles = new ArrayList<>();
            List<String> ranked = AnchorCastEngine.sortedRolesByCount(job);
            int idx = 0;
            for (String name : ranked) {
                AnalyzedRole r = new AnalyzedRole();
                r.name = name;
                int cnt = job.roleCounts.getOrDefault(name, 0);
                r.sampleLine = job.samples.get(name) == null ? "" : job.samples.get(name);
                r.importance = idx == 0 ? "protagonist" : (idx <= 4 && cnt >= 3 ? "supporting" : "minor");
                for (java.util.Map.Entry<String, String> e : job.aliases.entrySet()) {
                    String target = AnchorCastEngine.canonicalName(e.getValue(), job.aliases);
                    if (name.equals(target) && !r.aliases.contains(e.getKey())) r.aliases.add(e.getKey());
                }
                String sampleForGuess = (r.sampleLine == null ? "" : r.sampleLine) + " " + TextUtils.join(" ", r.aliases);
                r.gender = RoleCastingStore.guessGender(name, sampleForGuess);
                r.age = RoleCastingStore.guessAgeBucket(name, sampleForGuess);
                roles.add(r);
                idx++;
            }
            assignVoicesFromPool(roles, sourceText);
            CloudThemeHelper.safeRunOnUi(this, () -> {
                analyzedRoles.clear();
                analyzedRoles.addAll(roles);
                renderRoles();
                String msg = "锚点归属完成：识别 " + roles.size() + " 位角色，共归属 "
                        + job.assignedAnchors() + " 句台词";
                if (!job.failedWindows.isEmpty()) {
                    msg += " · 还有 " + job.failedWindows.size() + " 窗失败，可到「角色与配音 → AI 批量」只重试失败窗";
                }
                tvStatus.setText(msg);
                if (AnchorCastRunner.isRunning()) anchorStopBtn.setVisibility(View.VISIBLE);
            });
        });
    }

    private List<AnalyzedRole> analyzeWithAi(String text) throws Exception {
        String sample;
        if (text.length() <= 24000) {
            sample = text;
        } else {
            int head = 12000;
            int midStart = Math.max(head, (int) (text.length() * 0.35));
            int midEnd = Math.min(text.length(), midStart + 6000);
            int tailStart = Math.max(midEnd, (int) (text.length() * 0.70));
            int tailEnd = Math.min(text.length(), tailStart + 6000);
            sample = text.substring(0, head)
                    + "\n\n--- [中段章节采样] ---\n\n" + text.substring(midStart, midEnd)
                    + (tailEnd > tailStart ? "\n\n--- [后续章节采样] ---\n\n" + text.substring(tailStart, tailEnd) : "");
        }
        List<org.nobody.multitts.cloud.BackgroundRoleAnalyzer.FoundRole> found =
                org.nobody.multitts.cloud.BackgroundRoleAnalyzer.analyzeRoles(
                        this, sample, 25, true, existingRoles.keySet(), true);
        if (found == null || found.isEmpty()) throw new IllegalStateException("AI 与本地均未提取到有效角色");
        List<AnalyzedRole> out = new ArrayList<>();
        for (org.nobody.multitts.cloud.BackgroundRoleAnalyzer.FoundRole fr : found) {
            AnalyzedRole r = new AnalyzedRole();
            r.name = fr.name;
            r.aliases.addAll(fr.aliases);
            r.gender = fr.gender;
            r.age = fr.age;
            r.importance = fr.importance;
            out.add(r);
        }
        Collections.sort(out, (a, b) -> {
            int pa = "protagonist".equalsIgnoreCase(a.importance) ? 0 : ("supporting".equalsIgnoreCase(a.importance) ? 1 : 2);
            int pb = "protagonist".equalsIgnoreCase(b.importance) ? 0 : ("supporting".equalsIgnoreCase(b.importance) ? 1 : 2);
            return Integer.compare(pa, pb);
        });
        return out;
    }

    private List<AnalyzedRole> analyzeLocally(String text) {
        List<org.nobody.multitts.cloud.BackgroundRoleAnalyzer.FoundRole> found =
                org.nobody.multitts.cloud.BackgroundRoleAnalyzer.analyzeLocally(text, existingRoles.keySet(), 20);
        List<AnalyzedRole> out = new ArrayList<>();
        for (org.nobody.multitts.cloud.BackgroundRoleAnalyzer.FoundRole fr : found) {
            AnalyzedRole r = new AnalyzedRole();
            r.name = fr.name;
            r.aliases.addAll(fr.aliases);
            r.gender = fr.gender;
            r.age = fr.age;
            r.importance = fr.importance;
            out.add(r);
        }
        return out;
    }

    private void populateSampleLines(List<AnalyzedRole> roles, String sourceText) {
        if (roles == null || roles.isEmpty() || TextUtils.isEmpty(sourceText)) return;
        for (AnalyzedRole r : roles) {
            if (r == null || !TextUtils.isEmpty(r.sampleLine) || TextUtils.isEmpty(r.name)) continue;
            r.sampleLine = extractSampleLineForRole(sourceText, r.name);
        }
    }

    private static String extractSampleLineForRole(String text, String roleName) {
        if (TextUtils.isEmpty(text) || TextUtils.isEmpty(roleName)) return "";
        int pos = 0;
        while ((pos = text.indexOf(roleName, pos)) >= 0) {
            int end = Math.min(text.length(), pos + roleName.length() + 80);
            int q1 = text.indexOf('“', pos);
            int q2 = q1 >= 0 ? text.indexOf('”', q1 + 1) : -1;
            if (q1 >= 0 && q1 < end && q2 > q1 && (q2 - q1) <= 48) {
                String line = text.substring(q1 + 1, q2).trim();
                if (line.length() >= 2) {
                    return line.length() > 24 ? line.substring(0, 24) + "…" : line;
                }
            }
            pos += roleName.length();
        }
        return "";
    }

    private void assignVoicesFromPool(List<AnalyzedRole> roles) {
        String snap = (etPreviewText != null && etPreviewText.getText() != null)
                ? etPreviewText.getText().toString() : "";
        assignVoicesFromPool(roles, snap);
    }

    private void assignVoicesFromPool(List<AnalyzedRole> roles, String sourceText) {
        if (roles.isEmpty()) return;
        populateSampleLines(roles, sourceText);
        if (poolVoices.isEmpty()) {
            CloudThemeHelper.safeRunOnUi(this, () -> {
                if (tvStatus != null) tvStatus.setText("原生声音池为空，请先在「声音池」添加音色或点击「补全模板」");
                org.nobody.multitts.cloud.CloudErrorActionHelper.showAdviceDialog(this, "声音池为空", "原生声音池为空，无法自动分配音色");
            });
            return;
        }
        int strategy = org.nobody.multitts.cloud.BackgroundRoleAnalyzer.getVoicePoolStrategy(this);
        org.nobody.multitts.cloud.BackgroundRoleAnalyzer.setVoicePoolStrategy(this, strategy);
        String bookKey = etBookName != null ? etBookName.getText().toString().trim() : "";
        Map<String, Integer> usageCount = org.nobody.multitts.cloud.BackgroundRoleAnalyzer.loadPerBookUsagePublic(this, bookKey);
        for (String v : existingRoles.values()) {
            if (!TextUtils.isEmpty(v)) usageCount.put(v, usageCount.getOrDefault(v, 0) + 1);
        }
        Set<String> used = new LinkedHashSet<>();
        for (AnalyzedRole r : roles) {
            String ex = findExistingMatch(r);
            if (!TextUtils.isEmpty(ex)) {
                r.existingVoice = ex;
                r.assignedVoice = ex;
                r.selected = false; // Keep user's existing custom role/regex intact by default!
                used.add(ex);
                continue;
            }
            r.existingVoice = "";
            boolean genderKnown = "male".equalsIgnoreCase(r.gender) || "female".equalsIgnoreCase(r.gender);
            String targetGroup = genderKnown ? mapGroup(r.gender, r.age) : null;
            // 已知性别：先匹配同年龄/同性别，再放宽年龄但保留性别优先。
            // 未知性别：不寻找虚构的“中性声音”，直接在所有可用非旁白音色中均衡选择。
            String rTraits = org.nobody.multitts.cloud.VoiceTimbreAnalyzer.extractRoleTraits(
                    (r.name == null ? "" : r.name) + " " + (r.sampleLine == null ? "" : r.sampleLine));
            PoolVoice picked = pickBestVoice(targetGroup, genderKnown ? r.gender : null,
                    strategy, used, usageCount, rTraits);
            if (picked == null && genderKnown) {
                picked = pickBestVoice(null, r.gender, strategy, used, usageCount, rTraits);
                // 仅当没有同性别音色时，才允许使用性别元数据缺失的音色；这不代表“中性声音”。
                if (picked == null) picked = pickBestVoice(null, "unknown", strategy, used, usageCount, rTraits);
            }
            if (picked != null) {
                r.assignedVoice = picked.id;
                used.add(picked.id);
                usageCount.put(picked.id, usageCount.getOrDefault(picked.id, 0) + 1);
            }
        }
        if (!TextUtils.isEmpty(bookKey)) {
            org.nobody.multitts.cloud.BackgroundRoleAnalyzer.savePerBookUsagePublic(this, bookKey, usageCount);
        }
    }

    private PoolVoice pickBestVoice(String targetGroup, String requiredGender, int strategy, Set<String> used, Map<String, Integer> usageCount, String requiredTraits) {
        List<PoolVoice> cands = new ArrayList<>();
        for (PoolVoice pv : poolVoices) {
            if (pv.isNarration) continue;
            if (targetGroup != null) {
                String normTarget = normalizePoolGroupKey(targetGroup);
                String normPvGrp = normalizePoolGroupKey(pv.group);
                String normPvAge = normalizePoolGroupKey(pv.ageGroup);
                boolean grpMatch = normTarget.equals(normPvGrp) || normTarget.equals(normPvAge);
                if (!grpMatch) continue;
            }
            // requiredGender == null/空：人物性别未知，不限制音色性别；
            // requiredGender == "unknown"：已知性别找不到同性音色时的安全兜底，仅匹配未分类音色，绝不跨男女。
            if ("unknown".equalsIgnoreCase(requiredGender)) {
                if (!"unknown".equalsIgnoreCase(pv.gender) && !TextUtils.isEmpty(pv.gender)) continue;
            } else if (!TextUtils.isEmpty(requiredGender)) {
                if (!requiredGender.equalsIgnoreCase(pv.gender)) continue;
            }
            cands.add(pv);
        }
        if (cands.isEmpty()) return null;
        java.util.List<PoolVoice> sorted = new ArrayList<>(cands);
        Collections.sort(sorted, (a, b) -> {
            if (strategy == 1) {
                int network = Boolean.compare(a.isOnline, b.isOnline); // offline first
                if (network != 0) return network;
            } else if (strategy == 2) {
                int network = Boolean.compare(b.isOnline, a.isOnline); // online first
                if (network != 0) return network;
            }
            int ca = usageCount != null ? usageCount.getOrDefault(a.id, 0) : 0;
            int cb = usageCount != null ? usageCount.getOrDefault(b.id, 0) : 0;
            int ta = org.nobody.multitts.cloud.VoiceTimbreAnalyzer.computeTagMatchScore(a.tags, requiredTraits);
            int tb = org.nobody.multitts.cloud.VoiceTimbreAnalyzer.computeTagMatchScore(b.tags, requiredTraits);
            int ea = ca - ta * 2;
            int eb = cb - tb * 2;
            if (ea != eb) return Integer.compare(ea, eb);
            return Integer.compare(ca, cb);
        });
        for (PoolVoice pv : sorted) {
            if (!used.contains(pv.id)) return pv;
        }
        return sorted.get(0);
    }

    private static String inferVoiceGender(String id, String group, int dbGender) {
        return org.nobody.multitts.cloud.BackgroundRoleAnalyzer.inferVoiceGender(id, group, dbGender);
    }

    private static String mapGroup(String gender, String age) {
        boolean fem = "female".equalsIgnoreCase(gender);
        boolean male = "male".equalsIgnoreCase(gender);
        if (!fem && !male) return null;
        if ("child".equalsIgnoreCase(age)) return fem ? "女童" : "男童";
        if ("teen".equalsIgnoreCase(age)) return fem ? "女性少年" : "男性少年";
        if ("elder".equalsIgnoreCase(age)) return fem ? "女性老年" : "男性老年";
        if ("middle".equalsIgnoreCase(age)) return fem ? "女性中年" : "男性中年";
        return fem ? "女性青年" : "男性青年";
    }

    private void renderRoles() {
        listContainer.removeAllViews();
        if (analyzedRoles.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("未识别到明确说话角色，可尝试换一段对话更多的章节文本。");
            empty.setTextColor(CloudThemeHelper.textSecondary(this));
            listContainer.addView(empty);
            return;
        }
        for (final AnalyzedRole r : analyzedRoles) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(6), dp(4), dp(6));

            CheckBox cb = new CheckBox(this);
            cb.setChecked(r.selected);
            cb.setOnCheckedChangeListener((b, c) -> r.selected = c);
            row.addView(cb);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView tvName = new TextView(this);
            String aliasTxt = r.aliases.isEmpty() ? "" : ("（别名: " + TextUtils.join("/", r.aliases) + "）");
            String starBadge = "protagonist".equalsIgnoreCase(r.importance) ? "★ 主角 · " : "";
            tvName.setText(starBadge + r.name + aliasTxt);
            tvName.setTextSize(14f);
            tvName.setTypeface(Typeface.DEFAULT_BOLD);
            tvName.setTextColor(CloudThemeHelper.textPrimary(this));
            info.addView(tvName);

            final TextView tvSub = new TextView(this);
            tvSub.setText(buildRoleSubtitle(r));
            tvSub.setTextSize(11.5f);
            tvSub.setTextColor(CloudThemeHelper.primary(this));
            info.addView(tvSub);

            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView nextBtn = makePillBtn("同性换", v -> {
                if (poolVoices.isEmpty()) {
                    Toast.makeText(this, "原生声音池暂无已启用音色，请先补全模板", Toast.LENGTH_SHORT).show();
                    return;
                }
                cycleSameGroupVoice(r, tvSub);
            });
            LinearLayout.LayoutParams nbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nbLp.rightMargin = dp(4);
            row.addView(nextBtn, nbLp);

            TextView pick = makePillBtn("换音", v -> {
                if (poolVoices.isEmpty()) {
                    Toast.makeText(this, "原生声音池暂无已启用音色，请先在「声音池」勾选音色", Toast.LENGTH_SHORT).show();
                    return;
                }
                showGroupedVoicePickerDialog(r);
            });
            row.addView(pick);
            listContainer.addView(row);
        }
    }


    private static String localizeAgeLabel(String age) {
        if (age == null) return "通用";
        String a = age.trim().toLowerCase(java.util.Locale.ROOT);
        if ("child".equals(a)) return "儿童";
        if ("teen".equals(a)) return "少年";
        if ("young".equals(a)) return "青年";
        if ("middle".equals(a)) return "中年";
        if ("elder".equals(a) || "old".equals(a)) return "老年";
        return age.trim().isEmpty() ? "通用" : age.trim();
    }

    private PoolVoice findPoolVoiceById(String id) {
        if (TextUtils.isEmpty(id) || poolVoices == null) return null;
        for (PoolVoice pv : poolVoices) {
            if (pv != null && id.equals(pv.id)) return pv;
        }
        return null;
    }

    private String buildRoleSubtitle(AnalyzedRole r) {
        String prefix = !TextUtils.isEmpty(r.existingVoice) ? "[保留已有] " : "";
        String gLabel = "female".equals(r.gender) ? "女" : ("male".equals(r.gender) ? "男" : "未知");
        String head = prefix + gLabel + " · " + localizeAgeLabel(r.age);
        if (TextUtils.isEmpty(r.assignedVoice)) {
            return head + " → 未匹配(请先在声音池或引擎启用音色)";
        }
        PoolVoice pv = findPoolVoiceById(r.assignedVoice);
        if (pv != null) {
            String grp = org.nobody.multitts.cloud.CloudBackupManager.normalizePoolGroupKey(pv.group);
            String title = !TextUtils.isEmpty(pv.displayName) ? pv.displayName : pv.id;
            return head + " → [" + grp + "] " + title;
        }
        return head + " → " + r.assignedVoice;
    }

    private void cycleSameGroupVoice(AnalyzedRole r, TextView tvSub) {
        String targetGroup = normalizePoolGroupKey(mapGroup(r.gender, r.age));
        List<PoolVoice> cands = new ArrayList<>();
        for (PoolVoice pv : poolVoices) {
            if (pv == null || pv.isNarration || TextUtils.isEmpty(pv.id)) continue;
            if (!TextUtils.isEmpty(r.gender) && !"unknown".equalsIgnoreCase(r.gender)
                    && !r.gender.equalsIgnoreCase(pv.gender)) continue;
            if (targetGroup.equals(normalizePoolGroupKey(pv.group))) cands.add(pv);
        }
        if (cands.isEmpty()) {
            for (PoolVoice pv : poolVoices) {
                if (pv == null || pv.isNarration || TextUtils.isEmpty(pv.id)) continue;
                if (!TextUtils.isEmpty(r.gender) && !"unknown".equalsIgnoreCase(r.gender)
                        && !r.gender.equalsIgnoreCase(pv.gender)) continue;
                cands.add(pv);
            }
        }
        if (cands.isEmpty()) {
            Toast.makeText(this, "未找到同性别可用音色", Toast.LENGTH_SHORT).show();
            return;
        }
        int curIdx = -1;
        for (int i = 0; i < cands.size(); i++) {
            if (cands.get(i).id.equals(r.assignedVoice)) { curIdx = i; break; }
        }
        PoolVoice next = cands.get((curIdx + 1) % cands.size());
        r.assignedVoice = next.id;
        r.selected = true;
        if (tvSub != null) tvSub.setText(buildRoleSubtitle(r));
        String preview = !TextUtils.isEmpty(r.sampleLine) ? ("（样句：" + r.sampleLine + "）") : "";
        Toast.makeText(this, "已切换为 " + next.displayName + preview, Toast.LENGTH_SHORT).show();
    }

    private static String normalizePoolGroupKey(String raw) {
        return org.nobody.multitts.cloud.CloudBackupManager.normalizePoolGroupKey(raw);
    }

    private void showGroupedVoicePickerDialog(final AnalyzedRole r) {
        final Map<String, List<PoolVoice>> byGroup = new LinkedHashMap<>();
        final java.util.Set<String> seenIds = new java.util.LinkedHashSet<>();
        final List<PoolVoice> uniqueVoices = new ArrayList<>();
        for (PoolVoice pv : poolVoices) {
            if (pv == null || TextUtils.isEmpty(pv.id)) continue;
            String grp = normalizePoolGroupKey(pv.group);
            // 同分组内按音色 id 去重，避免导入与补全重复显示
            if (!seenIds.add(grp + "|" + pv.id)) continue;
            uniqueVoices.add(pv);
            List<PoolVoice> list = byGroup.get(grp);
            if (list == null) {
                list = new ArrayList<>();
                byGroup.put(grp, list);
            }
            list.add(pv);
        }

        final List<String> groupKeys = new ArrayList<>();
        groupKeys.add("全部");
        groupKeys.addAll(byGroup.keySet());

        String defaultGroup = normalizePoolGroupKey(mapGroup(r.gender, r.age));
        String matchedGroup = "全部";
        if (byGroup.containsKey(defaultGroup)) {
            matchedGroup = defaultGroup;
        } else {
            for (String gk : byGroup.keySet()) {
                if (gk != null && gk.contains(defaultGroup)) {
                    matchedGroup = gk;
                    break;
                }
            }
        }
        final String[] selectedGroup = new String[]{matchedGroup};

        LinearLayout outer = CloudThemeHelper.createDialogShell(
                this, "为「" + r.name + "」选择音色（共 " + uniqueVoices.size() + " 个）", null);

        final EditText etSearch = new EditText(this);
        etSearch.setHint("搜索音色名称或分组...");
        etSearch.setSingleLine(true);
        etSearch.setTextSize(13.5f);
        etSearch.setTextColor(CloudThemeHelper.textPrimary(this));
        etSearch.setHintTextColor(CloudThemeHelper.textSecondary(this));
        etSearch.setPadding(CloudThemeHelper.dp(this, 10), CloudThemeHelper.dp(this, 8),
                CloudThemeHelper.dp(this, 10), CloudThemeHelper.dp(this, 8));
        outer.addView(etSearch);

        // 单行横向滚动分组标签，避免 5 行标签挤掉下面音色列表
        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        final LinearLayout groupBar = new LinearLayout(this);
        groupBar.setOrientation(LinearLayout.HORIZONTAL);
        hsv.addView(groupBar);
        LinearLayout.LayoutParams gbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gbLp.topMargin = CloudThemeHelper.dp(this, 6);
        gbLp.bottomMargin = CloudThemeHelper.dp(this, 6);
        outer.addView(hsv, gbLp);

        // 使用 ScrollView + 显式样式行替代 simple_list_item_1 ListView，彻底避免 HyperOS/深浅主题下白字或高度塌陷
        android.widget.ScrollView listScroll = new android.widget.ScrollView(this);
        final LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(listContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        outer.addView(listScroll, lsLp);

        Button btnClose = CloudThemeHelper.createPillButton(this, "关闭", false);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.topMargin = CloudThemeHelper.dp(this, 8);
        outer.addView(btnClose, closeLp);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(this, outer);
        android.view.Window win = dialog.getWindow();
        if (win != null) {
            int w = (int) (getResources().getDisplayMetrics().widthPixels * 0.94f);
            int h = (int) (getResources().getDisplayMetrics().heightPixels * 0.78f);
            win.setLayout(w, h);
        }

        final Runnable refreshList = new Runnable() {
            @Override
            public void run() {
                String q = etSearch.getText() != null
                        ? etSearch.getText().toString().trim().toLowerCase(java.util.Locale.ROOT) : "";

                // 刷新分组 chip
                groupBar.removeAllViews();
                for (int idx = 0; idx < groupKeys.size(); idx++) {
                    final String gk = groupKeys.get(idx);
                    int cnt = "全部".equals(gk) ? uniqueVoices.size() : byGroup.get(gk).size();
                    boolean active = gk.equals(selectedGroup[0]) && q.isEmpty();
                    Button chip = CloudThemeHelper.createPillButton(
                            AiRoleAnalyzerActivity.this, gk + " (" + cnt + ")", active);
                    chip.setTextSize(12f);
                    chip.setSingleLine(true);
                    chip.setPadding(CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 10),
                            CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 6),
                            CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 10),
                            CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 6));
                    LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (idx < groupKeys.size() - 1) cLp.rightMargin = CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 6);
                    chip.setOnClickListener(cv -> {
                        selectedGroup[0] = gk;
                        if (!TextUtils.isEmpty(etSearch.getText())) {
                            etSearch.setText("");
                        } else {
                            this.run();
                        }
                    });
                    groupBar.addView(chip, cLp);
                }

                // 刷新音色列表行
                listContainer.removeAllViews();
                List<PoolVoice> base = (!q.isEmpty() || "全部".equals(selectedGroup[0]))
                        ? uniqueVoices
                        : byGroup.getOrDefault(selectedGroup[0], uniqueVoices);
                int shown = 0;
                for (final PoolVoice pv : base) {
                    String dn = !TextUtils.isEmpty(pv.displayName) ? pv.displayName : pv.id;
                    String grp = normalizePoolGroupKey(pv.group);
                    if (!q.isEmpty()) {
                        if (!dn.toLowerCase(java.util.Locale.ROOT).contains(q)
                                && !grp.toLowerCase(java.util.Locale.ROOT).contains(q)
                                && !pv.id.toLowerCase(java.util.Locale.ROOT).contains(q)) {
                            continue;
                        }
                    }
                    shown++;
                    boolean isCurrent = pv.id.equals(r.assignedVoice);
                    LinearLayout row = new LinearLayout(AiRoleAnalyzerActivity.this);
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setPadding(CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 10),
                            CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 10),
                            CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 10),
                            CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 10));
                    row.setClickable(true);
                    row.setFocusable(true);

                    TextView tvTitle = new TextView(AiRoleAnalyzerActivity.this);
                    tvTitle.setText((isCurrent ? "✓ " : "") + dn);
                    tvTitle.setTextSize(14f);
                    tvTitle.setTextColor(isCurrent
                            ? CloudThemeHelper.primary(AiRoleAnalyzerActivity.this)
                            : CloudThemeHelper.textPrimary(AiRoleAnalyzerActivity.this));
                    row.addView(tvTitle);

                    TextView tvSub = new TextView(AiRoleAnalyzerActivity.this);
                    tvSub.setText("[" + grp + "] " + pv.id);
                    tvSub.setTextSize(11.5f);
                    tvSub.setTextColor(CloudThemeHelper.textSecondary(AiRoleAnalyzerActivity.this));
                    row.addView(tvSub);

                    row.setOnClickListener(rv -> {
                        r.assignedVoice = pv.id;
                        r.selected = true;
                        renderRoles();
                        CloudThemeHelper.safeDismissDialog(dialog);
                    });
                    listContainer.addView(row, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                    View div = new View(AiRoleAnalyzerActivity.this);
                    div.setBackgroundColor(CloudThemeHelper.divider(AiRoleAnalyzerActivity.this));
                    listContainer.addView(div, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 1));
                }

                if (shown == 0) {
                    TextView empty = new TextView(AiRoleAnalyzerActivity.this);
                    empty.setText("没有匹配的音色，请换个关键字或分组");
                    empty.setTextSize(13f);
                    empty.setTextColor(CloudThemeHelper.textSecondary(AiRoleAnalyzerActivity.this));
                    empty.setPadding(CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 12),
                            CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 24),
                            CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 12),
                            CloudThemeHelper.dp(AiRoleAnalyzerActivity.this, 24));
                    listContainer.addView(empty);
                }
            }
        };

        etSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) { refreshList.run(); }
        });
        btnClose.setOnClickListener(cv -> CloudThemeHelper.safeDismissDialog(dialog));
        refreshList.run();
        CloudThemeHelper.safeShowDialog(this, dialog);
    }

    private File findAppDbFile() {
        String[] names = databaseList();
        if (names == null) return null;
        for (String n : names) {
            if (n != null && !n.endsWith("-wal") && !n.endsWith("-shm") && !n.endsWith("-journal")) {
                File f = getDatabasePath(n);
                if (f != null && f.exists()) {
                    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
                         Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
                        while (c.moveToNext()) {
                            String tbl = c.getString(0);
                            if (tableHasColumns(db, tbl, "person", "voice")) return f;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static boolean tableHasColumns(SQLiteDatabase db, String table, String... cols) {
        Set<String> set = new LinkedHashSet<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(`" + table + "`)", null)) {
            int idx = c.getColumnIndex("name");
            while (c.moveToNext()) {
                if (idx >= 0) set.add(c.getString(idx));
            }
        } catch (Throwable ignored) {}
        for (String col : cols) {
            if (!set.contains(col)) return false;
        }
        return true;
    }

    private static String findTableWithColumns(SQLiteDatabase db, String... cols) {
        try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
            while (c.moveToNext()) {
                String tbl = c.getString(0);
                if (tableHasColumns(db, tbl, cols)) return tbl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void loadVoicePoolFromDb() {
        poolVoices.clear();
        File dbFile = findAppDbFile();
        Map<String, Boolean> spkOnline = new HashMap<>();
        Map<String, String> spkNames = new HashMap<>();
        Map<String, String> spkGenders = new HashMap<>();
        Map<String, Integer> spkDbGender = new HashMap<>();
        String spkTbl = null;
        if (dbFile != null) {
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY)) {
                spkTbl = findTableWithColumns(db, "id", "name", "type");
                if (spkTbl == null) spkTbl = findTableWithColumns(db, "name", "type", "group");
                if (spkTbl != null) {
                    try (Cursor cs = db.rawQuery("SELECT `id`, `name`, `type`, `group`, `gender` FROM `" + spkTbl + "`", null)) {
                        while (cs.moveToNext()) {
                            String sid = cs.getString(0);
                            String sname = cs.getString(1);
                            String sgrp = cs.getString(3);
                            int sg = cs.getInt(4);
                            if (!TextUtils.isEmpty(sid)) {
                                spkOnline.put(sid, cs.getInt(2) != 0);
                                if (!TextUtils.isEmpty(sname)) spkNames.put(sid, sname);
                                spkDbGender.put(sid, sg);
                                spkGenders.put(sid, inferVoiceGender(!TextUtils.isEmpty(sname) ? sname : sid, sgrp, sg));
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }

        // 1. 优先读取宿主内存中的官版声音池（O6.j.f / O6.j.g），与声音池界面显示数量完全一致
        java.util.Set<String> seenIds = new java.util.HashSet<>();
        try {
            Class<?> ojCls = Class.forName("O6.j");
            java.util.List<Map<?, ?>> mapsToRead = new ArrayList<>();
            // Match background/template precedence: native active map g, then secondary map f.
            try {
                Object gObj = ojCls.getField("g").get(null);
                if (gObj instanceof Map && !((Map<?, ?>) gObj).isEmpty()) mapsToRead.add((Map<?, ?>) gObj);
            } catch (Throwable ignored) {}
            try {
                Object fObj = ojCls.getField("f").get(null);
                if (fObj instanceof Map && !((Map<?, ?>) fObj).isEmpty()) mapsToRead.add((Map<?, ?>) fObj);
            } catch (Throwable ignored) {}
            for (Map<?, ?> mapObj : mapsToRead) {
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) mapObj).entrySet()) {
                    Object listObj = entry.getValue();
                    if (!(listObj instanceof List)) continue;
                    String mapGroup = entry.getKey() != null ? String.valueOf(entry.getKey()) : "";
                    for (Object vi : (List<?>) listObj) {
                        if (vi == null) continue;
                        Class<?> viCls = vi.getClass();
                        boolean act;
                        try { act = viCls.getField("activate").getBoolean(vi); }
                        catch (Throwable ignored) { continue; }
                        if (!act) continue;
                        String val = null;
                        try { val = (String) viCls.getField("value").get(vi); } catch (Throwable ignored) {}
                        String vName = null;
                        try { vName = (String) viCls.getField("name").get(vi); } catch (Throwable ignored) {}
                        String vGrp = mapGroup;
                        try {
                            String gField = (String) viCls.getField("group").get(vi);
                            if (!TextUtils.isEmpty(gField)) vGrp = gField;
                        } catch (Throwable ignored) {}
                        if (TextUtils.isEmpty(val) || !seenIds.add(normalizePoolGroupKey(vGrp) + "|" + val)) continue;
                        PoolVoice pv = new PoolVoice();
                        pv.id = val;
                        pv.displayName = !TextUtils.isEmpty(vName) ? vName : (spkNames.containsKey(val) ? spkNames.get(val) : val);
                        pv.group = !TextUtils.isEmpty(vGrp) ? vGrp : "";
                        int dbg = spkDbGender.containsKey(val) ? spkDbGender.get(val) : 0;
                        pv.gender = spkGenders.containsKey(val) ? spkGenders.get(val) : inferVoiceGender(pv.displayName, pv.group, dbg);
                        pv.ageGroup = org.nobody.multitts.cloud.BackgroundRoleAnalyzer.inferAgeGroupLabel(pv.displayName, pv.group, pv.gender);
                        pv.isNarration = org.nobody.multitts.cloud.BackgroundRoleAnalyzer.isNarrationVoice(pv.displayName + " " + val, pv.group);
                        Boolean on = spkOnline.get(val);
                        pv.isOnline = on != null ? on : (val.startsWith("cloud_") || val.startsWith("edgetts_") || val.startsWith("xfpeiyin_") || val.startsWith("bytedance_"));
                        org.nobody.multitts.cloud.VoiceMetaStore.Meta _mm = org.nobody.multitts.cloud.VoiceMetaStore.getManualOverride(this, pv.id);
                        if (_mm != null) {
                            if (!TextUtils.isEmpty(_mm.gender)) pv.gender = _mm.gender;
                            String _mAge = org.nobody.multitts.cloud.VoiceMetaStore.ageGroupKeyToLabel(_mm.ageGroup, pv.gender);
                            if (!TextUtils.isEmpty(_mAge)) pv.ageGroup = _mAge;
                        }
                        pv.tags = org.nobody.multitts.cloud.VoiceMetaStore.getCachedTags(this, pv.id);
                        if (TextUtils.isEmpty(pv.tags)) {
                            pv.tags = org.nobody.multitts.cloud.VoiceTimbreAnalyzer.extractKeywordTags(pv.displayName, pv.group, pv.id);
                        }
                        poolVoices.add(pv);
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 2. 若内存声音池尚未加载，直接读取数据库 VoiceItem 表（value/name/group/activate）
        if (poolVoices.isEmpty() && dbFile != null) {
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY)) {
                String viTbl = findTableWithColumns(db, "value", "group", "activate");
                String idCol = "value";
                String actCol = "activate";
                if (viTbl == null) {
                    viTbl = findTableWithColumns(db, "id", "group", "activate");
                    idCol = "id";
                }
                if (viTbl == null) {
                    viTbl = findTableWithColumns(db, "value", "group", "enable");
                    idCol = "value";
                    actCol = "enable";
                }
                if (viTbl == null) {
                    viTbl = findTableWithColumns(db, "id", "group", "enable");
                    idCol = "id";
                    actCol = "enable";
                }
                if (viTbl != null) {
                    boolean hasNameCol = findTableWithColumns(db, idCol, "name", "group") != null;
                    String sql = hasNameCol
                            ? ("SELECT `" + idCol + "`, `group`, `name` FROM `" + viTbl + "` WHERE `" + actCol + "` = 1")
                            : ("SELECT `" + idCol + "`, `group` FROM `" + viTbl + "` WHERE `" + actCol + "` = 1");
                    try (Cursor c = db.rawQuery(sql, null)) {
                        while (c.moveToNext()) {
                            String rawId = c.getString(0);
                            String grp = c.getString(1);
                            String dbName = (hasNameCol && c.getColumnCount() > 2) ? c.getString(2) : null;
                            if (TextUtils.isEmpty(rawId)) continue;
                            String val = rawId;
                            if ("id".equals(idCol) && !TextUtils.isEmpty(grp) && val.startsWith(grp + "+")) {
                                val = val.substring(grp.length() + 1);
                            }
                            if (!seenIds.add(val)) continue;
                            PoolVoice pv = new PoolVoice();
                            pv.id = val;
                            pv.displayName = !TextUtils.isEmpty(dbName) ? dbName : (spkNames.containsKey(val) ? spkNames.get(val) : val);
                            pv.group = grp != null ? grp : "";
                            pv.gender = spkGenders.containsKey(val)
                                    ? spkGenders.get(val)
                                    : inferVoiceGender(pv.displayName, pv.group, 0);
                            Boolean on = spkOnline.get(val);
                            pv.isOnline = on != null && on;
                            org.nobody.multitts.cloud.VoiceMetaStore.Meta _mm = org.nobody.multitts.cloud.VoiceMetaStore.getManualOverride(this, pv.id);
                        if (_mm != null) {
                            if (!TextUtils.isEmpty(_mm.gender)) pv.gender = _mm.gender;
                            String _mAge = org.nobody.multitts.cloud.VoiceMetaStore.ageGroupKeyToLabel(_mm.ageGroup, pv.gender);
                            if (!TextUtils.isEmpty(_mAge)) pv.ageGroup = _mAge;
                        }
                        pv.tags = org.nobody.multitts.cloud.VoiceMetaStore.getCachedTags(this, pv.id);
                        if (TextUtils.isEmpty(pv.tags)) {
                            pv.tags = org.nobody.multitts.cloud.VoiceTimbreAnalyzer.extractKeywordTags(pv.displayName, pv.group, pv.id);
                        }
                        poolVoices.add(pv);
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }

        // 3. 仅当宿主的内存与数据库声音池都为空时，才回退到 voice_pool.yaml 或全部 Speaker
        if (poolVoices.isEmpty()) {
            java.util.List<org.nobody.multitts.cloud.BackgroundRoleAnalyzer.YamlVoiceItem> yamlPool =
                    org.nobody.multitts.cloud.BackgroundRoleAnalyzer.parseVoicePoolYaml(this);
            for (org.nobody.multitts.cloud.BackgroundRoleAnalyzer.YamlVoiceItem yi : yamlPool) {
                if (TextUtils.isEmpty(yi.id) || !seenIds.add(yi.id)) continue;
                PoolVoice pv = new PoolVoice();
                pv.id = yi.id;
                pv.displayName = !TextUtils.isEmpty(yi.name) ? yi.name : yi.id;
                int dbg = spkDbGender.containsKey(yi.id) ? spkDbGender.get(yi.id) : 0;
                pv.gender = inferVoiceGender(pv.displayName, yi.group, dbg);
                pv.group = !TextUtils.isEmpty(yi.group) ? yi.group
                        : org.nobody.multitts.cloud.BackgroundRoleAnalyzer.inferAgeGroupLabel(pv.displayName, "", pv.gender);
                Boolean on = spkOnline.get(pv.id);
                pv.isOnline = on != null ? on : (pv.id.startsWith("cloud_") || pv.id.startsWith("edgetts_") || pv.id.startsWith("xfpeiyin_") || pv.id.startsWith("bytedance_"));
                org.nobody.multitts.cloud.VoiceMetaStore.Meta _mm = org.nobody.multitts.cloud.VoiceMetaStore.getManualOverride(this, pv.id);
                        if (_mm != null) {
                            if (!TextUtils.isEmpty(_mm.gender)) pv.gender = _mm.gender;
                            String _mAge = org.nobody.multitts.cloud.VoiceMetaStore.ageGroupKeyToLabel(_mm.ageGroup, pv.gender);
                            if (!TextUtils.isEmpty(_mAge)) pv.ageGroup = _mAge;
                        }
                        pv.tags = org.nobody.multitts.cloud.VoiceMetaStore.getCachedTags(this, pv.id);
                        if (TextUtils.isEmpty(pv.tags)) {
                            pv.tags = org.nobody.multitts.cloud.VoiceTimbreAnalyzer.extractKeywordTags(pv.displayName, pv.group, pv.id);
                        }
                        poolVoices.add(pv);
            }
        }

        // Speaker is metadata only. It does not prove that a voice is enabled in the active pool.
        // If both the host pool and active VoiceItem/YAML sources are unavailable, fail closed.
    }
    private static String extractBookTitleFromName(String rawName) {
        if (TextUtils.isEmpty(rawName)) return "";
        String s = rawName;
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < s.length()) s = s.substring(slash + 1);
        int colon = s.lastIndexOf(':');
        if (colon >= 0 && colon + 1 < s.length()) s = s.substring(colon + 1);
        Matcher m = Pattern.compile("《([^》]+)》").matcher(s);
        if (m.find()) {
            String t = m.group(1);
            if (!TextUtils.isEmpty(t)) return t.replace("+", "").trim();
        }
        int dot = s.lastIndexOf('.');
        if (dot > 0) s = s.substring(0, dot);
        return s.replace("+", "").trim();
    }

    private static String extractBookTitleFromTextHeader(String text) {
        if (TextUtils.isEmpty(text)) return "";
        int limit = Math.min(text.length(), 1500);
        String sub = text.substring(0, limit);
        Matcher m = Pattern.compile("(?m)^\\s*书名[:：]\\s*(.+)$").matcher(sub);
        if (m.find()) {
            String clean = AudioPostProcessCallback.cleanBookName(m.group(1));
            if (!TextUtils.isEmpty(clean)) return clean;
        }
        int headLimit = Math.min(sub.length(), 200);
        Matcher m2 = Pattern.compile("^\\s*《([^》]{1,30})》").matcher(sub.substring(0, headLimit));
        if (m2.find()) {
            String clean = AudioPostProcessCallback.cleanBookName(m2.group(1));
            if (!TextUtils.isEmpty(clean)) return clean;
        }
        return "";
    }

    private void showQuickBookPicker() {
        java.util.Map<String, Integer> bookCounts = AudioPostProcessCallback.listKnownBookCounts(this);
        LinearLayout outer = CloudThemeHelper.createDialogShell(this, "选择归属书名", null);
        LinearLayout card = CloudThemeHelper.createCard(this);
        final Dialog d = CloudThemeHelper.createMd3Dialog(this, outer);

        Button btnGen = CloudThemeHelper.createPillButton(this, "清空书名（写入「通用」）", false);
        btnGen.setOnClickListener(v -> {
            currentBookName = "";
            if (etBookName != null) etBookName.setText("");
            loadExistingRolesFromDb();
            refreshStatus();
            CloudThemeHelper.safeDismissDialog(d);
        });
        card.addView(btnGen);

        for (Map.Entry<String, Integer> e : bookCounts.entrySet()) {
            final String b = e.getKey();
            int cnt = e.getValue() != null ? e.getValue() : 0;
            Button btnB = CloudThemeHelper.createPillButton(this, "《" + b + "》 (" + cnt + " 个角色)", false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            btnB.setOnClickListener(v -> {
                currentBookName = AudioPostProcessCallback.cleanBookName(b);
                if (etBookName != null) etBookName.setText(currentBookName);
                loadExistingRolesFromDb();
                refreshStatus();
                CloudThemeHelper.safeDismissDialog(d);
            });
            card.addView(btnB, lp);
        }
        outer.addView(card);
        CloudThemeHelper.safeShowDialog(this, d);
    }

    private String resolveBookPrefix() {
        if (etBookName != null && etBookName.getText() != null) {
            String typed = AudioPostProcessCallback.cleanBookName(etBookName.getText().toString());
            if (!TextUtils.isEmpty(typed)) return typed;
        }
        String text = etPreviewText != null ? etPreviewText.getText().toString() : "";
        String fromText = extractBookTitleFromTextHeader(text);
        if (!TextUtils.isEmpty(fromText)) return fromText;
        if (!TextUtils.isEmpty(currentBookName)) {
            String clean = AudioPostProcessCallback.cleanBookName(currentBookName);
            if (!TextUtils.isEmpty(clean)) return clean;
        }
        return "通用";
    }

    private void loadExistingRolesFromDb() {
        existingRoles.clear();
        existingRoleCount = 0;
        String curBook = AudioPostProcessCallback.cleanBookName(resolveBookPrefix());
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    String v = (String) vpCls.getField("voice").get(item);
                    if (!TextUtils.isEmpty(p) && !TextUtils.isEmpty(v)) {
                        String itemBook = AudioPostProcessCallback.extractBookNameFromPersonKey(p);
                        if (!itemBook.isEmpty() && !itemBook.equals(curBook)) {
                            continue;
                        }
                        existingRoleCount++;
                        existingRoles.put(p, v);
                        int plus = p.indexOf('+');
                        if (plus >= 0 && plus + 1 < p.length()) {
                            String pureName = p.substring(plus + 1);
                            if (!existingRoles.containsKey(pureName)) {
                                existingRoles.put(pureName, v);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private String findExistingMatch(AnalyzedRole r) {
        String rawBook = resolveBookPrefix();
        String bookPrefix = "通用".equals(rawBook) ? "通用" : AudioPostProcessCallback.formatBookGroupPrefix(rawBook);
        String prefixed = bookPrefix + "+" + r.name;
        if (existingRoles.containsKey(prefixed)) return existingRoles.get(prefixed);
        if (existingRoles.containsKey(r.name)) return existingRoles.get(r.name);
        for (String al : r.aliases) {
            String pAl = bookPrefix + "+" + al;
            if (existingRoles.containsKey(pAl)) return existingRoles.get(pAl);
            if (existingRoles.containsKey(al)) return existingRoles.get(al);
        }
        // Check if user wrote a custom regex in RoleActivity that already matches r.name
        for (Map.Entry<String, String> e : existingRoles.entrySet()) {
            String k = e.getKey();
            if (k == null) continue;
            int plus = k.indexOf('+');
            String kName = (plus >= 0 && plus + 1 < k.length()) ? k.substring(plus + 1) : k;
            if (kName.contains("*") || kName.contains("|") || kName.contains("[") || kName.contains("(")) {
                try {
                    if (Pattern.compile(kName).matcher(r.name).matches()) return e.getValue();
                } catch (Throwable ignored) {}
            }
        }
        return "";
    }

    private void applyToDatabase() {
        if (analyzedRoles.isEmpty()) {
            Toast.makeText(this, "请先运行分析", Toast.LENGTH_SHORT).show();
            return;
        }
        final String resolvedPrefix = resolveBookPrefix();
        final String curActiveBook = AudioPostProcessCallback.getActiveBookName(this);
        if ("通用".equals(resolvedPrefix) && !TextUtils.isEmpty(curActiveBook)) {
            LinearLayout outer = CloudThemeHelper.createDialogShell(this, "请确认归属书名", null);
            LinearLayout card = CloudThemeHelper.createCard(this);
            TextView tvMsg = new TextView(this);
            tvMsg.setText("当前未填写归属书名，但正在听《" + curActiveBook + "》。\n为防止写错书目，请选择本次导入角色的归属：");
            tvMsg.setTextSize(13.5f);
            tvMsg.setTextColor(CloudThemeHelper.textPrimary(this));
            card.addView(tvMsg);
            outer.addView(card);

            Button bBook = CloudThemeHelper.createPillButton(this, "写入《" + curActiveBook + "》", true);
            Button bGen = CloudThemeHelper.createPillButton(this, "写入「未分组 / 通用」", false);
            Button bCancel = CloudThemeHelper.createPillButton(this, "返回填写书名", false);
            LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp1.topMargin = dp(6);
            outer.addView(bBook, lp1);
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp2.topMargin = dp(6);
            outer.addView(bGen, lp2);
            LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp3.topMargin = dp(6);
            outer.addView(bCancel, lp3);

            final Dialog d = CloudThemeHelper.createMd3Dialog(this, outer);
            bBook.setOnClickListener(v -> {
                CloudThemeHelper.safeDismissDialog(d);
                if (etBookName != null) etBookName.setText(curActiveBook);
                applyToDatabaseWithPrefix(curActiveBook);
            });
            bGen.setOnClickListener(v -> {
                CloudThemeHelper.safeDismissDialog(d);
                applyToDatabaseWithPrefix("通用");
            });
            bCancel.setOnClickListener(v -> {
                CloudThemeHelper.safeDismissDialog(d);
                if (etBookName != null) etBookName.requestFocus();
            });
            CloudThemeHelper.safeShowDialog(this, d);
            return;
        }
        applyToDatabaseWithPrefix(resolvedPrefix);
    }

    private void applyToDatabaseWithPrefix(final String bookPrefix) {
        tvStatus.setText("正在写入原生声音池分配表（" + bookPrefix + "）...");
        final List<AnalyzedRole> snapshot = new ArrayList<>(analyzedRoles);
        SynthesisLimiter.runBackground(() -> {
            int saved = 0;
            try {
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                java.lang.reflect.Constructor<?> ctor = vpCls.getConstructor(String.class, String.class);
                java.lang.reflect.Method addMethod = vpCls.getMethod("add", vpCls);

                HostBridge.ensureRoleCacheCapacity(this, 500);
                String cleanBook = AudioPostProcessCallback.cleanBookName(bookPrefix);
                boolean groupByBook = AudioPostProcessCallback.isGroupByBookEnabled(this) && !TextUtils.isEmpty(cleanBook);
                if (!TextUtils.isEmpty(cleanBook)) {
                    AudioPostProcessCallback.setActiveBookName(this, cleanBook);
                }
                Map<String, String> existingKeyByPure = new LinkedHashMap<>();
                Map<String, String> existingVoiceByKey = new LinkedHashMap<>();
                boolean usedProtF = false;
                boolean usedProtM = false;
                try {
                    Object res = vpCls.getMethod("load").invoke(null);
                    if (res instanceof List) {
                        for (Object item : (List<?>) res) {
                            if (item == null) continue;
                            String p = (String) vpCls.getField("person").get(item);
                            String v = (String) vpCls.getField("voice").get(item);
                            if (TextUtils.isEmpty(p) || TextUtils.isEmpty(v)) continue;
                            String itemBook = AudioPostProcessCallback.extractBookNameFromPersonKey(p);
                            if (groupByBook) {
                                if (!itemBook.equals(cleanBook) && !itemBook.isEmpty()) continue;
                            } else {
                                if (!itemBook.isEmpty()) continue;
                            }
                            existingVoiceByKey.put(p, v);
                            if (p.contains("女性主角") || p.contains("女主角")) usedProtF = true;
                            if (p.contains("男性主角") || p.contains("男主角")) usedProtM = true;
                            int plus = p.indexOf('+');
                            String pure = (plus >= 0 && plus + 1 < p.length()) ? p.substring(plus + 1).trim() : p.trim();
                            if (!TextUtils.isEmpty(pure)) {
                                if (groupByBook && itemBook.equals(cleanBook)) {
                                    existingKeyByPure.put(pure, p);
                                } else {
                                    existingKeyByPure.putIfAbsent(pure, p);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}

                String cacheErr = "";
                for (AnalyzedRole r : snapshot) {
                    if (!r.selected || TextUtils.isEmpty(r.name) || TextUtils.isEmpty(r.assignedVoice)) continue;
                    String pureName = r.name.trim();
                    int plusSelf = pureName.indexOf('+');
                    if (plusSelf >= 0 && plusSelf + 1 < pureName.length()) {
                        pureName = pureName.substring(plusSelf + 1).trim();
                    }
                    String mainFromAlias = DialogueContextTracker.resolveAliasToMainRole(this, cleanBook, pureName);
                    if (!TextUtils.isEmpty(mainFromAlias) && !mainFromAlias.equals(pureName)
                            && existingKeyByPure.containsKey(mainFromAlias)) {
                        DialogueContextTracker.recordRoleAliases(this, cleanBook, mainFromAlias, java.util.Collections.singletonList(pureName));
                        continue;
                    }

                    String existingKey = existingKeyByPure.get(pureName);
                    String key;
                    if (!TextUtils.isEmpty(existingKey)) {
                        String oldVoice = existingVoiceByKey.get(existingKey);
                        if (r.assignedVoice.equals(oldVoice)) {
                            DialogueContextTracker.recordRoleAliases(this, cleanBook, pureName, r.aliases);
                            continue;
                        }
                        key = existingKey;
                    } else {
                        String rolePrefix = groupByBook
                                ? AudioPostProcessCallback.formatBookGroupPrefix(cleanBook)
                                : org.nobody.multitts.cloud.BackgroundRoleAnalyzer.resolveLockedRolePrefix(r.gender);
                        if (!groupByBook && "protagonist".equalsIgnoreCase(r.importance)) {
                            if ("female".equalsIgnoreCase(r.gender) && !usedProtF) {
                                rolePrefix = "女性主角";
                                usedProtF = true;
                            } else if ("male".equalsIgnoreCase(r.gender) && !usedProtM) {
                                rolePrefix = "男性主角";
                                usedProtM = true;
                            }
                        }
                        key = r.name.contains("+") ? r.name : (rolePrefix + "+" + pureName);
                    }
                    addMethod.invoke(null, ctor.newInstance(key, r.assignedVoice));
                    HostBridge.putRoleMemoryCache(key, r.assignedVoice);
                    existingKeyByPure.put(pureName, key);
                    existingVoiceByKey.put(key, r.assignedVoice);
                    boolean isProt = "protagonist".equalsIgnoreCase(r.importance);
                    DialogueContextTracker.recordRoleAbstractLabel(this, key,
                            DialogueContextTracker.formatAbstractRoleLabel(r.gender, r.age, isProt));
                    DialogueContextTracker.recordRoleAliases(this, cleanBook, pureName, r.aliases);
                    saved++;
                }
                DialogueContextTracker.invalidateVoicePairCache();
                final int finalSaved = saved;
                final String finalCacheErr = cacheErr;
                CloudThemeHelper.safeRunOnUi(this, () -> {
                    loadExistingRolesFromDb();
                    String msg = "已写入 " + finalSaved + " 条到「声音池 → 分配表」（" + bookPrefix + "）";
                    if (!finalCacheErr.isEmpty()) msg += " · 缓存异常: " + finalCacheErr;
                    tvStatus.setText(msg);
                    Toast.makeText(this, "已成功写入 " + finalSaved + " 条映射（可在「声音池 → 分配表」查看）", Toast.LENGTH_LONG).show();
                });
            } catch (Throwable e) {
                CloudThemeHelper.safeRunOnUi(this, () -> CloudThemeHelper.safeToast(this, "写入失败: " + e.getMessage(), Toast.LENGTH_LONG));
            }
        });
    }

    private static void insertOrReplacePair(SQLiteDatabase db, String tbl, String person, String voice) {
        ContentValues cv = new ContentValues();
        cv.put("person", person);
        cv.put("voice", voice);
        db.insertWithOnConflict(tbl, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(CloudThemeHelper.card(this));
        bg.setStroke(dp(1), CloudThemeHelper.divider(this));
        card.setBackground(bg);
        card.setElevation(dp(3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView makeSectionTitle(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(14.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(CloudThemeHelper.primary(this));
        tv.setPadding(0, 0, 0, dp(4));
        return tv;
    }

    private TextView makeActionBtn(String t, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(18f);
        tv.setTextColor(CloudThemeHelper.onTopBar(this));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(CloudThemeHelper.topBarActionBg(this));
        bg.setStroke(dp(1), CloudThemeHelper.divider(this));
        tv.setBackground(bg);
        tv.setElevation(dp(2));
        tv.setOnClickListener(l);
        return tv;
    }

    private TextView makePillBtn(String t, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(CloudThemeHelper.onPrimaryContainer(this));
        tv.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(CloudThemeHelper.primaryContainer(this));
        tv.setBackground(bg);
        tv.setOnClickListener(l);
        return tv;
    }

    private Button makePrimaryButton(String t, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextColor(0xFFFFFFFF);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(CloudThemeHelper.primary(this));
        b.setBackground(bg);
        b.setOnClickListener(l);
        return b;
    }

    private Button makeTonalButton(String t, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextColor(CloudThemeHelper.onPrimaryContainer(this));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(CloudThemeHelper.primaryContainer(this));
        b.setBackground(bg);
        b.setOnClickListener(l);
        return b;
    }

    /** 粘贴补人名：从剪贴板读一串名字，直接补进当前这本书的分配表。 */
    private void pasteRoleNames() {
        String clip = "";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                    && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                clip = cs == null ? "" : cs.toString();
            }
        } catch (Throwable ignored) {
        }
        CloudThemeHelper.showInput(this, "粘贴补人名", "可直接粘贴 AI 人物介绍（如「- 陆阳：本作男主……」「主要配角」下多行），也可一行一个或写：李丽质 女、秦寿 男主；会自动提取人名、跳过标题/描述",
                "人名或人物介绍", clip, 8, "补进本书", text -> {
                    String book = etBookName.getText() == null ? "" : etBookName.getText().toString().trim();
                    if (TextUtils.isEmpty(book)) book = currentBookName;
                    ClipboardRoleImporter.Result r = ClipboardRoleImporter.importNames(this, book, text == null ? "" : text);
                    Toast.makeText(this, r.message, Toast.LENGTH_LONG).show();
                    if (r.added > 0) {
                        BookHealthChecker.Report rep = BookHealthChecker.check(book, null);
                        if (rep.voiceClashes > 0 || rep.aliasConflicts > 0 || rep.badNames > 0) {
                            Toast.makeText(this, "体检：" + rep.summary(), Toast.LENGTH_LONG).show();
                        }
                    }
                }, null);
    }
}