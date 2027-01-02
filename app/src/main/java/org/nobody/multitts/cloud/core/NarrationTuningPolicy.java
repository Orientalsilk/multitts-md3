package org.nobody.multitts.cloud.core;

import java.util.Locale;

/**
 * 旁白 / 对白分参的纯策略：仅旁白应用速度与音量系数，对白恒为 1.0。
 * 默认值接近无感（旁白 0.95 倍速、0.90 倍音量），并带安全钳制。
 */
public final class NarrationTuningPolicy {

    public static final float DEFAULT_SPEED_MUL = 0.95f;
    public static final float DEFAULT_VOLUME_MUL = 0.90f;

    private NarrationTuningPolicy() {
    }

    public static float clampSpeed(float v) {
        if (Float.isNaN(v) || v <= 0f) return DEFAULT_SPEED_MUL;
        return Math.max(0.75f, Math.min(1.15f, v));
    }

    public static float clampVolume(float v) {
        if (Float.isNaN(v) || v <= 0f) return DEFAULT_VOLUME_MUL;
        return Math.max(0.60f, Math.min(1.10f, v));
    }

    public static float speedFactor(boolean enabled, float speedMul, boolean narration) {
        return narration && enabled ? clampSpeed(speedMul) : 1.0f;
    }

    public static float volumeFactor(boolean enabled, float volumeMul, boolean narration) {
        return narration && enabled ? clampVolume(volumeMul) : 1.0f;
    }

    public static String describe(boolean enabled, float speedMul, float volumeMul) {
        if (!enabled) return "已关闭";
        return String.format(Locale.US, "旁白 %.0f%% 语速 / %.0f%% 音量",
                clampSpeed(speedMul) * 100, clampVolume(volumeMul) * 100);
    }
}
