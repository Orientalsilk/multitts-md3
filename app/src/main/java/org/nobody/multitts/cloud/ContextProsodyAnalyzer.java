package org.nobody.multitts.cloud;

import java.util.regex.Pattern;

/**
 * 纯本地零延迟上下文情绪与节奏分析器：
 * 根据当前句文本、前文提示词与旁白/对话属性，自动微调语速、音调与云端导演指令/情感标签，
 * 避免宽泛单字误伤与感叹号优先级倒挂（如「太好了！」误判为 angry）。
 */
public final class ContextProsodyAnalyzer {

    public static final class EmotionProfile {
        public final String label;
        public final float speedDelta;
        public final float pitchDelta;
        public final String styleHint;
        public final String instructionHint;

        EmotionProfile(String label, float speedDelta, float pitchDelta, String styleHint, String instructionHint) {
            this.label = label;
            this.speedDelta = speedDelta;
            this.pitchDelta = pitchDelta;
            this.styleHint = styleHint;
            this.instructionHint = instructionHint;
        }
    }

    public static final EmotionProfile NEUTRAL = new EmotionProfile("平稳", 0.0f, 0.0f, "", "");

    private static final Pattern WHISPER_PATTERN = Pattern.compile(
            ".*(?:轻声|悄声|耳语|低声|压低声音|喃喃|默念|心想|暗想|暗道|暗忖|小心翼翼).*",
            Pattern.DOTALL
    );
    private static final Pattern SNEER_EXCLUDE = Pattern.compile(
            ".*(?:冷笑|苦笑|讥笑|嘲笑|皮笑肉不笑|皮笑).*",
            Pattern.DOTALL
    );
    private static final Pattern HAPPY_PATTERN = Pattern.compile(
            ".*(?:哈哈|嘻嘻|开心|高兴|欣喜|大笑|欢呼|太好了|恭喜|愉快|喜悦|眉开眼笑).*",
            Pattern.DOTALL
    );
    private static final Pattern SAD_PATTERN = Pattern.compile(
            ".*(?:悲伤|伤心|流泪|哭泣|呜咽|哽咽|叹息|叹了口气|绝望|惨然|凄凉|别了|永别).*",
            Pattern.DOTALL
    );
    private static final Pattern FEAR_PATTERN = Pattern.compile(
            ".*(?:惊恐|恐惧|害怕|畏惧|颤声|颤抖|发抖|毛骨悚然|不寒而栗).*",
            Pattern.DOTALL
    );
    private static final Pattern SURPRISE_PATTERN = Pattern.compile(
            ".*(?:惊讶|震惊|惊呼|失声道|难以置信|怎么可能|竟然|居然).*",
            Pattern.DOTALL
    );
    private static final Pattern TENSE_PATTERN = Pattern.compile(
            ".*(?:杀意|必杀|追杀|格杀|杀无赦|快逃|逃命|快跑|不好了|不妙|找死|滚开|住手|怒道|怒吼|咆哮|大喝|厉声|爆喝|气急|混蛋|该死|轰然|骤然|猛然|危急|来不及).*",
            Pattern.DOTALL
    );

    private ContextProsodyAnalyzer() {}

    public static EmotionProfile analyze(String text, String prevText, boolean isNarration) {
        if (isNarration || text == null) return NEUTRAL;
        String t = text.trim();
        if (t.isEmpty()) return NEUTRAL;
        String ctx = (prevText != null ? prevText.trim() : "") + " " + t;

        // 1. 轻声 / 耳语 / 内心独白（最优先，避免被感叹号误判）
        if (WHISPER_PATTERN.matcher(ctx).matches()) {
            return new EmotionProfile("轻声", -5.0f, -1.0f, "whisper", "轻声细语、放慢节奏、略带神秘与克制感");
        }

        // 2. 欢快 / 笑意（排除冷笑/苦笑/嘲笑，且优先于通用感叹号）
        if (!SNEER_EXCLUDE.matcher(ctx).matches() && HAPPY_PATTERN.matcher(ctx).matches()) {
            return new EmotionProfile("欢快", 3.0f, 1.5f, "cheerful", "语气轻松明快、自然带有笑意");
        }

        // 3. 悲伤 / 叹息 / 沉重
        boolean hasEllipsis = t.endsWith("……") || t.endsWith("...");
        if (SAD_PATTERN.matcher(ctx).matches() || (hasEllipsis && !isNarration)) {
            return new EmotionProfile("悲伤", -6.0f, -2.0f, "sad", "语气温柔低沉、节奏略缓、带有伤感与叹息感");
        }

        // 4. 惊恐 / 颤声
        if (FEAR_PATTERN.matcher(ctx).matches()) {
            return new EmotionProfile("惊恐", 4.0f, 2.0f, "fearful", "语气紧张颤抖、带有惊恐与慌乱感");
        }

        // 5. 明确紧张 / 战斗 / 怒喝
        if (TENSE_PATTERN.matcher(ctx).matches()) {
            return new EmotionProfile("紧张", 6.0f, 2.0f, "angry", "语气紧张急促、干脆有力、充满戏剧张力");
        }

        // 6. 惊讶 / 震惊
        if (SURPRISE_PATTERN.matcher(ctx).matches()) {
            return new EmotionProfile("惊讶", 2.5f, 2.5f, "surprised", "语气带有明显的惊讶与意外感");
        }

        // 5. 纯短感叹句兜底（仅微调语气活力，不强行挂 angry）
        boolean hasExclaim = t.endsWith("！") || t.endsWith("!");
        if (hasExclaim && !isNarration && t.length() <= 24) {
            return new EmotionProfile("激昂", 3.0f, 1.5f, "", "语气饱满有力、节奏略快");
        }

        // 6. 疑问 / 试探
        if (t.endsWith("？") || t.endsWith("?")) {
            return new EmotionProfile("疑问", -1.0f, 1.5f, "", "语气自然带有疑问与句尾微扬感");
        }

        return NEUTRAL;
    }
}
