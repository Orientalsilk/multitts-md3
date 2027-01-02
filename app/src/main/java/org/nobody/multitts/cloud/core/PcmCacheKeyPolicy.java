package org.nobody.multitts.cloud.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 云端 PCM 缓存键的规范化与哈希策略（纯 Java，从 CloudPcmCache 迁出）。
 *
 * 键包含：speaker、语速/音调（0.01 精度）、音量千分比、采样率、风格提示、指令提示与规范化正文。
 * 字段使用“长度:值|”编码，避免文本中的分隔符造成拼接歧义；正文空白折叠；空文本或超长文本拒绝缓存。
 */
public final class PcmCacheKeyPolicy {

    private static final int MAX_TEXT_CHARS = 2500;
    private static final ThreadLocal<MessageDigest> SHA256 = ThreadLocal.withInitial(() -> {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            return null;
        }
    });
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private PcmCacheKeyPolicy() {
    }

    public static String normalizeTextForKey(String text) {
        if (text == null) return "";
        String t = text.replace('\u3000', ' ').trim();
        if (t.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(t.length());
        boolean prevSpace = false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
                if (!prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else {
                sb.append(ch);
                prevSpace = false;
            }
        }
        return sb.toString();
    }

    public static String buildKey(String speakerId, float speed, float pitch, int sampleRate,
                                  String styleHint, String instructionHint, String text) {
        return buildKey(speakerId, speed, pitch, sampleRate, styleHint, instructionHint, text, 1000);
    }

    public static String buildKey(String speakerId, float speed, float pitch, int sampleRate,
                                  String styleHint, String instructionHint, String text, int volumePermille) {
        String normText = normalizeTextForKey(text);
        if (normText.isEmpty() || normText.length() > MAX_TEXT_CHARS) return null;
        try {
            MessageDigest md = SHA256.get();
            if (md == null) md = MessageDigest.getInstance("SHA-256");
            md.reset();
            StringBuilder raw = new StringBuilder(128);
            raw.append("v76|");
            appendLenField(raw, speakerId);
            // Match CloudAiTtsEngine's 0.01 precision.
            raw.append(Math.round(speed * 100f)).append('|')
                    .append(Math.round(pitch * 100f)).append('|')
                    .append(volumePermille).append('|')
                    .append(sampleRate).append('|');
            appendLenField(raw, styleHint);
            appendLenField(raw, instructionHint);
            appendLenField(raw, normText);
            byte[] digest = md.digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            char[] out = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                out[i * 2] = HEX_DIGITS[v >>> 4];
                out[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
            }
            return new String(out);
        } catch (Exception t) {
            return null;
        }
    }

    private static void appendLenField(StringBuilder sb, String s) {
        String v = s != null ? s : "";
        sb.append(v.length()).append(':').append(v).append('|');
    }
}
