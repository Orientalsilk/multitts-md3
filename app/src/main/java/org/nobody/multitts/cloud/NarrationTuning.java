package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 旁白 / 对白分参。
 *
 * <p>宿主每一段都会告诉我们这是不是对白（SegmentPlan.isNarration）。旁白通常长、平、信息密度高，
 * 略微放慢一点最耐听；对白要保持人物原有的利落感，所以只动旁白，不动对白。
 *
 * <p>全部是"乘一个系数"，默认值接近无感（旁白 0.95 倍速、0.90 倍音量），用户可一键关掉。
 */
public final class NarrationTuning {

    private static final String PREFS = "narration_tuning_v1";
    private static final String K_ENABLED = "enabled";
    private static final String K_SPEED = "narration_speed_mul";
    private static final String K_VOL = "narration_volume_mul";

    public static final float DEFAULT_SPEED_MUL = 0.95f;
    public static final float DEFAULT_VOLUME_MUL = 0.90f;

    private NarrationTuning() {
    }

    public static boolean enabled(Context ctx) {
        if (ctx == null) return true;
        try {
            return prefs(ctx).getBoolean(K_ENABLED, true);
        } catch (Throwable t) {
            return true;
        }
    }

    public static void setEnabled(Context ctx, boolean on) {
        if (ctx == null) return;
        try {
            prefs(ctx).edit().putBoolean(K_ENABLED, on).apply();
        } catch (Throwable ignored) {
        }
    }

    public static float speedMul(Context ctx) {
        if (ctx == null) return DEFAULT_SPEED_MUL;
        try {
            return clampSpeed(prefs(ctx).getFloat(K_SPEED, DEFAULT_SPEED_MUL));
        } catch (Throwable t) {
            return DEFAULT_SPEED_MUL;
        }
    }

    public static float volumeMul(Context ctx) {
        if (ctx == null) return DEFAULT_VOLUME_MUL;
        try {
            return clampVolume(prefs(ctx).getFloat(K_VOL, DEFAULT_VOLUME_MUL));
        } catch (Throwable t) {
            return DEFAULT_VOLUME_MUL;
        }
    }

    public static void set(Context ctx, float speedMul, float volumeMul) {
        if (ctx == null) return;
        try {
            prefs(ctx).edit()
                    .putFloat(K_SPEED, clampSpeed(speedMul))
                    .putFloat(K_VOL, clampVolume(volumeMul))
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private static float clampSpeed(float v) {
        if (Float.isNaN(v) || v <= 0f) return DEFAULT_SPEED_MUL;
        return Math.max(0.75f, Math.min(1.15f, v));
    }

    private static float clampVolume(float v) {
        if (Float.isNaN(v) || v <= 0f) return DEFAULT_VOLUME_MUL;
        return Math.max(0.60f, Math.min(1.10f, v));
    }

    /** 单段实际生效的系数；对白恒为 1.0。 */
    public static float speedFactor(Context ctx, boolean narration) {
        return narration && enabled(ctx) ? speedMul(ctx) : 1.0f;
    }

    public static float volumeFactor(Context ctx, boolean narration) {
        return narration && enabled(ctx) ? volumeMul(ctx) : 1.0f;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String describe(Context ctx) {
        if (!enabled(ctx)) return "已关闭";
        return String.format(java.util.Locale.US, "旁白 %.0f%% 语速 / %.0f%% 音量",
                speedMul(ctx) * 100, volumeMul(ctx) * 100);
    }
}
