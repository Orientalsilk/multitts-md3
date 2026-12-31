package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.Dialog;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ScrollView;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;
import android.content.Context;
import android.text.TextUtils;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.widget.CheckBox;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 全局音频后处理回调包装器（同时作用于离线 .so 引擎与在线/云端引擎）：
 * 1. RMS 自动响度平衡 + 防爆音软限幅（解决离线旁白与在线配角音量忽大忽小）
 * 2. 轻量人声 EQ（3kHz 轻度提亮 + 6kHz 柔化齿音）
 * 3. 句末自然呼吸停顿（句号/感叹号/问号/省略号补齐短静音帧）
 */
public final class AudioPostProcessCallback implements SynthesisCallback {

    public static final String PREFS_NAME = "cloud_tts_prefs";
    public static final String KEY_AUTO_LOUDNESS = "audio_auto_loudness";
    public static final String KEY_WARM_EQ = "audio_warm_eq";
    public static final String KEY_BREATH_PAUSE = "audio_breath_pause";
    public static final String KEY_POST_PROCESS_V2 = "audio_post_process_v2_enabled";
    public static final String KEY_DIALOGUE_TRACKER = "dialogue_context_tracker";
    public static final String KEY_FILTER_EMPHASIS_QUOTES = "filter_emphasis_quotes";
    public static final String KEY_AUTO_ROLE_ANALYZE = "auto_role_analyze_bg";
    public static final String KEY_AUTO_FALLBACK = "auto_offline_fallback";
    public static final String KEY_CONTEXT_EMOTION = "context_emotion_prosody";
    public static final String KEY_CLOUD_PREFETCH_CACHE = "cloud_prefetch_cache";
    public static final String KEY_ACTIVE_BOOK = "active_role_book_name";
    public static final String KEY_BOOK_SELF_VOICE_PREFIX = "book_self_voice_";
    public static final String KEY_GROUP_BY_BOOK = "group_role_by_book";
    public static final String KEY_AUTO_FOLLOW_READER_BOOK = "auto_follow_reader_book";
    public static final String KEY_ONBOARDING_DONE = "cloud_onboarding_done_v1";
    public static final String KEY_ROLE_ASSIGN_MODE = "role_assign_mode";
    public static final String ROLE_ASSIGN_MODE_LEGACY = "legacy";
    public static final String ROLE_ASSIGN_MODE_AI = "ai";

    public static final String HOST_PREF_AUTO_ASSIGN_ROLE = "config_auto_assign_role";
    public static final String HOST_PREF_RECORD_VOICE = "config_record_voice";
    public static final String HOST_PREF_RECORD_TEXT = "config_record_text";
    public static final String HOST_PREF_CONTINUE_DIALOGUE = "config_continue_dialogue";
    public static final String HOST_PREF_AI_AUTO_ROLE = "cloud_ai_auto_role_bg";

    public static SharedPreferences getHostDefaultPrefs(Context ctx) {
        return ctx.getSharedPreferences(ctx.getPackageName() + "_preferences", Context.MODE_PRIVATE);
    }

    private static final java.util.regex.Pattern BOOK_STATUS_PREFIX = java.util.regex.Pattern.compile(
            "^(?:正在朗读|正在播放|语音朗读|语音播放|朗读暂停|暂停朗读|暂停播放|朗读已暂停|已暂停|暂停中|继续朗读|准备朗读|正在听书|听书中|朗读中|播放中|AI朗读|自动朗读)[：:\\s\\-·|]+");
    private static final java.util.regex.Pattern BOOK_WHITESPACE = java.util.regex.Pattern.compile(
            "[\\s\\u00A0\\u3000]+");
    private static final int MAX_BOOK_NAME_LENGTH = 120;

    public static String cleanBookName(String raw) {
        if (raw == null) return "";
        String s = raw.replace("《", "").replace("》", "").replace("+", "");
        s = BOOK_WHITESPACE.matcher(s).replaceAll(" ").trim();
        s = BOOK_STATUS_PREFIX.matcher(s).replaceFirst("").trim();
        if (s.length() > MAX_BOOK_NAME_LENGTH) {
            int end = MAX_BOOK_NAME_LENGTH;
            if (Character.isHighSurrogate(s.charAt(end - 1))) end--;
            s = s.substring(0, end).trim();
        }
        if ("通用".equals(s) || "不限".equals(s) || "未分组".equals(s)) return "";
        return s;
    }

    public static String getActiveBookName(Context ctx) {
        if (ctx == null) return "";
        String raw = ctx.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_ACTIVE_BOOK, "");
        return cleanBookName(raw);
    }

    public static void setActiveBookName(Context ctx, String bookName) {
        if (ctx == null) return;
        String prev;
        String clean = cleanBookName(bookName);
        synchronized (BackgroundRoleAnalyzer.class) {
            prev = getActiveBookName(ctx);
            ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_ACTIVE_BOOK, clean).apply();
            if (!clean.equals(prev)) {
                BackgroundRoleAnalyzer.onActiveBookChanged();
            }
        }
        org.nobody.multitts.cloud.ui.BookAssignUiHelper.onActiveBookChanged(clean);
        if (!clean.equals(prev)) {
            DialogueContextTracker.onBookChanged();
        } else {
            DialogueContextTracker.invalidateVoicePairCache();
        }
    }

    public static String getBookSelfVoice(Context ctx, String bookName) {
        if (ctx == null) return "";
        String clean = cleanBookName(bookName);
        if (clean.isEmpty()) return "";
        String v = ctx.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_BOOK_SELF_VOICE_PREFIX + clean, "");
        return v == null ? "" : v.trim();
    }

    public static void setBookSelfVoice(Context ctx, String bookName, String voiceId) {
        if (ctx == null) return;
        String clean = cleanBookName(bookName);
        if (clean.isEmpty()) return;
        String v = voiceId == null ? "" : voiceId.trim();
        android.content.SharedPreferences.Editor ed = ctx.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit();
        if (v.isEmpty()) {
            ed.remove(KEY_BOOK_SELF_VOICE_PREFIX + clean);
        } else {
            ed.putString(KEY_BOOK_SELF_VOICE_PREFIX + clean, v);
        }
        ed.apply();
        DialogueContextTracker.invalidateVoicePairCache();
    }

    public static void showBookSelfVoicePicker(final Activity activity, final String bookName, final Runnable onPicked) {
        final String clean = cleanBookName(bookName);
        if (activity == null || clean.isEmpty()) {
            if (activity != null) {
                Toast.makeText(activity, "请先选择一本书籍再绑定「我」的音色", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        final java.util.List<String[]> entries = new java.util.ArrayList<>(); // {group, displayName, id}
        final java.util.LinkedHashMap<String, java.util.List<String[]>> byGroup = new java.util.LinkedHashMap<>();
        final java.util.LinkedHashSet<String> seenInGroup = new java.util.LinkedHashSet<>();
        final java.util.LinkedHashSet<String> seenUniqueIds = new java.util.LinkedHashSet<>();
        try {
            String poolYaml = CloudBackupManager.exportVoicePoolFromHostDb(activity, new int[1], new String[1]);
            if (!TextUtils.isEmpty(poolYaml)) {
                String curName = "";
                String curGroup = "通用";
                for (String ln : poolYaml.split("\\r?\\n")) {
                    String t = ln.trim();
                    if (!ln.startsWith(" ") && !ln.startsWith("\t") && t.endsWith(":")) {
                        curGroup = CloudBackupManager.normalizePoolGroupKey(t.substring(0, t.length() - 1).trim());
                        continue;
                    }
                    if (t.startsWith("name:")) {
                        curName = t.substring(5).trim().replaceAll("^['\"]|['\"]$", "");
                    } else if (t.startsWith("value:")) {
                        String val = t.substring(6).trim().replaceAll("^['\"]|['\"]$", "");
                        if (!val.isEmpty() && seenInGroup.add(curGroup + "|" + val)) {
                            String disp = curName.isEmpty() ? val : curName;
                            String[] row = new String[]{curGroup, disp, val};
                            seenUniqueIds.add(val);
                            entries.add(row);
                            java.util.List<String[]> gList = byGroup.get(curGroup);
                            if (gList == null) {
                                gList = new java.util.ArrayList<>();
                                byGroup.put(curGroup, gList);
                            }
                            gList.add(row);
                        }
                        curName = "";
                    }
                }
            }
        } catch (Throwable t) {
            TtsDiagnostics.recordRuntimeWarning("BookSelfVoicePicker", t.getClass().getSimpleName() + ":" + t.getMessage());
        }

        final java.util.List<String> groupKeys = new java.util.ArrayList<>();
        groupKeys.add("全部");
        groupKeys.addAll(byGroup.keySet());
        final String[] selectedGroup = new String[]{"全部"};
        final String curVoice = getBookSelfVoice(activity, clean);

        LinearLayout outer = CloudThemeHelper.createDialogShell(
                activity, "「我」的专属音色 · 《" + clean + "》", null);

        final android.widget.EditText etSearch = CloudThemeHelper.createInput(activity, "搜索音色名称或分组...", "", 1);
        etSearch.setSingleLine(true);
        outer.addView(etSearch);

        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(activity);
        hsv.setHorizontalScrollBarEnabled(false);
        final LinearLayout groupBar = new LinearLayout(activity);
        groupBar.setOrientation(LinearLayout.HORIZONTAL);
        hsv.addView(groupBar);
        LinearLayout.LayoutParams gbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gbLp.topMargin = CloudThemeHelper.dp(activity, 6);
        gbLp.bottomMargin = CloudThemeHelper.dp(activity, 6);
        outer.addView(hsv, gbLp);

        ScrollView sv = new ScrollView(activity);
        final LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        int maxListH = Math.max(CloudThemeHelper.dp(activity, 260),
                (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.45f));
        outer.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxListH));

        Button btnClose = CloudThemeHelper.createPillButton(activity, "取消", false);
        LinearLayout.LayoutParams bcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bcLp.topMargin = CloudThemeHelper.dp(activity, 8);
        outer.addView(btnClose, bcLp);

        final Dialog dlg = CloudThemeHelper.createMd3Dialog(activity, outer);
        btnClose.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dlg));

        final Runnable[] renderAll = new Runnable[1];
        renderAll[0] = () -> {
            // 重绘单行横向分组标签
            groupBar.removeAllViews();
            for (final String gk : groupKeys) {
                int cnt = "全部".equals(gk) ? seenUniqueIds.size()
                        : (byGroup.get(gk) != null ? byGroup.get(gk).size() : 0);
                boolean sel = gk.equals(selectedGroup[0]);
                Button chip = CloudThemeHelper.createPillButton(activity, gk + " (" + cnt + ")", sel);
                chip.setTextSize(11.5f);
                chip.setSingleLine(true);
                chip.setPadding(CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 6),
                        CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 6));
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cLp.rightMargin = CloudThemeHelper.dp(activity, 6);
                chip.setOnClickListener(v -> {
                    selectedGroup[0] = gk;
                    renderAll[0].run();
                });
                groupBar.addView(chip, cLp);
            }

            // 按当前分组 + 搜索词筛选列表
            list.removeAllViews();
            String q = etSearch.getText() == null ? "" : etSearch.getText().toString().trim().toLowerCase(java.util.Locale.US);

            if (q.isEmpty() && "全部".equals(selectedGroup[0])) {
                RadioButton rbClear = new RadioButton(activity);
                rbClear.setText("不单独指定（跟随角色表或默认逻辑）");
                rbClear.setTextSize(12.5f);
                rbClear.setTextColor(CloudThemeHelper.textPrimary(activity));
                rbClear.setChecked(curVoice.isEmpty());
                rbClear.setPadding(CloudThemeHelper.dp(activity, 4), CloudThemeHelper.dp(activity, 8),
                        CloudThemeHelper.dp(activity, 4), CloudThemeHelper.dp(activity, 8));
                rbClear.setOnClickListener(v -> {
                    setBookSelfVoice(activity, clean, "");
                    CloudThemeHelper.safeDismissDialog(dlg);
                    Toast.makeText(activity, "已清除《" + clean + "》的第一人称音色绑定", Toast.LENGTH_SHORT).show();
                    if (onPicked != null) onPicked.run();
                });
                list.addView(rbClear);
            }

            java.util.List<String[]> source = "全部".equals(selectedGroup[0]) ? entries : byGroup.get(selectedGroup[0]);
            java.util.Set<String> shownIds = new java.util.LinkedHashSet<>();
            int shownCount = 0;
            if (source != null) {
                for (final String[] row : source) {
                    String grp = row[0];
                    String disp = row[1];
                    final String vid = row[2];
                    if ("全部".equals(selectedGroup[0]) && !shownIds.add(vid)) continue;
                    if (!q.isEmpty()) {
                        String hay = (grp + " " + disp + " " + vid).toLowerCase(java.util.Locale.US);
                        if (!hay.contains(q)) continue;
                    }
                    shownCount++;
                    boolean isCur = vid.equals(curVoice);
                    LinearLayout item = new LinearLayout(activity);
                    item.setOrientation(LinearLayout.VERTICAL);
                    item.setPadding(CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 8),
                            CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 8));

                    TextView tvTop = new TextView(activity);
                    tvTop.setText((isCur ? "✓ " : "") + disp);
                    tvTop.setTextSize(13.5f);
                    tvTop.setTextColor(isCur ? CloudThemeHelper.primary(activity) : CloudThemeHelper.textPrimary(activity));
                    item.addView(tvTop);

                    TextView tvBot = new TextView(activity);
                    tvBot.setText("[" + grp + "] " + vid);
                    tvBot.setTextSize(11f);
                    tvBot.setTextColor(CloudThemeHelper.textSecondary(activity));
                    item.addView(tvBot);

                    item.setOnClickListener(v -> {
                        setBookSelfVoice(activity, clean, vid);
                        CloudThemeHelper.safeDismissDialog(dlg);
                        Toast.makeText(activity, "已将《" + clean + "》的「我」绑定为：" + disp, Toast.LENGTH_SHORT).show();
                        if (onPicked != null) onPicked.run();
                    });
                    list.addView(item);
                }
            }
            if (shownCount == 0) {
                TextView empty = new TextView(activity);
                empty.setText("未匹配到音色，试试更换分组或搜索词");
                empty.setTextSize(12.5f);
                empty.setTextColor(CloudThemeHelper.textSecondary(activity));
                empty.setPadding(CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 16),
                        CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 16));
                list.addView(empty);
            }
        };

        etSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) { renderAll[0].run(); }
        });

        renderAll[0].run();
        CloudThemeHelper.safeShowDialog(activity, dlg);
    }

    private static void runTemplateWithMode(final Activity activity, final Button triggerBtn,
                                              final String restoreLabel, final int poolMode,
                                              final Runnable onAfter) {
        if (triggerBtn != null) {
            triggerBtn.setEnabled(false);
            if (restoreLabel != null) triggerBtn.setText("处理中...");
        }
        boolean accepted = SynthesisLimiter.runCriticalBackground(() -> {
            final RoleTemplateHelper.TemplateResult res =
                    RoleTemplateHelper.completeTemplates(activity.getApplicationContext(), poolMode);
            CloudThemeHelper.safeRunOnUi(activity, () -> {
                if (triggerBtn != null) {
                    triggerBtn.setEnabled(true);
                    if (restoreLabel != null) triggerBtn.setText(restoreLabel);
                }
                Toast.makeText(activity, res.message, Toast.LENGTH_LONG).show();
                if (onAfter != null) onAfter.run();
            });
        });
        if (!accepted && triggerBtn != null) {
            triggerBtn.setEnabled(true);
            if (restoreLabel != null) triggerBtn.setText(restoreLabel);
            Toast.makeText(activity, "后台任务队列繁忙，请稍后重试", Toast.LENGTH_SHORT).show();
        }
    }

    private static void showBatchClearDialog(final Activity activity, final Runnable onAfter) {
        if (activity == null || activity.isFinishing()) return;
        final int[] counts = new int[]{-1, -1, -1};
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "清理与重置", null);

        TextView tvWarn = new TextView(activity);
        tvWarn.setText("清空前会自动保存一份本地快照，可随时撤销恢复");
        tvWarn.setTextSize(12f);
        tvWarn.setTextColor(CloudThemeHelper.textSecondary(activity));
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wLp.bottomMargin = CloudThemeHelper.dp(activity, 10);
        outer.addView(tvWarn, wLp);

        final Button btnClearPool = CloudThemeHelper.createPillButton(activity, "一键清空声音池（统计中…）", false);
        btnClearPool.setTextSize(12.5f);
        btnClearPool.setTextColor(0xFFC62828);
        outer.addView(btnClearPool, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Button btnClearPairs = CloudThemeHelper.createPillButton(activity, "一键清空分配表 · 全部书（统计中…）", false);
        btnClearPairs.setTextSize(12.5f);
        btnClearPairs.setTextColor(0xFFC62828);
        LinearLayout.LayoutParams p2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p2Lp.topMargin = CloudThemeHelper.dp(activity, 8);
        outer.addView(btnClearPairs, p2Lp);

        final Button btnClearRoles = CloudThemeHelper.createPillButton(activity, "一键清空角色管理（统计中…）", false);
        btnClearRoles.setTextSize(12.5f);
        btnClearRoles.setTextColor(0xFFC62828);
        LinearLayout.LayoutParams p3Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p3Lp.topMargin = CloudThemeHelper.dp(activity, 8);
        outer.addView(btnClearRoles, p3Lp);

        Button btnUndo = null;
        if (RoleTemplateHelper.hasClearSnapshot(activity)) {
            String sum = RoleTemplateHelper.getClearSnapshotSummary(activity);
            String undoLabel = TextUtils.isEmpty(sum) ? "撤销上次清空（恢复快照）" : ("撤销上次清空（" + sum + "）");
            btnUndo = CloudThemeHelper.createPillButton(activity, undoLabel, true);
            btnUndo.setTextSize(12f);
            LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            uLp.topMargin = CloudThemeHelper.dp(activity, 10);
            outer.addView(btnUndo, uLp);
        }

        Button btnCancel = CloudThemeHelper.createPillButton(activity, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = CloudThemeHelper.dp(activity, 8);
        outer.addView(btnCancel, cLp);

        final Dialog dlg = CloudThemeHelper.createMd3Dialog(activity, outer);
        if (btnUndo != null) {
            btnUndo.setOnClickListener(v -> {
                CloudThemeHelper.safeDismissDialog(dlg);
                boolean ok = SynthesisLimiter.runCriticalBackground(() -> {
                    final String msg = RoleTemplateHelper.restoreLastClearSnapshots(activity.getApplicationContext());
                    CloudThemeHelper.safeRunOnUi(activity, () -> {
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
                        if (onAfter != null) onAfter.run();
                    });
                });
                if (!ok) {
                    Toast.makeText(activity, "后台任务队列繁忙，请稍后重试", Toast.LENGTH_SHORT).show();
                }
            });
        }
        btnCancel.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dlg));
        btnClearPool.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dlg);
            String cText = counts[0] >= 0 ? (" " + counts[0] + " 条") : "全部";
            confirmBatchClearAction(activity, "确认清空声音池？",
                    "将彻底删除宿主声音池表中的" + cText + "音色及本地缓存文件，清空后可再点「补全模板」重建。",
                    0, onAfter);
        });
        btnClearPairs.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dlg);
            String cText = counts[1] >= 0 ? (" " + counts[1] + " 条") : "全部";
            confirmBatchClearAction(activity, "确认清空全部分配表？",
                    "将删除所有书籍的" + cText + "角色→音色分配记录（不可撤销，建议先备份）。",
                    1, onAfter);
        });
        btnClearRoles.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dlg);
            String cText = counts[2] >= 0 ? (" " + counts[2] + " 条") : "全部";
            confirmBatchClearAction(activity, "确认清空角色管理？",
                    "将删除「角色管理」里的" + cText + "角色规则（不可撤销），清空后可再点「补全模板」重建。",
                    2, onAfter);
        });
        CloudThemeHelper.safeShowDialog(activity, dlg);

        SynthesisLimiter.runCriticalBackground(() -> {
            final int[] live = RoleTemplateHelper.countClearTargets(activity.getApplicationContext());
            CloudThemeHelper.safeRunOnUi(activity, () -> {
                counts[0] = live[0];
                counts[1] = live[1];
                counts[2] = live[2];
                btnClearPool.setText("一键清空声音池（当前 " + live[0] + " 条）");
                btnClearPairs.setText("一键清空分配表 · 全部书（当前 " + live[1] + " 条）");
                btnClearRoles.setText("一键清空角色管理（当前 " + live[2] + " 条）");
            });
        });
    }

    private static void confirmBatchClearAction(final Activity activity, String title, String msg,
                                                final int targetType, final Runnable onAfter) {
        if (activity == null || activity.isFinishing()) return;
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, title, null);
        TextView tvMsg = new TextView(activity);
        tvMsg.setText(msg);
        tvMsg.setTextSize(12.5f);
        tvMsg.setTextColor(CloudThemeHelper.textPrimary(activity));
        outer.addView(tvMsg);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = CloudThemeHelper.dp(activity, 12);
        row.setLayoutParams(rLp);

        Button btnNo = CloudThemeHelper.createPillButton(activity, "取消", false);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nLp.rightMargin = CloudThemeHelper.dp(activity, 8);
        row.addView(btnNo, nLp);

        Button btnYes = CloudThemeHelper.createPillButton(activity, "确认清空", true);
        row.addView(btnYes, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        outer.addView(row);

        final Dialog dlg = CloudThemeHelper.createMd3Dialog(activity, outer);
        btnNo.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dlg));
        btnYes.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dlg);
            boolean accepted = SynthesisLimiter.runCriticalBackground(() -> {
                android.content.Context appCtx = activity.getApplicationContext();
                final boolean snapSaved = RoleTemplateHelper.saveClearSnapshotForTarget(appCtx, targetType);
                String[] err = new String[1];
                final int removed;
                final String label;
                if (targetType == 0) {
                    removed = RoleTemplateHelper.clearVoicePoolCompletely(appCtx, err);
                    label = "声音池";
                } else if (targetType == 1) {
                    removed = RoleTemplateHelper.clearVoicePairsCompletely(activity.getApplicationContext(), err);
                    label = "分配表";
                } else {
                    removed = RoleTemplateHelper.clearRoleRulesCompletely(activity.getApplicationContext(), err);
                    label = "角色管理";
                }
                final String errMsg = err[0];
                CloudThemeHelper.safeRunOnUi(activity, () -> {
                    String snapHint = snapSaved ? "，已自动快照" : "";
                    String toast = TextUtils.isEmpty(errMsg)
                            ? ("已清空" + label + "（共 " + removed + " 条" + snapHint + "）")
                            : ("清空" + label + "完成（" + removed + " 条" + snapHint + "），部分异常：" + errMsg);
                    Toast.makeText(activity, toast, Toast.LENGTH_LONG).show();
                    if (onAfter != null) onAfter.run();
                });
            });
            if (!accepted) {
                Toast.makeText(activity, "后台任务队列繁忙，请稍后重试", Toast.LENGTH_SHORT).show();
            }
        });
        CloudThemeHelper.safeShowDialog(activity, dlg);
    }

    private static void showVoicePoolDbChoiceDialog(final Activity activity, int staleCount,
                                                    final Runnable onKeepDb, final Runnable onRebuild) {
        if (activity == null || activity.isFinishing()) return;
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "声音池状态确认", null);
        TextView tvMsg = new TextView(activity);
        tvMsg.setText("当前界面声音池为空，但本地数据库仍有 " + staleCount
                + " 条记录（可能是刚启动尚未加载，也可能是你刚删空了分组但数据库有残留）。\n\n请选择处理方式：");
        tvMsg.setTextSize(12.5f);
        tvMsg.setTextColor(CloudThemeHelper.textPrimary(activity));
        outer.addView(tvMsg);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = CloudThemeHelper.dp(activity, 12);
        row.setLayoutParams(rLp);

        Button btnKeep = CloudThemeHelper.createPillButton(activity, "保留旧库", false);
        btnKeep.setTextSize(12f);
        btnKeep.setSingleLine(true);
        LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        kLp.rightMargin = CloudThemeHelper.dp(activity, 8);
        row.addView(btnKeep, kLp);

        Button btnRebuild = CloudThemeHelper.createPillButton(activity, "清空残留并重建", true);
        btnRebuild.setTextSize(12f);
        btnRebuild.setSingleLine(true);
        row.addView(btnRebuild, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        outer.addView(row);

        Button btnCancel = CloudThemeHelper.createPillButton(activity, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = CloudThemeHelper.dp(activity, 6);
        outer.addView(btnCancel, cLp);

        final Dialog dlg = CloudThemeHelper.createMd3Dialog(activity, outer);
        btnKeep.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dlg);
            if (onKeepDb != null) onKeepDb.run();
        });
        btnRebuild.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dlg);
            if (onRebuild != null) onRebuild.run();
        });
        btnCancel.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dlg));
        CloudThemeHelper.safeShowDialog(activity, dlg);
    }

    public static boolean isGroupByBookEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_GROUP_BY_BOOK, true);
    }

    public static boolean isAutoFollowReaderBookEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_FOLLOW_READER_BOOK, true);
    }

    public static void setAutoFollowReaderBookEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_FOLLOW_READER_BOOK, enabled).apply();
    }

    public static String formatBookGroupPrefix(String bookName) {
        String clean = cleanBookName(bookName);
        return clean.isEmpty() ? "" : ("《" + clean + "》");
    }

    public static String extractBookNameFromPersonKey(String personKey) {
        if (personKey == null) return "";
        int plus = personKey.indexOf('+');
        if (plus <= 0) return "";
        String prefix = personKey.substring(0, plus).trim();
        if (prefix.startsWith("《") && prefix.endsWith("》") && prefix.length() >= 3) {
            return cleanBookName(prefix);
        }
        return "";
    }

    /** 从 {@code 《书名》+人名} 里取出人名（与 DialogueContextTracker.stripBookPrefix 保持同一契约：无前缀时原样返回去空白文本，null/空串返回空串）。 */
    public static String stripBookPrefix(String personKey) {
        return DialogueContextTracker.stripBookPrefix(personKey);
    }

    public static boolean isBookGroupPersonKey(String personKey) {
        return !extractBookNameFromPersonKey(personKey).isEmpty();
    }

    public static java.util.Map<String, Integer> listKnownBookCounts(Context ctx) {
        java.util.LinkedHashMap<String, Integer> map = new java.util.LinkedHashMap<>();
        String cur = getActiveBookName(ctx);
        if (!cur.isEmpty()) map.put(cur, 0);
        try {
            // fix117：改读自有角色绑定表（HostBridge 首次从宿主 VoicePair 迁移）
            for (String[] pair : HostBridge.loadAllVoicePairs()) {
                if (pair == null || pair.length < 1) continue;
                String b = extractBookNameFromPersonKey(pair[0]);
                if (!b.isEmpty()) {
                    map.put(b, map.getOrDefault(b, 0) + 1);
                }
            }
        } catch (Throwable ignored) {}
        return map;
    }

    public static java.util.List<String> listKnownBookNames(Context ctx) {
        return new java.util.ArrayList<>(listKnownBookCounts(ctx).keySet());
    }

    public static void showActiveBookSelectorDialog(final Activity activity, final Runnable onChanged) {
        if (activity == null || activity.isFinishing()) return;
        ReaderBookDetector.forceSyncActiveBookFromReader(activity);

        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "当前在听小说（分配表分组）", null);
        LinearLayout card = CloudThemeHelper.createCard(activity);

        TextView tvHint = new TextView(activity);
        tvHint.setText("选择当前在听的小说后，同名角色只优先命中本书分组，后台静默分析也会自动归入该书名下；点右侧「删除」可单独清理该书目：");
        tvHint.setTextSize(12.5f);
        tvHint.setTextColor(CloudThemeHelper.textSecondary(activity));
        card.addView(tvHint);

        LinearLayout autoFollowRow = new LinearLayout(activity);
        autoFollowRow.setOrientation(LinearLayout.HORIZONTAL);
        autoFollowRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams afLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        afLp.topMargin = CloudThemeHelper.dp(activity, 6);
        autoFollowRow.setLayoutParams(afLp);

        final CheckBox cbAutoFollow = new CheckBox(activity);
        cbAutoFollow.setText("自动跟随阅读器书名");
        cbAutoFollow.setTextSize(13f);
        cbAutoFollow.setTextColor(CloudThemeHelper.textPrimary(activity));
        cbAutoFollow.setChecked(isAutoFollowReaderBookEnabled(activity));
        cbAutoFollow.setOnCheckedChangeListener((buttonView, isChecked) ->
                setAutoFollowReaderBookEnabled(activity, isChecked));
        autoFollowRow.addView(cbAutoFollow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView tvPermBtn = new TextView(activity);
        boolean listenerGranted = ReaderBookDetector.isNotificationListenerEnabled(activity);
        boolean listenerConnected = listenerGranted && ReaderBookDetector.isNotificationListenerConnected();
        tvPermBtn.setText(!listenerGranted ? "去授权" : (listenerConnected ? "已授权" : "重连中"));
        tvPermBtn.setTextSize(11.5f);
        tvPermBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tvPermBtn.setTextColor(!listenerGranted
                ? CloudThemeHelper.onPrimaryContainer(activity)
                : (listenerConnected
                    ? android.graphics.Color.parseColor("#146C2E")
                    : android.graphics.Color.parseColor("#B26A00")));
        android.graphics.drawable.GradientDrawable permBg = new android.graphics.drawable.GradientDrawable();
        permBg.setCornerRadius(CloudThemeHelper.dp(activity, 10));
        permBg.setColor(!listenerGranted
                ? CloudThemeHelper.primaryContainer(activity)
                : (listenerConnected
                    ? android.graphics.Color.parseColor("#1F146C2E")
                    : android.graphics.Color.parseColor("#1FB26A00")));
        tvPermBtn.setBackground(permBg);
        tvPermBtn.setPadding(CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 4),
                CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 4));
        tvPermBtn.setOnClickListener(v -> {
            if (!ReaderBookDetector.openNotificationListenerSettings(activity)) {
                Toast.makeText(activity, "请在系统设置 -> 通知使用权 中开启 MultiTTS", Toast.LENGTH_SHORT).show();
            }
        });
        autoFollowRow.addView(tvPermBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(autoFollowRow);

        TextView tvAutoStatus = new TextView(activity);
        String lastDetected = ReaderBookDetector.getLastDetectedBook();
        boolean protocolActive = ReaderBookDetector.hasRecentProtocolSync(30_000L);
        if (protocolActive) {
            tvAutoStatus.setText("已通过 Legado 从属协议同步"
                    + (lastDetected != null && !lastDetected.isEmpty()
                        ? ": 《" + lastDetected + "》" : "当前书名")
                    + "，不依赖通知使用权");
        } else if (listenerGranted && !listenerConnected) {
            tvAutoStatus.setText("通知权限已开，但系统监听服务暂未连接（正在自动重连）；如持续显示「重连中」，请点右侧重新开关一次");
        } else if (listenerGranted) {
            String detail = ReaderBookDetector.getLastSyncDetail();
            if (lastDetected != null && !lastDetected.isEmpty()) {
                tvAutoStatus.setText("已开启通知监听 · 最近识别: 《" + lastDetected + "》");
            } else if (detail != null && !detail.isEmpty()) {
                tvAutoStatus.setText(detail);
            } else {
                tvAutoStatus.setText("已开启通知监听 · 播放小说时自动切换（已屏蔽音乐/视频/聊天软件）");
            }
        } else {
            tvAutoStatus.setText("未授权通知使用权：点右侧「去授权」开启后，可在切书时自动跟随阅读器");
        }
        tvAutoStatus.setTextSize(11.5f);
        tvAutoStatus.setTextColor(CloudThemeHelper.textSecondary(activity));
        card.addView(tvAutoStatus);

        final android.widget.EditText etNew = new android.widget.EditText(activity);
        etNew.setHint("或输入新书名（留空代表下方所选）");
        etNew.setSingleLine(true);
        etNew.setTextSize(13.5f);
        etNew.setTextColor(CloudThemeHelper.textPrimary(activity));
        etNew.setHintTextColor(CloudThemeHelper.textSecondary(activity));
        card.addView(etNew);

        ScrollView listScroll = new ScrollView(activity);
        // 书目多时给列表一个明确高度上限，否则弹窗会按内容撑高并把下方按钮裁出屏幕。
        int listH = Math.max(CloudThemeHelper.dp(activity, 120),
                Math.min(CloudThemeHelper.dp(activity, 260),
                        (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.30f)));
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, listH);
        lsLp.topMargin = CloudThemeHelper.dp(activity, 4);
        listScroll.setLayoutParams(lsLp);

        final LinearLayout listContainer = new LinearLayout(activity);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(listContainer);
        card.addView(listScroll);
        outer.addView(card);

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
        Button btnSave = CloudThemeHelper.createPillButton(activity, "确定", true);
        btnRow.addView(btnSave, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        outer.addView(btnRow);

        LinearLayout shareRow = new LinearLayout(activity);
        shareRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = CloudThemeHelper.dp(activity, 6);
        shareRow.setLayoutParams(srLp);

        Button btnShareBook = CloudThemeHelper.createPillButton(activity, "分享本书配角（脱敏）", false);
        btnShareBook.setTextSize(11.5f);
        btnShareBook.setSingleLine(true);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sbLp.rightMargin = CloudThemeHelper.dp(activity, 6);
        shareRow.addView(btnShareBook, sbLp);

        Button btnImportBook = CloudThemeHelper.createPillButton(activity, "粘贴导入", false);
        btnImportBook.setTextSize(11.5f);
        btnImportBook.setSingleLine(true);
        shareRow.addView(btnImportBook, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));
        outer.addView(shareRow);

        Button btnSelfVoice = CloudThemeHelper.createPillButton(activity, "「我」的声音（第一人称）", false);
        btnSelfVoice.setTextSize(11.5f);
        btnSelfVoice.setSingleLine(true);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svLp.topMargin = CloudThemeHelper.dp(activity, 6);
        outer.addView(btnSelfVoice, svLp);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        final String[] selectedBook = new String[]{getActiveBookName(activity)};

        btnSelfVoice.setOnClickListener(v -> {
            String targetBook = selectedBook[0];
            if (targetBook == null || targetBook.isEmpty()) targetBook = getActiveBookName(activity);
            showBookSelfVoicePicker(activity, targetBook, onChanged);
        });
        final java.util.List<RadioButton> allRadios = new java.util.ArrayList<>();
        final Runnable[] rebuildList = new Runnable[1];

        btnShareBook.setOnClickListener(v -> {
            String targetBook = selectedBook[0];
            if (targetBook == null || targetBook.isEmpty()) targetBook = getActiveBookName(activity);
            if (targetBook.isEmpty()) {
                Toast.makeText(activity, "请先选择一本书籍再分享", Toast.LENGTH_SHORT).show();
                return;
            }
            String json = CloudBackupManager.exportSingleBookSchemeJson(activity, targetBook);
            if (json.isEmpty()) {
                Toast.makeText(activity, "本书暂无可导出的角色分配", Toast.LENGTH_SHORT).show();
                return;
            }
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("MultiTTS Book Scheme", json));
                Toast.makeText(activity, "已复制《" + targetBook + "》脱敏配角方案（不含任何 API Key）", Toast.LENGTH_LONG).show();
            }
        });
        btnImportBook.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip() == null
                    || cm.getPrimaryClip().getItemCount() == 0
                    || cm.getPrimaryClip().getItemAt(0).getText() == null) {
                Toast.makeText(activity, "剪贴板为空，请先复制书单 JSON", Toast.LENGTH_SHORT).show();
                return;
            }
            String clip = cm.getPrimaryClip().getItemAt(0).getText().toString();
            int n = CloudBackupManager.importSingleBookSchemeJson(activity, clip);
            Toast.makeText(activity, n > 0 ? ("已导入 " + n + " 条角色音色映射") : "未识别到有效的书单方案 JSON", Toast.LENGTH_SHORT).show();
            if (n > 0) {
                if (rebuildList[0] != null) rebuildList[0].run();
                if (onChanged != null) onChanged.run();
            }
        });
        rebuildList[0] = () -> {
            listContainer.removeAllViews();
            allRadios.clear();
            java.util.Map<String, Integer> bookCounts = listKnownBookCounts(activity);
            String curSel = selectedBook[0];
            if (!curSel.isEmpty() && !bookCounts.containsKey(curSel)) {
                curSel = "";
                selectedBook[0] = "";
            }

            final RadioButton rbNone = new RadioButton(activity);
            rbNone.setText("通用（不限定当前小说）");
            rbNone.setTextSize(13.5f);
            rbNone.setTextColor(CloudThemeHelper.textPrimary(activity));
            rbNone.setChecked(curSel.isEmpty());
            allRadios.add(rbNone);
            rbNone.setOnClickListener(v -> {
                selectedBook[0] = "";
                for (RadioButton r : allRadios) r.setChecked(r == rbNone);
            });
            listContainer.addView(rbNone);

            for (java.util.Map.Entry<String, Integer> entry : bookCounts.entrySet()) {
                final String b = entry.getKey();
                final int cnt = entry.getValue() != null ? entry.getValue() : 0;

                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.topMargin = CloudThemeHelper.dp(activity, 2);
                row.setLayoutParams(rLp);

                final RadioButton rb = new RadioButton(activity);
                rb.setText("《" + b + "》 (" + cnt + " 个角色)");
                rb.setTextSize(13.5f);
                rb.setTextColor(CloudThemeHelper.textPrimary(activity));
                rb.setChecked(b.equals(curSel));
                allRadios.add(rb);
                rb.setOnClickListener(v -> {
                    selectedBook[0] = b;
                    for (RadioButton r : allRadios) r.setChecked(r == rb);
                });
                row.addView(rb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView tvDel = new TextView(activity);
                tvDel.setText("删除");
                tvDel.setTextSize(11.5f);
                tvDel.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                tvDel.setTextColor(android.graphics.Color.parseColor("#B3261E"));
                android.graphics.drawable.GradientDrawable delBg = new android.graphics.drawable.GradientDrawable();
                delBg.setCornerRadius(CloudThemeHelper.dp(activity, 10));
                delBg.setColor(android.graphics.Color.parseColor("#1FB3261E"));
                tvDel.setBackground(delBg);
                tvDel.setPadding(CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 4),
                        CloudThemeHelper.dp(activity, 10), CloudThemeHelper.dp(activity, 4));
                tvDel.setOnClickListener(v -> {
                    LinearLayout cOuter = CloudThemeHelper.createDialogShell(activity, "删除书目「《" + b + "》」", null);
                    LinearLayout cCard = CloudThemeHelper.createCard(activity);
                    TextView cMsg = new TextView(activity);
                    cMsg.setText("确定要删除《" + b + "》下的 " + cnt + " 个角色分配吗？\n不会影响其他小说或通用角色。");
                    cMsg.setTextSize(13.5f);
                    cMsg.setTextColor(CloudThemeHelper.textPrimary(activity));
                    cCard.addView(cMsg);
                    cOuter.addView(cCard);

                    LinearLayout cBtnRow = new LinearLayout(activity);
                    cBtnRow.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams cbrLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    cbrLp.topMargin = CloudThemeHelper.dp(activity, 6);
                    cBtnRow.setLayoutParams(cbrLp);
                    Button cCancel = CloudThemeHelper.createPillButton(activity, "取消", false);
                    LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    ccLp.rightMargin = CloudThemeHelper.dp(activity, 8);
                    cBtnRow.addView(cCancel, ccLp);
                    Button cOk = CloudThemeHelper.createPillButton(activity, "确认删除", true);
                    cBtnRow.addView(cOk, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));
                    cOuter.addView(cBtnRow);

                    final Dialog confirmDlg = CloudThemeHelper.createMd3Dialog(activity, cOuter);
                    cCancel.setOnClickListener(cv -> CloudThemeHelper.safeDismissDialog(confirmDlg));
                    cOk.setOnClickListener(cv -> {
                        CloudThemeHelper.safeDismissDialog(confirmDlg);
                        SynthesisLimiter.runCriticalBackground(() -> {
                            int removed = HostBridge.deleteBookVoicePairs(activity.getApplicationContext(), b);
                            if (b.equals(getActiveBookName(activity))) {
                                setActiveBookName(activity, "");
                            }
                            if (b.equals(selectedBook[0])) {
                                selectedBook[0] = "";
                            }
                            CloudThemeHelper.safeRunOnUi(activity, () -> {
                                rebuildList[0].run();
                                if (onChanged != null) onChanged.run();
                                Toast.makeText(activity, "已删除《" + b + "》共 " + removed + " 个角色", Toast.LENGTH_SHORT).show();
                            });
                        });
                    });
                    CloudThemeHelper.safeShowDialog(activity, confirmDlg);
                });
                row.addView(tvDel, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                listContainer.addView(row);
            }
        };

        rebuildList[0].run();
        btnCancel.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        btnSave.setOnClickListener(v -> {
            setAutoFollowReaderBookEnabled(activity, cbAutoFollow.isChecked());
            String typed = etNew.getText() != null ? cleanBookName(etNew.getText().toString()) : "";
            String chosen = !typed.isEmpty() ? typed : selectedBook[0];
            setActiveBookName(activity, chosen);
            CloudThemeHelper.safeDismissDialog(dialog);
            if (onChanged != null) onChanged.run();
            Toast.makeText(activity,
                    chosen.isEmpty() ? "已切为：通用（不限定小说）" : ("当前小说已切换为：《" + chosen + "》"),
                    Toast.LENGTH_SHORT).show();
        });
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    public static boolean shouldUseAiAutoAssign(Context ctx) {
        if (ctx == null) return false;
        return isAutoRoleAnalyzeEnabled(ctx) && AiConfigHelper.isConfigured(ctx);
    }

    private static final String KEY_HOST_SUB_BACKED_UP = "host_sub_prefs_backed_up";
    private static final String KEY_BACKUP_RECORD_VOICE = "backup_config_record_voice";
    private static final String KEY_BACKUP_RECORD_TEXT = "backup_config_record_text";
    private static final String KEY_BACKUP_CONTINUE_DIALOGUE = "backup_config_continue_dialogue";

    private static final java.util.concurrent.atomic.AtomicBoolean sHostPrefListenerRegistered =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile boolean sSyncingHostPrefs = false;
    private static SharedPreferences.OnSharedPreferenceChangeListener sHostPrefListener;
    private static volatile Runnable sHostUiRefreshHook;

    public static void setHostUiRefreshHook(Runnable hook) {
        sHostUiRefreshHook = hook;
    }

    private static void restoreHostSubPrefsIfBackedUp(Context appCtx, SharedPreferences hostSp) {
        SharedPreferences sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (!sp.getBoolean(KEY_HOST_SUB_BACKED_UP, false)) return;
        boolean recVoice = sp.getBoolean(KEY_BACKUP_RECORD_VOICE, false);
        boolean recText = sp.getBoolean(KEY_BACKUP_RECORD_TEXT, false);
        boolean contDlg = sp.getBoolean(KEY_BACKUP_CONTINUE_DIALOGUE, false);
        sSyncingHostPrefs = true;
        try {
            hostSp.edit()
                    .putBoolean(HOST_PREF_RECORD_VOICE, recVoice)
                    .putBoolean(HOST_PREF_RECORD_TEXT, recText)
                    .putBoolean(HOST_PREF_CONTINUE_DIALOGUE, contDlg)
                    .apply();
        } finally {
            sSyncingHostPrefs = false;
        }
        sp.edit().putBoolean(KEY_HOST_SUB_BACKED_UP, false).apply();
    }

    public static void ensureHostRolePrefSyncRegistered(Context ctx) {
        if (ctx == null) return;
        final Context appCtx = ctx.getApplicationContext();
        if (!sHostPrefListenerRegistered.compareAndSet(false, true)) return;
        try {
            SharedPreferences hostSp = getHostDefaultPrefs(appCtx);
            sHostPrefListener = (sp, key) -> {
                if (sSyncingHostPrefs || key == null) return;
                if (HOST_PREF_AUTO_ASSIGN_ROLE.equals(key)) {
                    boolean hostAutoOn = sp.getBoolean(HOST_PREF_AUTO_ASSIGN_ROLE, false);
                    if (hostAutoOn && isAutoRoleAnalyzeEnabled(appCtx)) {
                        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                                .putString(KEY_ROLE_ASSIGN_MODE, ROLE_ASSIGN_MODE_LEGACY)
                                .putBoolean(KEY_AUTO_ROLE_ANALYZE, false)
                                .apply();
                        restoreHostSubPrefsIfBackedUp(appCtx, sp);
                        sSyncingHostPrefs = true;
                        try {
                            sp.edit().putBoolean(HOST_PREF_AI_AUTO_ROLE, false).apply();
                        } finally {
                            sSyncingHostPrefs = false;
                        }
                        BackgroundRoleAnalyzer.clearPendingBuffer();
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                            try {
                                Runnable hook = sHostUiRefreshHook;
                                if (hook != null) hook.run();
                                Toast.makeText(appCtx, "已开启宿主自动分配，AI 后台人物分析已自动关闭", Toast.LENGTH_SHORT).show();
                            } catch (Throwable ignored) {}
                        });
                    }
                } else if (HOST_PREF_AI_AUTO_ROLE.equals(key)) {
                    boolean wantAi = sp.getBoolean(HOST_PREF_AI_AUTO_ROLE, false);
                    if (wantAi && !AiConfigHelper.isConfigured(appCtx)) {
                        sSyncingHostPrefs = true;
                        try {
                            sp.edit().putBoolean(HOST_PREF_AI_AUTO_ROLE, false).apply();
                        } finally {
                            sSyncingHostPrefs = false;
                        }
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                            try {
                                Runnable hook = sHostUiRefreshHook;
                                if (hook != null) hook.run();
                                Toast.makeText(appCtx, "请先在「AI 模型与服务配置」中配置可用 AI Key，再开启 AI 后台分析", Toast.LENGTH_SHORT).show();
                            } catch (Throwable ignored) {}
                        });
                    } else {
                        applyRoleAssignMode(appCtx, wantAi ? ROLE_ASSIGN_MODE_AI : ROLE_ASSIGN_MODE_LEGACY);
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                            try {
                                Runnable hook = sHostUiRefreshHook;
                                if (hook != null) hook.run();
                                Toast.makeText(
                                        appCtx,
                                        wantAi ? "已开启 AI 静默分析，已接管并锁定下方宿主子开关"
                                               : "已关闭 AI 静默分析，已切回宿主自动分配",
                                        Toast.LENGTH_SHORT).show();
                            } catch (Throwable ignored) {}
                        });
                    }
                } else if (HOST_PREF_RECORD_VOICE.equals(key)
                        || HOST_PREF_RECORD_TEXT.equals(key)
                        || HOST_PREF_CONTINUE_DIALOGUE.equals(key)) {
                    if (sp.getBoolean(key, false) && shouldUseAiAutoAssign(appCtx)) {
                        sSyncingHostPrefs = true;
                        try {
                            sp.edit().putBoolean(key, false).apply();
                        } finally {
                            sSyncingHostPrefs = false;
                        }
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                            try {
                                Runnable hook = sHostUiRefreshHook;
                                if (hook != null) hook.run();
                                Toast.makeText(appCtx, "当前由 AI 后台人物分析接管，请先关闭「AI 边读边静默分析新人物」或开启「自动分配声音」切回宿主模式", Toast.LENGTH_SHORT).show();
                            } catch (Throwable ignored) {}
                        });
                    }
                }
            };
            hostSp.registerOnSharedPreferenceChangeListener(sHostPrefListener);
        } catch (Throwable ignored) {
            sHostPrefListenerRegistered.set(false);
        }
    }

    public static void syncAiSwitchPrefToHost(Context ctx) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext();
        SharedPreferences hostSp = getHostDefaultPrefs(appCtx);
        boolean aiActive = shouldUseAiAutoAssign(appCtx);
        if (hostSp.getBoolean(HOST_PREF_AI_AUTO_ROLE, false) != aiActive) {
            sSyncingHostPrefs = true;
            try {
                hostSp.edit().putBoolean(HOST_PREF_AI_AUTO_ROLE, aiActive).apply();
            } finally {
                sSyncingHostPrefs = false;
            }
        }
    }

    public static void syncHostAutoAssignPrefs(Context ctx) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext();
        ensureHostRolePrefSyncRegistered(appCtx);
        boolean useAi = shouldUseAiAutoAssign(appCtx);
        SharedPreferences hostSp = getHostDefaultPrefs(appCtx);
        SharedPreferences sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        sSyncingHostPrefs = true;
        try {
            SharedPreferences.Editor hostEd = hostSp.edit();
            if (useAi) {
                if (!sp.getBoolean(KEY_HOST_SUB_BACKED_UP, false)) {
                    sp.edit()
                            .putBoolean(KEY_BACKUP_RECORD_VOICE, hostSp.getBoolean(HOST_PREF_RECORD_VOICE, false))
                            .putBoolean(KEY_BACKUP_RECORD_TEXT, hostSp.getBoolean(HOST_PREF_RECORD_TEXT, false))
                            .putBoolean(KEY_BACKUP_CONTINUE_DIALOGUE, hostSp.getBoolean(HOST_PREF_CONTINUE_DIALOGUE, false))
                            .putBoolean(KEY_HOST_SUB_BACKED_UP, true)
                            .apply();
                }
                hostEd.putBoolean(HOST_PREF_AUTO_ASSIGN_ROLE, false)
                      .putBoolean(HOST_PREF_AI_AUTO_ROLE, true)
                      .putBoolean(HOST_PREF_RECORD_VOICE, false)
                      .putBoolean(HOST_PREF_RECORD_TEXT, false)
                      .putBoolean(HOST_PREF_CONTINUE_DIALOGUE, false);
                hostEd.apply();
            } else {
                hostEd.putBoolean(HOST_PREF_AUTO_ASSIGN_ROLE, true)
                      .putBoolean(HOST_PREF_AI_AUTO_ROLE, false);
                hostEd.apply();
                restoreHostSubPrefsIfBackedUp(appCtx, hostSp);
                BackgroundRoleAnalyzer.clearPendingBuffer();
            }
        } finally {
            sSyncingHostPrefs = false;
        }
    }

    public static String getRoleAssignMode(Context ctx) {
        return shouldUseAiAutoAssign(ctx) ? ROLE_ASSIGN_MODE_AI : ROLE_ASSIGN_MODE_LEGACY;
    }

    public static void applyRoleAssignMode(Context ctx, String mode) {
        if (ctx == null) return;
        boolean wantAi = ROLE_ASSIGN_MODE_AI.equals(mode);
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        sp.edit()
                .putString(KEY_ROLE_ASSIGN_MODE, wantAi ? ROLE_ASSIGN_MODE_AI : ROLE_ASSIGN_MODE_LEGACY)
                .putBoolean(KEY_AUTO_ROLE_ANALYZE, wantAi)
                .apply();
        syncHostAutoAssignPrefs(ctx);
    }

    private static final float TARGET_RMS = 3200.0f;
    private static final long IDLE_WITHOUT_PCM_MS = 15_000L;
    private static final java.util.concurrent.ScheduledExecutorService WATCHDOG_EXEC =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread th = new Thread(r, "multitts-cb-watchdog");
                th.setDaemon(true);
                return th;
            });
    private java.util.concurrent.ScheduledFuture<?> idleWatchdogFuture;
    /** perf177：记录最近一次收到 PCM 的单调时间，避免每个音频块都 cancel/schedule 一次看门狗。 */
    private long lastPcmAtMs;
    /** perf178：看门狗代际，防止旧回调在 start 重入后误触发新一轮请求的超时。 */
    private long idleWatchdogGeneration;
    private static final float GAIN_SMOOTH_REFERENCE_MS = 20.0f;
    private static final ThreadLocal<java.security.MessageDigest> SHA256 = ThreadLocal.withInitial(() -> {
        try {
            return java.security.MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            return null;
        }
    });
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private static long monoTimeMs() {
        return System.nanoTime() / 1_000_000L;
    }

    static float smoothRmsGain(float previousGain, float desiredGain, int sampleValues,
                               int sampleRate, int channelCount, boolean hasPrevious) {
        if (sampleValues <= 0 || sampleRate <= 0) return previousGain;
        int channels = Math.max(1, channelCount);
        double frames = (double) sampleValues / channels;
        double referenceFrames = sampleRate * (GAIN_SMOOTH_REFERENCE_MS / 1000.0);
        double durationRatio = frames / Math.max(1.0, referenceFrames);
        float baseAlpha = hasPrevious
                ? (desiredGain < previousGain ? 0.16f : 0.15f)
                : 0.45f;
        float alpha = (float) (1.0 - Math.pow(1.0 - baseAlpha, durationRatio));
        if (alpha < 0.0f) alpha = 0.0f;
        if (alpha > 1.0f) alpha = 1.0f;
        return previousGain * (1.0f - alpha) + desiredGain * alpha;
    }
    static final class SpeakerGainCache {
        private final int maxEntries;
        private final java.util.LinkedHashMap<String, Float> gains =
                new java.util.LinkedHashMap<String, Float>(16, 0.75f, true);

        SpeakerGainCache(int maxEntries) {
            this.maxEntries = Math.max(1, maxEntries);
        }

        synchronized Float get(String key) {
            return key != null ? gains.get(key) : null;
        }

        synchronized void put(String key, float gain) {
            if (key == null) return;
            gains.put(key, gain);
            while (gains.size() > maxEntries) {
                String eldest = gains.keySet().iterator().next();
                gains.remove(eldest);
            }
        }

        synchronized void clear() {
            gains.clear();
        }

        synchronized java.util.Map<String, Float> snapshot() {
            return new java.util.HashMap<>(gains);
        }

        synchronized int size() {
            return gains.size();
        }
    }

    private static final SpeakerGainCache SPEAKER_GAINS = new SpeakerGainCache(64);
    private static volatile Context sGainPersistCtx = null;
    private static final String KEY_SPEAKER_GAIN_PREFIX = "speaker_gain_v2_";
    private static final long GAIN_PERSIST_MIN_INTERVAL_MS = 20_000L;
    private static final float GAIN_PERSIST_MIN_DELTA = 0.02f;
    /** 按音色分别节流：全局节流会让 20 秒内先后出现的其他角色永远轮不到落盘。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> sGainPersistAtByKey =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile String activeSpeakerKey = "default";
    private volatile float volumeScale = 1.0f;

    public void setVolumeScale(float scale) {
        if (Float.isNaN(scale) || Float.isInfinite(scale)) return;
        this.volumeScale = Math.max(0.0f, Math.min(3.0f, scale));
    }

    /** fix173：用完整键的 SHA-256 做稳定摘要，避免 hashCode 碰撞串用别的角色增益。 */
    static String speakerGainPrefKey(String key) {
        String k = key == null ? "default" : key;
        try {
            java.security.MessageDigest md = SHA256.get();
            if (md == null) md = java.security.MessageDigest.getInstance("SHA-256");
            md.reset();
            byte[] d = md.digest(k.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(KEY_SPEAKER_GAIN_PREFIX.length() + 32);
            sb.append(KEY_SPEAKER_GAIN_PREFIX);
            for (int i = 0; i < 16 && i < d.length; i++) {
                int v = d[i] & 0xFF;
                sb.append(HEX_DIGITS[v >>> 4]).append(HEX_DIGITS[v & 0x0F]);
            }
            return sb.toString();
        } catch (Throwable t) {
            return KEY_SPEAKER_GAIN_PREFIX + Integer.toHexString(k.hashCode()) + "_" + k.length();
        }
    }

    private static Float loadPersistedSpeakerGain(String key) {
        Context ctx = sGainPersistCtx;
        if (ctx == null || key == null) return null;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            float v = sp.getFloat(speakerGainPrefKey(key), -1.0f);
            if (v >= 0.65f && v <= 1.30f) return v;
        } catch (Throwable ignored) {}
        return null;
    }

    private static void persistSpeakerGain(String key, float gain) {
        Context ctx = sGainPersistCtx;
        if (ctx == null || key == null || Float.isNaN(gain) || Float.isInfinite(gain)) return;
        float clamped = Math.max(0.65f, Math.min(1.30f, gain));
        long now = System.currentTimeMillis();
        Long last = sGainPersistAtByKey.get(key);
        if (last != null && now - last < GAIN_PERSIST_MIN_INTERVAL_MS) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String pk = speakerGainPrefKey(key);
            float old = sp.getFloat(pk, -1.0f);
            if (old >= 0.65f && Math.abs(old - clamped) < GAIN_PERSIST_MIN_DELTA) {
                sGainPersistAtByKey.put(key, now);
                return;
            }
            sp.edit().putFloat(pk, clamped).apply();
            sGainPersistAtByKey.put(key, now);
        } catch (Throwable ignored) {}
    }

    /** 清空内存缓存前，把还在 20 秒节流窗口里的增益补写一次，避免丢最后值。 */
    private static void flushSpeakerGains() {
        Context ctx = sGainPersistCtx;
        if (ctx == null) return;
        java.util.Map<String, Float> snap = SPEAKER_GAINS.snapshot();
        if (snap.isEmpty()) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = sp.edit();
            boolean changed = false;
            for (java.util.Map.Entry<String, Float> en : snap.entrySet()) {
                String key = en.getKey();
                Float gain = en.getValue();
                if (key == null || gain == null || Float.isNaN(gain) || Float.isInfinite(gain)) continue;
                float clamped = Math.max(0.65f, Math.min(1.30f, gain));
                String pk = speakerGainPrefKey(key);
                float old = sp.getFloat(pk, -1.0f);
                if (old >= 0.65f && Math.abs(old - clamped) < GAIN_PERSIST_MIN_DELTA) continue;
                ed.putFloat(pk, clamped);
                changed = true;
            }
            if (changed) ed.apply();
            sGainPersistAtByKey.clear();
        } catch (Throwable ignored) {}
    }

    static String normalizeSpeakerKey(String key) {
        return (key != null && !key.trim().isEmpty()) ? key.trim() : "default";
    }

    static boolean hasSpeakerKeyChanged(String current, String next) {
        return !normalizeSpeakerKey(current).equals(normalizeSpeakerKey(next));
    }

    public synchronized void setActiveSpeakerKey(String key) {
        String next = normalizeSpeakerKey(key);
        if (hasSpeakerKeyChanged(this.activeSpeakerKey, next)) {
            this.activeSpeakerKey = next;
            if (started) {
                resetForNextSegment();
            }
        }
    }

    public synchronized void resetForNextSegment() {
        if (started && !finished) {
            resetStreamState();
        }
    }

    public static void onHostSegmentBoundary(SynthesisCallback cb) {
        if (cb instanceof AudioPostProcessCallback) {
            ((AudioPostProcessCallback) cb).resetForNextSegment();
        }
    }

    private final SynthesisCallback delegate;
    private final boolean postProcessEnabled;
    private final boolean autoLoudness;
    private final boolean warmEq;
    private final int trailingPauseMs;

    private int sampleRate = 24000;
    private int audioFormat = AudioFormat.ENCODING_PCM_16BIT;
    private int channelCount = 1;
    private boolean started = false;
    private boolean finished = false;
    private boolean hasAudioSinceReset = false;
    private float lastAppliedGain = 1.0f;
    private boolean hasAppliedGain = false;
    private byte[] scratchBuf;
    private int lastOutputSampleLeft = 0;
    private int lastOutputSampleRight = 0;

    // 1-pole DC blocker + anti-click fade-in. 立体声左右各一份，避免交织采样互相污染。
    private float dcPrevX = 0.0f, dcPrevY = 0.0f;
    private float dcPrevXR = 0.0f, dcPrevYR = 0.0f;
    private int samplesProcessed = 0;
    private final boolean fadeInEnabled;
    private boolean hasPendingByte = false;
    private byte pendingByte = 0;
    private final byte[] frameCarry = new byte[4];
    private int frameCarryLen = 0;
    private boolean autoLoudnessRuntime = false;

    synchronized void setAutoLoudnessForTest(boolean enabled) {
        this.autoLoudnessRuntime = enabled;
    }

    // 2-band voice EQ states (mono channel: presence + de-esser)
    private float prX1, prX2, prY1, prY2;
    private float hsX1, hsX2, hsY1, hsY2;
    private float prB0, prB1, prB2, prA1, prA2;
    private float hsB0, hsB1, hsB2, hsA1, hsA2;
    private boolean coeffsInit = false;
    /** 上一次计算 EQ 系数时使用的采样率；不能拿已覆盖的 this.sampleRate 比较，否则换采样率不会重算。 */
    private int eqSampleRate = 0;

    private AudioPostProcessCallback(Context ctx, SynthesisRequest req, SynthesisCallback delegate) {
        this.delegate = delegate;
        CallerProtocol.Request caller = CallerProtocol.current();
        boolean slave = caller != null && caller.slave;
        if (ctx != null) sGainPersistCtx = ctx.getApplicationContext();
        this.fadeInEnabled = (ctx != null) && !slave;
        SharedPreferences sp = ctx != null ? ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) : null;
        this.postProcessEnabled = sp != null && sp.getBoolean(KEY_POST_PROCESS_V2, false);
        // 从属模式：音频后处理、淡入、尾停顿全部由阅读器统一负责，避免和 Legado 叠两层。
        this.autoLoudness = !slave && sp != null && sp.getBoolean(KEY_AUTO_LOUDNESS, true);
        this.autoLoudnessRuntime = this.autoLoudness;
        this.warmEq = false;
        boolean breath = !slave && this.postProcessEnabled && sp.getBoolean(KEY_BREATH_PAUSE, false);
        int pause = 0;
        if (breath && req != null && req.getCharSequenceText() != null) {
            String t = req.getCharSequenceText().toString().trim();
            if (t.endsWith("……") || t.endsWith("...")) {
                pause = 210;
            } else if (t.endsWith("。") || t.endsWith("！") || t.endsWith("？")
                    || t.endsWith(".") || t.endsWith("!") || t.endsWith("?")) {
                pause = 130;
            } else if (t.endsWith("，") || t.endsWith("；") || t.endsWith("：")
                    || t.endsWith(",") || t.endsWith(";") || t.endsWith(":")) {
                pause = 70;
            }
        }
        this.trailingPauseMs = pause;
        float initScale = 1.0f;
        try {
            float rawVol = -1.0f;
            if (req != null && req.getParams() != null && req.getParams().containsKey("volume")) {
                rawVol = req.getParams().getFloat("volume", -1.0f);
            }
            if (rawVol >= 0.0f) {
                initScale = rawVol <= 2.0f ? rawVol : (rawVol / 50.0f);
            } else {
                // fix117：优先读自有 CorePreferences 的全局音量；仅在未配置时兜底宿主 z6.a。
                float ownVol = -1.0f;
                try {
                    org.nobody.multitts.cloud.core.CoreKernel own =
                            org.nobody.multitts.cloud.core.CoreKernel.get();
                    if (own != null) ownVol = own.prefs().getFloat("global_volume", -1.0f);
                } catch (Throwable ignored) {}
                if (ownVol >= 0.0f) {
                    initScale = ownVol / 50.0f;
                } else {
                    Class<?> zaCls = Class.forName("z6.a");
                    Object za = zaCls.getField("a0").get(null);
                    if (za != null) {
                        float hostVol = zaCls.getField("d").getFloat(za);
                        if (hostVol >= 0.0f) initScale = hostVol / 50.0f;
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 从属模式：阅读器统一控制响度，忽略 MultiTTS 全局音量/宿主音量回退，避免隐形倍率叠乘。
        this.volumeScale = effectiveVolumeScale(slave, initScale);
    }

    static float effectiveVolumeScale(boolean slave, float fallbackScale) {
        return slave ? 1.0f : Math.max(0.0f, Math.min(3.0f, fallbackScale));
    }

    public static SynthesisCallback wrap(Context ctx, SynthesisRequest req, SynthesisCallback delegate) {
        // 必须在任何宿主合成分支之前捕获本次请求的从属参数；同一线程后续进入 DirectTtsPipeline。
        CallerProtocol.capture(req);
        CallerProtocol.Request callerRequest = CallerProtocol.current();
        if (ctx != null && callerRequest != null && callerRequest.slave
                && !callerRequest.bookName.isEmpty()) {
            // Legado 主动上报当前朗读书名：即使通知监听没连上或还在用旧书，也立刻切到真实在读的书。
            ReaderBookDetector.applyProtocolBook(ctx, callerRequest.bookName);
        }
        if (ctx != null) {
            HostBridge.ensureRoleCacheCapacity(ctx, 500);
        }
        if (ctx != null && req != null && req.getCharSequenceText() != null
                && !CallerProtocol.isSlaveMode()) {
            BackgroundRoleAnalyzer.onUtterance(ctx, req.getCharSequenceText().toString());
        }
        if (delegate == null) return null;
        if (delegate instanceof AudioPostProcessCallback) return delegate;
        return new AudioPostProcessCallback(ctx, req, delegate);
    }

    public static boolean isAutoRoleAnalyzeEnabled(Context ctx) {
        if (ctx == null) return false;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_ROLE_ANALYZE, false);
    }

    public static boolean isBreathPauseEnabled(Context ctx) {
        return false;
    }

    public static boolean isDialogueTrackerEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_DIALOGUE_TRACKER, true);
    }

    public static boolean isFilterEmphasisQuotesEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_FILTER_EMPHASIS_QUOTES, true);
    }

    public static boolean isAutoFallbackEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_FALLBACK, true);
    }

    /** "宁可断也不换声"：开启后主引擎失败不再偷偷换音色，直接按失败处理。 */
    public static boolean isVoiceLockOnFailure(Context ctx) {
        if (ctx == null) return false;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean("voice_lock_on_failure", false);
    }

    public static void setVoiceLockOnFailure(Context ctx, boolean on) {
        if (ctx == null) return;
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean("voice_lock_on_failure", on).apply();
    }

    public static boolean isContextEmotionEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_CONTEXT_EMOTION, true);
    }

    public static boolean isCloudPrefetchCacheEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_CLOUD_PREFETCH_CACHE, true);
    }

    private void initEqCoeffs(int sr) {
        if (coeffsInit && sr == eqSampleRate) return;
        float fs = Math.max(8000, sr);
        // Band 2: Presence +1.0 dB @ 3000 Hz (Q = 0.9) 温和提亮人声且不发尖破音
        double fcPr = Math.min(3000.0, fs * 0.36);
        double aPr = Math.pow(10.0, 1.0 / 40.0);
        double w0Pr = 2.0 * Math.PI * fcPr / fs;
        double cosPr = Math.cos(w0Pr);
        double alphaPr = Math.sin(w0Pr) / (2.0 * 0.9);
        double a0Pr = 1.0 + alphaPr / aPr;
        prB0 = (float) ((1.0 + alphaPr * aPr) / a0Pr);
        prB1 = (float) ((-2.0 * cosPr) / a0Pr);
        prB2 = (float) ((1.0 - alphaPr * aPr) / a0Pr);
        prA1 = (float) ((-2.0 * cosPr) / a0Pr);
        prA2 = (float) ((1.0 - alphaPr / aPr) / a0Pr);

        // Band 3: Gentle De-esser -0.8 dB @ 6000 Hz (Q = 1.6) 轻微去刺耳齿音且不压高频空气感
        double fc = Math.min(6000.0, fs * 0.43);
        double aHs = Math.pow(10.0, -0.8 / 40.0);
        double w0Hs = 2.0 * Math.PI * fc / fs;
        double cosHs = Math.cos(w0Hs);
        double alphaHs = Math.sin(w0Hs) / (2.0 * 1.6);
        double a0Hs = 1.0 + alphaHs / aHs;
        hsB0 = (float) ((1.0 + alphaHs * aHs) / a0Hs);
        hsB1 = (float) ((-2.0 * cosHs) / a0Hs);
        hsB2 = (float) ((1.0 - alphaHs * aHs) / a0Hs);
        hsA1 = (float) ((-2.0 * cosHs) / a0Hs);
        hsA2 = (float) ((1.0 - alphaHs / aHs) / a0Hs);
        eqSampleRate = sr;
        coeffsInit = true;
    }

    @Override
    public int getMaxBufferSize() {
        return delegate.getMaxBufferSize();
    }

    @Override
    public synchronized int start(int sampleRateInHz, int audioFormat, int channelCount) {
        this.sampleRate = sampleRateInHz > 0 ? sampleRateInHz : 24000;
        this.audioFormat = audioFormat;
        this.channelCount = channelCount > 0 ? channelCount : 1;
        this.started = true;
        this.finished = false;
        resetStreamState();
        initEqCoeffs(this.sampleRate);
        lastPcmAtMs = monoTimeMs();
        armIdleWatchdog(IDLE_WITHOUT_PCM_MS);
        return delegate.start(sampleRateInHz, audioFormat, channelCount);
    }

    private void resetStreamState() {
        hasPendingByte = false;
        pendingByte = 0;
        frameCarryLen = 0;
        dcPrevX = 0.0f;
        dcPrevY = 0.0f;
        dcPrevXR = 0.0f;
        dcPrevYR = 0.0f;
        samplesProcessed = 0;
        hasAudioSinceReset = false;
        lastOutputSampleLeft = 0;
        lastOutputSampleRight = 0;
        lastAppliedGain = 1.0f;
        hasAppliedGain = false;
        prX1 = prX2 = prY1 = prY2 = 0.0f;
        hsX1 = hsX2 = hsY1 = hsY2 = 0.0f;
    }

    @Override
    public synchronized int audioAvailable(byte[] buffer, int offset, int length) {
        if (finished) {
            return TextToSpeech.SUCCESS;
        }
        if (buffer == null || length <= 0 || offset < 0 || offset + length > buffer.length) {
            return delegate.audioAvailable(buffer, offset, length);
        }
        hasAudioSinceReset = true;
        // perf177：只更新时间戳，不在这里取消并重建看门狗任务；看门狗触发时会按空闲时长自行续约。
        lastPcmAtMs = monoTimeMs();
        boolean pcm16 = (audioFormat == AudioFormat.ENCODING_PCM_16BIT || audioFormat == AudioFormat.ENCODING_DEFAULT);
        final float userVolScale = this.volumeScale;
        final boolean needVolScale = Math.abs(userVolScale - 1.0f) > 0.001f;
        final int fadeInFrames = Math.max(32, (Math.max(8000, sampleRate) * 18) / 1000);
        final boolean needFadeIn = fadeInEnabled && samplesProcessed < fadeInFrames;
        if (!pcm16 || (channelCount != 1 && channelCount != 2)
                || (!autoLoudnessRuntime && !needVolScale && !needFadeIn)) {
            return delegate.audioAvailable(buffer, offset, length);
        }

        int frameBytes = channelCount * 2;
        byte[] work;
        int workOff;
        int workLen;
        if (frameCarryLen > 0) {
            int total = frameCarryLen + length;
            work = new byte[total];
            System.arraycopy(frameCarry, 0, work, 0, frameCarryLen);
            System.arraycopy(buffer, offset, work, frameCarryLen, length);
            workOff = 0;
            workLen = total;
            frameCarryLen = 0;
        } else {
            work = buffer;
            workOff = offset;
            workLen = length;
        }

        int usable = (workLen / frameBytes) * frameBytes;
        int rem = workLen - usable;
        if (rem > 0) {
            System.arraycopy(work, workOff + usable, frameCarry, 0, rem);
            frameCarryLen = rem;
        }
        if (usable <= 0) {
            return TextToSpeech.SUCCESS;
        }

        int sampleValues = usable / 2;
        int frames = usable / frameBytes;
        final float limiterThresh = 28500.0f;
        final float limiterHeadroom = 4260.0f; // 32760 - 28500
        float startGain = 1.0f;
        float endGain = 1.0f;
        if (autoLoudnessRuntime) {
            double sumSq = 0.0;
            int peakAbs = 0;
            int voicedSamples = 0;
            for (int i = 0; i < sampleValues; i++) {
                int bi = workOff + (i * 2);
                short s = (short) ((work[bi] & 0xFF) | ((work[bi + 1] & 0xFF) << 8));
                int a = s < 0 ? -s : s;
                if (a > peakAbs) peakAbs = a;
                // fix172：响度只按有效语音帧统计，排除首尾静音/停顿，避免长静音拉低 RMS 把增益推高。
                if (a >= 180) {
                    sumSq += (double) s * (double) s;
                    voicedSamples++;
                }
            }
            float rms = voicedSamples > 0
                    ? (float) Math.sqrt(sumSq / voicedSamples) : 0.0f;

            String key = normalizeSpeakerKey(activeSpeakerKey);
            Float cached = SPEAKER_GAINS.get(key);
            if (cached == null) cached = loadPersistedSpeakerGain(key);
            float targetGain = cached != null ? cached : 1.0f;
            if (rms >= 650.0f) {
                float rawDesired = TARGET_RMS / rms;
                if (rawDesired < 0.65f) rawDesired = 0.65f;
                if (rawDesired > 1.30f) rawDesired = 1.30f;
                targetGain = (cached == null)
                        ? (1.0f * 0.6f + rawDesired * 0.4f)
                        : (cached * 0.82f + rawDesired * 0.18f);
                if (targetGain < 0.65f) targetGain = 0.65f;
                if (targetGain > 1.30f) targetGain = 1.30f;
                SPEAKER_GAINS.put(key, targetGain);
                persistSpeakerGain(key, targetGain);
            }

            startGain = hasAppliedGain ? lastAppliedGain : targetGain;
            endGain = smoothRmsGain(startGain, targetGain, sampleValues, sampleRate, channelCount, hasAppliedGain);
            if (peakAbs > 0 && userVolScale > 0.0f) {
                float maxSafeGain = limiterThresh / (peakAbs * userVolScale);
                if (maxSafeGain < endGain) {
                    endGain = Math.max(0.50f, maxSafeGain);
                }
                if (maxSafeGain < startGain) {
                    startGain = Math.max(0.50f, maxSafeGain);
                }
            }
            lastAppliedGain = endGain;
            hasAppliedGain = true;
        }

        if (scratchBuf == null || scratchBuf.length < usable) {
            scratchBuf = new byte[usable];
        }
        final int baseFrame = samplesProcessed;
        for (int f = 0; f < frames; f++) {
            float t = frames > 1 ? ((float) f / (float) (frames - 1)) : 1.0f;
            float g = (startGain + (endGain - startGain) * t) * userVolScale;
            if (needFadeIn) {
                int absFrame = baseFrame + f;
                if (absFrame < fadeInFrames) {
                    double frac = (double) (absFrame + 1) / (double) fadeInFrames;
                    g *= (float) (0.5 - 0.5 * Math.cos(Math.PI * frac));
                }
            }
            for (int ch = 0; ch < channelCount; ch++) {
                int rel = (f * channelCount + ch) * 2;
                int inIdx = workOff + rel;
                short s = (short) ((work[inIdx] & 0xFF) | ((work[inIdx + 1] & 0xFF) << 8));
                float scaled = s * g;
                float abs = Math.abs(scaled);
                if (abs > limiterThresh) {
                    float excess = abs - limiterThresh;
                    float limited = limiterThresh + limiterHeadroom * (excess / (excess + limiterHeadroom));
                    scaled = scaled >= 0.0f ? limited : -limited;
                }
                int outSample = Math.round(scaled);
                if (outSample > 32767) outSample = 32767;
                if (outSample < -32768) outSample = -32768;
                scratchBuf[rel] = (byte) (outSample & 0xFF);
                scratchBuf[rel + 1] = (byte) ((outSample >>> 8) & 0xFF);
            }
        }
        samplesProcessed = baseFrame + frames;
        return delegate.audioAvailable(scratchBuf, 0, usable);
    }

    static byte[] buildFadeOutSilence(int sampleRate, int channelCount, int totalBytes,
                                      int lastLeft, int lastRight) {
        int channels = Math.max(1, channelCount);
        int evenBytes = Math.max(0, totalBytes & ~1);
        byte[] silence = new byte[evenBytes];
        int frames = evenBytes / (channels * 2);
        if (frames <= 0) return silence;
        int fadeFrames = Math.min(frames, Math.max(1, (Math.max(1, sampleRate) * 6) / 1000));
        for (int frame = 0; frame < fadeFrames; frame++) {
            float gain = 1.0f - ((float) (frame + 1) / (float) fadeFrames);
            for (int channel = 0; channel < channels; channel++) {
                int sample = Math.round((channel == 1 ? lastRight : lastLeft) * gain);
                int index = (frame * channels + channel) * 2;
                silence[index] = (byte) (sample & 0xFF);
                silence[index + 1] = (byte) ((sample >> 8) & 0xFF);
            }
        }
        return silence;
    }

    static int alignedSilenceChunkSize(int preferredMax, int remaining) {
        if (remaining < 2) return 0;
        int max = Math.max(2, Math.min(8192, preferredMax));
        max &= ~1;
        if (max < 2) max = 2;
        return Math.min(max, remaining & ~1);
    }

    private void cancelIdleWatchdog() {
        idleWatchdogGeneration++;
        java.util.concurrent.ScheduledFuture<?> f = idleWatchdogFuture;
        idleWatchdogFuture = null;
        if (f != null) {
            f.cancel(false);
        }
    }

    private void armIdleWatchdog(long delayMs) {
        cancelIdleWatchdog();
        scheduleIdleWatchdog(Math.max(1L, delayMs), idleWatchdogGeneration);
    }

    private void scheduleIdleWatchdog(long delayMs, long generation) {
        idleWatchdogFuture = WATCHDOG_EXEC.schedule(
                () -> onIdleWatchdogTimeout(generation), delayMs, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private void onIdleWatchdogTimeout(long generation) {
        SynthesisCallback target;
        synchronized (AudioPostProcessCallback.this) {
            if (generation != idleWatchdogGeneration) return;
            if (!started || finished) return;
            long idleMs = monoTimeMs() - lastPcmAtMs;
            if (idleMs < IDLE_WITHOUT_PCM_MS) {
                // 期间仍有 PCM 到达：不触发断流错误，按剩余空闲时间续约，避免每个音频块都重建任务。
                scheduleIdleWatchdog(Math.max(1L, IDLE_WITHOUT_PCM_MS - idleMs), generation);
                return;
            }
            finished = true;
            idleWatchdogFuture = null;
            resetStreamState();
            target = delegate;
        }
        TtsDiagnostics.incWatchdogTriggered();
        try {
            target.error(TextToSpeech.ERROR_SYNTHESIS);
        } catch (Throwable ignored) {}
    }

    @Override
    public synchronized int done() {
        hasPendingByte = false;
        if (finished) {
            return TextToSpeech.SUCCESS;
        }
        finished = true;
        cancelIdleWatchdog();
        return delegate.done();
    }

    @Override
    public synchronized void error() {
        if (finished) {
            return;
        }
        finished = true;
        cancelIdleWatchdog();
        resetStreamState();
        delegate.error();
    }

    @Override
    public synchronized void error(int errorCode) {
        if (finished) {
            return;
        }
        finished = true;
        cancelIdleWatchdog();
        resetStreamState();
        delegate.error(errorCode);
    }

    @Override
    public boolean hasStarted() {
        return delegate.hasStarted();
    }

    @Override
    public boolean hasFinished() {
        return delegate.hasFinished();
    }

    private static CheckBox makeStyledCheck(Activity act, String label, boolean checked) {
        CheckBox cb = new CheckBox(act);
        cb.setText(label);
        cb.setChecked(checked);
        cb.setTextSize(13.5f);
        cb.setTextColor(CloudThemeHelper.textPrimary(act));
        int p = CloudThemeHelper.dp(act, 4);
        cb.setPadding(p, p, p, p);
        return cb;
    }

    public static void showSettingsDialog(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        final SharedPreferences sp = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "AI合成中枢", null);
        ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 卡片 0：顶部当前小说状态卡（可点击切书）
        ReaderBookDetector.forceSyncActiveBookFromReader(activity);
        LinearLayout cardBook = CloudThemeHelper.createCard(activity);
        LinearLayout bookRow = new LinearLayout(activity);
        bookRow.setOrientation(LinearLayout.HORIZONTAL);
        bookRow.setGravity(android.view.Gravity.CENTER_VERTICAL);

        LinearLayout bookTextCol = new LinearLayout(activity);
        bookTextCol.setOrientation(LinearLayout.VERTICAL);
        final TextView tvBookTitle = new TextView(activity);
        tvBookTitle.setTextSize(14.5f);
        tvBookTitle.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        tvBookTitle.setTextColor(CloudThemeHelper.textPrimary(activity));

        final TextView tvBookSub = new TextView(activity);
        tvBookSub.setTextSize(11.5f);
        tvBookSub.setTextColor(CloudThemeHelper.textSecondary(activity));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = CloudThemeHelper.dp(activity, 2);
        tvBookSub.setLayoutParams(subLp);

        bookTextCol.addView(tvBookTitle);
        bookTextCol.addView(tvBookSub);
        bookRow.addView(bookTextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvBookArrow = new TextView(activity);
        tvBookArrow.setText("切换 ›");
        tvBookArrow.setTextSize(13f);
        tvBookArrow.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        tvBookArrow.setTextColor(CloudThemeHelper.primary(activity));
        tvBookArrow.setPadding(CloudThemeHelper.dp(activity, 8), 0, 0, 0);
        bookRow.addView(tvBookArrow);
        cardBook.addView(bookRow);

        final TextView tvFallbackBanner = new TextView(activity);
        tvFallbackBanner.setTextSize(11.5f);
        tvFallbackBanner.setTextColor(0xFFD97706);
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fbLp.topMargin = CloudThemeHelper.dp(activity, 6);
        tvFallbackBanner.setLayoutParams(fbLp);
        cardBook.addView(tvFallbackBanner);

        final Runnable refreshBookCard = () -> {
            String nb = getActiveBookName(activity);
            tvBookTitle.setText(nb.isEmpty() ? "当前模式：通用" : ("当前在听：《" + nb + "》"));
            boolean protocolActive = ReaderBookDetector.hasRecentProtocolSync(30_000L);
            boolean autoOn = protocolActive
                    || (isAutoFollowReaderBookEnabled(activity) && ReaderBookDetector.isNotificationListenerEnabled(activity));
            StringBuilder sub = new StringBuilder();
            sub.append(protocolActive
                    ? "从属协议 · 已同步"
                    : (autoOn ? "自动跟随 · 已开启" : "点击可切书或开启自动跟随"));
            if (!nb.isEmpty()) {
                java.util.Map<String, Integer> counts = listKnownBookCounts(activity);
                int roleCnt = counts.containsKey(nb) ? counts.get(nb) : 0;
                sub.append("  ·  已识别 ").append(roleCnt).append(" 位角色");
            }
            int hitPct = CloudPcmCache.getSessionHitRatePercent();
            if (hitPct >= 0) {
                sub.append("  ·  缓存命中 ").append(hitPct).append("%");
            }
            tvBookSub.setText(sub.toString());
            String banner = EngineHealthMonitor.buildActiveFallbackBanner();
            if (!banner.isEmpty()) {
                tvFallbackBanner.setText(banner + "（点此一键处理）");
                tvFallbackBanner.setVisibility(android.view.View.VISIBLE);
                final String rawBanner = banner;
                tvFallbackBanner.setOnClickListener(v ->
                        CloudErrorActionHelper.showAdviceDialog(activity, "降级告警处理", rawBanner));
            } else {
                tvFallbackBanner.setVisibility(android.view.View.GONE);
                tvFallbackBanner.setOnClickListener(null);
            }
        };
        refreshBookCard.run();
        body.addView(cardBook);

        // 首次使用 3 步快速向导（可一键收起/跳过）
        if (!sp.getBoolean(KEY_ONBOARDING_DONE, false)) {
            final LinearLayout cardGuide = CloudThemeHelper.createCard(activity);
            cardGuide.addView(CloudThemeHelper.createSectionTitle(activity, "快速开始（3 步）"));
            TextView tvGuide = new TextView(activity);
            tvGuide.setText("点下方按钮自动补全声音池和角色规则；如需先配云端引擎，点「① 配引擎」。");
            tvGuide.setTextSize(12f);
            tvGuide.setTextColor(CloudThemeHelper.textSecondary(activity));
            cardGuide.addView(tvGuide);

            final Button btnAutoSetup = CloudThemeHelper.createPillButton(activity, "自动配置并开始", true);
            btnAutoSetup.setTextSize(12.5f);
            LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            autoLp.topMargin = CloudThemeHelper.dp(activity, 8);
            cardGuide.addView(btnAutoSetup, autoLp);

            LinearLayout gRow = new LinearLayout(activity);
            gRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gLp.topMargin = CloudThemeHelper.dp(activity, 8);
            gRow.setLayoutParams(gLp);

            Button btnStepEngine = CloudThemeHelper.createPillButton(activity, "① 配引擎", false);
            btnStepEngine.setTextSize(11f);
            btnStepEngine.setSingleLine(true);
            Button btnStepPool = CloudThemeHelper.createPillButton(activity, "② 补声音池", false);
            btnStepPool.setTextSize(11f);
            btnStepPool.setSingleLine(true);
            Button btnSkipGuide = CloudThemeHelper.createPillButton(activity, "完成", false);
            btnSkipGuide.setTextSize(11f);
            btnSkipGuide.setSingleLine(true);

            LinearLayout.LayoutParams gl1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            gl1.rightMargin = CloudThemeHelper.dp(activity, 6);
            LinearLayout.LayoutParams gl2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            gl2.rightMargin = CloudThemeHelper.dp(activity, 6);
            gRow.addView(btnStepEngine, gl1);
            gRow.addView(btnStepPool, gl2);
            gRow.addView(btnSkipGuide, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));
            cardGuide.addView(gRow);

            btnStepEngine.setOnClickListener(v -> {
                try {
                    activity.startActivity(new android.content.Intent(activity,
                            org.nobody.multitts.cloud.ui.CloudEngineActivity.class));
                } catch (Throwable ignored) {}
            });
            btnStepPool.setOnClickListener(v -> {
                btnStepPool.setEnabled(false);
                SynthesisLimiter.runBackground(() -> {
                    RoleTemplateHelper.TemplateResult tr = RoleTemplateHelper.completeTemplates(activity);
                    CloudThemeHelper.safeRunOnUi(activity, () -> {
                        btnStepPool.setEnabled(true);
                        if (tr.needsDbChoice) {
                            showVoicePoolDbChoiceDialog(activity, tr.staleDbCount,
                                    () -> runTemplateWithMode(activity, btnStepPool, null, RoleTemplateHelper.POOL_MODE_KEEP_DB, refreshBookCard),
                                    () -> runTemplateWithMode(activity, btnStepPool, null, RoleTemplateHelper.POOL_MODE_REPLACE_EMPTY, refreshBookCard));
                            return;
                        }
                        Toast.makeText(activity, tr.message, Toast.LENGTH_LONG).show();
                        refreshBookCard.run();
                    });
                });
            });
            btnAutoSetup.setOnClickListener(v -> {
                btnAutoSetup.setEnabled(false);
                btnAutoSetup.setText("正在自动配置…");
                boolean ok = SynthesisLimiter.runCriticalBackground(() -> {
                    RoleTemplateHelper.TemplateResult tr = RoleTemplateHelper.completeTemplates(activity.getApplicationContext());
                    CloudThemeHelper.safeRunOnUi(activity, () -> {
                        btnAutoSetup.setEnabled(true);
                        btnAutoSetup.setText("自动配置并开始");
                        if (tr.needsDbChoice) {
                            showVoicePoolDbChoiceDialog(activity, tr.staleDbCount,
                                    () -> runTemplateWithMode(activity, btnAutoSetup, "自动配置并开始", RoleTemplateHelper.POOL_MODE_KEEP_DB, refreshBookCard),
                                    () -> runTemplateWithMode(activity, btnAutoSetup, "自动配置并开始", RoleTemplateHelper.POOL_MODE_REPLACE_EMPTY, refreshBookCard));
                            return;
                        }
                        sp.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply();
                        cardGuide.setVisibility(android.view.View.GONE);
                        Toast.makeText(activity, "已就绪：" + tr.message, Toast.LENGTH_LONG).show();
                        refreshBookCard.run();
                    });
                });
                if (!ok) {
                    btnAutoSetup.setEnabled(true);
                    btnAutoSetup.setText("自动配置并开始");
                    Toast.makeText(activity, "后台任务队列繁忙，请稍后重试", Toast.LENGTH_SHORT).show();
                }
            });
            btnSkipGuide.setOnClickListener(v -> {
                sp.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply();
                cardGuide.setVisibility(android.view.View.GONE);
            });
            body.addView(cardGuide);
        }

        // 卡片 1：智能合成设置（精简单行开关）
        LinearLayout cardRole = CloudThemeHelper.createCard(activity);
        cardRole.addView(CloudThemeHelper.createSectionTitle(activity, "一键模式预设"));
        LinearLayout presetRow = new LinearLayout(activity);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.bottomMargin = CloudThemeHelper.dp(activity, 8);
        presetRow.setLayoutParams(prLp);
        int pPadH = CloudThemeHelper.dp(activity, 4);
        int pPadV = CloudThemeHelper.dp(activity, 7);
        Button btnPresetFast = CloudThemeHelper.createPillButton(activity, "省流快读", false);
        btnPresetFast.setTextSize(11.5f);
        btnPresetFast.setSingleLine(true);
        btnPresetFast.setPadding(pPadH, pPadV, pPadH, pPadV);
        Button btnPresetBal = CloudThemeHelper.createPillButton(activity, "均衡推荐", true);
        btnPresetBal.setTextSize(11.5f);
        btnPresetBal.setSingleLine(true);
        btnPresetBal.setPadding(pPadH, pPadV, pPadH, pPadV);
        Button btnPresetQual = CloudThemeHelper.createPillButton(activity, "稳定高质", false);
        btnPresetQual.setTextSize(11.5f);
        btnPresetQual.setSingleLine(true);
        btnPresetQual.setPadding(pPadH, pPadV, pPadH, pPadV);
        LinearLayout.LayoutParams pl1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pl1.rightMargin = CloudThemeHelper.dp(activity, 6);
        LinearLayout.LayoutParams pl2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pl2.rightMargin = CloudThemeHelper.dp(activity, 6);
        presetRow.addView(btnPresetFast, pl1);
        presetRow.addView(btnPresetBal, pl2);
        presetRow.addView(btnPresetQual, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardRole.addView(presetRow);

        cardRole.addView(CloudThemeHelper.createSectionTitle(activity, "智能合成设置"));
        final CheckBox cbAutoLoudness = makeStyledCheck(activity, "自动平衡各音色音量", sp.getBoolean(KEY_AUTO_LOUDNESS, true));
        final CheckBox cbEmotion = makeStyledCheck(activity, "上下文情绪与语速自适应", sp.getBoolean(KEY_CONTEXT_EMOTION, true));
        final CheckBox cbTracker = makeStyledCheck(activity, "跨句对话记忆", sp.getBoolean(KEY_DIALOGUE_TRACKER, true));
        final CheckBox cbEmp = makeStyledCheck(activity, "表强调双引号按旁白朗读", sp.getBoolean(KEY_FILTER_EMPHASIS_QUOTES, true));
        final CheckBox cbFallback = makeStyledCheck(activity, "弱网自动降级本地音色", sp.getBoolean(KEY_AUTO_FALLBACK, true));
        final CheckBox cbPrefetch = makeStyledCheck(activity, "云端预取与本地缓存", sp.getBoolean(KEY_CLOUD_PREFETCH_CACHE, true));
        final CheckBox cbSlidingLlm = makeStyledCheck(activity, "后台滑动窗口 AI 逐句归因", SlidingWindowSpeakerCache.isEnabled(activity));
        final CheckBox cbVoiceLock = makeStyledCheck(activity, "宁可断也不换声（失败时不偷偷换音色）", isVoiceLockOnFailure(activity));
        cardRole.addView(cbAutoLoudness);
        cardRole.addView(cbEmotion);
        cardRole.addView(cbTracker);
        cardRole.addView(cbEmp);
        cardRole.addView(cbFallback);
        cardRole.addView(cbPrefetch);
        cardRole.addView(cbSlidingLlm);
        cardRole.addView(cbVoiceLock);
        cbVoiceLock.setOnCheckedChangeListener((b, checked) -> setVoiceLockOnFailure(activity, checked));
        btnPresetFast.setOnClickListener(v -> {
            cbAutoLoudness.setChecked(true);
            cbEmotion.setChecked(false);
            cbTracker.setChecked(true);
            cbEmp.setChecked(true);
            cbFallback.setChecked(true);
            cbPrefetch.setChecked(true);
            cbSlidingLlm.setChecked(false);
            sp.edit()
                    .putBoolean(KEY_AUTO_LOUDNESS, true)
                    .putBoolean(KEY_CONTEXT_EMOTION, false)
                    .putBoolean(KEY_DIALOGUE_TRACKER, true)
                    .putBoolean(KEY_FILTER_EMPHASIS_QUOTES, true)
                    .putBoolean(KEY_AUTO_FALLBACK, true)
                    .putBoolean(KEY_CLOUD_PREFETCH_CACHE, true)
                    .apply();
            SlidingWindowSpeakerCache.setEnabled(activity, false);
            Toast.makeText(activity, "已切到「省流快读」：关闭后台 AI 与情绪分析，响应更快", Toast.LENGTH_SHORT).show();
        });
        btnPresetBal.setOnClickListener(v -> {
            cbAutoLoudness.setChecked(true);
            cbEmotion.setChecked(true);
            cbTracker.setChecked(true);
            cbEmp.setChecked(true);
            cbFallback.setChecked(true);
            cbPrefetch.setChecked(true);
            cbSlidingLlm.setChecked(true);
            sp.edit()
                    .putBoolean(KEY_AUTO_LOUDNESS, true)
                    .putBoolean(KEY_CONTEXT_EMOTION, true)
                    .putBoolean(KEY_DIALOGUE_TRACKER, true)
                    .putBoolean(KEY_FILTER_EMPHASIS_QUOTES, true)
                    .putBoolean(KEY_AUTO_FALLBACK, true)
                    .putBoolean(KEY_CLOUD_PREFETCH_CACHE, true)
                    .apply();
            SlidingWindowSpeakerCache.setEnabled(activity, true);
            Toast.makeText(activity, "已切到「均衡推荐」：兼顾音质、连贯度与弱网稳定性", Toast.LENGTH_SHORT).show();
        });
        btnPresetQual.setOnClickListener(v -> {
            cbAutoLoudness.setChecked(true);
            cbEmotion.setChecked(true);
            cbTracker.setChecked(true);
            cbEmp.setChecked(true);
            cbFallback.setChecked(false);
            cbPrefetch.setChecked(true);
            cbSlidingLlm.setChecked(true);
            sp.edit()
                    .putBoolean(KEY_AUTO_LOUDNESS, true)
                    .putBoolean(KEY_CONTEXT_EMOTION, true)
                    .putBoolean(KEY_DIALOGUE_TRACKER, true)
                    .putBoolean(KEY_FILTER_EMPHASIS_QUOTES, true)
                    .putBoolean(KEY_AUTO_FALLBACK, false)
                    .putBoolean(KEY_CLOUD_PREFETCH_CACHE, true)
                    .apply();
            SlidingWindowSpeakerCache.setEnabled(activity, true);
            Toast.makeText(activity, "已切到「稳定高质」：优先保住云端音色，不轻易降级离线", Toast.LENGTH_SHORT).show();
        });
        body.addView(cardRole);

        // 卡片 2：高级与维护（默认折叠，降低主界面复杂度）
        LinearLayout cardTools = CloudThemeHelper.createCard(activity);
        int gap = CloudThemeHelper.dp(activity, 6);

        final Button btnToggleMaint = CloudThemeHelper.createPillButton(activity, "高级与维护（诊断 / 缓存 / 备份 / 重置）  ▸", false);
        btnToggleMaint.setTextSize(12f);
        btnToggleMaint.setSingleLine(true);
        cardTools.addView(btnToggleMaint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final LinearLayout maintBody = new LinearLayout(activity);
        maintBody.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mbLp.topMargin = gap;
        maintBody.setLayoutParams(mbLp);
        maintBody.setVisibility(android.view.View.GONE);

        Button btnDiag = CloudThemeHelper.createPillButton(activity, "实时合成诊断", false);
        btnDiag.setTextSize(12.5f);
        maintBody.addView(btnDiag, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout maintRow = new LinearLayout(activity);
        maintRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.topMargin = gap;
        maintRow.setLayoutParams(mLp);

        int padH = CloudThemeHelper.dp(activity, 4);
        int padV = CloudThemeHelper.dp(activity, 8);
        final Button btnTemplate = CloudThemeHelper.createPillButton(activity, "补全模板", false);
        btnTemplate.setTextSize(11.5f);
        btnTemplate.setSingleLine(true);
        btnTemplate.setPadding(padH, padV, padH, padV);

        Button btnStats = CloudThemeHelper.createPillButton(activity, "缓存清理", false);
        btnStats.setTextSize(11.5f);
        btnStats.setSingleLine(true);
        btnStats.setPadding(padH, padV, padH, padV);

        Button btnBackup = CloudThemeHelper.createPillButton(activity, "导入 / 导出", false);
        btnBackup.setTextSize(11.5f);
        btnBackup.setSingleLine(true);
        btnBackup.setPadding(padH, padV, padH, padV);

        LinearLayout.LayoutParams tLp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp1.rightMargin = gap;
        maintRow.addView(btnTemplate, tLp1);
        LinearLayout.LayoutParams tLp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp2.rightMargin = gap;
        maintRow.addView(btnStats, tLp2);
        maintRow.addView(btnBackup, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        maintBody.addView(maintRow);

        Button btnBatchClear = CloudThemeHelper.createPillButton(activity, "清理与重置", false);
        btnBatchClear.setTextSize(11.5f);
        btnBatchClear.setSingleLine(true);
        btnBatchClear.setTextColor(0xFFC62828);
        LinearLayout.LayoutParams bcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bcLp.topMargin = gap;
        maintBody.addView(btnBatchClear, bcLp);

        cardTools.addView(maintBody);
        btnToggleMaint.setOnClickListener(v -> {
            boolean expanded = maintBody.getVisibility() == android.view.View.VISIBLE;
            maintBody.setVisibility(expanded ? android.view.View.GONE : android.view.View.VISIBLE);
            btnToggleMaint.setText(expanded
                    ? "高级与维护（诊断 / 缓存 / 备份 / 重置）  ▸"
                    : "高级与维护（收起）  ▾");
        });
        body.addView(cardTools);

        // 底部按钮栏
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

        Button btnSave = CloudThemeHelper.createPillButton(activity, "保存并生效", true);
        btnRow.addView(btnSave, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        outer.addView(btnRow);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        btnDiag.setOnClickListener(v -> TtsDiagnostics.showDialog(activity));
        btnBatchClear.setOnClickListener(v -> showBatchClearDialog(activity, refreshBookCard));
        btnStats.setOnClickListener(v -> org.nobody.multitts.cloud.ui.CloudEngineActivity.showStatsAndCacheDialog(activity));
        btnBackup.setOnClickListener(v -> org.nobody.multitts.cloud.ui.CloudEngineActivity.showCloudBackupDialog(activity, null));
        cardBook.setOnClickListener(v -> showActiveBookSelectorDialog(activity, refreshBookCard));
        btnTemplate.setOnClickListener(v -> {
            btnTemplate.setEnabled(false);
            btnTemplate.setText("补全中...");
            boolean accepted = SynthesisLimiter.runCriticalBackground(() -> {
                try {
                    final RoleTemplateHelper.TemplateResult res = RoleTemplateHelper.completeTemplates(activity.getApplicationContext());
                    CloudThemeHelper.safeRunOnUi(activity, () -> {
                        btnTemplate.setEnabled(true);
                        btnTemplate.setText("补全模板");
                        if (res.needsDbChoice) {
                            showVoicePoolDbChoiceDialog(activity, res.staleDbCount,
                                    () -> runTemplateWithMode(activity, btnTemplate, "补全模板", RoleTemplateHelper.POOL_MODE_KEEP_DB, refreshBookCard),
                                    () -> runTemplateWithMode(activity, btnTemplate, "补全模板", RoleTemplateHelper.POOL_MODE_REPLACE_EMPTY, refreshBookCard));
                            return;
                        }
                        Toast.makeText(activity, res.message, Toast.LENGTH_LONG).show();
                    });
                } catch (Throwable t) {
                    CloudThemeHelper.safeRunOnUi(activity, () -> {
                        btnTemplate.setEnabled(true);
                        btnTemplate.setText("补全模板");
                        CloudErrorActionHelper.showAdviceDialog(activity, "模板补全失败", t.getMessage());
                    });
                }
            });
            if (!accepted) {
                btnTemplate.setEnabled(true);
                btnTemplate.setText("补全模板");
                Toast.makeText(activity, "后台任务队列繁忙，请稍后重试", Toast.LENGTH_SHORT).show();
            }
        });

        btnCancel.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        btnSave.setOnClickListener(v -> {
            sp.edit()
                    .putBoolean(KEY_POST_PROCESS_V2, false)
                    .putBoolean(KEY_AUTO_LOUDNESS, cbAutoLoudness.isChecked())
                    .putBoolean(KEY_WARM_EQ, false)
                    .putBoolean(KEY_BREATH_PAUSE, false)
                    .putBoolean(KEY_CONTEXT_EMOTION, cbEmotion.isChecked())
                    .putBoolean(KEY_DIALOGUE_TRACKER, cbTracker.isChecked())
                    .putBoolean(KEY_FILTER_EMPHASIS_QUOTES, cbEmp.isChecked())
                    .putBoolean(KEY_AUTO_FALLBACK, cbFallback.isChecked())
                    .putBoolean(KEY_CLOUD_PREFETCH_CACHE, cbPrefetch.isChecked())
                    .putBoolean(SlidingWindowSpeakerCache.PREF_ENABLED, cbSlidingLlm.isChecked())
                    .apply();
            flushSpeakerGains();
            SPEAKER_GAINS.clear();
            CloudThemeHelper.safeDismissDialog(dialog);
            Toast.makeText(activity, "听书增强设置已保存并立即生效", Toast.LENGTH_SHORT).show();
        });
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }
}