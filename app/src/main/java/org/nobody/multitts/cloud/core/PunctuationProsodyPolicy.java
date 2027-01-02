package org.nobody.multitts.cloud.core;

/**
 * 标点韵律纯策略（fix103/fix104）：只看标点给出语速/音调/停顿增量，不读写偏好、不依赖 Android。
 */
public final class PunctuationProsodyPolicy {

    public static final class Profile {
        public final float speedDelta;
        public final float pitchDelta;
        public final int pauseMs;
        public final String label;

        public Profile(float speedDelta, float pitchDelta, int pauseMs, String label) {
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

    private static final float MAX_SPEED_DELTA = 4.5f;
    private static final float MAX_PITCH_DELTA = 2.0f;
    private static final int MAX_PAUSE_MS = 320;
    private static final float NARRATION_SCALE = 0.6f;

    public static final float SAFE_SPEED_UP = 4.5f;
    public static final float SAFE_SPEED_DOWN = -3.5f;
    public static final float SAFE_PITCH_UP = 1.5f;
    public static final float SAFE_PITCH_DOWN = -1.0f;

    private PunctuationProsodyPolicy() {}

    public static float combineSpeedDelta(float emoDelta, float punctDelta) {
        float sum = emoDelta + punctDelta;
        if (sum > SAFE_SPEED_UP) sum = SAFE_SPEED_UP;
        if (sum < SAFE_SPEED_DOWN) sum = SAFE_SPEED_DOWN;
        return sum;
    }

    public static float combinePitchDelta(float emoDelta, float punctDelta) {
        float sum = emoDelta + punctDelta;
        if (sum > SAFE_PITCH_UP) sum = SAFE_PITCH_UP;
        if (sum < SAFE_PITCH_DOWN) sum = SAFE_PITCH_DOWN;
        return sum;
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
            boolean isEll = (c == '…') || (c == '.');
            if (c == '.') {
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

        if (endEx) {
            speed += ex >= 3 ? 4.0f : (ex == 2 ? 3.2f : 2.5f);
            pitch += ex >= 3 ? 1.4f : 1.0f;
            label = "感叹";
        } else if (ex > 0) {
            speed += Math.min(1.5f, 0.5f * ex);
            pitch += 0.5f;
            label = "感叹";
        }

        if (endQm) {
            pitch += qm >= 2 ? 1.4f : 0.8f;
            if (ex > 0) speed += 0.8f;
            label = label == null ? "疑问" : label + "疑问";
        }

        if (ellRuns > 0) {
            int runs = Math.min(2, ellRuns);
            speed -= 2.2f * runs;
            pitch -= 0.5f;
            pause += 140 * runs;
            label = label == null ? "拖音" : label + "+拖音";
        }

        if (dashRuns > 0) {
            int runs = Math.min(2, dashRuns);
            speed -= 0.8f * runs;
            pause += 90 * runs;
            label = label == null ? "停顿" : label + "+停顿";
        }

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
