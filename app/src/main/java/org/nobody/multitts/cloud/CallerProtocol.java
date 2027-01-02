package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.ContextProsodyAnalyzer;
import android.os.Bundle;
import android.speech.tts.SynthesisRequest;

import java.util.Locale;

/**
 * Legado（或其它阅读器）→ MultiTTS 的从属合成协议。
 *
 * <p>阅读器负责分句、说话人、角色、情绪与句间停顿，MultiTTS 只按本次请求发声。
 * 参数通过 Android {@code TextToSpeech.speak(..., Bundle, ...)} 或
 * {@code synthesizeToFile(..., Bundle, ...)} 的 extras 传入，未知键会被普通引擎忽略。
 * 没有 {@link #KEY_SLAVE} 时 MultiTTS 完全走原有独立模式，不做任何行为变化。</p>
 */
public final class CallerProtocol {
    /** "1"/"true" 表示本次请求由外部阅读器主导，启用从属模式。 */
    public static final String KEY_SLAVE = "legado.slave";
    public static final String KEY_ROLE_NAME = "legado.role.name";
    /** narrator / character / thought / unknown */
    public static final String KEY_ROLE_TYPE = "legado.role.type";
    public static final String KEY_EMOTION = "legado.emotion";
    /** 显式尾停顿；传 0 表示阅读器自己管停顿，MultiTTS 不再追加。 */
    public static final String KEY_PAUSE_AFTER_MS = "legado.pause_after_ms";
    /** 可选的 provider style 覆盖（如 cheerful / sad / angry）。 */
    public static final String KEY_STYLE = "legado.style";
    /** 可选的角色表演补充说明（与情绪指令合并）。 */
    public static final String KEY_INSTRUCTION = "legado.instruction";
    /** 主控端（Legado）当前正在朗读的书籍名，用于覆盖通知监听，避免跨书残留。 */
    public static final String KEY_BOOK_NAME = "legado.book.name";

    public static final class Request {
        public final boolean slave;
        public final String voiceName;
        public final String roleName;
        public final String roleType;
        public final String emotion;
        public final boolean hasPause;
        public final int pauseAfterMs;
        public final String style;
        public final String instruction;
        public final String bookName;

        Request(
                boolean slave,
                String voiceName,
                String roleName,
                String roleType,
                String emotion,
                boolean hasPause,
                int pauseAfterMs,
                String style,
                String instruction,
                String bookName
        ) {
            this.slave = slave;
            this.voiceName = safe(voiceName);
            this.roleName = safe(roleName);
            this.roleType = safe(roleType).toLowerCase(Locale.ROOT);
            this.emotion = safe(emotion);
            this.hasPause = hasPause;
            this.pauseAfterMs = clampPause(pauseAfterMs);
            this.style = safe(style);
            this.instruction = safe(instruction);
            this.bookName = safe(bookName);
        }

        public boolean isNarration() {
            if (roleType.isEmpty() || "narrator".equals(roleType) || "unknown".equals(roleType)
                    || "旁白".equals(roleType)) {
                return true;
            }
            return false;
        }
    }

    private static final ThreadLocal<Request> CURRENT = new ThreadLocal<>();

    private CallerProtocol() {}

    /**
     * 在 TTSService.onSynthesizeText 的入口（AudioPostProcessCallback.wrap）捕获请求参数。
     * 同一线程同步进入 R6/i 的合成链，DirectTtsPipeline 直接读取即可。
     */
    public static void capture(SynthesisRequest req) {
        CURRENT.remove();
        if (req == null) return;
        try {
            Bundle b = req.getParams();
            if (b == null || !readBoolean(b, KEY_SLAVE, false)) return;
            String roleName = readString(b, KEY_ROLE_NAME);
            String roleType = readString(b, KEY_ROLE_TYPE);
            String emotion = readString(b, KEY_EMOTION);
            String style = readString(b, KEY_STYLE);
            String instruction = readString(b, KEY_INSTRUCTION);
            String bookName = readString(b, KEY_BOOK_NAME);
            boolean hasPause = b.containsKey(KEY_PAUSE_AFTER_MS);
            int pause = hasPause ? b.getInt(KEY_PAUSE_AFTER_MS, 0) : -1;
            String voiceName = "";
            try {
                voiceName = req.getVoiceName();
            } catch (Throwable ignored) {}
            CURRENT.set(new Request(true, voiceName, roleName, roleType, emotion,
                    hasPause, pause, style, instruction, bookName));
        } catch (Throwable ignored) {
            CURRENT.remove();
        }
    }

    /** 仅用于单测/内部构造，不读 Bundle。 */
    static Request fromFields(
            String voiceName,
            String roleName,
            String roleType,
            String emotion,
            boolean hasPause,
            int pauseAfterMs,
            String style,
            String instruction
    ) {
        return fromFields(voiceName, roleName, roleType, emotion,
                hasPause, pauseAfterMs, style, instruction, "");
    }

    static Request fromFields(
            String voiceName,
            String roleName,
            String roleType,
            String emotion,
            boolean hasPause,
            int pauseAfterMs,
            String style,
            String instruction,
            String bookName
    ) {
        return new Request(true, voiceName, roleName, roleType, emotion,
                hasPause, pauseAfterMs, style, instruction, bookName);
    }

    /** 防御性清理：处理完成后释放当前线程上的从属请求上下文。 */
    public static void clear() {
        CURRENT.remove();
    }

    public static Request current() {
        return CURRENT.get();
    }

    public static boolean isSlaveMode() {
        Request r = CURRENT.get();
        return r != null && r.slave;
    }

    /** 阅读器传了情绪就按阅读器；没传则保持中性，不做自动文本情绪猜测。 */
    public static ContextProsodyAnalyzer.EmotionProfile emotionProfile(Request req) {
        if (req == null || !req.slave || req.emotion.isEmpty()) {
            return withCallerOverrides(ContextProsodyAnalyzer.NEUTRAL, req);
        }
        return withCallerOverrides(emotionProfile(req.emotion), req);
    }

    static ContextProsodyAnalyzer.EmotionProfile emotionProfile(String raw) {
        String e = safe(raw).toLowerCase(Locale.ROOT);
        if (e.isEmpty() || "neutral".equals(e) || "平稳".equals(e) || "中性".equals(e)) {
            return ContextProsodyAnalyzer.NEUTRAL;
        }
        if ("cheerful".equals(e) || "happy".equals(e) || "欢快".equals(e)
                || "开心".equals(e) || "高兴".equals(e) || "愉快".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "欢快", 3.5f, 1.0f, "cheerful", "语气轻松明快、自然带有笑意");
        }
        if ("sad".equals(e) || "悲伤".equals(e) || "难过".equals(e) || "悲伤低落".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "悲伤", -3.5f, -1.0f, "sad", "语气温柔低沉、带有伤感与叹息感");
        }
        if ("angry".equals(e) || "愤怒".equals(e) || "生气".equals(e) || "怒".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "愤怒", 4.5f, 1.5f, "angry", "语气愤怒有力、充满压迫感与戏剧张力");
        }
        if ("fearful".equals(e) || "fear".equals(e) || "恐惧".equals(e)
                || "惊恐".equals(e) || "害怕".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "惊恐", 4.0f, 1.5f, "fearful", "语气紧张颤抖、带有惊恐与慌乱感");
        }
        if ("surprised".equals(e) || "surprise".equals(e) || "惊讶".equals(e) || "震惊".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "惊讶", 3.0f, 1.5f, "surprised", "语气带有明显的惊讶与意外感");
        }
        if ("disgusted".equals(e) || "disgust".equals(e) || "厌恶".equals(e) || "嫌弃".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "厌恶", 1.0f, -0.5f, "", "语气带着明显的厌恶与不满");
        }
        if ("whispering".equals(e) || "whisper".equals(e) || "轻声".equals(e)
                || "耳语".equals(e) || "小声".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "轻声", -3.5f, -0.5f, "whisper", "轻声细语、略带神秘与克制感");
        }
        if ("calm".equals(e) || "平静".equals(e) || "从容".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "平静", -1.0f, 0.0f, "calm", "语气平静从容、自然舒缓");
        }
        if ("激昂".equals(e) || "激动".equals(e) || "excited".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "激昂", 3.0f, 1.0f, "", "语气饱满有力、节奏略快");
        }
        if ("疑问".equals(e) || "questioning".equals(e) || "question".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "疑问", 0.0f, 1.0f, "", "语气自然带有疑问与句尾微扬感");
        }
        if ("紧张".equals(e) || "tense".equals(e) || "nervous".equals(e)) {
            return new ContextProsodyAnalyzer.EmotionProfile(
                    "紧张", 4.5f, 1.5f, "angry", "语气紧张急促、干脆有力、充满戏剧张力");
        }
        return ContextProsodyAnalyzer.NEUTRAL;
    }

    private static ContextProsodyAnalyzer.EmotionProfile withCallerOverrides(
            ContextProsodyAnalyzer.EmotionProfile base,
            Request req
    ) {
        if (req == null || !req.slave) return base;
        String style = req.style.isEmpty() ? base.styleHint : req.style;
        String instruction = base.instructionHint;
        if (!req.instruction.isEmpty()) {
            instruction = instruction.isEmpty() ? req.instruction : instruction + "；" + req.instruction;
        }
        if (style.equals(base.styleHint) && instruction.equals(base.instructionHint)) {
            return base;
        }
        return new ContextProsodyAnalyzer.EmotionProfile(
                base.label, base.speedDelta, base.pitchDelta, style, instruction);
    }

    static boolean readBoolean(Bundle b, String key, boolean fallback) {
        try {
            Object v = b.get(key);
            if (v instanceof Boolean) return (Boolean) v;
            if (v instanceof Number) return ((Number) v).intValue() != 0;
            if (v instanceof String) {
                String s = ((String) v).trim().toLowerCase(Locale.ROOT);
                return "1".equals(s) || "true".equals(s) || "yes".equals(s);
            }
        } catch (Throwable ignored) {}
        return fallback;
    }

    private static String readString(Bundle b, String key) {
        try {
            Object v = b.get(key);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int clampPause(int ms) {
        if (ms < 0) return 0;
        return Math.min(ms, 5000);
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}