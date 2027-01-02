package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 云端 TTS 长文本分句与并发切分、可朗读文本清洗（纯 Java）。
 */
public final class CloudTextChunkPolicy {

    private CloudTextChunkPolicy() {
    }

    public static String sanitizeSpeakable(String s) {
        if (s == null) return "";
        String cleaned = s.replaceAll("[\\u200B-\\u200D\\uFEFF\\u00AD]", "").trim();
        for (int i = 0; i < cleaned.length(); i++) {
            if (Character.isLetterOrDigit(cleaned.charAt(i))) {
                return cleaned;
            }
        }
        return "";
    }

    private static boolean isEmpty(CharSequence text) {
        return text == null || text.length() == 0;
    }

    public static List<String> splitBySentence(String text, int maxChunkLen, boolean splitEverySentence,
                                               int commaFallbackLen) {
        List<String> out = new ArrayList<>();
        if (isEmpty(text)) return out;
        String trimmed = text.toString().trim();
        if (trimmed.isEmpty()) return out;
        int hardLimit = maxChunkLen > 0 ? maxChunkLen : 350;
        int softLimit = commaFallbackLen > 0 ? commaFallbackLen : hardLimit;
        if (!splitEverySentence) {
            if (trimmed.length() <= hardLimit) {
                out.add(trimmed);
                return out;
            }
            List<String> sentences = splitBySentence(trimmed, hardLimit, true, softLimit);
            List<String> packed = new ArrayList<>();
            StringBuilder buf = new StringBuilder();
            for (String s : sentences) {
                if (buf.length() == 0) {
                    buf.append(s);
                } else if (buf.length() + s.length() <= hardLimit) {
                    buf.append(s);
                } else {
                    packed.add(buf.toString());
                    buf.setLength(0);
                    buf.append(s);
                }
            }
            if (buf.length() > 0) {
                packed.add(buf.toString());
            }
            if (packed.isEmpty()) packed.add(trimmed);
            return packed;
        }
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            cur.append(ch);
            boolean isHardBreak = (ch == '。' || ch == '！' || ch == '？' || ch == '\n' || ch == '；' || ch == '!' || ch == '?');
            boolean isSoftBreak = (ch == '，' || ch == ',' || ch == '、');
            boolean shouldCut = (isHardBreak && cur.length() >= 12)
                    || (isSoftBreak && cur.length() >= softLimit)
                    || cur.length() >= softLimit + 50;
            if (shouldCut) {
                while (i + 1 < trimmed.length()) {
                    char nextCh = trimmed.charAt(i + 1);
                    if (nextCh == '”' || nextCh == '」' || nextCh == '』' || nextCh == '"' || nextCh == '’'
                            || nextCh == '…' || nextCh == '。' || nextCh == '！' || nextCh == '？'
                            || nextCh == '!' || nextCh == '?') {
                        cur.append(nextCh);
                        i++;
                    } else {
                        break;
                    }
                }
                String seg = cur.toString().trim();
                if (!seg.isEmpty()) {
                    if (sanitizeSpeakable(seg).isEmpty()) {
                        if (!out.isEmpty()) {
                            int last = out.size() - 1;
                            out.set(last, out.get(last) + seg);
                        }
                    } else {
                        out.add(seg);
                    }
                }
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) {
            String tail = cur.toString().trim();
            if (!tail.isEmpty()) {
                if (!out.isEmpty() && (tail.length() < 12 || sanitizeSpeakable(tail).isEmpty())) {
                    int last = out.size() - 1;
                    out.set(last, out.get(last) + tail);
                } else if (!sanitizeSpeakable(tail).isEmpty()) {
                    out.add(tail);
                }
            }
        }
        if (out.isEmpty()) out.add(trimmed);
        return out;
    }

    public static List<String> splitLongTextForConcurrency(String text, int maxChunkLen) {
        List<String> out = new ArrayList<>();
        if (isEmpty(text)) return out;
        String trimmed = text.toString().trim();
        if (trimmed.length() <= 36) {
            out.add(trimmed);
            return out;
        }
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            cur.append(ch);
            boolean isFirst = out.isEmpty();
            boolean isHardBreak = (ch == '。' || ch == '！' || ch == '？' || ch == '\n' || ch == '；' || ch == '!' || ch == '?');
            boolean isSoftBreak = (ch == '，' || ch == ',' || ch == '、');
            boolean shouldCut = isFirst
                    ? ((isHardBreak && cur.length() >= 12) || (isSoftBreak && cur.length() >= 18) || cur.length() >= 34)
                    : ((isHardBreak && cur.length() >= 30) || (isSoftBreak && cur.length() >= maxChunkLen) || cur.length() >= maxChunkLen + 40);
            if (shouldCut) {
                String seg = cur.toString().trim();
                if (!seg.isEmpty()) {
                    if (sanitizeSpeakable(seg).isEmpty()) {
                        if (!out.isEmpty()) {
                            int last = out.size() - 1;
                            out.set(last, out.get(last) + seg);
                        }
                    } else {
                        out.add(seg);
                    }
                }
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) {
            String tail = cur.toString().trim();
            if (!tail.isEmpty()) {
                if (!out.isEmpty() && (tail.length() < 12 || sanitizeSpeakable(tail).isEmpty())) {
                    int last = out.size() - 1;
                    out.set(last, out.get(last) + tail);
                } else if (!sanitizeSpeakable(tail).isEmpty()) {
                    out.add(tail);
                }
            }
        }
        if (out.isEmpty()) out.add(trimmed);
        return out;
    }
}
