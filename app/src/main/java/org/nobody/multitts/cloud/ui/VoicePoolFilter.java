package org.nobody.multitts.cloud.ui;

import java.text.Normalizer;
import java.util.Locale;

/**
 * 声音池过滤 / 副行规范化的纯 Java 逻辑（不依赖 Android 类型），便于 JVM 单测。
 */
public final class VoicePoolFilter {

    private VoicePoolFilter() {}

    public static String normalize(String raw) {
        if (raw == null) return "";
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (!Character.isWhitespace(ch) && ch != '\u3000') sb.append(ch);
        }
        return sb.toString();
    }

    public static String joinFields(String... fields) {
        StringBuilder sb = new StringBuilder();
        for (String field : fields) {
            if (sb.length() > 0) sb.append('\u0001');
            sb.append(field == null ? "" : field);
        }
        return sb.toString();
    }

    /**
     * 统一说话人副行里的逗号空格："zh-CN,Xiaoxiao" → "zh-CN, Xiaoxiao"，
     * 多余空白压成单个空格；配合 item_speaker.xml 单行省略，长 ID 不再硬断行。
     */
    public static String normalizeSpeakerDesc(String desc) {
        if (desc == null) return "";
        String s = desc.trim();
        if (s.isEmpty()) return s;
        StringBuilder out = new StringBuilder(s.length() + 4);
        boolean lastSpace = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == ',' || ch == '\uff0c') {
                int end = out.length();
                while (end > 0 && out.charAt(end - 1) == ' ') {
                    out.deleteCharAt(end - 1);
                    end--;
                }
                if (out.length() == 0) continue;
                while (i + 1 < s.length()) {
                    char next = s.charAt(i + 1);
                    if (next == ' ' || next == '\u3000' || next == ',' || next == '\uff0c') {
                        i++;
                    } else {
                        break;
                    }
                }
                if (i + 1 < s.length()) {
                    out.append(", ");
                    lastSpace = true;
                }
            } else if (ch == '\u3000' || Character.isWhitespace(ch)) {
                if (out.length() > 0 && !lastSpace) {
                    out.append(' ');
                    lastSpace = true;
                }
            } else {
                out.append(ch);
                lastSpace = false;
            }
        }
        int end = out.length();
        while (end > 0 && out.charAt(end - 1) == ' ') end--;
        if (end >= 1 && out.charAt(end - 1) == ',') end--;
        out.setLength(end);
        return out.toString();
    }
}
