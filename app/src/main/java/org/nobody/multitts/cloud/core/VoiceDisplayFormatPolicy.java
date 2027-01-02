package org.nobody.multitts.cloud.core;

/**
 * 音色条目展示副标题格式化（纯 Java）：引擎 · 分组 · 性别 · 年龄 · 在线。
 */
public final class VoiceDisplayFormatPolicy {

    private VoiceDisplayFormatPolicy() {
    }

    private static boolean isEmpty(String s) {
        return s == null || s.isEmpty();
    }

    public static String formatVoiceSubtitle(String engineLabel, String group, String gender,
                                             String ageGroup, boolean isOnline) {
        StringBuilder sb = new StringBuilder();
        if (!isEmpty(engineLabel)) sb.append(engineLabel);
        if (!isEmpty(group)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(group);
        }
        if (!isEmpty(gender)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("female".equals(gender) ? "女声" : ("male".equals(gender) ? "男声" : gender));
        }
        if (!isEmpty(ageGroup)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(ageGroup);
        }
        if (isOnline) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("在线");
        }
        return sb.toString();
    }
}
