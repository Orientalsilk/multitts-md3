package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;

import org.nobody.multitts.cloud.core.NarrationTuningPolicy;

/**
 * 旁白 / 对白分参。
 *
 * <p>宿主每一段都会告诉我们这是不是对白（SegmentPlan.isNarration）。旁白通常长、平、信息密度高，
 * 略微放慢一点最耐听；对白要保持人物原有的利落感，所以只动旁白，不动对白。</p>
 *
 * <p>全部是"乘一个系数"，默认值接近无感（旁白 0.95 倍速、0.90 倍音量），用户可一键关掉。
 * 纯数值钳制与描述逻辑已迁至 {@link NarrationTuningPolicy}。</p>
 */
public final class NarrationTuning {

    private static final String PREFS = "narration_tuning_v1";
    private static final String K_ENABLED = "enabled";
    private static final String K_SPEED = "narration_speed_mul";
    private static final String K_VOL = "narration_volume_mul";

    public static final float DEFAULT_SPEED_MUL = NarrationTuningPolicy.DEFAULT_SPEED_MUL;
    public static final float DEFAULT_VOLUME_MUL = NarrationTuningPolicy.DEFAULT_VOLUME_MUL;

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
            return NarrationTuningPolicy.clampSpeed(prefs(ctx).getFloat(K_SPEED, DEFAULT_SPEED_MUL));
        } catch (Throwable t) {
            return DEFAULT_SPEED_MUL;
        }
    }

    public static float volumeMul(Context ctx) {
        if (ctx == null) return DEFAULT_VOLUME_MUL;
        try {
            return NarrationTuningPolicy.clampVolume(prefs(ctx).getFloat(K_VOL, DEFAULT_VOLUME_MUL));
        } catch (Throwable t) {
            return DEFAULT_VOLUME_MUL;
        }
    }

    public static void set(Context ctx, float speedMul, float volumeMul) {
        if (ctx == null) return;
        try {
            prefs(ctx).edit()
                    .putFloat(K_SPEED, NarrationTuningPolicy.clampSpeed(speedMul))
                    .putFloat(K_VOL, NarrationTuningPolicy.clampVolume(volumeMul))
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /** 单段实际生效的系数；对白恒为 1.0。 */
    public static float speedFactor(Context ctx, boolean narration) {
        return NarrationTuningPolicy.speedFactor(enabled(ctx), speedMul(ctx), narration);
    }

    public static float volumeFactor(Context ctx, boolean narration) {
        return NarrationTuningPolicy.volumeFactor(enabled(ctx), volumeMul(ctx), narration);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String describe(Context ctx) {
        return NarrationTuningPolicy.describe(enabled(ctx), speedMul(ctx), volumeMul(ctx));
    }
}
