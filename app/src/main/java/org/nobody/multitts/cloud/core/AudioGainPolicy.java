package org.nobody.multitts.cloud.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 按引擎做音量归一化的纯策略：引擎 key 归一、出厂增益、钳制范围与 dB 文案。
 * 偏好持久化留在外围 {@code AudioGainProfile}。
 */
public final class AudioGainPolicy {

    /** 已知引擎的出厂增益：只做轻微纠偏，不追求绝对一致。 */
    private static final Map<String, Float> DEFAULTS;

    static {
        Map<String, Float> m = new LinkedHashMap<>();
        m.put("edgetts", 1.10f);      // Edge 整体偏轻
        m.put("edge", 1.10f);
        m.put("huoshan", 0.92f);      // 火山偏响
        m.put("volc", 0.92f);
        m.put("bdotts", 0.96f);
        m.put("baidu", 0.96f);
        m.put("fish", 1.00f);
        m.put("xfpeiyin", 1.02f);
        m.put("azure", 1.00f);
        m.put("polly", 1.04f);
        m.put("openai", 1.00f);
        m.put("gemini", 1.00f);
        m.put("dashscope", 1.00f);
        m.put("glm", 1.00f);
        m.put("mimo", 1.00f);
        DEFAULTS = Collections.unmodifiableMap(m);
    }

    private AudioGainPolicy() {}

    public static float clamp(float gain) {
        if (Float.isNaN(gain)) return 1.0f;
        return Math.max(0.4f, Math.min(1.8f, gain));
    }

    /** 宿主引擎 code 往往带后缀，如 huoshan_tts / edgetts_v2。 */
    public static String normalizeKey(String engineKey) {
        if (engineKey == null) return "";
        String k = engineKey.trim().toLowerCase(Locale.ROOT);
        for (String known : DEFAULTS.keySet()) {
            if (k.equals(known) || k.startsWith(known + "_") || k.contains(known)) return known;
        }
        return k;
    }

    public static float defaultGain(String engineKey) {
        Float v = DEFAULTS.get(normalizeKey(engineKey));
        return v == null ? 1.0f : v;
    }

    public static Set<String> knownEngineKeys() {
        return new LinkedHashSet<>(DEFAULTS.keySet());
    }

    /** 中文说明：当前增益相当于多少 dB，方便用户理解。 */
    public static String describe(float gain) {
        double db = 20.0 * Math.log10(Math.max(0.01f, gain));
        String sign = db >= 0 ? "+" : "";
        return String.format(Locale.US, "%s%.1f dB", sign, db);
    }
}
