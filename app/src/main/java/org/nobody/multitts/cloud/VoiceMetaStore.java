package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;

/**
 * 音色元数据持久化缓存表（voice_meta）：
 * - Key: voice value / id
 * - 优先级：人工覆盖(manual) > 宿主原生字段(native) > 已缓存推断(guess) > 首次关键词推断
 * - 避免每次读声音池都重跑正则猜测，并支持 UI 标记「待确认(guess)」及人工修正
 */
public final class VoiceMetaStore {

    private static final String PREF_NAME = "cloud_tts_prefs";
    private static final String KEY_META_JSON = "voice_meta_store_v1";

    public static final String SRC_MANUAL = "manual";
    public static final String SRC_NATIVE = "native";
    public static final String SRC_GUESS = "guess";

    public static final class Meta {
        public final String gender;      // "male" / "female" / ""
        public final String ageGroup;    // "child" / "teen" / "young" / "middle" / "elder" / ""
        public final String source;      // SRC_MANUAL / SRC_NATIVE / SRC_GUESS
        public final long updatedAt;
        public final String displayName; // 可选中文显示名

        Meta(String gender, String ageGroup, String source, long updatedAt, String displayName) {
            this.gender = gender == null ? "" : gender;
            this.ageGroup = ageGroup == null ? "" : ageGroup;
            this.source = source == null ? SRC_GUESS : source;
            this.updatedAt = updatedAt;
            this.displayName = displayName == null ? "" : displayName;
        }
    }

    private static final Map<String, Meta> MEM = new HashMap<>();
    private static volatile boolean sLoaded = false;
    private static volatile boolean sDirty = false;

    private VoiceMetaStore() {}

    private static synchronized void ensureLoaded(Context ctx) {
        if (sLoaded || ctx == null) return;
        sLoaded = true;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_META_JSON, "");
            if (TextUtils.isEmpty(raw)) return;
            JSONObject root = new JSONObject(raw);
            Iterator<String> it = root.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject o = root.optJSONObject(k);
                if (o == null || TextUtils.isEmpty(k)) continue;
                MEM.put(k, new Meta(
                        o.optString("g", ""),
                        o.optString("a", ""),
                        o.optString("s", SRC_GUESS),
                        o.optLong("t", 0L),
                        o.optString("n", "")
                ));
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized void flushIfDirty(Context ctx) {
        if (!sDirty || ctx == null) return;
        sDirty = false;
        try {
            JSONObject root = new JSONObject();
            for (Map.Entry<String, Meta> e : MEM.entrySet()) {
                Meta m = e.getValue();
                if (m == null) continue;
                JSONObject o = new JSONObject();
                o.put("g", m.gender);
                o.put("a", m.ageGroup);
                o.put("s", m.source);
                o.put("t", m.updatedAt);
                if (!TextUtils.isEmpty(m.displayName)) o.put("n", m.displayName);
                root.put(e.getKey(), o);
            }
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_META_JSON, root.toString())
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static synchronized Meta getOrRecord(Context ctx, String voiceId,
                                                String nativeGender, String inferredGender,
                                                String inferredAge) {
        return getOrRecord(ctx, voiceId, "", nativeGender, inferredGender, inferredAge);
    }

    /**
     * 获取或写入音色元数据。
     * 规则：manual 永不被自动覆盖；native 优先于 guess；已有 guess 不重复推断。
     */
    public static synchronized Meta getOrRecord(Context ctx, String voiceId, String displayName,
                                                String nativeGender, String inferredGender,
                                                String inferredAge) {
        String cleanName = displayName == null ? "" : displayName.trim();
        if (TextUtils.isEmpty(voiceId)) {
            return new Meta(
                    !TextUtils.isEmpty(nativeGender) ? nativeGender : inferredGender,
                    inferredAge,
                    !TextUtils.isEmpty(nativeGender) ? SRC_NATIVE : SRC_GUESS,
                    0L,
                    cleanName
            );
        }
        ensureLoaded(ctx);
        Meta existing = MEM.get(voiceId);
        if (existing != null) {
            // 若仅补齐中文显示名，保留原有来源与人工/原生字段不变
            if (!TextUtils.isEmpty(cleanName) && !cleanName.equals(existing.displayName)) {
                existing = new Meta(existing.gender, existing.ageGroup, existing.source, existing.updatedAt, cleanName);
                MEM.put(voiceId, existing);
                sDirty = true;
            }
            if (SRC_MANUAL.equals(existing.source)) {
                return existing;
            }
            if (SRC_NATIVE.equals(existing.source) && TextUtils.isEmpty(nativeGender)) {
                return existing;
            }
        }
        if (!TextUtils.isEmpty(nativeGender)) {
            String age = !TextUtils.isEmpty(inferredAge)
                    ? inferredAge
                    : (existing != null ? existing.ageGroup : "");
            String name = !TextUtils.isEmpty(cleanName)
                    ? cleanName
                    : (existing != null ? existing.displayName : "");
            if (existing == null || !SRC_NATIVE.equals(existing.source)
                    || !nativeGender.equals(existing.gender)
                    || (!TextUtils.isEmpty(age) && !age.equals(existing.ageGroup))) {
                Meta m = new Meta(nativeGender, age, SRC_NATIVE, System.currentTimeMillis(), name);
                MEM.put(voiceId, m);
                sDirty = true;
                return m;
            }
            return existing;
        }
        if (existing != null) {
            return existing;
        }
        Meta m = new Meta(inferredGender, inferredAge, SRC_GUESS, System.currentTimeMillis(), cleanName);
        MEM.put(voiceId, m);
        sDirty = true;
        return m;
    }

    public static synchronized void setManualOverride(Context ctx, String voiceId,
                                                      String gender, String ageGroup) {
        if (TextUtils.isEmpty(voiceId)) return;
        ensureLoaded(ctx);
        Meta prev = MEM.get(voiceId);
        String name = prev != null ? prev.displayName : "";
        MEM.put(voiceId, new Meta(gender, ageGroup, SRC_MANUAL, System.currentTimeMillis(), name));
        sDirty = true;
        flushIfDirty(ctx);
    }

    public static synchronized void clearManualOverride(Context ctx, String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return;
        ensureLoaded(ctx);
        Meta m = MEM.get(voiceId);
        if (m != null && SRC_MANUAL.equals(m.source)) {
            MEM.remove(voiceId);
            sDirty = true;
            flushIfDirty(ctx);
        }
    }

    public static synchronized int countBySource(Context ctx, String source) {
        ensureLoaded(ctx);
        int cnt = 0;
        for (Meta m : MEM.values()) {
            if (m != null && source.equals(m.source)) cnt++;
        }
        return cnt;
    }

    private static String genderLabel(String g) {
        if ("female".equals(g)) return "女";
        if ("male".equals(g)) return "男";
        return "未知";
    }

    private static String ageLabel(String a) {
        if ("child".equals(a)) return "儿童";
        if ("teen".equals(a)) return "少年";
        if ("young".equals(a)) return "青年";
        if ("middle".equals(a)) return "中年";
        if ("elder".equals(a)) return "老年";
        return "未标";
    }

    private static String sourceLabel(String s) {
        if (SRC_MANUAL.equals(s)) return "人工已校";
        if (SRC_NATIVE.equals(s)) return "原生字段";
        return "待确认";
    }

    private static Activity unwrapActivity(Context context) {
        Context c = context;
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) return (Activity) c;
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    private static List<Map.Entry<String, Meta>> getSortedEntries(Context context) {
        ensureLoaded(context);
        final List<Map.Entry<String, Meta>> entries;
        synchronized (VoiceMetaStore.class) {
            entries = new ArrayList<>(MEM.entrySet());
        }
        Collections.sort(entries, new Comparator<Map.Entry<String, Meta>>() {
            private int rank(String s) {
                if (SRC_GUESS.equals(s)) return 0;
                if (SRC_MANUAL.equals(s)) return 1;
                return 2;
            }
            @Override
            public int compare(Map.Entry<String, Meta> a, Map.Entry<String, Meta> b) {
                int ra = rank(a.getValue().source);
                int rb = rank(b.getValue().source);
                if (ra != rb) return ra - rb;
                String na = !TextUtils.isEmpty(a.getValue().displayName) ? a.getValue().displayName : a.getKey();
                String nb = !TextUtils.isEmpty(b.getValue().displayName) ? b.getValue().displayName : b.getKey();
                return na.compareTo(nb);
            }
        });
        return entries;
    }

    /**
     * 供宿主「声音池」第 3 Tab（VoiceMetaTabFragment）直接挂载的原生视图。
     * 不依赖任何宿主混淆类，改完性别/年龄后原地刷新列表与计数。
     */
    public static View buildVoiceMetaTabView(final Context context) {
        final LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        int pad = CloudThemeHelper.dp(context, 12);
        root.setPadding(pad, pad, pad, pad);

        final LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = CloudThemeHelper.dp(context, 8);
        root.addView(headerRow, hLp);

        final TextView summary = new TextView(context);
        summary.setTextSize(12.5f);
        summary.setTextColor(CloudThemeHelper.textSecondary(context));
        headerRow.addView(summary, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Button refreshBtn = CloudThemeHelper.createPillButton(context, "刷新", false);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.leftMargin = CloudThemeHelper.dp(context, 8);
        headerRow.addView(refreshBtn, rLp);

        final ScrollView sv = new ScrollView(context);
        final LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Runnable[] renderRef = new Runnable[1];
        renderRef[0] = () -> {
            List<Map.Entry<String, Meta>> entries = getSortedEntries(context);
            int cManual = 0, cNative = 0, cGuess = 0;
            for (Map.Entry<String, Meta> e : entries) {
                String s = e.getValue().source;
                if (SRC_MANUAL.equals(s)) cManual++;
                else if (SRC_NATIVE.equals(s)) cNative++;
                else cGuess++;
            }
            summary.setText("待确认 " + cGuess + " · 人工已校 " + cManual + " · 原生字段 " + cNative + "\n点击任意条目即可修正性别/年龄");
            body.removeAllViews();
            if (entries.isEmpty()) {
                TextView empty = new TextView(context);
                empty.setText("当前暂无已缓存的音色元数据。\n请先在「声音池」浏览音色或执行一次角色分析。");
                empty.setTextSize(13f);
                empty.setGravity(Gravity.CENTER);
                empty.setTextColor(CloudThemeHelper.textSecondary(context));
                empty.setPadding(CloudThemeHelper.dp(context, 12), CloudThemeHelper.dp(context, 36),
                        CloudThemeHelper.dp(context, 12), CloudThemeHelper.dp(context, 36));
                body.addView(empty);
                return;
            }
            final Activity act = unwrapActivity(context);
            for (final Map.Entry<String, Meta> e : entries) {
                final String voiceId = e.getKey();
                final Meta m = e.getValue();
                final String shownName = !TextUtils.isEmpty(m.displayName) ? m.displayName : voiceId;

                LinearLayout card = CloudThemeHelper.createCard(context);
                TextView tvTitle = new TextView(context);
                tvTitle.setText("[" + sourceLabel(m.source) + "] " + shownName);
                tvTitle.setTextSize(14f);
                tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tvTitle.setTextColor(SRC_GUESS.equals(m.source)
                        ? CloudThemeHelper.primary(context)
                        : CloudThemeHelper.textPrimary(context));
                card.addView(tvTitle);

                String metaText = "性别: " + genderLabel(m.gender) + " · 年龄: " + ageLabel(m.ageGroup);
                if (!shownName.equals(voiceId)) {
                    metaText += " · " + voiceId;
                }
                TextView tvSub = new TextView(context);
                tvSub.setText(metaText);
                tvSub.setTextSize(11.5f);
                tvSub.setTextColor(CloudThemeHelper.textSecondary(context));
                tvSub.setPadding(0, CloudThemeHelper.dp(context, 2), 0, 0);
                card.addView(tvSub);

                if (act != null) {
                    card.setOnClickListener(v ->
                            showEditSingleMetaDialog(act, voiceId, shownName, m, renderRef[0], false));
                }
                body.addView(card);
            }
        };
        refreshBtn.setOnClickListener(v -> renderRef[0].run());
        renderRef[0].run();
        return root;
    }

    public static void showVoiceMetaManagerDialog(final Activity activity) {
        showVoiceMetaManagerDialog(activity, null);
    }

    /**
     * MD3 统一壳子版 UI 入口：展示音色中文名 + 状态标签（「待确认」置顶），改完即时回调刷新外部按钮计数。
     */
    public static void showVoiceMetaManagerDialog(final Activity activity, final Runnable onChanged) {
        if (activity == null) return;
        ensureLoaded(activity);
        final List<Map.Entry<String, Meta>> entries;
        synchronized (VoiceMetaStore.class) {
            entries = new ArrayList<>(MEM.entrySet());
        }
        Collections.sort(entries, new Comparator<Map.Entry<String, Meta>>() {
            private int rank(String s) {
                if (SRC_GUESS.equals(s)) return 0;
                if (SRC_MANUAL.equals(s)) return 1;
                return 2;
            }
            @Override
            public int compare(Map.Entry<String, Meta> a, Map.Entry<String, Meta> b) {
                int ra = rank(a.getValue().source);
                int rb = rank(b.getValue().source);
                if (ra != rb) return ra - rb;
                String na = !TextUtils.isEmpty(a.getValue().displayName) ? a.getValue().displayName : a.getKey();
                String nb = !TextUtils.isEmpty(b.getValue().displayName) ? b.getValue().displayName : b.getKey();
                return na.compareTo(nb);
            }
        });
        int cManual = 0, cNative = 0, cGuess = 0;
        for (Map.Entry<String, Meta> e : entries) {
            String s = e.getValue().source;
            if (SRC_MANUAL.equals(s)) cManual++;
            else if (SRC_NATIVE.equals(s)) cNative++;
            else cGuess++;
        }

        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "音色元数据校对", null);
        TextView summary = new TextView(activity);
        summary.setText("待确认 " + cGuess + " · 人工已校 " + cManual + " · 原生字段 " + cNative + "（点击条目即可修正）");
        summary.setTextSize(12.5f);
        summary.setTextColor(CloudThemeHelper.textSecondary(activity));
        summary.setPadding(0, 0, 0, CloudThemeHelper.dp(activity, 8));
        outer.addView(summary);

        ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        if (entries.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText("当前暂无已缓存的音色元数据，请先读取声音池或执行一次角色分析。");
            empty.setTextSize(13f);
            empty.setGravity(Gravity.CENTER);
            empty.setTextColor(CloudThemeHelper.textSecondary(activity));
            empty.setPadding(CloudThemeHelper.dp(activity, 12), CloudThemeHelper.dp(activity, 24),
                    CloudThemeHelper.dp(activity, 12), CloudThemeHelper.dp(activity, 24));
            body.addView(empty);
        } else {
            for (final Map.Entry<String, Meta> e : entries) {
                final String voiceId = e.getKey();
                final Meta m = e.getValue();
                final String shownName = !TextUtils.isEmpty(m.displayName) ? m.displayName : voiceId;

                LinearLayout card = CloudThemeHelper.createCard(activity);
                TextView tvTitle = new TextView(activity);
                tvTitle.setText("[" + sourceLabel(m.source) + "] " + shownName);
                tvTitle.setTextSize(14f);
                tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tvTitle.setTextColor(SRC_GUESS.equals(m.source)
                        ? CloudThemeHelper.primary(activity)
                        : CloudThemeHelper.textPrimary(activity));
                card.addView(tvTitle);

                String metaText = "性别: " + genderLabel(m.gender) + " · 年龄: " + ageLabel(m.ageGroup);
                if (!shownName.equals(voiceId)) {
                    metaText += " · " + voiceId;
                }
                TextView tvSub = new TextView(activity);
                tvSub.setText(metaText);
                tvSub.setTextSize(11.5f);
                tvSub.setTextColor(CloudThemeHelper.textSecondary(activity));
                tvSub.setPadding(0, CloudThemeHelper.dp(activity, 2), 0, 0);
                card.addView(tvSub);

                card.setOnClickListener(v -> {
                    CloudThemeHelper.safeDismissDialog(dialog);
                    showEditSingleMetaDialog(activity, voiceId, shownName, m, onChanged, true);
                });
                body.addView(card);
            }
        }

        Button closeBtn = CloudThemeHelper.createPillButton(activity, "关闭", false);
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clLp.topMargin = CloudThemeHelper.dp(activity, 8);
        closeBtn.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dialog);
            if (onChanged != null) onChanged.run();
        });
        outer.addView(closeBtn, clLp);
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    private static void showEditSingleMetaDialog(final Activity activity, final String voiceId,
                                                 final String shownName, final Meta cur,
                                                 final Runnable onChanged, final boolean reopenDialog) {
        final String[] gLabels = {"男", "女", "未知"};
        final String[] gValues = {"male", "female", ""};
        final int[] gSel = {0};
        if ("female".equals(cur.gender)) gSel[0] = 1;
        else if (TextUtils.isEmpty(cur.gender)) gSel[0] = 2;

        new AlertDialog.Builder(activity)
                .setTitle("修正性别：" + shownName)
                .setSingleChoiceItems(gLabels, gSel[0], (d, w) -> gSel[0] = w)
                .setPositiveButton("下一步：选年龄", (d, w) -> {
                    final String chosenG = gValues[gSel[0]];
                    final String[] aLabels = {"儿童", "少年", "青年", "中年", "老年", "未标"};
                    final String[] aValues = {"child", "teen", "young", "middle", "elder", ""};
                    int aInit = 5;
                    for (int i = 0; i < aValues.length; i++) {
                        if (aValues[i].equals(cur.ageGroup)) { aInit = i; break; }
                    }
                    final int[] aSel = {aInit};
                    new AlertDialog.Builder(activity)
                            .setTitle("修正年龄：" + shownName)
                            .setSingleChoiceItems(aLabels, aSel[0], (d2, w2) -> aSel[0] = w2)
                            .setPositiveButton("保存", (d2, w2) -> {
                                setManualOverride(activity, voiceId, chosenG, aValues[aSel[0]]);
                                BackgroundRoleAnalyzer.invalidatePoolSnapshot();
                                if (onChanged != null) onChanged.run();
                                if (reopenDialog) showVoiceMetaManagerDialog(activity, onChanged);
                            })
                            .setNeutralButton("恢复自动", (d2, w2) -> {
                                clearManualOverride(activity, voiceId);
                                BackgroundRoleAnalyzer.invalidatePoolSnapshot();
                                if (onChanged != null) onChanged.run();
                                if (reopenDialog) showVoiceMetaManagerDialog(activity, onChanged);
                            })
                            .setNegativeButton("取消", (d2, w2) -> showVoiceMetaManagerDialog(activity, onChanged))
                            .show();
                })
                .setNeutralButton("恢复自动", (d, w) -> {
                    clearManualOverride(activity, voiceId);
                    BackgroundRoleAnalyzer.invalidatePoolSnapshot();
                    if (onChanged != null) onChanged.run();
                    if (reopenDialog) showVoiceMetaManagerDialog(activity, onChanged);
                })
                .setNegativeButton("取消", (d, w) -> showVoiceMetaManagerDialog(activity, onChanged))
                .show();
    }
}
