package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import org.json.JSONObject;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;

/**
 * AI 多音字纠错词库生成器（v69 MD3 统一版 + 全 AI 通用复用）：
 * - 统一复用 AiConfigHelper（自动支持智谱 / DeepSeek / Gemini / 通义千问 / OpenAI 兼容 / 多 Key 轮换）
 * - 视觉样式与引擎页、AI 角色分析页 1:1 统一（日/夜间护眼灰底 + 1dp 描边纯白/深炭卡片 + 矿石青主按钮）
 */
public final class PolyphonicDictHelper {

    private PolyphonicDictHelper() {}

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    private static LinearLayout makeCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = dp(ctx, 14);
        card.setPadding(p, p, p, p);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CloudThemeHelper.card(ctx));
        bg.setCornerRadius(dp(ctx, 14));
        bg.setStroke(dp(ctx, 1), CloudThemeHelper.divider(ctx));
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 10);
        card.setLayoutParams(lp);
        return card;
    }

    private static Button makePillBtn(Context ctx, String text, boolean primary) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13f);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setTextColor(primary ? (CloudThemeHelper.isNight(ctx) ? 0xFF003738 : 0xFFFFFFFF)
                : CloudThemeHelper.onPrimaryContainer(ctx));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(primary ? CloudThemeHelper.primary(ctx) : CloudThemeHelper.primaryContainer(ctx));
        bg.setCornerRadius(dp(ctx, 20));
        b.setBackground(bg);
        b.setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8));
        return b;
    }

    private static int countReplacesYamlRules(Context ctx) {
        try {
            File f = VoiceYaml.path(ctx, "replaces.yaml");   // fix50：真实位置 files/voice/
            if (!f.isFile()) return 0;
            byte[] buf = new byte[(int) Math.min(f.length(), 1024 * 1024)];
            try (FileInputStream fis = new FileInputStream(f)) {
                int n = fis.read(buf);
                if (n <= 0) return 0;
                String s = new String(buf, 0, n, StandardCharsets.UTF_8);
                int cnt = 0;
                for (String line : s.split("\\r?\\n")) {
                    if (line.trim().startsWith("- name:")) cnt++;
                }
                return cnt;
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static void showDialog(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;

        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(CloudThemeHelper.surface(activity));
        int outerPad = dp(activity, 14);
        outer.setPadding(outerPad, outerPad, outerPad, outerPad);

        // 顶栏（与引擎页 / AI 角色分析页风格一致）
        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = dp(activity, 10);
        topRow.setLayoutParams(topLp);

        TextView titleTv = new TextView(activity);
        titleTv.setText("AI 多音字纠错词库");
        titleTv.setTextSize(18f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleTv.setTextColor(CloudThemeHelper.textPrimary(activity));
        topRow.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnSwitchAi = makePillBtn(activity, "切换 AI 模型", false);
        btnSwitchAi.setTextSize(12f);
        btnSwitchAi.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        btnSwitchAi.setMinHeight(0);
        btnSwitchAi.setMinimumHeight(0);
        topRow.addView(btnSwitchAi, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        outer.addView(topRow);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        outer.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 卡片 1：当前 AI 来源与词库状态
        LinearLayout statusCard = makeCard(activity);
        final TextView tvAiSource = new TextView(activity);
        tvAiSource.setTextSize(13f);
        tvAiSource.setTextColor(CloudThemeHelper.primary(activity));
        tvAiSource.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        statusCard.addView(tvAiSource);

        final TextView tvDictStat = new TextView(activity);
        tvDictStat.setTextSize(12.5f);
        tvDictStat.setTextColor(CloudThemeHelper.textSecondary(activity));
        tvDictStat.setPadding(0, dp(activity, 4), 0, 0);
        statusCard.addView(tvDictStat);
        body.addView(statusCard);

        final Runnable[] refreshMetaRef = new Runnable[1];
        refreshMetaRef[0] = () -> {
            String label = AiConfigHelper.getActiveSourceLabel(activity);
            if (TextUtils.isEmpty(label)) {
                tvAiSource.setText("当前未配置 AI（点此前往配置，或在「软件设置」中统一配置）");
                tvAiSource.setOnClickListener(v -> AiConfigHelper.showConfigDialog(activity, refreshMetaRef[0]));
            } else {
                tvAiSource.setText("当前 AI：" + label + "（点击切换）");
                tvAiSource.setOnClickListener(v -> showQuickAiSwitcher(activity, refreshMetaRef[0]));
            }
            int rules = countReplacesYamlRules(activity);
            tvDictStat.setText("当前 replaces.yaml 已生效规则：" + rules + " 条 · 朗读时零延迟本地替换");
        };
        final Runnable refreshMeta = refreshMetaRef[0];
        refreshMeta.run();
        btnSwitchAi.setOnClickListener(v -> showQuickAiSwitcher(activity, refreshMeta));

        // 卡片 2：待扫描文本输入
        LinearLayout inputCard = makeCard(activity);
        TextView secTitle = new TextView(activity);
        secTitle.setText("1. 粘贴小说片段或专有名词（人名 / 地名 / 多音词）");
        secTitle.setTextSize(14f);
        secTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        secTitle.setTextColor(CloudThemeHelper.textPrimary(activity));
        secTitle.setPadding(0, 0, 0, dp(activity, 8));
        inputCard.addView(secTitle);

        final EditText etSample = new EditText(activity);
        etSample.setHint("例如：尉迟恭、单雄信、大宛、龟兹、长孙无忌、一行人重重围住…");
        etSample.setTextColor(CloudThemeHelper.textPrimary(activity));
        etSample.setHintTextColor(CloudThemeHelper.textSecondary(activity));
        etSample.setTextSize(13.5f);
        etSample.setMinLines(4);
        etSample.setGravity(Gravity.TOP | Gravity.START);
        GradientDrawable editBg = new GradientDrawable();
        editBg.setColor(CloudThemeHelper.surface(activity));
        editBg.setCornerRadius(dp(activity, 10));
        editBg.setStroke(dp(activity, 1), CloudThemeHelper.divider(activity));
        etSample.setBackground(editBg);
        etSample.setPadding(dp(activity, 10), dp(activity, 10), dp(activity, 10), dp(activity, 10));
        inputCard.addView(etSample);

        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.topMargin = dp(activity, 10);
        actionRow.setLayoutParams(arLp);

        Button btnPaste = makePillBtn(activity, "读取剪贴板", false);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pLp.rightMargin = dp(activity, 8);
        actionRow.addView(btnPaste, pLp);

        Button btnRun = makePillBtn(activity, "AI 提取多音词", true);
        actionRow.addView(btnRun, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        inputCard.addView(actionRow);
        body.addView(inputCard);

        btnPaste.setOnClickListener(v -> {
            try {
                ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(activity);
                    if (!TextUtils.isEmpty(cs)) {
                        etSample.setText(cs.toString());
                        Toast.makeText(activity, "已从剪贴板导入 " + cs.length() + " 字", Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
                Toast.makeText(activity, "剪贴板为空", Toast.LENGTH_SHORT).show();
            } catch (Throwable t) {
                Toast.makeText(activity, "读取剪贴板失败", Toast.LENGTH_SHORT).show();
            }
        });

        btnRun.setOnClickListener(v -> {
            String sample = etSample.getText().toString().trim();
            if (TextUtils.isEmpty(sample)) {
                Toast.makeText(activity, "请先粘贴或读取要扫描的文本", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!AiConfigHelper.isConfigured(activity)) {
                Toast.makeText(activity, "请先配置或引用任意 AI 服务", Toast.LENGTH_SHORT).show();
                AiConfigHelper.showConfigDialog(activity, refreshMeta);
                return;
            }
            runExtraction(activity, sample, refreshMeta);
        });

        Button btnClose = makePillBtn(activity, "关闭", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(activity, 8);
        outer.addView(btnClose, cLp);
        btnClose.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));

        dialog.setContentView(outer);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    private static void runExtraction(final Activity act, final String sample, final Runnable onSaved) {
        if (!SynthesisLimiter.runCriticalBackground(() -> {
            try {
                String sys = "你是中文语音合成校对助手。从用户提供的文本中找出TTS容易读错的多音词、古词、生僻人名地名，"
                        + "仅返回一个纯JSON对象，键为原词，值为同音常见汉字替换词（如 {\"尉迟\":\"玉迟\",\"单雄信\":\"善雄信\"}）。"
                        + "注意：不要返回原词与替换词完全相同的条目，不要输出Markdown或多余解释。如果没有易错词返回 {}。";
                String content = AiConfigHelper.chatCompletion(act, sys, sample, 1000);
                if (TextUtils.isEmpty(content)) {
                    CloudThemeHelper.safeRunOnUi(act, () -> CloudThemeHelper.safeToast(act, "AI 返回为空", Toast.LENGTH_SHORT));
                    return;
                }
                int sIdx = content.indexOf('{');
                int eIdx = content.lastIndexOf('}');
                if (sIdx >= 0 && eIdx > sIdx) {
                    content = content.substring(sIdx, eIdx + 1);
                }
                final JSONObject dict = new JSONObject(content);
                if (dict.length() == 0) {
                    CloudThemeHelper.safeRunOnUi(act, () -> CloudThemeHelper.safeToast(act, "未发现高风险多音词", Toast.LENGTH_SHORT));
                    return;
                }

                final StringBuilder yamlAppend = new StringBuilder();
                final StringBuilder preview = new StringBuilder();
                int validCount = 0;
                Iterator<String> it = dict.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = dict.optString(k, "");
                    k = k != null ? k.trim() : "";
                    v = v != null ? v.trim() : "";
                    if (!isSafePolyphonicPair(k, v)) continue;
                    validCount++;
                    yamlAppend.append("\n- name: 'AI纠错-").append(k.replace("'", "''")).append("'")
                            .append("\n  pattern: '").append(k.replace("'", "''")).append("'")
                            .append("\n  replacement: '").append(v.replace("'", "''")).append("'")
                            .append("\n  enable: true\n");
                    preview.append(validCount).append(". ").append(k).append("  →  ").append(v).append("\n");
                }
                if (validCount == 0) {
                    CloudThemeHelper.safeRunOnUi(act, () -> CloudThemeHelper.safeToast(act, "未发现需要替换的高风险多音词", Toast.LENGTH_SHORT));
                    return;
                }
                final int finalCount = validCount;
                final String previewText = preview.toString().trim();

                CloudThemeHelper.safeRunOnUi(act, () -> {
                    CloudThemeHelper.showMessage(act, "提取到 " + finalCount + " 条纠错词", previewText,
                            new CloudThemeHelper.MsgAction("写入 MultiTTS 词库", true, () -> {
                                final String entriesToAppend = yamlAppend.toString();
                                boolean accepted = SynthesisLimiter.runCriticalBackground(() -> {
                                    boolean ok = appendToReplacesYaml(act.getApplicationContext(), entriesToAppend);
                                    CloudThemeHelper.safeRunOnUi(act, () -> {
                                        if (ok) {
                                            if (onSaved != null) onSaved.run();
                                            Toast.makeText(act, "已写入 replaces.yaml 并重载", Toast.LENGTH_SHORT).show();
                                        } else {
                                            Toast.makeText(act, "写入 replaces.yaml 失败", Toast.LENGTH_SHORT).show();
                                        }
                                    });
                                });
                                if (!accepted) {
                                    Toast.makeText(act, "后台任务队列繁忙，请稍后重试", Toast.LENGTH_SHORT).show();
                                }
                            }),
                            new CloudThemeHelper.MsgAction("复制给 Legado", false, () -> {
                                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                                if (cm != null) {
                                    cm.setPrimaryClip(ClipData.newPlainText("PolyphonicDict", preview.toString()));
                                    Toast.makeText(act, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
                                }
                            }),
                            new CloudThemeHelper.MsgAction("取消", false, null));
                });
            } catch (final Throwable t) {
                CloudThemeHelper.safeRunOnUi(act, () -> CloudThemeHelper.safeToast(act, "生成失败: " + t.getMessage(), Toast.LENGTH_SHORT));
            }
        })) {
            CloudThemeHelper.safeToast(act, "后台任务队列繁忙，请稍后重试", Toast.LENGTH_SHORT);
        } else {
            Toast.makeText(act, "AI 正在分析易错多音词（支持多 Key 自动轮询）…", Toast.LENGTH_SHORT).show();
        }
    }

    private static void showQuickAiSwitcher(final Activity activity, final Runnable onSwitched) {
        final java.util.List<AiConfigHelper.SwitchProfile> profiles = AiConfigHelper.getSwitchableProfiles(activity);
        String[] items = new String[profiles.size() + 1];
        for (int i = 0; i < profiles.size(); i++) {
            items[i] = profiles.get(i).label;
        }
        items[profiles.size()] = "打开完整 AI 服务配置...";
        CloudThemeHelper.showActionList(activity, "快速切换多音字 AI 模型",
                "按额度从高到低排列，选中后立即生效", null, CloudThemeHelper.itemsOf(items), idx -> {
                    if (idx < profiles.size()) {
                        AiConfigHelper.applySwitchProfile(activity, profiles.get(idx));
                        if (onSwitched != null) onSwitched.run();
                        Toast.makeText(activity, "已切换: " + profiles.get(idx).label, Toast.LENGTH_SHORT).show();
                    } else {
                        AiConfigHelper.showConfigDialog(activity, onSwitched);
                    }
                });
    }

    public static boolean isSafePolyphonicPair(String k, String v) {
        if (k == null || v == null) return false;
        if (k.indexOf('\n') >= 0 || k.indexOf('\r') >= 0 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) return false;
        String kt = k.trim();
        String vt = v.trim();
        if (kt.isEmpty() || vt.isEmpty() || kt.equals(vt)) return false;
        return kt.matches("\\A[\\u4e00-\\u9fa5]{2,8}\\z") && vt.matches("\\A[\\u4e00-\\u9fa5]{2,8}\\z");
    }

    private static synchronized boolean appendToReplacesYaml(Context ctx, String entries) {
        if (ctx == null || entries == null) return false;
        try {
            File f = VoiceYaml.writeTarget(ctx, "replaces.yaml");   // fix50：写回 files/voice/
            if (f != null && !f.isFile()) { java.io.File legacy = VoiceYaml.legacyRoot(ctx, "replaces.yaml"); if (legacy != null && legacy.isFile()) f = legacy; }
            String existing = "";
            if (f.isFile()) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream((int) Math.min(f.length(), 1024 * 1024));
                byte[] buf = new byte[8192];
                try (FileInputStream fis = new FileInputStream(f)) {
                    int n;
                    while ((n = fis.read(buf)) != -1) {
                        bos.write(buf, 0, n);
                    }
                }
                existing = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write((existing + entries).getBytes(StandardCharsets.UTF_8));
            }
            HostBridge.reloadHostCaches();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
