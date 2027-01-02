package org.nobody.multitts.cloud.core;

/**
 * 统一情绪标签到各家云 TTS style 参数的纯映射。
 */
public final class EmotionStylePolicy {

    private EmotionStylePolicy() {
    }

    public static String mapEmotionToMimoStyle(String s) {
        if (s == null) return "";
        switch (s) {
            case "whisper": return "小声";
            case "cheerful": return "开心";
            case "sad": return "悲伤";
            case "angry": return "愤怒";
            case "fearful": return "恐惧";
            case "surprised": return "惊讶";
            default: return "";
        }
    }

    public static String mapEmotionToAzureStyle(String s) {
        if (s == null) return "";
        switch (s) {
            case "whisper": return "whispering";
            case "cheerful": return "cheerful";
            case "sad": return "sad";
            case "angry": return "angry";
            case "fearful": return "fearful";
            case "surprised": return "excited";
            default: return "";
        }
    }

    public static String mapEmotionToVolcStyle(String s) {
        if (s == null) return "";
        switch (s) {
            case "cheerful": return "happy";
            case "sad": return "sad";
            case "angry": return "angry";
            case "fearful": return "scared";
            case "surprised": return "surprised";
            default: return "";
        }
    }
}
