package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * fix103：标点韵律（全局通用）。
 *
 * <p>不看语义、只看标点，对所有走本模块合成的段落统一生效（云端 / 直连内置 / 在线JS），
 * 与角色、音色、引擎无关：
 * <ul>
 *   <li>感叹号收尾：语速略快、音调略扬；连用多个感叹号再叠一档；</li>
 *   <li>问号收尾：只微扬句尾音调，不加速；「？！」连用再加一点急促；</li>
 *   <li>省略号：放慢、压低一点、句尾留白（停顿）；</li>
 *   <li>破折号：以停顿为主、略放慢；</li>
 *   <li>逗号密的长句：略提速，避免一句里停停顿顿拖沓；</li>
 *   <li>普通句号陈述句：完全不动。</li>
 * </ul>
 * <p>数值沿用宿主 0-100 的语速/音调单位（±3 左右为可感知的轻微变化）。
 * 旁白按 0.6 倍强度生效，避免旁白也一惊一乍。开关默认开启。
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

    private static final float MAX_SPEED_DELTA = 4.5f;
    private static final float MAX_PITCH_DELTA = 2.0f;
    private static final int MAX_PAUSE_MS = 320;
    private static final float NARRATION_SCALE = 0.6f;

    /**
     * fix104：fix103 之前「云端情绪」单独能给出的最大增量包络（ContextProsodyAnalyzer：
     * 语速 -3.5(轻声/悲伤) ~ +4.5(紧张)，音调 -1.0(悲伤) ~ +1.5(惊恐/紧张/惊讶)）。
     * 标点增量与情绪增量合并后必须钳在这个旧包络内——绝不把语速/音调推出修复前的上限，
     * 这样 Sonic 变调与云端合成不会出现新的失真（电流声、破音）。
     */
    public static final float SAFE_SPEED_UP = 4.5f;
    public static final float SAFE_SPEED_DOWN = -3.5f;
    public static final float SAFE_PITCH_UP = 1.5f;
    public static final float SAFE_PITCH_DOWN = -1.0f;

    private PunctuationProsody() {}

    /** 情绪增量 + 标点增量合并，并钳在 fix103 之前的既有包络内。 */
    public static float combineSpeedDelta(float emoDelta, float punctDelta) {
        float sum = emoDelta + punctDelta;
        if (sum > SAFE_SPEED_UP) sum = SAFE_SPEED_UP;
        if (sum < SAFE_SPEED_DOWN) sum = SAFE_SPEED_DOWN;
        return sum;
    }

    /** 情绪增量 + 标点增量合并，并钳在 fix103 之前的既有包络内。 */
    public static float combinePitchDelta(float emoDelta, float punctDelta) {
        float sum = emoDelta + punctDelta;
        if (sum > SAFE_PITCH_UP) sum = SAFE_PITCH_UP;
        if (sum < SAFE_PITCH_DOWN) sum = SAFE_PITCH_DOWN;
        return sum;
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
        if (text == null) return NEUTRAL;
        String core = stripQuotes(text.trim());
        if (core.length() < 2) return NEUTRAL;

        int ex = 0, qm = 0, commas = 0;
        int ellRuns = 0, dashRuns = 0;
        boolean inEll = false, inDash = false;
        for (int i = 0; i < core.length(); i++) {
            char c = core.charAt(i);
            if (c == '！' || c == '!') ex++;
            else if (c == '？' || c == '?') qm++;
            else if (c == '，' || c == ',' || c == '、' || c == '；' || c == ';') commas++;
            boolean isEll = (c == '…') || (c == '.' );
            if (c == '.') {
                // 只有连续 2 个以上英文点才算省略号，单个句号/小数点不算
                boolean prevDot = i > 0 && core.charAt(i - 1) == '.';
                boolean nextDot = i + 1 < core.length() && core.charAt(i + 1) == '.';
                isEll = prevDot || nextDot;
            }
            if (isEll) {
                if (!inEll) {
                    ellRuns++;
                    inEll = true;
                }
            } else if (c != '…') {
                inEll = false;
            }
            boolean isDash = (c == '—' || c == '－' || c == '-');
            if (c == '-') {
                boolean prevDash = i > 0 && core.charAt(i - 1) == '-';
                boolean nextDash = i + 1 < core.length() && core.charAt(i + 1) == '-';
                isDash = prevDash || nextDash;
            }
            if (isDash) {
                if (!inDash) {
                    dashRuns++;
                    inDash = true;
                }
            } else if (c != '—' && c != '－') {
                inDash = false;
            }
        }

        char last = core.charAt(core.length() - 1);
        boolean endEx = last == '！' || last == '!';
        boolean endQm = last == '？' || last == '?';

        float speed = 0.0f;
        float pitch = 0.0f;
        int pause = 0;
        String label = null;

        // 1) 感叹号：收尾最重，句中连用轻推
        if (endEx) {
            speed += ex >= 3 ? 4.0f : (ex == 2 ? 3.2f : 2.5f);
            pitch += ex >= 3 ? 1.4f : 1.0f;
            label = "感叹";
        } else if (ex > 0) {
            speed += Math.min(1.5f, 0.5f * ex);
            pitch += 0.5f;
            label = "感叹";
        }

        // 2) 问号：只扬音调，不加速；「？！」连用略微急促
        if (endQm) {
            pitch += qm >= 2 ? 1.4f : 0.8f;
            if (ex > 0) speed += 0.8f;
            label = label == null ? "疑问" : label + "疑问";
        }

        // 3) 省略号：拖长、放慢、留白
        if (ellRuns > 0) {
            int runs = Math.min(2, ellRuns);
            speed -= 2.2f * runs;
            pitch -= 0.5f;
            pause += 140 * runs;
            label = label == null ? "拖音" : label + "+拖音";
        }

        // 4) 破折号：停顿为主，略放慢
        if (dashRuns > 0) {
            int runs = Math.min(2, dashRuns);
            speed -= 0.8f * runs;
            pause += 90 * runs;
            label = label == null ? "停顿" : label + "+停顿";
        }

        // 5) 逗号密集的长句：略微提速，避免拖沓
        if (ellRuns == 0 && dashRuns == 0) {
            if (commas >= 4) {
                speed += 1.2f;
                if (label == null) label = "长句";
            } else if (commas >= 2 && core.length() >= 36) {
                speed += 0.8f;
                if (label == null) label = "长句";
            }
        }

        if (label == null) return NEUTRAL;

        if (isNarration) {
            speed *= NARRATION_SCALE;
            pitch *= NARRATION_SCALE;
            pause = Math.round(pause * NARRATION_SCALE);
        }
        speed = Math.max(-MAX_SPEED_DELTA, Math.min(MAX_SPEED_DELTA, speed));
        pitch = Math.max(-MAX_PITCH_DELTA, Math.min(MAX_PITCH_DELTA, pitch));
        pause = Math.max(0, Math.min(MAX_PAUSE_MS, pause));
        if (Math.abs(speed) < 0.01f && Math.abs(pitch) < 0.01f && pause <= 0) return NEUTRAL;
        return new Profile(speed, pitch, pause, label);
    }

    /** 去掉首尾空白和包裹的引号/括号，便于判断真正的收尾标点（“太好了！” 也要算感叹收尾）。 */
    private static String stripQuotes(String s) {
        if (s == null) return "";
        int start = 0, end = s.length();
        while (start < end && isWrapChar(s.charAt(start))) start++;
        while (end > start && isWrapChar(s.charAt(end - 1))) end--;
        return s.substring(start, end).trim();
    }

    private static boolean isWrapChar(char c) {
        return c == '“' || c == '”' || c == '「' || c == '」' || c == '『' || c == '』' || c == '"'
                || c == '\'' || c == '‘' || c == '’' || c == ' ' || c == '\u3000';
    }
}
