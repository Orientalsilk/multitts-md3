package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 按引擎做音量归一化。
 *
 * <p>同样把系统音量调到头，Edge 偏小、火山偏大、本地离线又不一样，切一次音色就"忽大忽小"。
 * 这里给每个引擎记一个增益系数（1.0 = 不调），播放前统一乘上去，只影响响度，不改音色。
 *
 * <p>默认值是按常见听感给的保守值，用户可以在「声音池 → 音色元数据校对」里逐个微调。
 */
public final class AudioGainProfile {

    private static final String PREFS = "audio_gain_profile_v1";
    private static final String KEY_PREFIX = "gain_";

    /** 已知引擎的出厂增益：只做轻微纠偏，不追求绝对一致。 */
    private static final Map<String, Float> DEFAULTS = new LinkedHashMap<>();

    static {
        DEFAULTS.put("edgetts", 1.10f);      // Edge 整体偏轻
        DEFAULTS.put("edge", 1.10f);
        DEFAULTS.put("huoshan", 0.92f);      // 火山偏响
        DEFAULTS.put("volc", 0.92f);
        DEFAULTS.put("bdotts", 0.96f);
        DEFAULTS.put("baidu", 0.96f);
        DEFAULTS.put("fish", 1.00f);
        DEFAULTS.put("xfpeiyin", 1.02f);
        DEFAULTS.put("azure", 1.00f);
        DEFAULTS.put("polly", 1.04f);
        DEFAULTS.put("openai", 1.00f);
        DEFAULTS.put("gemini", 1.00f);
        DEFAULTS.put("dashscope", 1.00f);
        DEFAULTS.put("glm", 1.00f);
        DEFAULTS.put("mimo", 1.00f);
    }

    private AudioGainProfile() {
    }

    public static float clamp(float gain) {
        if (Float.isNaN(gain)) return 1.0f;
        return Math.max(0.4f, Math.min(1.8f, gain));
    }

    private static String normalizeKey(String engineKey) {
        if (engineKey == null) return "";
        String k = engineKey.trim().toLowerCase();
        // 宿主引擎 code 往往带后缀，如 huoshan_tts / edgetts_v2
        for (String known : DEFAULTS.keySet()) {
            if (k.equals(known) || k.startsWith(known + "_") || k.contains(known)) return known;
        }
        return k;
    }

    public static float getDefault(String engineKey) {
        Float v = DEFAULTS.get(normalizeKey(engineKey));
        return v == null ? 1.0f : v;
    }

    public static float gainFor(Context ctx, String engineKey) {
        String key = normalizeKey(engineKey);
        if (key.isEmpty()) return 1.0f;
        if (ctx == null) return getDefault(key);
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return clamp(sp.getFloat(KEY_PREFIX + key, getDefault(key)));
        } catch (Throwable t) {
            return getDefault(key);
        }
    }

    public static void setGain(Context ctx, String engineKey, float gain) {
        String key = normalizeKey(engineKey);
        if (ctx == null || key.isEmpty()) return;
        try {
            ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putFloat(KEY_PREFIX + key, clamp(gain)).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void resetAll(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().clear().apply();
        } catch (Throwable ignored) {
        }
    }

    /** 当前所有已知引擎的增益（给设置页展示用）。 */
    public static Map<String, Float> snapshot(Context ctx) {
        Map<String, Float> out = new LinkedHashMap<>();
        for (String key : DEFAULTS.keySet()) {
            out.put(key, gainFor(ctx, key));
        }
        return out;
    }

    /** 中文说明：当前增益相当于多少 dB，方便用户理解。 */
    public static String describe(float gain) {
        double db = 20.0 * Math.log10(Math.max(0.01f, gain));
        String sign = db >= 0 ? "+" : "";
        return String.format(java.util.Locale.US, "%s%.1f dB", sign, db);
    }
}
