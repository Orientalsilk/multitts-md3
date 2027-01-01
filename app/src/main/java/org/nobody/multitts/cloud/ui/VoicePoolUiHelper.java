package org.nobody.multitts.cloud.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import org.nobody.multitts.cloud.VoicePlatformNaming;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 声音池管理页（宿主 g7/l + b7/h）的展示增强。
 *
 * <p>宿主没有源码，只通过 smali 钩子接入，所有宿主类型都用反射访问，避免把宿主类打进 cloud dex：
 * <ul>
 *   <li>{@link #bindVoiceRow}：条目副行显示具体引擎名（bdetts / 小米语音 / 讯飞配音 / Google Gemini 等），
 *       若 name 已带「平台 · 音色名」前缀则标题只留音色名，避免重复；</li>
 *   <li>{@link #filterVoiceItems}：搜索覆盖音色名、声音池和引擎名（中文标签与平台键都匹配），
 *       并叠加角色/引擎筛选；</li>
 *   <li>{@link #attachFragmentView}：在 fragment_recycler 的 RecyclerView 上方插入搜索框与两排筛选 chips，
 *       不改宿主布局结构，不影响其他 tab。</li>
 * </ul>
 */
public final class VoicePoolUiHelper {

    private static final String OTHER_ROLE = "__other__";

    private static WeakReference<Object> sAdapterRef = new WeakReference<>(null);
    private static WeakReference<RecyclerView> sRecyclerViewRef = new WeakReference<>(null);
    private static WeakReference<EditText> sSearchBoxRef = new WeakReference<>(null);
    private static WeakReference<TextView> sEmptyViewRef = new WeakReference<>(null);
    private static final List<ChipBinding> sChips = new ArrayList<>();
    private static String sEngineIdPkg = "";
    private static int sEngineIdRes = 0;

    private static String sQuery = "";
    private static String sRoleFilter = null;
    private static String sEngineFilter = null;

    private static final Map<String, Field> FIELD_CACHE = new LinkedHashMap<>();

    private VoicePoolUiHelper() {}

    // ------------------------------------------------------------------ 反射小工具

    private static Field field(Class<?> type, String name) {
        String key = type.getName() + "#" + name;
        Field cached = FIELD_CACHE.get(key);
        if (cached != null) return cached;
        Class<?> c = type;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                FIELD_CACHE.put(key, f);
                return f;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static String readString(Object obj, String fieldName) {
        if (obj == null) return "";
        Field f = field(obj.getClass(), fieldName);
        if (f == null) return "";
        try {
            Object v = f.get(obj);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Object readField(Object obj, String fieldName) {
        if (obj == null) return null;
        Field f = field(obj.getClass(), fieldName);
        if (f == null) return null;
        try {
            return f.get(obj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean writeField(Object obj, String fieldName, Object value) {
        if (obj == null) return false;
        Field f = field(obj.getClass(), fieldName);
        if (f == null) return false;
        try {
            f.set(obj, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String normalize(String raw) {
        if (raw == null) return "";
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (!Character.isWhitespace(ch) && ch != '\u3000') sb.append(ch);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ 引擎名

    private static String engineCodeOfVoiceItem(Object voiceItem) {
        String value = readString(voiceItem, "value");
        String code = VoicePlatformNaming.resolveEngineCode(value);
        if (!code.isEmpty()) return code;
        String prefix = splitNamePrefix(readString(voiceItem, "name"));
        if (!prefix.isEmpty()) {
            String canonical = VoicePlatformNaming.resolveEngineCode(prefix);
            if (!canonical.isEmpty()) return canonical;
        }
        return "";
    }

    /** 所属公司/品牌分组键：微软（Edge/离线/翻译）、百度（bdetts/bdotts）、字节/火山 等。 */
    public static String engineFamilyKeyOfVoiceItem(Object voiceItem) {
        String code = engineCodeOfVoiceItem(voiceItem);
        if (!code.isEmpty()) {
            String family = VoicePlatformNaming.platformFamilyKey(code);
            if (!family.isEmpty()) return family;
        }
        String label = engineLabelOfVoiceItem(voiceItem);
        if (!label.isEmpty()) return VoicePlatformNaming.familyKeyForLabel(label);
        return "";
    }

    /** 所属公司/品牌的用户可读标签，用于引擎筛选 chips。 */
    public static String engineFamilyNameOfVoiceItem(Object voiceItem) {
        String key = engineFamilyKeyOfVoiceItem(voiceItem);
        if (key.isEmpty()) return "";
        if (key.startsWith("label:")) return key.substring("label:".length());
        return VoicePlatformNaming.platformFamilyName(key);
    }

    private static boolean matchesEngineFilter(Object item, String engineFilter) {
        if (engineFilter == null) return true;
        String familyKey = engineFamilyKeyOfVoiceItem(item);
        if (engineFilter.equalsIgnoreCase(familyKey)) return true;
        String familyName = engineFamilyNameOfVoiceItem(item);
        if (engineFilter.equalsIgnoreCase(familyName)) return true;
        return engineFilter.equalsIgnoreCase(engineLabelOfVoiceItem(item));
    }

    /** 从 VoiceItem.value（voiceId）或已带前缀的 name 里解析可读引擎标签。 */
    public static String engineLabelOfVoiceItem(Object voiceItem) {
        // 与角色配音、导出命名共用 VoicePlatformNaming.platformLabel，避免各页各写一套映射。
        String value = readString(voiceItem, "value");
        String name = readString(voiceItem, "name");
        return VoicePlatformNaming.platformLabel(value, name);
    }

    private static String splitNamePrefix(String name) {
        if (name == null) return "";
        String s = name.trim();
        int idx = s.indexOf(" · ");
        if (idx <= 0) idx = s.indexOf(" • ");
        if (idx <= 0) idx = s.indexOf('•');
        if (idx <= 0) idx = s.indexOf('·');
        if (idx <= 0) idx = s.indexOf('｜');
        if (idx <= 0) idx = s.indexOf('|');
        if (idx <= 0) return "";
        String prefix = s.substring(0, idx).trim();
        // 「男童-云亦」这类是音色名本身，不做前缀拆解
        if (prefix.isEmpty() || prefix.contains("-") || prefix.contains("_")) return "";
        return prefix;
    }

    private static String stripEnginePrefix(String name, String engineLabel) {
        String s = name == null ? "" : name.trim();
        if (engineLabel == null || engineLabel.isEmpty()) return s;
        String[] separators = {" · ", " • ", "•", "·", "｜", "|"};
        for (String sep : separators) {
            String prefix = engineLabel + sep;
            if (s.length() > prefix.length() && s.regionMatches(true, 0, prefix, 0, prefix.length())) {
                String rest = s.substring(prefix.length()).trim();
                if (!rest.isEmpty()) return rest;
            }
        }
        return s;
    }

    /** smali 钩子：在 b7/h.n 绑定声音池条目后补齐引擎副行。 */
    public static void bindVoiceRow(Object holder, Object voiceItem) {
        if (holder == null || voiceItem == null) return;
        try {
            Object titleObj = readField(holder, "z");
            Object groupObj = readField(holder, "y");
            if (!(titleObj instanceof TextView)) return;
            TextView title = (TextView) titleObj;
            String rawName = readString(voiceItem, "name");
            String engine = engineLabelOfVoiceItem(voiceItem);
            String cleanName = stripEnginePrefix(rawName, engine);
            if (!cleanName.isEmpty() && !cleanName.contentEquals(title.getText())) {
                title.setText(cleanName);
            }
            if (groupObj instanceof TextView) {
                TextView groupView = (TextView) groupObj;
                String group = readString(voiceItem, "group").trim();
                if (!group.isEmpty() && !group.contentEquals(groupView.getText())) {
                    groupView.setText(group);
                }
            }
            View parent = (View) title.getParent();
            if (parent instanceof ViewGroup) {
                String pkg = parent.getContext().getPackageName();
                if (!pkg.equals(sEngineIdPkg)) {
                    sEngineIdPkg = pkg;
                    sEngineIdRes = parent.getResources().getIdentifier("voice_item_engine", "id", pkg);
                }
                int id = sEngineIdRes;
                if (id != 0) {
                    View engineView = parent.findViewById(id);
                    if (engineView instanceof TextView) {
                        TextView ev = (TextView) engineView;
                        if (engine.isEmpty()) {
                            ev.setVisibility(View.GONE);
                        } else {
                            ev.setVisibility(View.VISIBLE);
                            ev.setText(engine);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            android.util.Log.e("VoicePoolUi", "bind failed", t);
        }
    }

    // ------------------------------------------------------------------ 过滤

    /** smali 钩子：替换 b7/h.g 里声音池分支的宿主过滤，额外匹配引擎标签并叠加 chips 筛选。 */
    public static void filterVoiceItems(String query, List source, ArrayList out) {
        if (out == null) return;
        out.clear();
        if (source == null) return;
        String q = normalize(query == null ? "" : query);
        String roleFilter = sRoleFilter;
        String engineFilter = sEngineFilter;
        for (Object item : source) {
            if (item == null) continue;
            String group = readString(item, "group").trim();
            String roleKey = group.isEmpty() ? OTHER_ROLE : group;
            if (roleFilter != null && !roleFilter.equals(roleKey)) continue;
            String engine = engineLabelOfVoiceItem(item);
            if (!matchesEngineFilter(item, engineFilter)) continue;
            if (!q.isEmpty()) {
                String value = readString(item, "value");
                String id = readString(item, "id");
                String name = readString(item, "name");
                String code = VoicePlatformNaming.resolveEngineCode(value);
                String platform = code.isEmpty() ? "" : VoicePlatformNaming.platformDisplayName(code);
                String familyKey = engineFamilyKeyOfVoiceItem(item);
                String familyName = engineFamilyNameOfVoiceItem(item);
                String haystack = normalize(joinFields(
                        name, value, id, group, engine, platform, code, familyKey, familyName));
                if (!haystack.contains(q)) continue;
            }
            out.add(item);
        }
    }

    /** 供 cloud 侧或测试直接调用：判断单个条目是否匹配关键词与筛选。 */
    public static boolean matchesVoiceItem(Object item, String query, String roleFilter, String engineFilter) {
        if (item == null) return false;
        String group = readString(item, "group").trim();
        String roleKey = group.isEmpty() ? OTHER_ROLE : group;
        if (roleFilter != null && !roleFilter.equals(roleKey)) return false;
        String engine = engineLabelOfVoiceItem(item);
        if (!matchesEngineFilter(item, engineFilter)) return false;
        String q = normalize(query == null ? "" : query);
        if (q.isEmpty()) return true;
        String value = readString(item, "value");
        String id = readString(item, "id");
        String name = readString(item, "name");
        String code = VoicePlatformNaming.resolveEngineCode(value);
        String platform = code.isEmpty() ? "" : VoicePlatformNaming.platformDisplayName(code);
        String familyKey = engineFamilyKeyOfVoiceItem(item);
        String familyName = engineFamilyNameOfVoiceItem(item);
        String haystack = normalize(joinFields(
                name, value, id, group, engine, platform, code, familyKey, familyName));
        return haystack.contains(q);
    }

    private static String joinFields(String... fields) {
        StringBuilder sb = new StringBuilder();
        for (String field : fields) {
            if (sb.length() > 0) sb.append('\u0001');
            sb.append(field == null ? "" : field);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ UI 注入

    private static int dp(Context ctx, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                ctx.getResources().getDisplayMetrics()));
    }

    private static int themeColor(Context ctx, int attr, int fallback) {
        try {
            TypedValue tv = new TypedValue();
            if (ctx.getTheme().resolveAttribute(attr, tv, true)) {
                if (tv.resourceId != 0) {
                    // getColor(int) 全 API 可用；Context.getColor 要 API 23，minSdk 是 21。
                    return ctx.getResources().getColor(tv.resourceId);
                }
                return tv.data;
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static GradientDrawable roundedBg(int fill, int stroke, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(radiusPx);
        d.setColor(fill);
        if (stroke != 0) d.setStroke(Math.max(1, radiusPx / 16), stroke);
        return d;
    }

    private static final class ChipBinding {
        final WeakReference<TextView> viewRef;
        final String value;

        ChipBinding(TextView view, String value) {
            this.viewRef = new WeakReference<>(view);
            this.value = value;
        }
    }

    /** smali 钩子：在 g7/l.w 创建 RecyclerView 后插入搜索框与角色/引擎筛选。 */
    public static void attachFragmentView(View root, Object fragment) {
        android.util.Log.d("VoicePoolUi", "attach root=" + (root == null ? "null" : root.getClass().getName()));
        // 每次挂载先断开旧页面引用并重置筛选，早退分支也不能留着上一个 Fragment/Activity 的 View。
        sAdapterRef = new WeakReference<>(null);
        sRecyclerViewRef = new WeakReference<>(null);
        sSearchBoxRef = new WeakReference<>(null);
        sEmptyViewRef = new WeakReference<>(null);
        sChips.clear();
        sQuery = "";
        sRoleFilter = null;
        sEngineFilter = null;
        if (!(root instanceof ViewGroup)) return;
        try {
            Context ctx = root.getContext();
            int rvId = ctx.getResources().getIdentifier("recycler_list", "id", ctx.getPackageName());
            if (rvId == 0) {
                android.util.Log.w("VoicePoolUi", "attach: recycler_list id not found in " + ctx.getPackageName());
                return;
            }
            View rvView = root.findViewById(rvId);
            android.util.Log.d("VoicePoolUi", "attach: rv=" + (rvView == null ? "null" : rvView.getClass().getName()));
            if (!(rvView instanceof RecyclerView)) return;
            RecyclerView rv = (RecyclerView) rvView;
            // 宿主 R8 裁剪掉了 RecyclerView.getAdapter()，不能直接调用；从 Fragment 字段 Y 取合并适配器。
            Object adapter = readField(fragment, "Y");
            android.util.Log.d("VoicePoolUi", "attach: adapter=" + (adapter == null ? "null" : adapter.getClass().getName())
                    + " parent=" + (rv.getParent() == null ? "null" : rv.getParent().getClass().getName()));
            if (adapter == null || !"b7.h".equals(adapter.getClass().getName())) return;
            View parentView = (View) rv.getParent();
            if (!(parentView instanceof ViewGroup)) return;
            ViewGroup parent = (ViewGroup) parentView;

            sAdapterRef = new WeakReference<>(adapter);
            sRecyclerViewRef = new WeakReference<>(rv);

            List source = (List) readField(adapter, "k");
            Map<String, String> roles = new LinkedHashMap<>();
            Map<String, String> engines = new LinkedHashMap<>();
            if (source != null) {
                for (Object item : source) {
                    String g = readString(item, "group").trim();
                    roles.put(g.isEmpty() ? OTHER_ROLE : g, g.isEmpty() ? "其他" : g);
                    String familyKey = engineFamilyKeyOfVoiceItem(item);
                    String familyName = engineFamilyNameOfVoiceItem(item);
                    if (!familyKey.isEmpty() && !familyName.isEmpty() && !engines.containsKey(familyKey)) {
                        engines.put(familyKey, familyName);
                    }
                }
            }

            int index = parent.indexOfChild(rv);
            ViewGroup.LayoutParams rvLp = rv.getLayoutParams();
            parent.removeView(rv);

            LinearLayout container = new LinearLayout(ctx);
            container.setOrientation(LinearLayout.VERTICAL);
            container.setClipToPadding(false);
            container.setPadding(0, dp(ctx, 4), 0, 0);

            int textColor = themeColor(ctx, android.R.attr.textColorPrimary, 0xFF1C1B1F);
            int hintColor = themeColor(ctx, android.R.attr.textColorHint, 0xFF79747E);
            int accent = themeColor(ctx, android.R.attr.colorAccent, 0xFF6750A4);
            int outline = 0x33888888;

            // 搜索框
            EditText search = new EditText(ctx);
            search.setSingleLine(true);
            search.setHint("搜索音色 / 引擎 / 角色");
            search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            search.setTextColor(textColor);
            search.setHintTextColor(hintColor);
            search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
            search.setInputType(InputType.TYPE_CLASS_TEXT);
            search.setPadding(dp(ctx, 14), dp(ctx, 9), dp(ctx, 14), dp(ctx, 9));
            search.setBackground(roundedBg(0x12888888, outline, dp(ctx, 18)));
            search.setText(sQuery);
            search.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    sQuery = s == null ? "" : s.toString();
                    refreshFromUi();
                }
            });
            LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            searchLp.setMargins(dp(ctx, 12), dp(ctx, 4), dp(ctx, 12), dp(ctx, 2));
            container.addView(search, searchLp);
            sSearchBoxRef = new WeakReference<>(search);

            // 角色筛选
            if (!roles.isEmpty()) {
                container.addView(buildChipRow(ctx, "角色", roles, true, textColor, accent, outline));
            }
            // 所属公司/品牌筛选（微软 / 百度 / 字节/火山 / 小米 / 讯飞 等），具体在线/离线引擎仍在条目副行显示
            if (!engines.isEmpty()) {
                container.addView(buildChipRow(ctx, "平台", engines, false, textColor, accent, outline));
            }

            LinearLayout.LayoutParams rvNewLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            container.addView(rv, rvNewLp);

            TextView empty = new TextView(ctx);
            empty.setText("没有匹配的音色\n点此清空搜索与筛选");
            empty.setGravity(Gravity.CENTER);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            empty.setTextColor(hintColor);
            empty.setPadding(dp(ctx, 16), dp(ctx, 32), dp(ctx, 16), dp(ctx, 32));
            empty.setVisibility(View.GONE);
            empty.setOnClickListener(v -> {
                sQuery = "";
                sRoleFilter = null;
                sEngineFilter = null;
                updateChipStyles(accent, textColor);
                EditText box = sSearchBoxRef == null ? null : sSearchBoxRef.get();
                if (box != null && box.length() > 0) {
                    // setText 会走 TextWatcher 再刷新一次，不重复调用 refreshFromUi。
                    box.setText("");
                } else {
                    refreshFromUi();
                }
            });
            LinearLayout.LayoutParams emptyLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            container.addView(empty, emptyLp);
            sEmptyViewRef = new WeakReference<>(empty);

            parent.addView(container, index, rvLp);
            updateChipStyles(accent, textColor);
            rv.post(() -> updateEmptyState(adapter));
            android.util.Log.d("VoicePoolUi", "attach: injected chips=" + sChips.size() + " roles=" + roles.size()
                    + " engines=" + engines.size());
        } catch (Throwable t) {
            android.util.Log.e("VoicePoolUi", "attach failed", t);
        }
    }

    private static int sAccent = 0xFF6750A4;
    private static int sTextColor = 0xFF1C1B1F;

    private static HorizontalScrollView buildChipRow(
            Context ctx,
            String label,
            Map<String, String> options,
            boolean roleMode,
            int textColor,
            int accent,
            int outline
    ) {
        sAccent = accent;
        sTextColor = textColor;
        HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 12), dp(ctx, 3), dp(ctx, 12), dp(ctx, 3));

        TextView labelView = new TextView(ctx);
        labelView.setText(label);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        labelView.setTextColor(themeColor(ctx, android.R.attr.textColorSecondary, 0xFF49454F));
        labelView.setPadding(0, 0, dp(ctx, 6), 0);
        row.addView(labelView);

        addChip(ctx, row, "全部", null, roleMode, textColor, accent, outline);
        for (Map.Entry<String, String> e : options.entrySet()) {
            addChip(ctx, row, e.getValue(), e.getKey(), roleMode, textColor, accent, outline);
        }
        scroll.addView(row, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private static void addChip(
            Context ctx,
            LinearLayout row,
            String text,
            String value,
            boolean roleMode,
            int textColor,
            int accent,
            int outline
    ) {
        TextView chip = new TextView(ctx);
        chip.setText(text);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5));
        chip.setClickable(true);
        chip.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(ctx, 6), 0);
        row.addView(chip, lp);
        sChips.add(new ChipBinding(chip, (roleMode ? "r:" : "e:") + (value == null ? "" : value)));
        chip.setOnClickListener(v -> {
            if (roleMode) {
                sRoleFilter = value;
            } else {
                sEngineFilter = value;
            }
            updateChipStyles(accent, textColor);
            refreshFromUi();
        });
    }

    private static void updateChipStyles(int accent, int textColor) {
        for (ChipBinding b : sChips) {
            TextView chipView = b.viewRef.get();
            if (chipView == null) continue;
            boolean selected;
            boolean isRole = b.value.startsWith("r:");
            String raw = b.value.substring(2);
            String current = isRole ? sRoleFilter : sEngineFilter;
            if (raw.isEmpty()) {
                selected = current == null;
            } else {
                selected = raw.equals(current);
            }
            int radius = dp(chipView.getContext(), 14);
            if (selected) {
                chipView.setBackground(roundedBg(accent, 0, radius));
                chipView.setTextColor(0xFFFFFFFF);
            } else {
                chipView.setBackground(roundedBg(0x00000000, 0x55888888, radius));
                chipView.setTextColor(textColor);
            }
        }
    }

    private static void refreshFromUi() {
        Object adapter = sAdapterRef == null ? null : sAdapterRef.get();
        if (adapter == null) return;
        try {
            Method g = adapter.getClass().getMethod("g", String.class, String.class);
            g.setAccessible(true);
            g.invoke(adapter, "", sQuery == null ? "" : sQuery);
            android.util.Log.d("VoicePoolUi", "refresh ok query=[" + sQuery + "] role=" + sRoleFilter + " engine=" + sEngineFilter);
        } catch (Throwable t) {
            android.util.Log.e("VoicePoolUi", "refresh g failed", t);
        }
        RecyclerView rv = sRecyclerViewRef == null ? null : sRecyclerViewRef.get();
        if (rv != null) {
            rv.post(() -> updateEmptyState(adapter));
        } else {
            updateEmptyState(adapter);
        }
    }

    private static void updateEmptyState(Object adapter) {
        int count;
        try {
            Method e = adapter.getClass().getMethod("e");
            e.setAccessible(true);
            Object v = e.invoke(adapter);
            count = v instanceof Number ? ((Number) v).intValue() : 0;
        } catch (Throwable t) {
            android.util.Log.e("VoicePoolUi", "refresh e failed", t);
            count = 0;
        }
        RecyclerView rv = sRecyclerViewRef == null ? null : sRecyclerViewRef.get();
        TextView empty = sEmptyViewRef == null ? null : sEmptyViewRef.get();
        if (rv != null) rv.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        if (empty != null) empty.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
    }
}
