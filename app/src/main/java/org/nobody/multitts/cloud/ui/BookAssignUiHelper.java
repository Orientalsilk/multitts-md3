package org.nobody.multitts.cloud.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.nobody.multitts.cloud.AudioPostProcessCallback;
import org.nobody.multitts.cloud.BackgroundRoleAnalyzer;
import org.nobody.multitts.cloud.DialogueContextTracker;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 宿主原生「声音池 → 分配表」（Lg7/c）折叠分组辅助器：
 * - O6.g 字段定义：a = 纯人名（如 "赵无忌"），b = 前缀/分组（如 "《楚臣》" 或 "男"），c = 音色名；
 * - 按《书名》聚合成可点击展开/收起的折叠分组头（小说分组置顶，未分组置底）；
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

    private static String resolveGroupLabel(Object o6g) {
        String prefix = extractPrefix(o6g).trim();
        if (prefix.startsWith("《") && prefix.endsWith("》") && prefix.length() >= 3) {
            String book = AudioPostProcessCallback.cleanBookName(prefix);
            if (!TextUtils.isEmpty(book)) {
                return "《" + book + "》";
            }
        }
        String pureName = extractPureName(o6g);
        String bookFromA = AudioPostProcessCallback.extractBookNameFromPersonKey(pureName);
        if (!TextUtils.isEmpty(bookFromA)) {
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

    public static void bindItemPrefixView(TextView tv, Object o6g) {
        if (tv == null) return;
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
    }

    public static synchronized void initGroups(ArrayList<?> fullList, ArrayList<Object> displayList) {
        sLastQuery = "";
        rebuildDisplayList(fullList, displayList, "", null);
    }

    public static synchronized void filterGroups(ArrayList<?> fullList, ArrayList<Object> displayList, String query) {
        sLastQuery = query == null ? "" : query.trim();
        rebuildDisplayList(fullList, displayList, sLastQuery, null);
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
        int pv = CloudThemeHelper.dp(ctx, 11);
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
        row.addView(tvCount, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return row;
    }

    public static void bindHeaderView(View itemView,
                                      final ArrayList<?> fullList,
                                      final ArrayList<Object> displayList,
                                      int position,
                                      final Object adapter) {
        if (itemView == null || displayList == null || position < 0 || position >= displayList.size()) return;
        Object obj = displayList.get(position);
        if (!(obj instanceof BookHeader)) return;
        final BookHeader header = (BookHeader) obj;

        TextView tvTitle = itemView.findViewById(TAG_TITLE_VIEW);
        TextView tvCount = itemView.findViewById(TAG_COUNT_VIEW);
        if (tvTitle != null) {
            tvTitle.setText((header.expanded ? "▼  " : "▶  ") + header.bookLabel);
        }
        if (tvCount != null) {
            tvCount.setText(header.count + " 个角色");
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
                if (!k.contains(q) && !n.contains(q) && !v.contains(q)) {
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
