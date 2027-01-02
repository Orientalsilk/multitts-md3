package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;

import org.nobody.multitts.cloud.core.AudioGainPolicy;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 按引擎做音量归一化。
 *
 * <p>同样把系统音量调到头，Edge 偏小、火山偏大、本地离线又不一样，切一次音色就"忽大忽小"。
 * 这里给每个引擎记一个增益系数（1.0 = 不调），播放前统一乘上去，只影响响度，不改音色。
 *
 * <p>默认值、key 归一与钳制规则已迁至 {@link AudioGainPolicy}；本类只保留 Android 偏好读写。
 */
public final class AudioGainProfile {

    private static final String PREFS = "audio_gain_profile_v1";
    private static final String KEY_PREFIX = "gain_";

    private AudioGainProfile() {
    }

    public static float clamp(float gain) {
        return AudioGainPolicy.clamp(gain);
    }

    public static float getDefault(String engineKey) {
        return AudioGainPolicy.defaultGain(engineKey);
    }

    public static float gainFor(Context ctx, String engineKey) {
        String key = AudioGainPolicy.normalizeKey(engineKey);
        if (key.isEmpty()) return 1.0f;
        if (ctx == null) return AudioGainPolicy.defaultGain(key);
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return AudioGainPolicy.clamp(sp.getFloat(KEY_PREFIX + key, AudioGainPolicy.defaultGain(key)));
        } catch (Throwable t) {
            return AudioGainPolicy.defaultGain(key);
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
        for (String key : AudioGainPolicy.knownEngineKeys()) {
            out.put(key, gainFor(ctx, key));
        }
        return out;
    }

    /** 中文说明：当前增益相当于多少 dB，方便用户理解。 */
    public static String describe(float gain) {
        return AudioGainPolicy.describe(gain);
    }
}
