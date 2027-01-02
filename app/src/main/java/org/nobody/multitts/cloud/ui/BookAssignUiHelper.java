package org.nobody.multitts.cloud.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import org.nobody.multitts.cloud.AudioPostProcessCallback;
import org.nobody.multitts.cloud.BackgroundRoleAnalyzer;
import org.nobody.multitts.cloud.DialogueContextTracker;
import org.nobody.multitts.cloud.HostBridge;
import org.nobody.multitts.cloud.SynthesisLimiter;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 宿主原生「声音池 → 分配表」（Lg7/c）折叠分组辅助器：
 * - O6.g 字段定义：a = 纯人名（如 "赵无忌"），b = 前缀/分组（如 "《楚臣》" 或 "男"），c = 音色名；
 * - 按《书名》聚合成可点击展开/收起的折叠分组头（小说分组置顶，未分组置底）；
 * - 每个分组头右侧提供独立的「清理」按钮，支持按单个书目安全清理而不影响其他书目；
 * - 小说分组内的子行中间橙色列显示对应的抽象角色条目（如 👨男性青年 / 👨男性中年 / 👴男性老年 / 👩女性青年）；
 * - 与宿主原生的删除（LM3/j）和改音色（LZ6/f）完全兼容。
 */
public final class BookAssignUiHelper {

    public static final class BookHeader {
        public final String bookLabel;
        public final int count;
        public final boolean expanded;

        public BookHeader(String bookLabel, int count, boolean expanded) {
            this.bookLabel = bookLabel;
            this.count = count;
            this.expanded = expanded;
        }
    }

    private static final String DEFAULT_GROUP_LABEL = "未分组 / 通用";
    private static final Set<String> EXPANDED_GROUPS = new HashSet<>();
    private static volatile boolean sInitializedDefaults = false;
    private static volatile String sLastQuery = "";

    private static final int TAG_TITLE_VIEW = 0x71000101;
    private static final int TAG_COUNT_VIEW = 0x71000102;
    private static final int TAG_CLEAR_VIEW = 0x71000103;
    private static final int TAG_MOVE_VIEW = 0x71000104;

    private static java.lang.ref.WeakReference<ArrayList<?>> sLastFullListRef = new java.lang.ref.WeakReference<>(null);
    private static java.lang.ref.WeakReference<ArrayList<Object>> sLastDisplayListRef = new java.lang.ref.WeakReference<>(null);
    private static java.lang.ref.WeakReference<Object> sLastAdapterRef = new java.lang.ref.WeakReference<>(null);

    private BookAssignUiHelper() {
    }

    private static String extractPureName(Object o6g) {
        if (o6g == null) return "";
        try {
            Field f = o6g.getClass().getField("a");
            Object val = f.get(o6g);
            return val instanceof String ? (String) val : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String extractPrefix(Object o6g) {
        if (o6g == null) return "";
        try {
            Field f = o6g.getClass().getField("b");
            Object val = f.get(o6g);
            return val instanceof String ? (String) val : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String extractVoiceName(Object o6g) {
        if (o6g == null) return "";
        try {
            Field f = o6g.getClass().getField("c");
            Object val = f.get(o6g);
            return val instanceof String ? (String) val : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String extractVoiceIdOrName(Object o6g) {
        if (o6g == null) return "";
        try {
            Field fd = o6g.getClass().getField("d");
            Object vd = fd.get(o6g);
            if (vd instanceof String && !((String) vd).trim().isEmpty()) {
                return (String) vd;
            }
        } catch (Throwable ignored) {}
        return extractVoiceName(o6g);
    }

    private static String buildPersonKey(Object o6g) {
        String prefix = extractPrefix(o6g).trim();
        String pure = extractPureName(o6g).trim();
        if (prefix.isEmpty()) return pure;
        if (pure.isEmpty()) return prefix;
        return prefix + "+" + pure;
    }

    private static String resolveGroupLabel(Object o6g) {
        String prefix = extractPrefix(o6g).trim();
        if (prefix.startsWith("《") && prefix.endsWith("》") && prefix.length() >= 3) {
            String book = AudioPostProcessCallback.cleanBookName(prefix);
            if (book != null && !book.isEmpty()) {
                return "《" + book + "》";
            }
        }
        String pureName = extractPureName(o6g);
        String bookFromA = AudioPostProcessCallback.extractBookNameFromPersonKey(pureName);
        if (bookFromA != null && !bookFromA.isEmpty()) {
            return "《" + bookFromA + "》";
        }
        return DEFAULT_GROUP_LABEL;
    }

    private static String inferAbstractLabelFromVoice(String voiceName) {
        String v = voiceName == null ? "" : voiceName;
        String gender = BackgroundRoleAnalyzer.inferVoiceGender(v, null, 0);
        String age = "young";
        if (v.contains("老年") || v.contains("老者") || v.contains("老头") || v.contains("老汉") || v.contains("老人")) {
            age = "elder";
        } else if (v.contains("中年") || v.contains("大叔") || v.contains("成熟") || v.contains("御姐")) {
            age = "middle";
        } else if (v.contains("少年") || v.contains("少女") || v.contains("正太") || v.contains("萝莉") || v.contains("童")) {
            age = "teen";
        }
        return DialogueContextTracker.formatAbstractRoleLabel(gender, age, false);
    }

    private static volatile boolean sRegroupPending = false;

    private static void ensureGroupedAfterHostRefresh(final View anchor) {
        if (anchor == null || sRegroupPending) return;
        final ArrayList<Object> displayList = sLastDisplayListRef.get();
        if (displayList == null || displayList.isEmpty()) return;
        if (displayList.get(0) instanceof BookHeader) return;
        sRegroupPending = true;
        anchor.post(() -> {
            sRegroupPending = false;
            try {
                ArrayList<Object> dl = sLastDisplayListRef.get();
                if (dl == null || dl.isEmpty() || (dl.get(0) instanceof BookHeader)) return;
                HostBridge.ensureRoleCacheCapacity(null, 500);
                ArrayList<?> fl = sLastFullListRef.get();
                List<Object> snapshot = new ArrayList<>();
                synchronized (BookAssignUiHelper.class) {
                    for (Object item : dl) {
                        if (item != null && !(item instanceof BookHeader)) {
                            snapshot.add(item);
                        }
                    }
                    if (snapshot.isEmpty()) return;
                    if (fl != null && fl != dl) {
                        @SuppressWarnings("unchecked")
                        ArrayList<Object> mutableFl = (ArrayList<Object>) fl;
                        // fix81：宿主刷新时绝不用搜索过滤后的 displayList 覆盖完整 fullList。
                        if (sLastQuery == null || sLastQuery.isEmpty()) {
                            java.util.Set<Object> existing = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                            existing.addAll(mutableFl);
                            for (Object item : snapshot) {
                                if (!existing.contains(item)) {
                                    mutableFl.add(item);
                                }
                            }
                        }
                        syncMissingFromVoicePair(mutableFl);
                        refreshGroupsPreservingFullList(mutableFl, dl, sLastQuery, anchor.getContext());
                    } else {
                        ArrayList<Object> tempFull = new ArrayList<>(snapshot);
                        syncMissingFromVoicePair(tempFull);
                        rebuildDisplayList(tempFull, dl, sLastQuery, anchor.getContext());
                    }
                }
                Object adapter = resolveAdapter(anchor);
                if (adapter != null) {
                    Method notifyMethod = adapter.getClass().getMethod("i");
                    notifyMethod.invoke(adapter);
                }
            } catch (Throwable ignored) {}
        });
    }

    /** fix121：旧版按书分组把书名写进 O6.g.b，宿主编辑弹窗却把 b 当抽象角色，导致打开后空白。 */
    private static boolean isBookPrefix(String prefix) {
        return prefix != null && prefix.startsWith("《") && prefix.endsWith("》") && prefix.length() >= 3;
    }

    /** fix121：按书分组条目在编辑弹窗中应展示的“声线角色”；非按书分组返回原 abstract 值。 */
    public static String editGroupText(Context ctx, Object o6g) {
        if (o6g == null) return "";
        String prefix = extractPrefix(o6g).trim();
        if (!isBookPrefix(prefix)) return prefix;
        String personKey = prefix + "+" + extractPureName(o6g).trim();
        String label = DialogueContextTracker.getRoleAbstractLabel(ctx, personKey);
        if (TextUtils.isEmpty(label)) label = inferAbstractLabelFromVoice(extractVoiceName(o6g));
        return TextUtils.isEmpty(label) ? "通用角色" : label;
    }

    /** fix121：编辑弹窗里给按书分组条目回填“声线抽象角色”，避免“抽象角色”空白像没入组。 */
    public static void applyEditGroupText(Context ctx, Object o6g, TextView tv) {
        if (tv == null || o6g == null) return;
        String prefix = extractPrefix(o6g).trim();
        if (!isBookPrefix(prefix)) return;
        String label = editGroupText(ctx, o6g);
        if (!TextUtils.isEmpty(label)) tv.setText(label);
        tv.setHint("所属分组：" + prefix);
    }

    /** fix129：去掉展示用 emoji，写回宿主分组/角色键时保持纯文本，避免“👨男性中年+方龄”这类带表情键。 */
    private static String normalizeAbstractLabel(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        while (!s.isEmpty()) {
            char c = s.charAt(0);
            if (Character.isHighSurrogate(c) && s.length() >= 2) {
                int cp = Character.codePointAt(s, 0);
                if ((cp >= 0x1F000 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF)) {
                    s = s.substring(2).trim();
                    continue;
                }
            }
            break;
        }
        return s;
    }

    /** fix130：给宿主编辑弹窗里的“抽象角色”原子引用回填当前真实取值（无 book 前缀）。 */
    public static String getEditGroupSelectionForAtomic(Context ctx, Object o6g) {
        if (o6g == null) return "";
        String prefix = extractPrefix(o6g).trim();
        if (!isBookPrefix(prefix)) return prefix;
        String label = normalizeAbstractLabel(editGroupText(ctx, o6g));
        return label.isEmpty() ? "通用角色" : label;
    }

    /**
     * fix130：宿主 O6.d.g() 只收集 isAbstract=true 的角色，导致 fix130 把男女主角改成非抽象后，
     * 分配表编辑弹窗反而选不到“男性主角/女性主角”。这里只在编辑弹窗候选中补回这两个分组以及兜底项。
     */
    public static ArrayList<String> augmentAbstractRoleOptions(ArrayList<String> raw) {
        ArrayList<String> out = raw != null ? raw : new ArrayList<String>();
        for (String s : new String[]{"男性主角", "女性主角", "通用角色"}) {
            if (!TextUtils.isEmpty(s) && !out.contains(s)) out.add(s);
        }
        return out;
    }

    /** fix130：确保当前显示的抽象角色一定在下拉候选里，避免宿主 r2.q.i 找不到 PairItem 时把输入框清空。 */
    public static void ensureAbstractOption(ArrayList<Object> items, String value) {
        if (items == null || TextUtils.isEmpty(value)) return;
        try {
            Class<?> pairCls = Class.forName("org.nobody.multitts.ui.common.PairItem");
            for (Object item : items) {
                if (item == null) continue;
                Object v = pairCls.getField("value").get(item);
                if (value.equals(v)) return;
            }
            Object created = pairCls.getConstructor(String.class, String.class).newInstance(value, value);
            items.add(created);
        } catch (Throwable ignored) {}
    }

    /**
     * fix129：按书分组条目在编辑弹窗保存时：
     * 1) O6.g.b 继续保留《书名》，不把角色移出本书分组；
     * 2) 用户选的“抽象角色”写入独立标签表（按 personKey），让列表/编辑弹窗立即读到新分组；
     * 3) 未改动抽象角色（picked 仍为《书名》或空）时，保留原标签，不覆盖成书名。
     */
    public static String applyEditGroupOnSave(Context ctx, Object o6g, String picked) {
        if (o6g != null) {
            String prefix = extractPrefix(o6g).trim();
            if (isBookPrefix(prefix)) {
                String label = normalizeAbstractLabel(picked);
                String personKey = buildPersonKey(o6g);
                if (!personKey.isEmpty()) {
                    try {
                        if (label.isEmpty()) {
                            // fix130：用户清空抽象角色选择时恢复自动分组
                            DialogueContextTracker.clearRoleAbstractLabelManual(ctx, personKey);
                        } else if (!isBookPrefix(label) && !label.equals(prefix)) {
                            DialogueContextTracker.recordRoleAbstractLabelManual(ctx, personKey, label);
                        }
                    } catch (Throwable ignored) {}
                }
                return prefix;
            }
        }
        return normalizeAbstractLabel(picked);
    }

    /** fix121：按书分组条目保存时必须保留书名前缀，不能把抽象角色写回 O6.g.b 把角色移出本书分组。 */
    public static String resolveEditGroupOnSave(Object o6g, String picked) {
        if (o6g != null) {
            String prefix = extractPrefix(o6g).trim();
            if (isBookPrefix(prefix)) return prefix;
        }
        return picked == null ? "" : picked;
    }

    public static void bindItemPrefixView(TextView tv, final Object o6g) {
        if (tv == null) return;
        ensureGroupedAfterHostRefresh(tv);
        String prefix = extractPrefix(o6g).trim();
        if (prefix.startsWith("《") && prefix.endsWith("》") && prefix.length() >= 3) {
            String pureName = extractPureName(o6g).trim();
            String personKey = prefix + "+" + pureName;
            String abstractLabel = DialogueContextTracker.getRoleAbstractLabel(tv.getContext(), personKey);
            if (TextUtils.isEmpty(abstractLabel)) {
                abstractLabel = inferAbstractLabelFromVoice(extractVoiceName(o6g));
            }
            tv.setText(abstractLabel);
            tv.setVisibility(View.VISIBLE);
        } else {
            tv.setText(extractPrefix(o6g));
            tv.setVisibility(View.VISIBLE);
        }
        tv.setOnClickListener(v -> showMoveSingleItemDialog(v, o6g));
        View row = findRowParent(tv);
        if (row != null) {
            row.setOnLongClickListener(v -> {
                showMoveSingleItemDialog(v, o6g);
                return true;
            });
        }
    }

    private static View findRowParent(View v) {
        android.view.ViewParent cur = v.getParent();
        View last = v;
        while (cur instanceof View) {
            View pv = (View) cur;
            if (pv.getClass().getName().contains("RecyclerView") || pv instanceof android.widget.ListView) {
                return last;
            }
            last = pv;
            cur = pv.getParent();
        }
        return null;
    }

    private static Object resolveAdapter(View anyView) {
        Object adapter = sLastAdapterRef.get();
        if (adapter != null) return adapter;
        android.view.ViewParent cur = anyView != null ? anyView.getParent() : null;
        while (cur != null) {
            if (cur.getClass().getName().contains("RecyclerView")) {
                try {
                    Method gm = cur.getClass().getMethod("getAdapter");
                    return gm.invoke(cur);
                } catch (Throwable ignored) {}
                break;
            }
            cur = cur.getParent();
        }
        return null;
    }

    public static synchronized void onActiveBookChanged(String bookName) {
        String clean = AudioPostProcessCallback.cleanBookName(bookName);
        if (!TextUtils.isEmpty(clean)) {
            EXPANDED_GROUPS.add("《" + clean + "》");
            sInitializedDefaults = true;
        }
    }

    public static synchronized void initGroups(ArrayList<?> fullList, ArrayList<Object> displayList) {
        HostBridge.ensureRoleCacheCapacity(null, 500);
        syncMissingFromVoicePair(fullList);
        sLastFullListRef = new java.lang.ref.WeakReference<>(fullList);
        sLastDisplayListRef = new java.lang.ref.WeakReference<>(displayList);
        sLastQuery = "";
        rebuildDisplayList(fullList, displayList, "", null);
    }

    /** fix81：搜索状态下触发宿主刷新时保留完整 fullList，并按当前 query 重建显示列表。 */
    public static synchronized void refreshGroupsPreservingFullList(ArrayList<?> fullList, ArrayList<Object> displayList, String query) {
        refreshGroupsPreservingFullList(fullList, displayList, query, null);
    }

    public static synchronized void refreshGroupsPreservingFullList(ArrayList<?> fullList, ArrayList<Object> displayList, String query, Context ctx) {
        if (fullList == null || displayList == null) return;
        sLastFullListRef = new java.lang.ref.WeakReference<>(fullList);
        sLastDisplayListRef = new java.lang.ref.WeakReference<>(displayList);
        sLastQuery = query == null ? "" : query.trim();
        rebuildDisplayList(fullList, displayList, sLastQuery, ctx);
    }

    public static synchronized void filterGroups(ArrayList<?> fullList, ArrayList<Object> displayList, String query) {
        sLastFullListRef = new java.lang.ref.WeakReference<>(fullList);
        sLastDisplayListRef = new java.lang.ref.WeakReference<>(displayList);
        sLastQuery = query == null ? "" : query.trim();
        rebuildDisplayList(fullList, displayList, sLastQuery, null);
    }

    /** fix82：直接使用 O6/g.smali 补丁提供的无参构造创建对象，不再猜测多参构造默认值或使用 Unsafe。 */
    private static Object instantiateO6g(Class<?> o6gCls, java.lang.reflect.Constructor<?> noArgCtor) {
        if (noArgCtor == null || noArgCtor.getParameterTypes().length != 0) return null;
        try {
            return noArgCtor.newInstance();
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static void syncMissingFromVoicePair(ArrayList<?> fullList) {
        if (fullList == null) return;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (!(res instanceof List)) return;
            List<?> vpList = (List<?>) res;
            if (vpList.isEmpty()) return;

            HostBridge.syncVoiceItemDisplayNames();
            Map<String, String> liveDisplayMap = HostBridge.buildLiveSpeakerDisplayMap();
            Set<String> existingKeys = new HashSet<>();
            Map<String, String> voiceToDisplay = new LinkedHashMap<>(liveDisplayMap);
            Class<?> o6gCls = null;
            for (Object item : fullList) {
                if (item == null) continue;
                if (o6gCls == null) o6gCls = item.getClass();
                String key = buildPersonKey(item);
                if (!TextUtils.isEmpty(key)) existingKeys.add(key);
                String disp = extractVoiceName(item);
                String vid = extractVoiceIdOrName(item);
                if (!TextUtils.isEmpty(vid)) {
                    String liveDisp = liveDisplayMap.get(vid);
                    if (!TextUtils.isEmpty(liveDisp) && !liveDisp.equals(disp)) {
                        try {
                            Field fcLive = item.getClass().getDeclaredField("c");
                            fcLive.setAccessible(true);
                            fcLive.set(item, liveDisp);
                            disp = liveDisp;
                        } catch (Throwable ignored) {}
                    }
                    if (!TextUtils.isEmpty(disp)) {
                        voiceToDisplay.putIfAbsent(vid, disp);
                    }
                }
            }
            if (o6gCls == null) {
                o6gCls = Class.forName("O6.g");
            }

            // Also collect display names from O6.j.g / O6.j.f VoiceItem pools
            try {
                Class<?> ojCls = Class.forName("O6.j");
                for (String fn : new String[]{"g", "f"}) {
                    try {
                        Object mObj = ojCls.getField(fn).get(null);
                        if (!(mObj instanceof Map)) continue;
                        for (Object listObj : ((Map<?, ?>) mObj).values()) {
                            if (!(listObj instanceof List)) continue;
                            for (Object vi : (List<?>) listObj) {
                                if (vi == null) continue;
                                Object val = null;
                                Object name = null;
                                try { val = vi.getClass().getField("value").get(vi); } catch (Throwable ignored) {}
                                try { name = vi.getClass().getField("name").get(vi); } catch (Throwable ignored) {}
                                if (val instanceof String && name instanceof String
                                        && !((String) val).isEmpty() && !((String) name).isEmpty()) {
                                    voiceToDisplay.putIfAbsent((String) val, (String) name);
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}

            java.lang.reflect.Constructor<?> bestCtor = null;
            try {
                bestCtor = o6gCls.getDeclaredConstructor();
                bestCtor.setAccessible(true);
            } catch (Throwable ignored) {}

            Field fa = o6gCls.getDeclaredField("a");
            fa.setAccessible(true);
            Field fb = o6gCls.getDeclaredField("b");
            fb.setAccessible(true);
            Field fc = o6gCls.getDeclaredField("c");
            fc.setAccessible(true);
            Field fd = null;
            try {
                fd = o6gCls.getDeclaredField("d");
                fd.setAccessible(true);
            } catch (Throwable ignored) {}

            ArrayList<Object> mutableFull = (ArrayList<Object>) fullList;
            for (Object vp : vpList) {
                if (vp == null) continue;
                String person = (String) vpCls.getField("person").get(vp);
                String voice = (String) vpCls.getField("voice").get(vp);
                if (TextUtils.isEmpty(person) || TextUtils.isEmpty(voice)) continue;
                if (existingKeys.contains(person)) continue;

                int plus = person.indexOf('+');
                String prefix = (plus > 0) ? person.substring(0, plus).trim() : "";
                String pure = (plus >= 0 && plus + 1 < person.length()) ? person.substring(plus + 1).trim() : person.trim();
                String displayVoice = voiceToDisplay.get(voice);
                if (TextUtils.isEmpty(displayVoice)) displayVoice = voice;

                Object obj = instantiateO6g(o6gCls, bestCtor);
                if (obj == null) break;
                fa.set(obj, pure);
                fb.set(obj, prefix);
                fc.set(obj, displayVoice);
                if (fd != null) fd.set(obj, voice);

                mutableFull.add(obj);
                existingKeys.add(person);
            }
        } catch (Throwable ignored) {}
    }

    public static int getItemViewType(ArrayList<?> displayList, int position) {
        if (displayList == null || position < 0 || position >= displayList.size()) return 0;
        return (displayList.get(position) instanceof BookHeader) ? 1 : 0;
    }

    public static View createHeaderView(ViewGroup parent) {
        Context ctx = parent.getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int mh = CloudThemeHelper.dp(ctx, 10);
        int mv = CloudThemeHelper.dp(ctx, 5);
        lp.setMargins(mh, mv, mh, mv);
        row.setLayoutParams(lp);

        int ph = CloudThemeHelper.dp(ctx, 14);
        int pv = CloudThemeHelper.dp(ctx, 10);
        row.setPadding(ph, pv, ph, pv);

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(CloudThemeHelper.dp(ctx, 14));
        bg.setColor(CloudThemeHelper.card(ctx));
        bg.setStroke(CloudThemeHelper.dp(ctx, 1), CloudThemeHelper.divider(ctx));
        row.setBackground(bg);

        TextView tvTitle = new TextView(ctx);
        tvTitle.setId(TAG_TITLE_VIEW);
        tvTitle.setTextSize(14.5f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(CloudThemeHelper.textPrimary(ctx));
        row.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvCount = new TextView(ctx);
        tvCount.setId(TAG_COUNT_VIEW);
        tvCount.setTextSize(12f);
        tvCount.setTextColor(CloudThemeHelper.primary(ctx));
        LinearLayout.LayoutParams cntLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cntLp.rightMargin = CloudThemeHelper.dp(ctx, 8);
        row.addView(tvCount, cntLp);

        TextView tvMove = new TextView(ctx);
        tvMove.setId(TAG_MOVE_VIEW);
        tvMove.setText("移动");
        tvMove.setTextSize(12.5f);
        tvMove.setTypeface(Typeface.DEFAULT_BOLD);
        tvMove.setGravity(Gravity.CENTER);
        tvMove.setMinHeight(CloudThemeHelper.dp(ctx, 48));
        tvMove.setTextColor(CloudThemeHelper.onPrimaryContainer(ctx));
        GradientDrawable mvBg = new GradientDrawable();
        mvBg.setCornerRadius(CloudThemeHelper.dp(ctx, 12));
        mvBg.setColor(CloudThemeHelper.primaryContainer(ctx));
        tvMove.setBackground(mvBg);
        tvMove.setPadding(CloudThemeHelper.dp(ctx, 10), CloudThemeHelper.dp(ctx, 8),
                CloudThemeHelper.dp(ctx, 10), CloudThemeHelper.dp(ctx, 8));
        LinearLayout.LayoutParams mvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mvLp.rightMargin = CloudThemeHelper.dp(ctx, 6);
        row.addView(tvMove, mvLp);

        TextView tvClear = new TextView(ctx);
        tvClear.setId(TAG_CLEAR_VIEW);
        tvClear.setText("清理");
        tvClear.setTextSize(12.5f);
        tvClear.setTypeface(Typeface.DEFAULT_BOLD);
        tvClear.setGravity(Gravity.CENTER);
        tvClear.setMinHeight(CloudThemeHelper.dp(ctx, 48));
        tvClear.setTextColor(CloudThemeHelper.onErrorContainer(ctx));
        GradientDrawable clrBg = new GradientDrawable();
        clrBg.setCornerRadius(CloudThemeHelper.dp(ctx, 12));
        clrBg.setColor(CloudThemeHelper.errorContainer(ctx));
        tvClear.setBackground(clrBg);
        tvClear.setPadding(CloudThemeHelper.dp(ctx, 10), CloudThemeHelper.dp(ctx, 8),
                CloudThemeHelper.dp(ctx, 10), CloudThemeHelper.dp(ctx, 8));
        row.addView(tvClear, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return row;
    }

    public static void bindHeaderView(View itemView,
                                      final ArrayList<?> fullList,
                                      final ArrayList<Object> displayList,
                                      int position,
                                      final Object adapter) {
        if (fullList != null) sLastFullListRef = new java.lang.ref.WeakReference<>(fullList);
        if (displayList != null) sLastDisplayListRef = new java.lang.ref.WeakReference<>(displayList);
        if (adapter != null) sLastAdapterRef = new java.lang.ref.WeakReference<>(adapter);
        if (itemView == null || displayList == null || position < 0 || position >= displayList.size()) return;
        Object obj = displayList.get(position);
        if (!(obj instanceof BookHeader)) return;
        final BookHeader header = (BookHeader) obj;

        TextView tvTitle = itemView.findViewById(TAG_TITLE_VIEW);
        TextView tvCount = itemView.findViewById(TAG_COUNT_VIEW);
        TextView tvMove = itemView.findViewById(TAG_MOVE_VIEW);
        TextView tvClear = itemView.findViewById(TAG_CLEAR_VIEW);
        if (tvTitle != null) {
            tvTitle.setText((header.expanded ? "▼  " : "▶  ") + header.bookLabel);
        }
        if (tvCount != null) {
            tvCount.setText(header.count + " 个角色");
        }
        if (tvMove != null) {
            tvMove.setOnClickListener(v -> showBatchMoveGroupDialog(
                    v, header, fullList, displayList, adapter));
        }
        if (tvClear != null) {
            tvClear.setOnClickListener(v -> showConfirmClearGroupDialog(
                    v.getContext(), header, fullList, displayList, adapter));
        }

        itemView.setOnClickListener(v -> {
            synchronized (BookAssignUiHelper.class) {
                sInitializedDefaults = true;
                if (EXPANDED_GROUPS.contains(header.bookLabel)) {
                    EXPANDED_GROUPS.remove(header.bookLabel);
                } else {
                    EXPANDED_GROUPS.add(header.bookLabel);
                }
                rebuildDisplayList(fullList, displayList, sLastQuery, v.getContext());
            }
            if (adapter != null) {
                try {
                    Method notifyMethod = adapter.getClass().getMethod("i");
                    notifyMethod.invoke(adapter);
                } catch (Throwable ignored) {}
            }
        });
    }

    private static void showConfirmClearGroupDialog(final Context ctx,
                                                    final BookHeader header,
                                                    final ArrayList<?> fullList,
                                                    final ArrayList<Object> displayList,
                                                    final Object adapter) {
        if (ctx == null || header == null) return;
        if (!(ctx instanceof Activity)) {
            clearSingleGroup(ctx, header.bookLabel, fullList, displayList, adapter);
            return;
        }
        Activity act = (Activity) ctx;
        if (act.isFinishing()) return;

        LinearLayout outer = CloudThemeHelper.createDialogShell(act, "清理分组「" + header.bookLabel + "」", null);
        LinearLayout card = CloudThemeHelper.createCard(act);
        TextView tvMsg = new TextView(act);
        tvMsg.setText("确定要删除该分组下的 " + header.count + " 个角色分配吗？\n仅删除此分组条目，不会影响其他小说或通用角色。");
        tvMsg.setTextSize(13.5f);
        tvMsg.setTextColor(CloudThemeHelper.textPrimary(act));
        card.addView(tvMsg);
        outer.addView(card);

        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = CloudThemeHelper.dp(act, 6);
        btnRow.setLayoutParams(brLp);

        Button btnCancel = CloudThemeHelper.createPillButton(act, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = CloudThemeHelper.dp(act, 8);
        btnRow.addView(btnCancel, cLp);

        Button btnConfirm = CloudThemeHelper.createPillButton(act, "确认清理", true);
        btnRow.addView(btnConfirm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));
        outer.addView(btnRow);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(act, outer);
        btnCancel.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        btnConfirm.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dialog);
            clearSingleGroup(act, header.bookLabel, fullList, displayList, adapter);
        });
        CloudThemeHelper.safeShowDialog(act, dialog);
    }

    private static void clearSingleGroup(final Context ctx,
                                         final String targetGroupLabel,
                                         final ArrayList<?> fullList,
                                         final ArrayList<Object> displayList,
                                         final Object adapter) {
        if (fullList == null || targetGroupLabel == null) return;
        final List<Object> targetItems = new ArrayList<>();
        final List<String[]> toDelete = new ArrayList<>();
        synchronized (BookAssignUiHelper.class) {
            for (Object item : fullList) {
                if (item == null || !targetGroupLabel.equals(resolveGroupLabel(item))) continue;
                String personKey = buildPersonKey(item);
                String voiceName = extractVoiceName(item);
                if (!TextUtils.isEmpty(personKey)) {
                    targetItems.add(item);
                    toDelete.add(new String[]{personKey, voiceName});
                }
            }
        }
        if (toDelete.isEmpty()) return;
        SynthesisLimiter.runCriticalBackground(() -> {
            final List<Object> deletedItems = new ArrayList<>();
            int failed = 0;
            for (int i = 0; i < toDelete.size(); i++) {
                String[] pair = toDelete.get(i);
                try {
                    String existingVoice = findVoicePairVoice(pair[0]);
                    if (existingVoice == null) {
                        deletedItems.add(targetItems.get(i)); // already absent in the database
                        continue;
                    }
                    HostBridge.deleteVoicePairNoVerify(pair[0], existingVoice);
                    if (findVoicePairVoice(pair[0]) == null) deletedItems.add(targetItems.get(i));
                    else failed++;
                } catch (Throwable ignored) {
                    failed++;
                }
            }
            DialogueContextTracker.invalidateVoicePairCache();
            final int removed = deletedItems.size();
            final int failedCount = failed;
            Runnable applyUi = () -> {
                synchronized (BookAssignUiHelper.class) {
                    for (Object item : deletedItems) fullList.remove(item);
                    if (removed == targetItems.size()) EXPANDED_GROUPS.remove(targetGroupLabel);
                    rebuildDisplayList(fullList, displayList, sLastQuery, ctx);
                }
                if (adapter != null) {
                    try { adapter.getClass().getMethod("i").invoke(adapter); } catch (Throwable ignored) {}
                }
                if (ctx instanceof Activity) {
                    String msg = "已清理「" + targetGroupLabel + "」" + removed + " 个角色";
                    if (failedCount > 0) msg += "；" + failedCount + " 个未能确认删除，已保留在列表中";
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
                }
            };
            if (ctx instanceof Activity) CloudThemeHelper.safeRunOnUi((Activity) ctx, applyUi);
            else applyUi.run();
        });
    }

    /** Returns the current voice for a person key, or null when the key is absent. */
    private static String findVoicePairVoice(String personKey) throws Exception {
        Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
        Object result = vpCls.getMethod("load").invoke(null);
        if (!(result instanceof List)) throw new IllegalStateException("VoicePair.load() did not return a list");
        for (Object item : (List<?>) result) {
            if (item == null) continue;
            String person = (String) vpCls.getField("person").get(item);
            if (personKey.equals(person)) return (String) vpCls.getField("voice").get(item);
        }
        return null;
    }


    private static List<String> collectBookGroupOptions(ArrayList<?> fullList, Context ctx) {
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
        String active = ctx != null ? AudioPostProcessCallback.getActiveBookName(ctx) : "";
        if (!TextUtils.isEmpty(active)) {
            set.add("《" + active + "》");
        }
        if (fullList != null) {
            for (Object item : fullList) {
                if (item == null) continue;
                String lbl = resolveGroupLabel(item);
                if (!DEFAULT_GROUP_LABEL.equals(lbl)) {
                    set.add(lbl);
                }
            }
        }
        set.add(DEFAULT_GROUP_LABEL);
        return new ArrayList<>(set);
    }

    private static void showMoveSingleItemDialog(View anchor, final Object o6g) {
        if (anchor == null || o6g == null) return;
        Context ctx = anchor.getContext();
        if (!(ctx instanceof Activity)) return;
        final Activity act = (Activity) ctx;
        if (act.isFinishing()) return;

        final ArrayList<?> fullList = sLastFullListRef.get();
        final ArrayList<Object> displayList = sLastDisplayListRef.get();
        final Object adapter = resolveAdapter(anchor);

        final String pureName = extractPureName(o6g).trim();
        final String curGroup = resolveGroupLabel(o6g);
        List<String> options = collectBookGroupOptions(fullList, act);

        LinearLayout outer = CloudThemeHelper.createDialogShell(
                act,
                "调整分组：" + (pureName.isEmpty() ? "角色" : pureName),
                null);

        LinearLayout card = CloudThemeHelper.createCard(act);
        TextView tvSub = new TextView(act);
        tvSub.setText("当前所在分组：" + curGroup + "（也可长按任意角色行调整）");
        tvSub.setTextSize(12.5f);
        tvSub.setTextColor(CloudThemeHelper.textSecondary(act));
        tvSub.setPadding(0, 0, 0, CloudThemeHelper.dp(act, 6));
        card.addView(tvSub);
        final android.widget.RadioGroup rg = new android.widget.RadioGroup(act);
        rg.setOrientation(LinearLayout.VERTICAL);
        final String[] selected = new String[]{ curGroup };
        for (int i = 0; i < options.size(); i++) {
            final String opt = options.get(i);
            android.widget.RadioButton rb = new android.widget.RadioButton(act);
            rb.setText(opt);
            rb.setTextSize(14f);
            rb.setTextColor(CloudThemeHelper.textPrimary(act));
            rb.setPadding(CloudThemeHelper.dp(act, 4), CloudThemeHelper.dp(act, 6),
                    CloudThemeHelper.dp(act, 4), CloudThemeHelper.dp(act, 6));
            rb.setChecked(opt.equals(curGroup));
            rb.setOnCheckedChangeListener((b, isChecked) -> {
                if (isChecked) selected[0] = opt;
            });
            rg.addView(rb);
        }
        card.addView(rg);

        final android.widget.EditText etNew = new android.widget.EditText(act);
        etNew.setHint("或输入新小说名（如：楚臣）");
        etNew.setSingleLine(true);
        etNew.setTextSize(13.5f);
        etNew.setTextColor(CloudThemeHelper.textPrimary(act));
        etNew.setHintTextColor(CloudThemeHelper.textSecondary(act));
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etLp.topMargin = CloudThemeHelper.dp(act, 8);
        card.addView(etNew, etLp);
        outer.addView(card);

        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = CloudThemeHelper.dp(act, 6);
        btnRow.setLayoutParams(brLp);

        Button btnCancel = CloudThemeHelper.createPillButton(act, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = CloudThemeHelper.dp(act, 8);
        btnRow.addView(btnCancel, cLp);

        Button btnSave = CloudThemeHelper.createPillButton(act, "移入分组", true);
        btnRow.addView(btnSave, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        outer.addView(btnRow);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(act, outer);
        btnCancel.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        btnSave.setOnClickListener(v -> {
            String typed = etNew.getText() != null ? AudioPostProcessCallback.cleanBookName(etNew.getText().toString()) : "";
            String targetGroup = !TextUtils.isEmpty(typed) ? ("《" + typed + "》") : selected[0];
            CloudThemeHelper.safeDismissDialog(dialog);
            if (targetGroup.equals(curGroup)) return;
            List<Object> one = new ArrayList<>();
            one.add(o6g);
            moveItemsToGroup(act, one, targetGroup, fullList, displayList, adapter);
        });
        CloudThemeHelper.safeShowDialog(act, dialog);
    }

    private static void showBatchMoveGroupDialog(View anchor,
                                                 final BookHeader header,
                                                 final ArrayList<?> fullList,
                                                 final ArrayList<Object> displayList,
                                                 final Object adapter) {
        if (anchor == null || header == null || fullList == null) return;
        Context ctx = anchor.getContext();
        if (!(ctx instanceof Activity)) return;
        final Activity act = (Activity) ctx;
        if (act.isFinishing()) return;

        final List<Object> groupItems = new ArrayList<>();
        for (Object item : fullList) {
            if (item != null && header.bookLabel.equals(resolveGroupLabel(item))) {
                groupItems.add(item);
            }
        }
        if (groupItems.isEmpty()) return;

        List<String> options = collectBookGroupOptions(fullList, act);
        options.remove(header.bookLabel);

        LinearLayout outer = CloudThemeHelper.createDialogShell(
                act,
                "批量移动「" + header.bookLabel + "」",
                null);

        LinearLayout cardTarget = CloudThemeHelper.createCard(act);
        TextView tvSub = new TextView(act);
        tvSub.setText("勾选要移动的角色（共 " + groupItems.size() + " 个），移入目标小说分组");
        tvSub.setTextSize(12.5f);
        tvSub.setTextColor(CloudThemeHelper.textSecondary(act));
        tvSub.setPadding(0, 0, 0, CloudThemeHelper.dp(act, 6));
        cardTarget.addView(tvSub);
        TextView tvT = CloudThemeHelper.createSectionTitle(act, "目标分组");
        cardTarget.addView(tvT);

        final android.widget.RadioGroup rg = new android.widget.RadioGroup(act);
        rg.setOrientation(LinearLayout.VERTICAL);
        final String[] selected = new String[]{ options.isEmpty() ? DEFAULT_GROUP_LABEL : options.get(0) };
        for (int i = 0; i < options.size(); i++) {
            final String opt = options.get(i);
            android.widget.RadioButton rb = new android.widget.RadioButton(act);
            rb.setText(opt);
            rb.setTextSize(14f);
            rb.setTextColor(CloudThemeHelper.textPrimary(act));
            rb.setChecked(i == 0);
            rb.setOnCheckedChangeListener((b, isChecked) -> {
                if (isChecked) selected[0] = opt;
            });
            rg.addView(rb);
        }
        cardTarget.addView(rg);

        final android.widget.EditText etNew = new android.widget.EditText(act);
        etNew.setHint("或输入新小说名（如：楚臣）");
        etNew.setSingleLine(true);
        etNew.setTextSize(13.5f);
        etNew.setTextColor(CloudThemeHelper.textPrimary(act));
        etNew.setHintTextColor(CloudThemeHelper.textSecondary(act));
        cardTarget.addView(etNew);
        outer.addView(cardTarget);

        LinearLayout cardItems = CloudThemeHelper.createCard(act);
        TextView tvI = CloudThemeHelper.createSectionTitle(act, "选择角色（默认全选）");
        cardItems.addView(tvI);

        android.widget.ScrollView sv = new android.widget.ScrollView(act);
        LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        final boolean[] checkedArr = new boolean[groupItems.size()];
        for (int i = 0; i < groupItems.size(); i++) {
            checkedArr[i] = true;
            Object item = groupItems.get(i);
            final int idx = i;
            android.widget.CheckBox cb = new android.widget.CheckBox(act);
            cb.setText(extractPureName(item) + "  ·  " + extractVoiceName(item));
            cb.setTextSize(13f);
            cb.setTextColor(CloudThemeHelper.textPrimary(act));
            cb.setChecked(true);
            cb.setOnCheckedChangeListener((b, isChecked) -> checkedArr[idx] = isChecked);
            listBox.addView(cb);
        }
        sv.addView(listBox);
        int maxH = CloudThemeHelper.dp(act, 200);
        cardItems.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));
        outer.addView(cardItems);

        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = CloudThemeHelper.dp(act, 6);
        btnRow.setLayoutParams(brLp);

        Button btnCancel = CloudThemeHelper.createPillButton(act, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = CloudThemeHelper.dp(act, 8);
        btnRow.addView(btnCancel, cLp);

        Button btnMove = CloudThemeHelper.createPillButton(act, "确认移动", true);
        btnRow.addView(btnMove, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        outer.addView(btnRow);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(act, outer);
        btnCancel.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        btnMove.setOnClickListener(v -> {
            String typed = etNew.getText() != null ? AudioPostProcessCallback.cleanBookName(etNew.getText().toString()) : "";
            String targetGroup = !TextUtils.isEmpty(typed) ? ("《" + typed + "》") : selected[0];
            List<Object> chosen = new ArrayList<>();
            for (int i = 0; i < groupItems.size(); i++) {
                if (checkedArr[i]) chosen.add(groupItems.get(i));
            }
            CloudThemeHelper.safeDismissDialog(dialog);
            if (chosen.isEmpty() || targetGroup.equals(header.bookLabel)) return;
            moveItemsToGroup(act, chosen, targetGroup, fullList, displayList, adapter);
        });
        CloudThemeHelper.safeShowDialog(act, dialog);
    }

    private static void moveItemsToGroup(final Activity act,
                                         final List<Object> items,
                                         final String targetGroupLabel,
                                         final ArrayList<?> fullList,
                                         final ArrayList<Object> displayList,
                                         final Object adapter) {
        if (act == null || items == null || items.isEmpty() || TextUtils.isEmpty(targetGroupLabel)) return;
        final boolean toDefault = DEFAULT_GROUP_LABEL.equals(targetGroupLabel);
        final List<String[]> ops = new ArrayList<>(); // { oldKey, newKey, voiceName, newPrefix, abstractLabel }
        final List<Object> opObjs = new ArrayList<>();

        synchronized (BookAssignUiHelper.class) {
            for (Object o6g : items) {
                if (o6g == null) continue;
                String oldPrefix = extractPrefix(o6g).trim();
                String pureName = extractPureName(o6g).trim();
                String voiceName = extractVoiceIdOrName(o6g);
                if (TextUtils.isEmpty(pureName) || TextUtils.isEmpty(voiceName)) continue;

                String oldKey = buildPersonKey(o6g);
                String abstractLabel = DialogueContextTracker.getRoleAbstractLabel(act, oldKey);
                if (TextUtils.isEmpty(abstractLabel) && !oldPrefix.startsWith("《") && !TextUtils.isEmpty(oldPrefix)) {
                    abstractLabel = oldPrefix;
                }
                if (TextUtils.isEmpty(abstractLabel)) {
                    abstractLabel = inferAbstractLabelFromVoice(voiceName);
                }

                String newPrefix = toDefault ? normalizeAbstractLabel(abstractLabel) : targetGroupLabel;
                if (newPrefix == null || newPrefix.isEmpty()) newPrefix = "通用角色";
                String newKey = newPrefix + "+" + pureName;
                if (newKey.equals(oldKey)) continue;

                ops.add(new String[]{ oldKey, newKey, voiceName, newPrefix, abstractLabel != null ? abstractLabel : "" });
                opObjs.add(o6g);
            }
        }

        final int movedCount = ops.size();
        if (movedCount == 0) return;

        SynthesisLimiter.runCriticalBackground(() -> {
            final List<Integer> succeededIdx = new ArrayList<>();
            int failed = 0;
            String errMsg = null;
            try {
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                java.lang.reflect.Constructor<?> ctor = vpCls.getConstructor(String.class, String.class);
                Method addMethod = vpCls.getMethod("add", vpCls);
                for (int i = 0; i < ops.size(); i++) {
                    String[] op = ops.get(i);
                    String oldKey = op[0];
                    String newKey = op[1];
                    String fallbackVoice = op[2];
                    String abstractLabel = op[4];
                    String voice = fallbackVoice;
                    boolean createdNew = false;
                    boolean safeToKeepNew = false;
                    try {
                        String oldVoice = findVoicePairVoice(oldKey);
                        if (!TextUtils.isEmpty(oldVoice)) {
                            voice = oldVoice;
                        }
                        String newVoice = findVoicePairVoice(newKey);
                        if (newVoice != null && !voice.equals(newVoice)) {
                            HostBridge.deleteVoicePairNoVerify(newKey, newVoice);
                            newVoice = findVoicePairVoice(newKey);
                        }
                        if (newVoice == null) {
                            addMethod.invoke(null, ctor.newInstance(newKey, voice));
                            createdNew = true;
                            if (!voice.equals(findVoicePairVoice(newKey))) {
                                throw new IllegalStateException("新分组映射写入后未能验证：" + newKey);
                            }
                        }

                        if (oldVoice != null) {
                            HostBridge.deleteVoicePairNoVerify(oldKey, oldVoice);
                            if (findVoicePairVoice(oldKey) != null) {
                                throw new IllegalStateException("旧分组映射删除失败或仍然存在：" + oldKey);
                            }
                        }

                        safeToKeepNew = true;
                        succeededIdx.add(i);
                        try {
                            HostBridge.invalidateRoleMemoryCacheKey(oldKey);
                            HostBridge.putRoleMemoryCache(newKey, voice);
                            if (!toDefault && !TextUtils.isEmpty(abstractLabel)) {
                                DialogueContextTracker.recordRoleAbstractLabelManual(act, newKey, abstractLabel);
                            }
                        } catch (Throwable ignored) {}
                    } catch (Throwable itemError) {
                        failed++;
                        // Roll back only when the old mapping was not safely removed/confirmed.
                        if (createdNew && !safeToKeepNew) {
                            try {
                                if (voice.equals(findVoicePairVoice(newKey))) {
                                    HostBridge.deleteVoicePairNoVerify(newKey, voice);
                                }
                            } catch (Throwable ignored) {}
                        }
                        if (errMsg == null) errMsg = itemError.getMessage();
                    }
                }
                DialogueContextTracker.invalidateVoicePairCache();
            } catch (Throwable t) {
                errMsg = t.getMessage();
            }
            final String finalErr = errMsg;
            final int failedCount = failed;
            CloudThemeHelper.safeRunOnUi(act, () -> {
                if (!succeededIdx.isEmpty()) {
                    synchronized (BookAssignUiHelper.class) {
                        for (int idx : succeededIdx) {
                            Object o6g = opObjs.get(idx);
                            String newKey = ops.get(idx)[1];
                            String newPrefix = ops.get(idx)[3];
                            if (fullList != null) {
                                java.util.Iterator<?> it = fullList.iterator();
                                while (it.hasNext()) {
                                    Object existing = it.next();
                                    if (existing != null && existing != o6g && newKey.equals(buildPersonKey(existing))) {
                                        it.remove();
                                    }
                                }
                            }
                            try {
                                Field bf = o6g.getClass().getField("b");
                                bf.set(o6g, newPrefix);
                            } catch (Throwable ignored) {}
                        }
                        EXPANDED_GROUPS.add(targetGroupLabel);
                        sInitializedDefaults = true;
                        if (fullList != null && displayList != null) {
                            rebuildDisplayList(fullList, displayList, sLastQuery, act);
                        }
                    }
                    if (adapter != null) {
                        try {
                            Method notifyMethod = adapter.getClass().getMethod("i");
                            notifyMethod.invoke(adapter);
                        } catch (Throwable ignored) {}
                    }
                }
                if (finalErr != null && succeededIdx.isEmpty()) {
                    Toast.makeText(act, "移动失败，原分组已保留：" + finalErr, Toast.LENGTH_LONG).show();
                } else if (finalErr != null && failedCount > 0) {
                    Toast.makeText(act, "已将 " + succeededIdx.size() + " 个角色移入「" + targetGroupLabel + "」；" + failedCount + " 个保留原分组（" + finalErr + "）", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(act, "已将 " + succeededIdx.size() + " 个角色移入「" + targetGroupLabel + "」", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private static void rebuildDisplayList(ArrayList<?> fullList,
                                           ArrayList<Object> displayList,
                                           String query,
                                           Context ctx) {
        if (displayList == null) return;
        displayList.clear();
        if (fullList == null || fullList.isEmpty()) return;

        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        Map<String, List<Object>> bookGroups = new LinkedHashMap<>();
        List<Object> defaultItems = new ArrayList<>();

        for (Object item : fullList) {
            if (item == null) continue;
            if (!q.isEmpty()) {
                String k = extractPrefix(item).toLowerCase(Locale.ROOT);
                String n = extractPureName(item).toLowerCase(Locale.ROOT);
                String v = extractVoiceName(item).toLowerCase(Locale.ROOT);
                // fix129：橙色列显示的抽象角色也要可搜索，否则用户搜“男性中年”找不到按书分组的人
                String roleLabel = editGroupText(ctx, item).toLowerCase(Locale.ROOT);
                if (!k.contains(q) && !n.contains(q) && !v.contains(q) && !roleLabel.contains(q)) {
                    continue;
                }
            }
            String label = resolveGroupLabel(item);
            if (DEFAULT_GROUP_LABEL.equals(label)) {
                defaultItems.add(item);
            } else {
                List<Object> list = bookGroups.get(label);
                if (list == null) {
                    list = new ArrayList<>();
                    bookGroups.put(label, list);
                }
                list.add(item);
            }
        }

        Map<String, List<Object>> ordered = new LinkedHashMap<>(bookGroups);
        if (!defaultItems.isEmpty()) {
            ordered.put(DEFAULT_GROUP_LABEL, defaultItems);
        }

        if (!sInitializedDefaults && !ordered.isEmpty()) {
            sInitializedDefaults = true;
            String activeBook = ctx != null ? AudioPostProcessCallback.getActiveBookName(ctx) : "";
            String activeLabel = !TextUtils.isEmpty(activeBook) ? ("《" + activeBook + "》") : "";
            if (!activeLabel.isEmpty() && ordered.containsKey(activeLabel)) {
                EXPANDED_GROUPS.add(activeLabel);
            } else if (ordered.size() <= 2) {
                EXPANDED_GROUPS.addAll(ordered.keySet());
            } else {
                String firstKey = ordered.keySet().iterator().next();
                EXPANDED_GROUPS.add(firstKey);
            }
        }

        for (Map.Entry<String, List<Object>> entry : ordered.entrySet()) {
            String label = entry.getKey();
            List<Object> items = entry.getValue();
            boolean expanded = !q.isEmpty() || EXPANDED_GROUPS.contains(label);
            displayList.add(new BookHeader(label, items.size(), expanded));
            if (expanded) {
                displayList.addAll(items);
            }
        }
    }
}
