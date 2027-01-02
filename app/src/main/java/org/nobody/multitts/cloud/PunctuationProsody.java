package org.nobody.multitts.cloud;

import android.content.Context;

import org.nobody.multitts.cloud.core.PunctuationProsodyPolicy;

/**
 * fix103：标点韵律（全局通用），纯算法已迁至 {@link PunctuationProsodyPolicy}。
 * 本类保留 Android 偏好开关与原有对外类型，调用方无需改动。
 */
public final class PunctuationProsody {

    public static final class Profile {
        public final float speedDelta;
        public final float pitchDelta;
        public final int pauseMs;
        public final String label;

        Profile(float speedDelta, float pitchDelta, int pauseMs, String label) {
            this.speedDelta = speedDelta;
            this.pitchDelta = pitchDelta;
            this.pauseMs = pauseMs;
            this.label = label;
        }

        public boolean isNeutral() {
            return Math.abs(speedDelta) < 0.01f && Math.abs(pitchDelta) < 0.01f && pauseMs <= 0;
        }
    }

    public static final Profile NEUTRAL = new Profile(0.0f, 0.0f, 0, "平稳");

    private static final String PREFS = "punctuation_prosody_v1";
    private static final String K_ENABLED = "enabled";

    public static final float SAFE_SPEED_UP = PunctuationProsodyPolicy.SAFE_SPEED_UP;
    public static final float SAFE_SPEED_DOWN = PunctuationProsodyPolicy.SAFE_SPEED_DOWN;
    public static final float SAFE_PITCH_UP = PunctuationProsodyPolicy.SAFE_PITCH_UP;
    public static final float SAFE_PITCH_DOWN = PunctuationProsodyPolicy.SAFE_PITCH_DOWN;

    private PunctuationProsody() {}

    /** 情绪增量 + 标点增量合并，并钳在 fix103 之前的既有包络内。 */
    public static float combineSpeedDelta(float emoDelta, float punctDelta) {
        return PunctuationProsodyPolicy.combineSpeedDelta(emoDelta, punctDelta);
    }

    /** 情绪增量 + 标点增量合并，并钳在 fix103 之前的既有包络内。 */
    public static float combinePitchDelta(float emoDelta, float punctDelta) {
        return PunctuationProsodyPolicy.combinePitchDelta(emoDelta, punctDelta);
    }

    public static boolean enabled(Context ctx) {
        if (ctx == null) return true;
        try {
            return ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(K_ENABLED, true);
        } catch (Throwable t) {
            return true;
        }
    }

    public static void setEnabled(Context ctx, boolean on) {
        if (ctx == null) return;
        try {
            ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(K_ENABLED, on).apply();
        } catch (Throwable ignored) {}
    }

    public static Profile analyze(String text) {
        return analyze(text, false);
    }

    public static Profile analyze(String text, boolean isNarration) {
        PunctuationProsodyPolicy.Profile p = PunctuationProsodyPolicy.analyze(text, isNarration);
        if (p == null || p.isNeutral()) return NEUTRAL;
        return new Profile(p.speedDelta, p.pitchDelta, p.pauseMs, p.label);
    }
}
