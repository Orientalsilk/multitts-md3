package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Typeface;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ScrollView;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.text.TextUtils;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/**
 * 分角色独立语速/音调/停顿微调管理器：
 * 允许用户针对特定角色名（如“旁白”、“自定义角色”）或音色名（如“示例音色”）
 * 设置相对语速偏移 (-30..+30)、音调偏移 (-20..+20) 及句尾额外停顿 (0..400ms)。
 */
public final class RoleProsodyManager {

    private static final String PREFS_NAME = "cloud_tts_role_prosody";
    private static final String KEY_OVERRIDES_JSON = "overrides_json";
    private static final Object CACHE_LOCK = new Object();
    private static volatile String cachedRaw;
    private static volatile Map<String, Override> cachedOverrides = Collections.emptyMap();

    public static final class Override {
        public float speedOffset = 0.0f;
        public float pitchOffset = 0.0f;
        public int extraPauseMs = 0;

        public Override() {}

        public Override(float speedOffset, float pitchOffset, int extraPauseMs) {
            this.speedOffset = clamp(speedOffset, -30.0f, 30.0f);
            this.pitchOffset = clamp(pitchOffset, -20.0f, 20.0f);
            this.extraPauseMs = Math.max(0, Math.min(400, extraPauseMs));
        }

        public boolean isNeutral() {
            return Math.abs(speedOffset) < 0.1f && Math.abs(pitchOffset) < 0.1f && extraPauseMs <= 0;
        }
    }

    private RoleProsodyManager() {}

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static Map<String, Override> parseOverrides(String raw) {
        Map<String, Override> map = new LinkedHashMap<>();
        if (TextUtils.isEmpty(raw)) return map;
        try {
            JSONObject obj = new JSONObject(raw);
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject item = obj.optJSONObject(k);
                if (item == null || TextUtils.isEmpty(k)) continue;
                Override ov = new Override(
                        (float) item.optDouble("s", 0.0),
                        (float) item.optDouble("p", 0.0),
                        item.optInt("pause", 0)
                );
                if (!ov.isNeutral()) map.put(k.trim(), ov);
            }
        } catch (Exception ignored) {}
        return map;
    }

    private static Map<String, Override> getCachedOverrides(Context ctx) {
        if (ctx == null) return Collections.emptyMap();
        String raw;
        try {
            SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            raw = sp.getString(KEY_OVERRIDES_JSON, "{}");
        } catch (Exception ignored) {
            return Collections.emptyMap();
        }
        if (raw == null) raw = "{}";
        Map<String, Override> snapshot = cachedOverrides;
        if (raw.equals(cachedRaw)) return snapshot;
        synchronized (CACHE_LOCK) {
            if (!raw.equals(cachedRaw)) {
                Map<String, Override> parsed = parseOverrides(raw);
                cachedOverrides = Collections.unmodifiableMap(parsed);
                cachedRaw = raw;
            }
            return cachedOverrides;
        }
    }

    private static Override copyOverride(Override source) {
        return source == null ? null
                : new Override(source.speedOffset, source.pitchOffset, source.extraPauseMs);
    }

    public static Map<String, Override> loadAll(Context ctx) {
        Map<String, Override> snapshot = getCachedOverrides(ctx);
        Map<String, Override> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Override> entry : snapshot.entrySet()) {
            copy.put(entry.getKey(), copyOverride(entry.getValue()));
        }
        return copy;
    }

    public static void saveAll(Context ctx, Map<String, Override> map) {
        if (ctx == null) return;
        try {
            JSONObject root = new JSONObject();
            if (map != null) {
                for (Map.Entry<String, Override> e : map.entrySet()) {
                    if (TextUtils.isEmpty(e.getKey()) || e.getValue() == null || e.getValue().isNeutral()) continue;
                    JSONObject item = new JSONObject();
                    item.put("s", (double) e.getValue().speedOffset);
                    item.put("p", (double) e.getValue().pitchOffset);
                    item.put("pause", e.getValue().extraPauseMs);
                    root.put(e.getKey().trim(), item);
                }
            }
            String raw = root.toString();
            ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_OVERRIDES_JSON, raw).apply();
            synchronized (CACHE_LOCK) {
                cachedOverrides = Collections.unmodifiableMap(parseOverrides(raw));
                cachedRaw = raw;
            }
        } catch (Exception ignored) {}
    }

    public static void putOverride(Context ctx, String targetName, Override ov) {
        if (ctx == null || TextUtils.isEmpty(targetName)) return;
        synchronized (CACHE_LOCK) {
            Map<String, Override> map = loadAll(ctx);
            String key = targetName.trim();
            if (ov == null || ov.isNeutral()) {
                map.remove(key);
            } else {
                map.put(key, ov);
            }
            saveAll(ctx, map);
        }
    }

    private static Override findOverride(Map<String, Override> map, String roleName, String speakerName) {
        if (map == null || map.isEmpty()) return null;
        if (!TextUtils.isEmpty(roleName)) {
            Override ov = map.get(roleName.trim());
            if (ov != null) return ov;
            String pure = DialogueContextTracker.stripBookPrefix(roleName);
            if (!pure.isEmpty() && !pure.equals(roleName.trim())) {
                ov = map.get(pure);
                if (ov != null) return ov;
            }
        }
        if (!TextUtils.isEmpty(speakerName)) return map.get(speakerName.trim());
        return null;
    }

    public static Override findOverride(Context ctx, String roleName, String speakerName) {
        return copyOverride(findOverride(getCachedOverrides(ctx), roleName, speakerName));
    }

    static boolean hasSameEffectiveProsody(Map<String, Override> map, String roleA, String roleB,
                                           String speakerName, float baseSpeed, float basePitch) {
        Override a = findOverride(map, roleA, speakerName);
        Override b = findOverride(map, roleB, speakerName);
        float speedA = a != null ? clamp(baseSpeed + a.speedOffset, 5.0f, 100.0f) : baseSpeed;
        float speedB = b != null ? clamp(baseSpeed + b.speedOffset, 5.0f, 100.0f) : baseSpeed;
        float pitchA = a != null ? clamp(basePitch + a.pitchOffset, 0.0f, 100.0f) : basePitch;
        float pitchB = b != null ? clamp(basePitch + b.pitchOffset, 0.0f, 100.0f) : basePitch;
        int pauseA = a != null ? a.extraPauseMs : 0;
        int pauseB = b != null ? b.extraPauseMs : 0;
        return Math.abs(speedA - speedB) < 0.05f
                && Math.abs(pitchA - pitchB) < 0.05f && pauseA == pauseB;
    }

    public static boolean hasSameEffectiveProsody(Context ctx, String roleA, String roleB,
                                                   String speakerName, float baseSpeed, float basePitch) {
        return hasSameEffectiveProsody(getCachedOverrides(ctx), roleA, roleB,
                speakerName, baseSpeed, basePitch);
    }

    public static float getEffectiveSpeed(Context ctx, String roleName, String speakerName, float baseSpeed) {
        Override ov = findOverride(ctx, roleName, speakerName);
        if (ov == null) return baseSpeed;
        return clamp(baseSpeed + ov.speedOffset, 5.0f, 100.0f);
    }

    public static float getEffectivePitch(Context ctx, String roleName, String speakerName, float basePitch) {
        Override ov = findOverride(ctx, roleName, speakerName);
        if (ov == null) return basePitch;
        return clamp(basePitch + ov.pitchOffset, 0.0f, 100.0f);
    }

    public static int getExtraPauseMs(Context ctx, String roleName, String speakerName) {
        Override ov = findOverride(ctx, roleName, speakerName);
        return ov != null ? ov.extraPauseMs : 0;
    }

    public static void showManageDialog(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        final Map<String, Override> map = loadAll(activity);
        final List<String> keys = new ArrayList<>(map.keySet());
        Collections.sort(keys);

        Button btnAdd = CloudThemeHelper.createPillButton(activity, "＋ 新增", true);
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "分角色语速 / 音调 / 停顿微调", btnAdd);

        ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        if (keys.isEmpty()) {
            LinearLayout emptyCard = CloudThemeHelper.createCard(activity);
            TextView tv = new TextView(activity);
            tv.setText("暂无分角色微调规则。\n点击右上角「＋ 新增」可针对特定角色（如 旁白、自定义角色）或音色独立调节语速、音调与停顿。");
            tv.setTextSize(13f);
            tv.setTextColor(CloudThemeHelper.textSecondary(activity));
            emptyCard.addView(tv);
            body.addView(emptyCard);
        } else {
            for (final String k : keys) {
                final Override ov = map.get(k);
                LinearLayout itemCard = CloudThemeHelper.createCard(activity);
                TextView nameTv = new TextView(activity);
                nameTv.setText(k);
                nameTv.setTextSize(14.5f);
                nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                nameTv.setTextColor(CloudThemeHelper.textPrimary(activity));
                itemCard.addView(nameTv);

                TextView subTv = new TextView(activity);
                subTv.setText("语速 " + fmtSigned(ov.speedOffset)
                        + "  ·  音调 " + fmtSigned(ov.pitchOffset)
                        + "  ·  停顿 +" + ov.extraPauseMs + "ms（点击编辑）");
                subTv.setTextSize(12.5f);
                subTv.setTextColor(CloudThemeHelper.primary(activity));
                subTv.setPadding(0, CloudThemeHelper.dp(activity, 3), 0, 0);
                itemCard.addView(subTv);

                itemCard.setOnClickListener(v -> {
                    CloudThemeHelper.safeDismissDialog(dialog);
                    showEditDialog(activity, k, ov);
                });
                body.addView(itemCard);
            }
        }

        Button btnClose = CloudThemeHelper.createPillButton(activity, "关闭", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = CloudThemeHelper.dp(activity, 6);
        outer.addView(btnClose, cLp);

        btnAdd.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dialog);
            showEditDialog(activity, "", new Override());
        });
        btnClose.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    private static String fmtSigned(float v) {
        int iv = Math.round(v);
        return iv >= 0 ? ("+" + iv) : String.valueOf(iv);
    }

    private static void showEditDialog(final Activity activity, final String initialName, final Override initial) {
        LinearLayout outer = CloudThemeHelper.createDialogShell(
                activity, TextUtils.isEmpty(initialName) ? "新增分角色微调" : ("编辑：" + initialName), null);

        LinearLayout card = CloudThemeHelper.createCard(activity);
        TextView tip = new TextView(activity);
        tip.setText("填写角色名（如 旁白、自定义角色）或音色名（如 示例音色），数值在全局滑块基础上叠加：");
        tip.setTextSize(12.5f);
        tip.setTextColor(CloudThemeHelper.textSecondary(activity));
        tip.setPadding(0, 0, 0, CloudThemeHelper.dp(activity, 8));
        card.addView(tip);

        final EditText etName = CloudThemeHelper.createInput(activity, "角色名或音色名（如：旁白）", initialName, 1);
        card.addView(etName);

        final EditText etSpeed = CloudThemeHelper.createInput(
                activity, "语速偏移 (-30 到 +30，默认 0)",
                String.valueOf(Math.round(initial != null ? initial.speedOffset : 0)), 1);
        etSpeed.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        card.addView(etSpeed);

        final EditText etPitch = CloudThemeHelper.createInput(
                activity, "音调偏移 (-20 到 +20，默认 0)",
                String.valueOf(Math.round(initial != null ? initial.pitchOffset : 0)), 1);
        etPitch.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        card.addView(etPitch);

        final EditText etPause = CloudThemeHelper.createInput(
                activity, "句尾额外停顿毫秒 (0 到 400，默认 0)",
                String.valueOf(initial != null ? initial.extraPauseMs : 0), 1);
        etPause.setInputType(InputType.TYPE_CLASS_NUMBER);
        card.addView(etPause);
        outer.addView(card);

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = CloudThemeHelper.dp(activity, 4);
        btnRow.setLayoutParams(brLp);

        Button btnCancel = CloudThemeHelper.createPillButton(activity, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = CloudThemeHelper.dp(activity, 6);
        btnRow.addView(btnCancel, cLp);

        Button btnDel = null;
        if (!TextUtils.isEmpty(initialName)) {
            btnDel = CloudThemeHelper.createPillButton(activity, "删除", false);
            btnDel.setTextColor(CloudThemeHelper.onErrorContainer(activity));
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            dLp.rightMargin = CloudThemeHelper.dp(activity, 6);
            btnRow.addView(btnDel, dLp);
        }

        Button btnSave = CloudThemeHelper.createPillButton(activity, "保存", true);
        btnRow.addView(btnSave, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        outer.addView(btnRow);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        btnCancel.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dialog);
            showManageDialog(activity);
        });
        if (btnDel != null) {
            btnDel.setOnClickListener(v -> {
                putOverride(activity, initialName, null);
                Toast.makeText(activity, "已移除【" + initialName + "】微调", Toast.LENGTH_SHORT).show();
                CloudThemeHelper.safeDismissDialog(dialog);
                showManageDialog(activity);
            });
        }
        btnSave.setOnClickListener(v -> {
            String name = etName.getText().toString().trim();
            if (TextUtils.isEmpty(name)) {
                Toast.makeText(activity, "名称不能为空", Toast.LENGTH_SHORT).show();
                return;
            }
            float spd = parseFloatSafe(etSpeed.getText().toString(), 0f);
            float pit = parseFloatSafe(etPitch.getText().toString(), 0f);
            int pause = Math.round(parseFloatSafe(etPause.getText().toString(), 0f));
            if (!TextUtils.isEmpty(initialName) && !initialName.equals(name)) {
                putOverride(activity, initialName, null);
            }
            putOverride(activity, name, new Override(spd, pit, pause));
            Toast.makeText(activity, "已保存【" + name + "】微调配置", Toast.LENGTH_SHORT).show();
            CloudThemeHelper.safeDismissDialog(dialog);
            showManageDialog(activity);
        });
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    private static float parseFloatSafe(String s, float def) {
        try {
            return TextUtils.isEmpty(s) ? def : Float.parseFloat(s.trim());
        } catch (Exception ignored) {
            return def;
        }
    }
}
