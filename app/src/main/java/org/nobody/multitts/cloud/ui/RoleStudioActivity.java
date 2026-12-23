package org.nobody.multitts.cloud.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.nobody.multitts.cloud.AiConfigHelper;
import org.nobody.multitts.cloud.AnchorCastEngine;
import org.nobody.multitts.cloud.AnchorCastRunner;
import org.nobody.multitts.cloud.AnchorCastStore;
import org.nobody.multitts.cloud.AudioPostProcessCallback;
import org.nobody.multitts.cloud.BookHealthChecker;
import org.nobody.multitts.cloud.DialogueContextTracker;
import org.nobody.multitts.cloud.HostBridge;
import org.nobody.multitts.cloud.RoleCastingStore;
import org.nobody.multitts.cloud.SynthesisLimiter;
import org.nobody.multitts.cloud.TtsDiagnostics;
import org.nobody.multitts.cloud.VoiceMetaStore;
import org.nobody.multitts.cloud.VoicePreviewPlayer;
import org.nobody.multitts.cloud.VoiceProbeSampler;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * fix108：「角色与配音中心」——把原来散落在侧边栏/声音池/诊断里的角色相关入口整合到一处：
 * 顶部选书，四个分组页签：角色配音（卡片工作台 + 试听 + 换音色 + 未绑定/撞音提示）、
 * 听串纠错（归属摘要 + 最近段落预览 + 就地改角色）、AI 批量（锚点整窗归属进度/续跑/失败重试 +
 * 书级别名记忆）、声音池（直接复用声音池元数据与归位工具）。
 */
public class RoleStudioActivity extends Activity {

    public static final String EXTRA_TAB = "tab";
    public static final int TAB_ROLE = 0;
    public static final int TAB_FIX = 1;
    public static final int TAB_AI = 2;
    public static final int TAB_POOL = 3;

    private static final int FILTER_ALL = 0;
    private static final int FILTER_WARN = 1;
    private static final int FILTER_CLASH = 2;
    private static final int FILTER_OK = 3;

    private int currentTab = TAB_ROLE;
    private boolean firstResume = true;
    private boolean isNight;
    private String selectedBook = "";

    private LinearLayout contentHost;
    private final TextView[] tabBtns = new TextView[4];
    private TextView tvBookLabel;

    private final List<RoleCastingStore.RoleRow> roleRows = new ArrayList<>();
    private List<RoleCastingStore.VoiceOption> voiceOptions = null;
    private String roleRowsBook = "";
    private boolean roleLoading = false;
    private int roleLoadGen = 0;
    private int roleFilter = FILTER_ALL;
    private String roleQuery = "";
    private LinearLayout roleListHost;

    private View poolView;

    private AnchorCastEngine.Job aiJob;
    private String aiJobBook = "";
    private TextView aiProgressView;
    private ProgressBar aiProgressBar;

    private final AnchorCastEngine.Listener runnerListener = new AnchorCastEngine.Listener() {
        @Override public void onProgress(int done, int total, String message) {
            if (isFinishing()) return;
            runOnUiThread(() -> {
                if (aiProgressView != null) aiProgressView.setText("正在批量归属 " + done + "/" + total
                        + " 窗 · " + (message == null ? "" : message));
                if (aiProgressBar != null) {
                    aiProgressBar.setMax(Math.max(1, total));
                    aiProgressBar.setProgress(Math.max(0, Math.min(done, total)));
                }
            });
        }

        @Override public void onFinished(AnchorCastEngine.Job result) {
            if (isFinishing()) return;
            runOnUiThread(() -> {
                invalidateRoleData();
                if (currentTab == TAB_AI) selectTab(TAB_AI);
            });
        }

        @Override public void onError(String message) {
            if (isFinishing()) return;
            runOnUiThread(() -> {
                if (!TextUtils.isEmpty(message)) CloudThemeHelper.safeToast(RoleStudioActivity.this, message, Toast.LENGTH_LONG);
                if (currentTab == TAB_AI) selectTab(TAB_AI);
            });
        }
    };

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        isNight = CloudThemeHelper.isNight(this);
        int initialTab = getIntent() != null ? getIntent().getIntExtra(EXTRA_TAB, TAB_ROLE) : TAB_ROLE;
        currentTab = Math.max(TAB_ROLE, Math.min(TAB_POOL, initialTab));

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

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(10), dp(8), dp(12), dp(6));
        topBar.setBackgroundColor(CloudThemeHelper.topBar(this));

        TextView back = new TextView(this);
        back.setText("←");
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        back.setTextColor(CloudThemeHelper.onTopBar(this));
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> finish());
        topBar.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));

        TextView title = new TextView(this);
        title.setText("角色与配音");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(CloudThemeHelper.onTopBar(this));
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView refresh = makePill("刷新", false, v -> {
            invalidateRoleData();
            if (currentTab == TAB_POOL && poolView != null) {
                selectTab(TAB_POOL);
            } else {
                selectTab(currentTab);
            }
        });
        topBar.addView(refresh);
        root.addView(topBar);

        // 选书条：所有角色功能共用一本书，不再散落在各页面各自设置
        LinearLayout bookRow = new LinearLayout(this);
        bookRow.setOrientation(LinearLayout.HORIZONTAL);
        bookRow.setGravity(Gravity.CENTER_VERTICAL);
        bookRow.setPadding(dp(14), dp(4), dp(14), dp(6));
        tvBookLabel = new TextView(this);
        tvBookLabel.setTextSize(13f);
        tvBookLabel.setTextColor(CloudThemeHelper.textPrimary(this));
        tvBookLabel.setSingleLine(true);
        tvBookLabel.setEllipsize(TextUtils.TruncateAt.END);
        bookRow.addView(tvBookLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView switchBook = makePill("切换书籍", false, v -> showBookPicker());
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.leftMargin = dp(6);
        bookRow.addView(switchBook, sbLp);
        TextView importBtn = makePill("AI 导入", true, v -> openAnalyzer());
        LinearLayout.LayoutParams ibLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ibLp.leftMargin = dp(6);
        bookRow.addView(importBtn, ibLp);
        root.addView(bookRow);

        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setPadding(dp(10), dp(2), dp(10), dp(6));
        String[] labels = {"角色配音", "听串纠错", "AI 批量", "声音池"};
        for (int i = 0; i < 4; i++) {
            final int tab = i;
            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(13f);
            tv.setPadding(0, dp(7), 0, dp(7));
            tv.setOnClickListener(v -> {
                if (currentTab != tab) selectTab(tab);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(5);
            tabBar.addView(tv, lp);
            tabBtns[i] = tv;
        }
        root.addView(tabBar);

        contentHost = new LinearLayout(this);
        contentHost.setOrientation(LinearLayout.VERTICAL);
        root.addView(contentHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        CloudThemeHelper.applyEdgeToEdgeInsets(this, root, topBar);
    }

    /** 供声音池内嵌视图等页内入口直接切到指定分组页，不再 Stack 新开同页。 */
    public void showTab(int tab) {
        selectTab(tab);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (firstResume) {
            firstResume = false;
            refreshBookHeader();
            selectTab(currentTab);
        } else {
            refreshBookHeader();
            if (currentTab == TAB_ROLE) {
                invalidateRoleData();
                selectTab(TAB_ROLE);
            } else {
                ensureRolesLoadedSilently();
                selectTab(currentTab);
            }
        }
    }

    @Override
    protected void onDestroy() {
        AnchorCastRunner.detachListener(runnerListener);
        VoicePreviewPlayer.stop();
        super.onDestroy();
    }

    // ====================== 顶部书与页签 ======================

    private void refreshBookHeader() {
        List<String> books = RoleCastingStore.listBooks(this);
        if (TextUtils.isEmpty(selectedBook)) {
            selectedBook = books.isEmpty() ? "" : books.get(0);
        }
        if (tvBookLabel != null) {
            if (TextUtils.isEmpty(selectedBook)) {
                tvBookLabel.setText("还没有书籍角色记录");
            } else {
                tvBookLabel.setText("当前书：《" + selectedBook + "》");
            }
        }
    }

    private void showBookPicker() {
        List<String> books = RoleCastingStore.listBooks(this);
        if (!TextUtils.isEmpty(selectedBook) && !books.contains(selectedBook)) books.add(0, selectedBook);
        if (books.isEmpty()) {
            CloudThemeHelper.safeToast(this, "还没有书籍角色记录，先点「AI 导入」识别角色", Toast.LENGTH_SHORT);
            return;
        }
        String[] labels = books.toArray(new String[0]);
        int checked = books.indexOf(selectedBook);
        CloudThemeHelper.showSingleChoice(this, "切换书籍", "角色配音 / 听串纠错 / AI 批量都会跟着这本书切",
                labels, checked, idx -> {
                    if (idx < 0 || idx >= books.size()) return;
                    String picked = books.get(idx);
                    if (!picked.equals(selectedBook)) {
                        selectedBook = picked;
                        invalidateRoleData();
                        aiJob = null;
                        aiJobBook = "";
                        refreshBookHeader();
                        loadRolesAsync();
                        selectTab(currentTab);
                    }
                });
    }

    private void openAnalyzer() {
        startActivity(new Intent(this, AiRoleAnalyzerActivity.class));
    }

    private void selectTab(int tab) {
        currentTab = Math.max(TAB_ROLE, Math.min(TAB_POOL, tab));
        for (int i = 0; i < 4; i++) styleTab(tabBtns[i], i == currentTab);
        contentHost.removeAllViews();
        roleListHost = null;
        aiProgressView = null;
        aiProgressBar = null;
        if (currentTab == TAB_AI) {
            aiJob = null;
            aiJobBook = "";
        }
        View v;
        if (currentTab == TAB_ROLE) v = buildRoleTab();
        else if (currentTab == TAB_FIX) v = buildFixTab();
        else if (currentTab == TAB_AI) v = buildAiTab();
        else {
            if (poolView == null) poolView = VoiceMetaStore.buildVoiceMetaTabView(this);
            else if (poolView.getParent() instanceof ViewGroup) ((ViewGroup) poolView.getParent()).removeView(poolView);
            v = poolView;
        }
        contentHost.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void styleTab(TextView tv, boolean active) {
        if (tv == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(active ? CloudThemeHelper.primary(this) : CloudThemeHelper.cardHigh(this));
        bg.setStroke(dp(1), active ? CloudThemeHelper.primary(this) : CloudThemeHelper.divider(this));
        tv.setBackground(bg);
        tv.setTextColor(active ? CloudThemeHelper.onPrimary(this) : CloudThemeHelper.textPrimary(this));
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    // ====================== 角色配音页 ======================

    private void invalidateRoleData() {
        roleLoadGen++;
        roleRowsBook = "";
        roleLoading = false;
        voiceOptions = null;
    }

    private void loadRolesAsync() {
        final String book = selectedBook;
        if (TextUtils.isEmpty(book)) {
            roleRows.clear();
            roleRowsBook = "";
            roleLoading = false;
            return;
        }
        final int gen = ++roleLoadGen;
        roleLoading = true;
        final Context appCtx = getApplicationContext();
        SynthesisLimiter.runBackground(() -> {
            final List<RoleCastingStore.RoleRow> loaded = RoleCastingStore.listRoleRows(appCtx, book);
            final List<RoleCastingStore.VoiceOption> opts = RoleCastingStore.listVoiceOptions(appCtx);
            CloudThemeHelper.safeRunOnUi(this, () -> {
                if (gen != roleLoadGen) return;
                roleRows.clear();
                roleRows.addAll(loaded);
                roleRowsBook = book;
                voiceOptions = opts;
                roleLoading = false;
                if (currentTab == TAB_ROLE) selectTab(TAB_ROLE);
            });
        });
    }

    /** 其他页签只静默预热角色列表（用于听串纠错显示音色名），不抢当前页。 */
    private void ensureRolesLoadedSilently() {
        if (TextUtils.isEmpty(selectedBook) || selectedBook.equals(roleRowsBook) || roleLoading) return;
        final String book = selectedBook;
        final int gen = ++roleLoadGen;
        roleLoading = true;
        final Context appCtx = getApplicationContext();
        SynthesisLimiter.runBackground(() -> {
            final List<RoleCastingStore.RoleRow> loaded = RoleCastingStore.listRoleRows(appCtx, book);
            final List<RoleCastingStore.VoiceOption> opts = RoleCastingStore.listVoiceOptions(appCtx);
            CloudThemeHelper.safeRunOnUi(this, () -> {
                if (gen != roleLoadGen) return;
                roleRows.clear();
                roleRows.addAll(loaded);
                roleRowsBook = book;
                voiceOptions = opts;
                roleLoading = false;
            });
        });
    }

    private View buildRoleTab() {
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(8), dp(14), dp(26));
        sv.addView(body);

        if (TextUtils.isEmpty(selectedBook)) {
            body.addView(buildEmptyState("还没有书籍角色",
                    "先在「AI 导入」里选择 TXT / EPUB，让 AI 识别并写入角色表，回到这里就能按角色换音色、试听。",
                    "AI 导入角色", v -> openAnalyzer()));
            return sv;
        }
        if (!AudioPostProcessCallback.isGroupByBookEnabled(this)) {
            LinearLayout warn = CloudThemeHelper.createCard(this);
            TextView t = text("当前关闭了「按书分组」，角色表按性别/年龄段归档，因此这里看不到《" + selectedBook + "》的独立角色。", 12.5f,
                    CloudThemeHelper.textSecondary(this));
            warn.addView(t);
            body.addView(warn);
        }
        if (roleLoading || !selectedBook.equals(roleRowsBook)) {
            if (!roleLoading) loadRolesAsync();
            LinearLayout loadingCard = CloudThemeHelper.createCard(this);
            TextView t = text("正在读取本书角色与声音池…", 13f, CloudThemeHelper.textSecondary(this));
            loadingCard.addView(t);
            ProgressBar pb = new ProgressBar(this);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28));
            plp.topMargin = dp(6);
            loadingCard.addView(pb, plp);
            body.addView(loadingCard);
            return sv;
        }

        final int missing = RoleCastingStore.countStatus(roleRows, RoleCastingStore.STATUS_MISSING);
        final int invalid = RoleCastingStore.countStatus(roleRows, RoleCastingStore.STATUS_INVALID);
        final int clash = RoleCastingStore.countStatus(roleRows, RoleCastingStore.STATUS_CLASH);

        LinearLayout summaryCard = CloudThemeHelper.createCard(this);
        summaryCard.addView(CloudThemeHelper.createSectionTitle(this, "本书角色配音"));
        summaryCard.addView(text(RoleCastingStore.buildSummary(roleRows), 13f, CloudThemeHelper.textPrimary(this)));
        if (missing + invalid > 0) {
            TextView warn = text("有 " + (missing + invalid) + " 个角色还没绑上可用音色，念到他们时会落进通用对话音，容易听串。",
                    12.5f, CloudThemeHelper.isNight(this) ? 0xFFFFB4AB : 0xFFB3261E);
            warn.setPadding(0, dp(6), 0, dp(2));
            summaryCard.addView(warn);
            Button autoBtn = CloudThemeHelper.createPillButton(this, "自动补全缺失音色", true);
            autoBtn.setOnClickListener(v -> runAutoBind());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            summaryCard.addView(autoBtn, lp);
        }
        if (clash > 0) {
            TextView warn = text("有 " + clash + " 个角色和别人共用同一个音色，连续对话时容易听成同一个人。",
                    12.5f, CloudThemeHelper.textSecondary(this));
            warn.setPadding(0, dp(6), 0, dp(2));
            summaryCard.addView(warn);
            Button fixBtn = CloudThemeHelper.createPillButton(this, "一键修撞音（保留第一个）", false);
            fixBtn.setOnClickListener(v -> runFixClash());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            summaryCard.addView(fixBtn, lp);
        }
        body.addView(summaryCard);

        if (roleRows.isEmpty()) {
            body.addView(buildEmptyState("这本书还没有角色",
                    "用 AI 导入识别角色并写入角色表，或在上方切到已配置过的书。",
                    "AI 导入角色", v -> openAnalyzer()));
            return sv;
        }

        EditText search = CloudThemeHelper.createInput(this, "搜索角色 / 别名 / 当前音色", roleQuery, 1);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                roleQuery = s == null ? "" : s.toString().trim();
                if (currentTab == TAB_ROLE && roleListHost != null) fillRoleList(roleListHost);
            }
        });
        body.addView(search);

        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setPadding(0, 0, 0, dp(8));
        addFilterChip(filterRow, "全部 " + roleRows.size(), FILTER_ALL);
        addFilterChip(filterRow, "待配音 " + (missing + invalid), FILTER_WARN);
        addFilterChip(filterRow, "撞音 " + clash, FILTER_CLASH);
        addFilterChip(filterRow, "已绑定 " + RoleCastingStore.countStatus(roleRows, RoleCastingStore.STATUS_OK), FILTER_OK);
        body.addView(filterRow);

        roleListHost = new LinearLayout(this);
        roleListHost.setOrientation(LinearLayout.VERTICAL);
        body.addView(roleListHost);
        fillRoleList(roleListHost);
        return sv;
    }

    private void fillRoleList(LinearLayout host) {
        if (host == null) return;
        host.removeAllViews();
        List<RoleCastingStore.RoleRow> filtered = filterRoleRows();
        if (filtered.isEmpty()) {
            TextView empty = text("没有符合筛选的角色，试试切回「全部」或清空搜索。", 13f, CloudThemeHelper.textSecondary(this));
            empty.setPadding(dp(4), dp(16), dp(4), dp(16));
            host.addView(empty);
            return;
        }
        for (RoleCastingStore.RoleRow row : filtered) host.addView(buildRoleCard(row));
    }

    private void addFilterChip(LinearLayout row, String label, final int filter) {
        TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextSize(12f);
        chip.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        boolean on = roleFilter == filter;
        bg.setColor(on ? CloudThemeHelper.primaryContainer(this) : CloudThemeHelper.cardHigh(this));
        bg.setStroke(dp(1), on ? CloudThemeHelper.primary(this) : CloudThemeHelper.divider(this));
        chip.setBackground(bg);
        chip.setTextColor(on ? CloudThemeHelper.onPrimaryContainer(this) : CloudThemeHelper.textPrimary(this));
        chip.setOnClickListener(v -> {
            roleFilter = filter;
            if (currentTab == TAB_ROLE) selectTab(TAB_ROLE);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        row.addView(chip, lp);
    }

    private List<RoleCastingStore.RoleRow> filterRoleRows() {
        List<RoleCastingStore.RoleRow> out = new ArrayList<>();
        String q = roleQuery == null ? "" : roleQuery.trim().toLowerCase(Locale.ROOT);
        for (RoleCastingStore.RoleRow r : roleRows) {
            if (roleFilter == FILTER_WARN && r.status != RoleCastingStore.STATUS_MISSING
                    && r.status != RoleCastingStore.STATUS_INVALID) continue;
            if (roleFilter == FILTER_CLASH && r.status != RoleCastingStore.STATUS_CLASH) continue;
            if (roleFilter == FILTER_OK && r.status != RoleCastingStore.STATUS_OK) continue;
            if (!q.isEmpty()) {
                String hay = (r.name + " " + r.aliases + " " + r.voiceName + " " + r.engineLabel + " " + r.group + " " + r.voiceId)
                        .toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            out.add(r);
        }
        return out;
    }

    private View buildRoleCard(final RoleCastingStore.RoleRow row) {
        final LinearLayout card = CloudThemeHelper.createCard(this);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        boolean warn = row.status != RoleCastingStore.STATUS_OK;
        TextView avatar = new TextView(this);
        avatar.setText(row.name != null && !row.name.isEmpty() ? row.name.substring(0, 1) : "?");
        avatar.setTextSize(16f);
        avatar.setTypeface(Typeface.DEFAULT_BOLD);
        avatar.setGravity(Gravity.CENTER);
        avatar.setTextColor(warn ? CloudThemeHelper.onErrorContainer(this) : CloudThemeHelper.onPrimaryContainer(this));
        GradientDrawable abg = new GradientDrawable();
        abg.setShape(GradientDrawable.OVAL);
        abg.setColor(warn ? CloudThemeHelper.errorContainer(this) : CloudThemeHelper.primaryContainer(this));
        avatar.setBackground(abg);
        head.addView(avatar, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout nameCol = new LinearLayout(this);
        nameCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams nclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nclp.leftMargin = dp(10);
        TextView name = new TextView(this);
        name.setText(row.name);
        name.setTextSize(16f);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(CloudThemeHelper.textPrimary(this));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        nameCol.addView(name);
        TextView roleMeta = text(buildRoleMeta(row), 12f, CloudThemeHelper.textSecondary(this));
        roleMeta.setPadding(0, dp(2), 0, 0);
        nameCol.addView(roleMeta);
        head.addView(nameCol, nclp);

        TextView badge = new TextView(this);
        badge.setText(row.statusLabel + (row.clash && row.status == RoleCastingStore.STATUS_CLASH ? "×2" : ""));
        badge.setTextSize(11.5f);
        badge.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable bbg = new GradientDrawable();
        bbg.setCornerRadius(dp(12));
        bbg.setColor(warn ? CloudThemeHelper.errorContainer(this) : CloudThemeHelper.primaryContainer(this));
        badge.setBackground(bbg);
        badge.setTextColor(warn ? CloudThemeHelper.onErrorContainer(this) : CloudThemeHelper.onPrimaryContainer(this));
        head.addView(badge);
        card.addView(head);

        TextView voice = new TextView(this);
        voice.setTextSize(13f);
        if (row.missing) {
            voice.setText("音色：未绑定 · 下一句会走通用对话音");
            voice.setTextColor(CloudThemeHelper.isNight(this) ? 0xFFFFB4AB : 0xFFB3261E);
        } else if (!row.available) {
            voice.setText("音色记录失效：" + row.voiceId + "（引擎未启用或音色已不存在）");
            voice.setTextColor(CloudThemeHelper.isNight(this) ? 0xFFFFB4AB : 0xFFB3261E);
        } else {
            StringBuilder vs = new StringBuilder("音色：").append(row.voiceName);
            String sub = row.engineLabel;
            if (!TextUtils.isEmpty(row.group)) sub += (sub.isEmpty() ? "" : " · ") + row.group;
            if (!TextUtils.isEmpty(row.gender)) sub += (sub.isEmpty() ? "" : " · ") + ("female".equals(row.gender) ? "女声" : "男声");
            if (!TextUtils.isEmpty(row.ageLabel)) sub += (sub.isEmpty() ? "" : " · ") + row.ageLabel;
            if (!TextUtils.isEmpty(sub)) vs.append("（").append(sub).append("）");
            if (row.clash) vs.append(" · 与其他角色撞音");
            voice.setText(vs.toString());
            voice.setTextColor(row.clash ? CloudThemeHelper.textPrimary(this) : CloudThemeHelper.textSecondary(this));
        }
        voice.setPadding(0, dp(8), 0, 0);
        card.addView(voice);

        if (!TextUtils.isEmpty(row.aliases)) {
            TextView al = text("别名：" + row.aliases, 12f, CloudThemeHelper.textSecondary(this));
            al.setPadding(0, dp(4), 0, 0);
            card.addView(al);
        }
        if (!TextUtils.isEmpty(row.recentLine)) {
            TextView rl = text("最近台词：" + row.recentLine, 12f, CloudThemeHelper.textSecondary(this));
            rl.setPadding(0, dp(4), 0, 0);
            card.addView(rl);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(10), 0, 0);
        Button audition = CloudThemeHelper.createPillButton(this, "试听", false);
        audition.setOnClickListener(v -> {
            if (row.missing || !row.available) {
                CloudThemeHelper.safeToast(this, "先给「" + row.name + "」选一个可用音色再试听", Toast.LENGTH_SHORT);
                return;
            }
            String sample = TextUtils.isEmpty(row.recentLine) ? VoiceProbeSampler.PROBE_TEXT : row.recentLine;
            CloudThemeHelper.safeToast(this, "正在合成「" + row.voiceName + "」试听…", Toast.LENGTH_SHORT);
            String playId = TextUtils.isEmpty(row.resolvedVoiceId) ? row.voiceId : row.resolvedVoiceId;
            VoicePreviewPlayer.play(this, playId, sample,
                    err -> CloudThemeHelper.safeToast(this, err, Toast.LENGTH_LONG));
        });
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.rightMargin = dp(6);
        actions.addView(audition, aLp);

        Button change = CloudThemeHelper.createPillButton(this,
                row.missing ? "选音色" : (!row.available ? "重选音色" : "换音色"), true);
        change.setOnClickListener(v -> showVoicePicker(row));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.rightMargin = dp(6);
        actions.addView(change, cLp);

        if (!row.missing) {
            Button clear = CloudThemeHelper.createPillButton(this, "清除绑定", false);
            clear.setOnClickListener(v -> confirmClearVoice(row));
            actions.addView(clear);
        }
        card.addView(actions);
        return card;
    }

    private String buildRoleMeta(RoleCastingStore.RoleRow row) {
        String g = "female".equals(row.genderGuess) ? "女角倾向" : ("male".equals(row.genderGuess) ? "男角倾向" : "性别待定");
        return "角色 · " + g;
    }

    private void showVoicePicker(final RoleCastingStore.RoleRow row) {
        if (voiceOptions == null || voiceOptions.isEmpty()) {
            CloudThemeHelper.safeToast(this, "声音池为空，先在「声音池」页启用音色", Toast.LENGTH_SHORT);
            return;
        }
        final LinearLayout shell = CloudThemeHelper.createDialogShell(this, "为「" + row.name + "」选音色", null);
        TextView hint = text("点一行直接绑定；当前：" + (row.missing ? "未绑定" : row.voiceName)
                + "。已按" + ("female".equals(row.genderGuess) ? "女角" : ("male".equals(row.genderGuess) ? "男角" : "通用")) + "倾向排序。",
                12f, CloudThemeHelper.textSecondary(this));
        hint.setPadding(0, 0, 0, dp(8));
        shell.addView(hint);
        final EditText search = CloudThemeHelper.createInput(this, "搜索音色名 / 分组 / 标签", "", 1);
        shell.addView(search);
        final ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setDividerHeight(0);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(360));
        shell.addView(lv, llp);
        final List<RoleCastingStore.VoiceOption> shown = new ArrayList<>();
        final VoiceAdapter adapter = new VoiceAdapter(shown);
        lv.setAdapter(adapter);
        Runnable refill = () -> {
            shown.clear();
            String q = search.getText() == null ? "" : search.getText().toString().trim().toLowerCase(Locale.ROOT);
            for (RoleCastingStore.VoiceOption o : voiceOptions) {
                if (!q.isEmpty() && !o.searchText.contains(q)) continue;
                shown.add(o);
            }
            sortVoicesForRole(shown, row.genderGuess);
            adapter.notifyDataSetChanged();
        };
        refill.run();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refill.run(); }
        });
        final Dialog dialog = CloudThemeHelper.createMd3Dialog(this, shell);
        lv.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= shown.size()) return;
            RoleCastingStore.VoiceOption o = shown.get(position);
            CloudThemeHelper.safeDismissDialog(dialog);
            bindRoleToVoice(row, o.id, o.name);
        });
        CloudThemeHelper.safeShowDialog(this, dialog);
    }

    private void sortVoicesForRole(List<RoleCastingStore.VoiceOption> list, final String genderGuess) {
        Collections.sort(list, (a, b) -> {
            int sa = voiceScore(a, genderGuess), sb = voiceScore(b, genderGuess);
            if (sa != sb) return Integer.compare(sb, sa);
            int c = a.group.compareToIgnoreCase(b.group);
            return c != 0 ? c : a.name.compareToIgnoreCase(b.name);
        });
    }

    private int voiceScore(RoleCastingStore.VoiceOption o, String genderGuess) {
        int s = 0;
        if (!TextUtils.isEmpty(genderGuess) && !"unknown".equals(genderGuess) && genderGuess.equals(o.gender)) s += 20;
        if (!o.isOnline) s += 3;
        return s;
    }

    private final class VoiceAdapter extends BaseAdapter {
        private final List<RoleCastingStore.VoiceOption> data;

        VoiceAdapter(List<RoleCastingStore.VoiceOption> data) {
            this.data = data;
        }

        @Override public int getCount() { return data.size(); }
        @Override public Object getItem(int position) { return data.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row = new LinearLayout(RoleStudioActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackground(CloudThemeHelper.rowBackground(RoleStudioActivity.this, false));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(6);
            row.setLayoutParams(rlp);
            RoleCastingStore.VoiceOption o = data.get(position);
            TextView name = new TextView(RoleStudioActivity.this);
            name.setText(o.name);
            name.setTextSize(14.5f);
            name.setTextColor(CloudThemeHelper.textPrimary(RoleStudioActivity.this));
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(name);
            TextView sub = new TextView(RoleStudioActivity.this);
            sub.setText(o.subtitle() + (TextUtils.isEmpty(o.tags) ? "" : (" · " + o.tags)));
            sub.setTextSize(12f);
            sub.setTextColor(CloudThemeHelper.textSecondary(RoleStudioActivity.this));
            sub.setMaxLines(2);
            row.addView(sub);
            return row;
        }
    }

    private void bindRoleToVoice(final RoleCastingStore.RoleRow row, final String voiceId, final String voiceName) {
        final String book = selectedBook;
        SynthesisLimiter.runBackground(() -> {
            boolean ok = RoleCastingStore.bindRoleVoice(book, row.name, row.missing ? null : row.voiceId, voiceId);
            String note = ok ? "" : BookHealthChecker.consumeFixNote();
            CloudThemeHelper.safeRunOnUi(this, () -> {
                CloudThemeHelper.safeToast(this,
                        ok ? ("已把「" + row.name + "」配给 " + voiceName) : ("保存失败" + (note.isEmpty() ? "" : "：" + note)),
                        Toast.LENGTH_SHORT);
                invalidateRoleData();
                if (currentTab == TAB_ROLE) selectTab(TAB_ROLE);
            });
        });
    }

    private void confirmClearVoice(final RoleCastingStore.RoleRow row) {
        CloudThemeHelper.confirm(this, "清除角色音色", "把「" + row.name + "」从本书分配表移除？之后会走通用对话音。",
                "清除", () -> {
                    final String book = selectedBook;
                    SynthesisLimiter.runBackground(() -> {
                        boolean ok = RoleCastingStore.clearRoleVoice(book, row.name, row.voiceId);
                        CloudThemeHelper.safeRunOnUi(this, () -> {
                            CloudThemeHelper.safeToast(this, ok ? "已清除「" + row.name + "」的音色" : "清除失败，可能已被其他页面修改",
                                    Toast.LENGTH_SHORT);
                            invalidateRoleData();
                            if (currentTab == TAB_ROLE) selectTab(TAB_ROLE);
                        });
                    });
                });
    }

    private void runAutoBind() {
        final String book = selectedBook;
        final Context appCtx = getApplicationContext();
        SynthesisLimiter.runBackground(() -> {
            final RoleCastingStore.AutoBindResult res = RoleCastingStore.autoBindMissing(appCtx, book);
            CloudThemeHelper.safeRunOnUi(this, () -> {
                String msg = res.changed > 0 ? ("已自动补全 " + res.changed + " 个角色音色")
                        : "没有可补全的角色";
                if (res.unresolved > 0) msg += "，另有 " + res.unresolved + " 个没找到合适音色";
                CloudThemeHelper.safeToast(this, msg, Toast.LENGTH_LONG);
                invalidateRoleData();
                if (currentTab == TAB_ROLE) selectTab(TAB_ROLE);
            });
        });
    }

    private void runFixClash() {
        final String book = selectedBook;
        final Context appCtx = getApplicationContext();
        SynthesisLimiter.runBackground(() -> {
            final int n = BookHealthChecker.fixClashes(appCtx, book, null);
            final String note = BookHealthChecker.consumeFixNote();
            CloudThemeHelper.safeRunOnUi(this, () -> {
                String msg = n > 0 ? ("已换掉 " + n + " 个撞音") : "没找到可替换的撞音音色";
                if (!note.isEmpty()) msg += "；" + note;
                CloudThemeHelper.safeToast(this, msg, Toast.LENGTH_LONG);
                invalidateRoleData();
                if (currentTab == TAB_ROLE) selectTab(TAB_ROLE);
            });
        });
    }

    private View buildEmptyState(String title, String desc, String actionLabel, View.OnClickListener action) {
        LinearLayout card = CloudThemeHelper.createCard(this);
        TextView t = text(title, 15f, CloudThemeHelper.textPrimary(this));
        t.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(t);
        TextView d = text(desc, 13f, CloudThemeHelper.textSecondary(this));
        d.setPadding(0, dp(6), 0, dp(10));
        card.addView(d);
        Button b = CloudThemeHelper.createPillButton(this, actionLabel, true);
        b.setOnClickListener(action);
        card.addView(b, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    // ====================== 听串纠错页 ======================

    private View buildFixTab() {
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(8), dp(14), dp(26));
        sv.addView(body);

        final List<DialogueContextTracker.RecentSegment> segs = DialogueContextTracker.getRecentSegments();
        LinearLayout summary = CloudThemeHelper.createCard(this);
        summary.addView(CloudThemeHelper.createSectionTitle(this, "听串纠错"));
        summary.addView(text("最近 " + segs.size() + " 句 · " + TtsDiagnostics.buildRoleHitSummary(),
                13f, CloudThemeHelper.textPrimary(this)));
        List<String> top = TtsDiagnostics.topRoleHitSources(4);
        if (!top.isEmpty()) {
            TextView src = text("归属来源：" + TextUtils.join(" · ", top), 12f, CloudThemeHelper.textSecondary(this));
            src.setPadding(0, dp(6), 0, 0);
            summary.addView(src);
        }
        TextView tip = text("点某一句的「改角色」，记住后同一本书的同类句子下一句起生效。", 12f, CloudThemeHelper.textSecondary(this));
        tip.setPadding(0, dp(6), 0, dp(8));
        summary.addView(tip);
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        Button refreshBtn = CloudThemeHelper.createPillButton(this, "刷新列表", true);
        refreshBtn.setOnClickListener(v -> selectTab(TAB_FIX));
        btns.addView(refreshBtn);
        Button diagBtn = CloudThemeHelper.createPillButton(this, "实时诊断", false);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = dp(6);
        diagBtn.setOnClickListener(v -> TtsDiagnostics.showDialog(this));
        btns.addView(diagBtn, dlp);
        summary.addView(btns);
        body.addView(summary);

        if (segs.isEmpty()) {
            body.addView(buildEmptyState("还没有听到句子",
                    "回阅读器听几句再回来，这里会按时间列出最近 20 句的角色归属与上文，听串了直接点一句改。",
                    "刷新", v -> selectTab(TAB_FIX)));
            return sv;
        }

        // 段落预览：按「同一本书 + 连续同一角色」聚成对话段落卡，避免一句一张大卡片太碎
        List<List<DialogueContextTracker.RecentSegment>> blocks = new ArrayList<>();
        for (DialogueContextTracker.RecentSegment seg : segs) {
            String role = DialogueContextTracker.stripBookPrefix(seg.role);
            if (!blocks.isEmpty()) {
                List<DialogueContextTracker.RecentSegment> last = blocks.get(blocks.size() - 1);
                DialogueContextTracker.RecentSegment prev = last.get(last.size() - 1);
                String prevRole = DialogueContextTracker.stripBookPrefix(prev.role);
                boolean sameBook = clean(prev.book).equals(clean(seg.book));
                if (sameBook && role.equals(prevRole) && last.size() < 4) {
                    last.add(seg);
                    continue;
                }
            }
            List<DialogueContextTracker.RecentSegment> b = new ArrayList<>();
            b.add(seg);
            blocks.add(b);
        }

        String shownBook = "";
        for (List<DialogueContextTracker.RecentSegment> block : blocks) {
            DialogueContextTracker.RecentSegment first = block.get(0);
            if (!clean(first.book).equals(clean(shownBook))) {
                shownBook = first.book;
                TextView header = text("《" + (TextUtils.isEmpty(shownBook) ? "未识别书名" : shownBook) + "》",
                        14f, CloudThemeHelper.textPrimary(this));
                header.setTypeface(Typeface.DEFAULT_BOLD);
                header.setPadding(dp(2), dp(6), 0, dp(6));
                body.addView(header);
            }
            body.addView(buildFixBlockCard(block));
        }
        return sv;
    }

    private View buildFixBlockCard(final List<DialogueContextTracker.RecentSegment> block) {
        LinearLayout card = CloudThemeHelper.createCard(this);
        DialogueContextTracker.RecentSegment first = block.get(0);
        String pureRole = DialogueContextTracker.stripBookPrefix(first.role);
        if (TextUtils.isEmpty(pureRole)) pureRole = "未归属";
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView roleChip = new TextView(this);
        roleChip.setText("连续对话 · " + pureRole + (block.size() > 1 ? " × " + block.size() + " 句" : ""));
        roleChip.setTextSize(12.5f);
        roleChip.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(CloudThemeHelper.primaryContainer(this));
        roleChip.setBackground(bg);
        roleChip.setTextColor(CloudThemeHelper.onPrimaryContainer(this));
        head.addView(roleChip, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView time = text(formatTime(first.at), 11.5f, CloudThemeHelper.textSecondary(this));
        head.addView(time);
        card.addView(head);

        for (int i = 0; i < block.size(); i++) {
            final DialogueContextTracker.RecentSegment seg = block.get(i);
            if (i > 0) {
                View div = new View(this);
                div.setBackgroundColor(CloudThemeHelper.divider(this));
                LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
                dl.topMargin = dp(9);
                dl.bottomMargin = dp(9);
                card.addView(div, dl);
            }
            TextView txt = text(seg.text, 14f, CloudThemeHelper.textPrimary(this));
            txt.setLineSpacing(dp(2), 1f);
            txt.setPadding(0, dp(8), 0, 0);
            card.addView(txt);
            if (!TextUtils.isEmpty(seg.prevText)) {
                String p = seg.prevText.replace('\n', ' ').trim();
                if (p.length() > 56) p = p.substring(0, 56) + "…";
                TextView ctx = text("上文：" + p, 12f, CloudThemeHelper.textSecondary(this));
                ctx.setPadding(0, dp(5), 0, 0);
                card.addView(ctx);
            }
            String roleNow = DialogueContextTracker.stripBookPrefix(seg.role);
            if (TextUtils.isEmpty(roleNow)) roleNow = "未归属";
            TextView meta = text("当前：" + roleNow + " · 音色：" + displayVoice(seg.book, roleNow, seg.voice),
                    12f, CloudThemeHelper.textSecondary(this));
            meta.setPadding(0, dp(5), 0, 0);
            card.addView(meta);
            Button fix = CloudThemeHelper.createPillButton(this, "改角色", true);
            fix.setOnClickListener(v -> TtsDiagnostics.startRoleCorrection(this, seg, () -> {
                if (!isFinishing() && currentTab == TAB_FIX) selectTab(TAB_FIX);
            }));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.topMargin = dp(8);
            card.addView(fix, flp);
        }
        return card;
    }

    private String displayVoice(String book, String role, String voice) {
        String raw = voice == null ? "" : voice.trim();
        if (!clean(book).equals(clean(selectedBook))) return TextUtils.isEmpty(raw) ? "未绑定" : raw;
        RoleCastingStore.RoleRow hit = null;
        for (RoleCastingStore.RoleRow r : roleRows) {
            String named = r.name == null ? "" : r.name.trim();
            if (named.equals(role)) { hit = r; break; }
        }
        if (hit != null) {
            if (hit.missing) return "未绑定（通用对话音）";
            if (!hit.available) return raw + "（失效）";
            if (!TextUtils.isEmpty(hit.voiceName)) return hit.voiceName;
        }
        if (raw.isEmpty()) return "未绑定";
        // 映射表里的 raw 可能是 id，能查到已加载的音色就显示名字
        if (voiceOptions != null) {
            for (RoleCastingStore.VoiceOption o : voiceOptions) {
                if (raw.equals(o.id) || raw.equalsIgnoreCase(o.name)) return o.name;
            }
        }
        return raw;
    }

    private String formatTime(long at) {
        try {
            return new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date(at));
        } catch (Throwable t) {
            return "--:--";
        }
    }

    private static String clean(String book) {
        return AudioPostProcessCallback.cleanBookName(book);
    }

    // ====================== AI 批量页 ======================

    private View buildAiTab() {
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(8), dp(14), dp(26));
        sv.addView(body);

        LinearLayout intro = CloudThemeHelper.createCard(this);
        intro.addView(CloudThemeHelper.createSectionTitle(this, "AI 锚点整批归属"));
        intro.addView(text("规则先行：明确「谁说道」和「所谓 XX 二字」直接定；AI 只判断不确定的引号台词。",
                13f, CloudThemeHelper.textPrimary(this)));
        TextView det = text("全文按 9000 字整窗、每窗最多 120 个锚点，不切断句子；自动积累书级别名；每窗完成即保存，可继续上次或只重试失败窗。",
                12.5f, CloudThemeHelper.textSecondary(this));
        det.setPadding(0, dp(5), 0, dp(6));
        intro.addView(det);
        boolean aiOk = AiConfigHelper.isConfigured(this);
        TextView cfg = text(aiOk ? "AI 模型：已配置" : "AI 模型：未配置（批量归属需要先填 Key）",
                12.5f, aiOk ? CloudThemeHelper.textSecondary(this) : CloudThemeHelper.primary(this));
        cfg.setOnClickListener(v -> AiConfigHelper.showConfigDialog(this, () -> {
            if (currentTab == TAB_AI) selectTab(TAB_AI);
        }));
        cfg.setPadding(0, dp(4), 0, dp(8));
        intro.addView(cfg);
        LinearLayout introBtns = new LinearLayout(this);
        introBtns.setOrientation(LinearLayout.HORIZONTAL);
        Button newBtn = CloudThemeHelper.createPillButton(this, "选择 TXT / EPUB 开始", true);
        newBtn.setOnClickListener(v -> openAnalyzer());
        introBtns.addView(newBtn);
        if (!aiOk) {
            Button cfgBtn = CloudThemeHelper.createPillButton(this, "配置 AI", false);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = dp(6);
            cfgBtn.setOnClickListener(v -> AiConfigHelper.showConfigDialog(this, () -> {
                if (currentTab == TAB_AI) selectTab(TAB_AI);
            }));
            introBtns.addView(cfgBtn, clp);
        }
        intro.addView(introBtns);
        body.addView(intro);

        if (TextUtils.isEmpty(selectedBook)) {
            body.addView(buildEmptyState("先选一本书", "选好书后，AI 批量结果、失败重试和别名记忆都按书保存。",
                    "AI 导入角色", v -> openAnalyzer()));
            return sv;
        }

        if (aiJob == null || !selectedBook.equals(aiJobBook)) {
            aiJob = AnchorCastStore.loadJob(this, selectedBook);
            aiJobBook = selectedBook;
        }
        final boolean running = AnchorCastRunner.isRunning()
                && clean(selectedBook).equals(clean(AnchorCastRunner.getActiveBook()));
        final String source = AnchorCastStore.loadSource(this, selectedBook);

        if (aiJob != null) {
            LinearLayout jobCard = CloudThemeHelper.createCard(this);
            jobCard.addView(CloudThemeHelper.createSectionTitle(this, "「" + selectedBook + "」任务进度"));
            String state;
            if (running) state = "运行中";
            else if (aiJob.isComplete()) state = "已完成";
            else if (aiJob.completedWindows.isEmpty() && aiJob.failedWindows.isEmpty()) state = "尚未开始";
            else state = "未完成";
            TextView st = text("状态：" + state + " · 已完成 " + aiJob.completedWindows.size() + "/" + aiJob.totalWindows
                    + " 窗 · 失败 " + aiJob.failedWindows.size() + " 窗", 13f, CloudThemeHelper.textPrimary(this));
            jobCard.addView(st);
            TextView stat = text("已归属 " + aiJob.assignedAnchors() + " 句台词 · 识别 " + aiJob.roleCounts.size() + " 个角色"
                    + (aiJob.applied ? (" · 已写入本书 " + aiJob.appliedCount + " 个角色") : ""),
                    12.5f, CloudThemeHelper.textSecondary(this));
            stat.setPadding(0, dp(4), 0, dp(6));
            jobCard.addView(stat);

            if (running) {
                aiProgressView = text(AnchorCastRunner.getProgressTotal() > 0
                        ? ("正在批量归属 " + AnchorCastRunner.getProgressDone() + "/" + AnchorCastRunner.getProgressTotal()
                        + " 窗 · " + AnchorCastRunner.getProgressMessage())
                        : "正在批量归属 · " + AnchorCastRunner.getProgressMessage(),
                        12.5f, CloudThemeHelper.primary(this));
                aiProgressView.setPadding(0, dp(4), 0, dp(6));
                jobCard.addView(aiProgressView);
                aiProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                aiProgressBar.setMax(Math.max(1, AnchorCastRunner.getProgressTotal()));
                aiProgressBar.setProgress(Math.max(0, AnchorCastRunner.getProgressDone()));
                LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
                pblp.bottomMargin = dp(8);
                jobCard.addView(aiProgressBar, pblp);
                Button stop = CloudThemeHelper.createPillButton(this, "停止（保留已完成窗）", false);
                stop.setOnClickListener(v -> {
                    AnchorCastRunner.cancel();
                    if (aiProgressView != null) aiProgressView.setText("正在停止当前窗，已完成的部分会保留，可稍后续跑…");
                });
                jobCard.addView(stop, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if (!aiJob.isComplete()) {
                LinearLayout btns = new LinearLayout(this);
                btns.setOrientation(LinearLayout.HORIZONTAL);
                if (!TextUtils.isEmpty(source)) {
                    Button resume = CloudThemeHelper.createPillButton(this, "继续未完成", true);
                    resume.setOnClickListener(v -> startAiJob(AnchorCastRunner.MODE_RESUME));
                    btns.addView(resume);
                }
                if (!aiJob.failedWindows.isEmpty() && !TextUtils.isEmpty(source)) {
                    Button retry = CloudThemeHelper.createPillButton(this, "只重试失败窗（" + aiJob.failedWindows.size() + "）", false);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.leftMargin = dp(6);
                    retry.setOnClickListener(v -> startAiJob(AnchorCastRunner.MODE_RETRY_FAILED));
                    btns.addView(retry, rlp);
                }
                if (btns.getChildCount() > 0) {
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    blp.topMargin = dp(4);
                    jobCard.addView(btns, blp);
                }
                if (TextUtils.isEmpty(source)) {
                    TextView lost = text("上次的原文已丢失，请重新在「AI 导入」里选择书开始新任务。", 12f,
                            CloudThemeHelper.textSecondary(this));
                    lost.setPadding(0, dp(6), 0, 0);
                    jobCard.addView(lost);
                }
            } else {
                Button restart = CloudThemeHelper.createPillButton(this, "用已保存原文重新跑一遍", false);
                restart.setOnClickListener(v -> {
                    if (TextUtils.isEmpty(source)) {
                        CloudThemeHelper.safeToast(this, "原文已丢失，请在「AI 导入」里重新选择书籍", Toast.LENGTH_SHORT);
                        return;
                    }
                    startAiJob(AnchorCastRunner.MODE_RESTART);
                });
                jobCard.addView(restart, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }

            if (!aiJob.errors.isEmpty()) {
                StringBuilder eb = new StringBuilder();
                int c = 0;
                for (Map.Entry<Integer, String> e : aiJob.errors.entrySet()) {
                    if (c >= 3) { eb.append("\n…还有 ").append(aiJob.errors.size() - c).append(" 窗失败"); break; }
                    if (eb.length() > 0) eb.append('\n');
                    eb.append("第 ").append(e.getKey() + 1).append(" 窗：").append(e.getValue());
                    c++;
                }
                TextView err = text(eb.toString(), 12f, CloudThemeHelper.isNight(this) ? 0xFFFFB4AB : 0xFFB3261E);
                LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                elp.topMargin = dp(8);
                jobCard.addView(err, elp);
            }

            List<String> ranked = AnchorCastEngine.sortedRolesByCount(aiJob);
            if (!ranked.isEmpty()) {
                TextView rt = text("识别角色（按台词数）", 12.5f, CloudThemeHelper.primary(this));
                rt.setPadding(0, dp(10), 0, dp(4));
                jobCard.addView(rt);
                int max = Math.min(12, ranked.size());
                for (int i = 0; i < max; i++) {
                    String role = ranked.get(i);
                    int count = aiJob.roleCounts.getOrDefault(role, 0);
                    String sample = aiJob.samples.get(role);
                    LinearLayout line = new LinearLayout(this);
                    line.setOrientation(LinearLayout.VERTICAL);
                    line.setPadding(0, dp(4), 0, dp(4));
                    TextView nm = text(role + " · " + count + " 句", 13f, CloudThemeHelper.textPrimary(this));
                    line.addView(nm);
                    if (!TextUtils.isEmpty(sample)) {
                        line.addView(text("「" + sample + "」", 11.5f, CloudThemeHelper.textSecondary(this)));
                    }
                    jobCard.addView(line);
                }
                if (ranked.size() > max) {
                    jobCard.addView(text("另外 " + (ranked.size() - max) + " 个角色写入后可在「角色配音」页查看。",
                            12f, CloudThemeHelper.textSecondary(this)));
                }
                Button apply = CloudThemeHelper.createPillButton(this,
                        aiJob.applied ? "再次写入并补齐缺失音色" : "写入本书并绑定音色", true);
                apply.setOnClickListener(v -> applyAiJob(aiJob));
                LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                alp.topMargin = dp(10);
                jobCard.addView(apply, alp);
            } else {
                TextView none = text("还没有识别出角色。检查 AI 配置后重新跑一遍。", 12.5f, CloudThemeHelper.textSecondary(this));
                none.setPadding(0, dp(8), 0, 0);
                jobCard.addView(none);
            }
            body.addView(jobCard);
        } else {
            LinearLayout empty = CloudThemeHelper.createCard(this);
            empty.addView(CloudThemeHelper.createSectionTitle(this, "还没有 AI 批量任务"));
            TextView t = text("点上方「选择 TXT / EPUB 开始」，会读取原文并按整窗锚点归属角色，过程可停、可续、失败窗可单独重试。",
                    12.5f, CloudThemeHelper.textSecondary(this));
            empty.addView(t);
            body.addView(empty);
        }

        // 书级别名记忆
        Map<String, String> aliases = AnchorCastStore.loadAliases(this, selectedBook);
        LinearLayout memCard = CloudThemeHelper.createCard(this);
        memCard.addView(CloudThemeHelper.createSectionTitle(this, "书级别名记忆"));
        if (aliases.isEmpty()) {
            memCard.addView(text("还没有别名。AI 批量归属时会自动积累，也可手动加一条，下一句归属会优先按主名合并。",
                    12.5f, CloudThemeHelper.textSecondary(this)));
        } else {
            StringBuilder sb = new StringBuilder();
            int c = 0;
            for (Map.Entry<String, String> e : aliases.entrySet()) {
                if (c >= 10) { sb.append("\n…共 ").append(aliases.size()).append(" 条"); break; }
                if (sb.length() > 0) sb.append('\n');
                sb.append(e.getKey()).append(" → ").append(e.getValue());
                c++;
            }
            memCard.addView(text(sb.toString(), 12.5f, CloudThemeHelper.textPrimary(this)));
        }
        LinearLayout memBtns = new LinearLayout(this);
        memBtns.setOrientation(LinearLayout.HORIZONTAL);
        memBtns.setPadding(0, dp(8), 0, 0);
        Button addAlias = CloudThemeHelper.createPillButton(this, "手动添加别名", false);
        addAlias.setOnClickListener(v -> promptAddAlias());
        memBtns.addView(addAlias);
        if (!aliases.isEmpty()) {
            Button viewAll = CloudThemeHelper.createPillButton(this, "查看全部", false);
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            vlp.leftMargin = dp(6);
            viewAll.setOnClickListener(v -> {
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String> e : aliases.entrySet()) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(e.getKey()).append(" → ").append(e.getValue());
                }
                CloudThemeHelper.alert(this, "《" + selectedBook + "》别名记忆", sb.toString());
            });
            memBtns.addView(viewAll, vlp);
            Button clearAlias = CloudThemeHelper.createPillButton(this, "清空本书记忆", false);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = dp(6);
            clearAlias.setOnClickListener(v -> CloudThemeHelper.confirm(this, "清空别名记忆",
                    "只清空《" + selectedBook + "》的别名映射，不动角色分配与朗读纠正记录。", "清空", () -> {
                        AnchorCastStore.clearAliases(this, selectedBook);
                        aiJob = null;
                        aiJobBook = "";
                        selectTab(TAB_AI);
                    }));
            memBtns.addView(clearAlias, clp);
        }
        memCard.addView(memBtns);
        body.addView(memCard);
        return sv;
    }

    private void promptAddAlias() {
        final String book = selectedBook;
        if (TextUtils.isEmpty(book)) return;
        CloudThemeHelper.showInput(this, "主名 / 正式角色名", "例如：钱羽馨", "主名", "", 1, "下一步", mainRaw -> {
            final String main = AnchorCastEngine.normalizeRoleName(mainRaw);
            if (main.isEmpty()) {
                CloudThemeHelper.safeToast(this, "主名不能为空", Toast.LENGTH_SHORT);
                return;
            }
            CloudThemeHelper.showInput(this, "这个角色的别名", "例如：小羽（以后 AI 看到小羽会自动归到 " + main + "）",
                    "别名", "", 1, "保存", aliasRaw -> {
                        boolean ok = AnchorCastStore.putAlias(this, book, aliasRaw, main);
                        CloudThemeHelper.safeToast(this, ok ? ("已记住别名：" + aliasRaw + " → " + main) : "别名无效或与主名相同",
                                Toast.LENGTH_SHORT);
                        if (currentTab == TAB_AI) selectTab(TAB_AI);
                    }, null);
        }, null);
    }

    private void startAiJob(int mode) {
        if (AnchorCastRunner.isRunning()) {
            CloudThemeHelper.safeToast(this, "已有任务在运行，先在「AI 批量」页停止或等它完成", Toast.LENGTH_SHORT);
            return;
        }
        boolean ok = AnchorCastRunner.start(this, selectedBook, null, mode, runnerListener);
        if (!ok) {
            String err = AnchorCastRunner.getLastError();
            CloudThemeHelper.safeToast(this, TextUtils.isEmpty(err) ? "无法开始任务" : err, Toast.LENGTH_LONG);
        }
        if (currentTab == TAB_AI) selectTab(TAB_AI);
    }

    private void applyAiJob(AnchorCastEngine.Job job) {
        if (job == null) return;
        if (AnchorCastRunner.isRunning()) {
            CloudThemeHelper.safeToast(this, "任务仍在运行，先停止或等它完成再写入", Toast.LENGTH_SHORT);
            return;
        }
        final String book = selectedBook;
        final Context appCtx = getApplicationContext();
        SynthesisLimiter.runBackground(() -> {
            final AnchorCastRunner.ApplyResult res = AnchorCastRunner.applyJobToBook(appCtx, book, job);
            CloudThemeHelper.safeRunOnUi(this, () -> {
                CloudThemeHelper.safeToast(this, res.summary(), Toast.LENGTH_LONG);
                invalidateRoleData();
                AnchorCastEngine.Job savedJob = AnchorCastStore.loadJob(this, book);
                if (savedJob != null) {
                    savedJob.applied = true;
                    savedJob.appliedCount = res.added + res.kept;
                    AnchorCastStore.saveJob(this, savedJob);
                    aiJob = savedJob;
                    aiJobBook = book;
                }
                selectTab(TAB_ROLE);
            });
        });
    }

    // ====================== 小工具 ======================

    private TextView text(String s, float sp, int color) {
        TextView tv = new TextView(this);
        tv.setText(s == null ? "" : s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        return tv;
    }

    private TextView makePill(String label, boolean primary, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(11), dp(6), dp(11), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(primary ? CloudThemeHelper.primary(this) : CloudThemeHelper.topBarActionBg(this));
        tv.setBackground(bg);
        tv.setTextColor(primary ? CloudThemeHelper.onPrimary(this) : CloudThemeHelper.onTopBar(this));
        tv.setOnClickListener(l);
        return tv;
    }
}
