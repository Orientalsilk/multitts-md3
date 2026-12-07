package org.nobody.multitts.cloud;

import java.util.regex.Pattern;

/**
 * 纯本地零延迟上下文情绪与节奏分析器：
 * 根据当前句文本、前文提示词与旁白/对话属性，自动微调语速、音调与云端导演指令/情感标签，
 * 让朗读在紧张、悲伤、轻声、欢快、疑问场景下更有起伏与代入感。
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
            ".*(?:轻声|悄声|耳语|低声|压低声音|喃喃|默念|心想|暗想|暗道|暗忖|小心翼翼).*"
    );
    private static final Pattern TENSE_PATTERN = Pattern.compile(
            ".*(?:杀|逃|快跑|不好|小心|找死|滚开|住手|怒吼|大喝|厉声|爆喝|轰然|骤然|猛然|危急|来不及).*"
    );
    private static final Pattern SAD_PATTERN = Pattern.compile(
            ".*(?:悲伤|伤心|流泪|哭泣|呜咽|哽咽|叹息|叹了口气|可惜|无奈|绝望|惨然|凄凉|别了|永别).*"
    );
    private static final Pattern HAPPY_PATTERN = Pattern.compile(
            ".*(?:哈哈|嘻嘻|开心|高兴|欣喜|大笑|笑道|欢呼|太好了|恭喜|愉快|喜悦).*"
    );

    private ContextProsodyAnalyzer() {}

    public static EmotionProfile analyze(String text, String prevText, boolean isNarration) {
        if (text == null) return NEUTRAL;
        String t = text.trim();
        if (t.isEmpty()) return NEUTRAL;
        String ctx = (prevText != null ? prevText.trim() : "") + " " + t;

        // 1. 轻声 / 耳语 / 内心独白（优先判断，避免被感叹号误判为激昂）
        if (WHISPER_PATTERN.matcher(ctx).matches()) {
            return new EmotionProfile("轻声", -5.0f, -1.0f, "whisper", "轻声细语、放慢节奏、略带神秘与克制感");
        }

        // 2. 紧张 / 战斗 / 怒喝
        boolean hasExclaim = t.endsWith("！") || t.endsWith("!");
        if (TENSE_PATTERN.matcher(ctx).matches() || (hasExclaim && !isNarration && t.length() <= 24)) {
            return new EmotionProfile("紧张", 6.0f, 2.0f, "angry", "语气紧张急促、干脆有力、充满戏剧张力");
        }

        // 3. 悲伤 / 叹息 / 沉重
        boolean hasEllipsis = t.endsWith("……") || t.endsWith("...");
        if (SAD_PATTERN.matcher(ctx).matches() || (hasEllipsis && !isNarration)) {
            return new EmotionProfile("悲伤", -6.0f, -2.0f, "sad", "语气温柔低沉、节奏略缓、带有伤感与叹息感");
        }

        // 4. 欢快 / 笑意
        if (HAPPY_PATTERN.matcher(ctx).matches()) {
            return new EmotionProfile("欢快", 3.0f, 1.5f, "cheerful", "语气轻松明快、自然带有笑意");
        }

        // 5. 疑问 / 试探
        if (t.endsWith("？") || t.endsWith("?")) {
            return new EmotionProfile("疑问", -1.0f, 1.5f, "", "语气自然带有疑问与句尾微扬感");
        }

        return NEUTRAL;
    }
}
