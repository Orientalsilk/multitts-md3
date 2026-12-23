package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.List;

/**
 * fix117：自有分句 / 段落切分器（替代宿主 S6.c / R6.p 的文本预处理部分）。
 *
 * <p>只做纯文本处理，不依赖宿主、不依赖 Android：
 * 段落切分 → 引号内对白/旁白拆分 → 句末标点切句 → 超长句按逗号/顿号软切。
 * 结果可直接喂给 DirectTtsPipeline / 离线引擎 / 云端引擎。</p>
 */
public final class TextSegmenter {

    public static final class Segment {
        public String text = "";
        /** 引号内对白为 true，旁白为 false。 */
        public boolean dialogue = false;
        public int paragraphIndex = 0;
        public int order = 0;

        public Segment() {}
        public Segment(String text, boolean dialogue, int paragraphIndex, int order) {
            this.text = text;
            this.dialogue = dialogue;
            this.paragraphIndex = paragraphIndex;
            this.order = order;
        }
    }

    public static final int DEFAULT_MAX_SENTENCE_CHARS = 120;

    private TextSegmenter() {}

    /** 按换行切段落；连续空行合并，去掉首尾空白。 */
    public static List<String> splitParagraphs(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (c == '\n') {
                String p = cur.toString().trim();
                if (!p.isEmpty()) out.add(p);
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        String last = cur.toString().trim();
        if (!last.isEmpty()) out.add(last);
        return out;
    }

    /** 把一段拆成句；保留句末标点与紧随其后的右引号/右括号。 */
    public static List<String> splitSentences(String paragraph) {
        return splitSentences(paragraph, DEFAULT_MAX_SENTENCE_CHARS);
    }

    public static List<String> splitSentences(String paragraph, int maxChars) {
        List<String> out = new ArrayList<>();
        if (paragraph == null) return out;
        String s = paragraph.trim();
        if (s.isEmpty()) return out;
        StringBuilder cur = new StringBuilder();
        int limit = maxChars <= 0 ? DEFAULT_MAX_SENTENCE_CHARS : maxChars;
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            cur.append(c);
            i++;
            if (isSentenceEnd(c)) {
                // 连续标点（……、？！、!?）一起归入当前句
                while (i < n && isSentenceEnd(s.charAt(i))) {
                    cur.append(s.charAt(i));
                    i++;
                }
                // 右引号/右括号紧跟句末
                while (i < n && isClosingQuote(s.charAt(i))) {
                    cur.append(s.charAt(i));
                    i++;
                }
                String sent = cur.toString().trim();
                if (!sent.isEmpty()) out.addAll(hardSplitIfTooLong(sent, limit));
                cur.setLength(0);
            } else if (c == '\n') {
                String sent = cur.toString().trim();
                if (!sent.isEmpty()) out.addAll(hardSplitIfTooLong(sent, limit));
                cur.setLength(0);
            }
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty()) out.addAll(hardSplitIfTooLong(tail, limit));
        return out;
    }

    /**
     * 把一段文字拆成按顺序交替的「旁白 / 对白」片段。
     * 支持中文引号 “”、『』、「」 和英文双引号 "..."；引号不配对时剩余部分按旁白处理。
     */
    public static List<Segment> splitDialogueAndNarration(String paragraph) {
        List<Segment> out = new ArrayList<>();
        if (paragraph == null) return out;
        String s = paragraph.trim();
        if (s.isEmpty()) return out;
        StringBuilder buf = new StringBuilder();
        int parenDepth = 0;
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            char close = openingQuoteFor(c);
            if (c == '（' || c == '(') {
                parenDepth++;
                buf.append(c);
                i++;
                continue;
            }
            if (c == '）' || c == ')') {
                if (parenDepth > 0) parenDepth--;
                buf.append(c);
                i++;
                continue;
            }
            if (close != 0 && parenDepth == 0) {
                String lead = buf.toString().trim();
                if (!lead.isEmpty()) out.add(new Segment(lead, false, 0, out.size()));
                buf.setLength(0);
                int end = s.indexOf(close, i + 1);
                if (end < 0) {
                    // 不成对引号：整段当旁白
                    buf.append(s.substring(i));
                    i = s.length();
                    break;
                }
                String inside = s.substring(i + 1, end).trim();
                if (!inside.isEmpty()) out.add(new Segment(inside, true, 0, out.size()));
                i = end + 1;
                continue;
            }
            buf.append(c);
            i++;
        }
        String tail = buf.toString().trim();
        if (!tail.isEmpty()) out.add(new Segment(tail, false, 0, out.size()));
        return out;
    }

    /**
     * 完整流水线：段落 → 引号对白/旁白 → 句级切分 → 超长软切。
     * 每个 Segment 保留是否对白、段落下标与全局顺序。
     */
    public static List<Segment> split(String text) {
        return split(text, DEFAULT_MAX_SENTENCE_CHARS);
    }

    public static List<Segment> split(String text, int maxSentenceChars) {
        List<Segment> out = new ArrayList<>();
        List<String> paragraphs = splitParagraphs(text);
        for (int pi = 0; pi < paragraphs.size(); pi++) {
            List<Segment> blocks = splitDialogueAndNarration(paragraphs.get(pi));
            for (Segment block : blocks) {
                List<String> sentences = splitSentences(block.text, maxSentenceChars);
                for (String sent : sentences) {
                    out.add(new Segment(sent, block.dialogue, pi, out.size()));
                }
            }
        }
        return out;
    }

    /** 超长句优先在逗号/顿号/冒号处软切，切完仍超长才按字数硬切。 */
    static List<String> hardSplitIfTooLong(String sentence, int limit) {
        List<String> out = new ArrayList<>();
        if (sentence == null) return out;
        String s = sentence.trim();
        if (s.isEmpty()) return out;
        if (s.length() <= limit) {
            out.add(s);
            return out;
        }
        int start = 0;
        while (start < s.length()) {
            if (s.length() - start <= limit) {
                String rest = s.substring(start).trim();
                if (!rest.isEmpty()) out.add(rest);
                break;
            }
            int idealEnd = start + limit;
            int cut = -1;
            for (int i = idealEnd; i > start + Math.max(12, limit / 3); i--) {
                char c = s.charAt(i - 1);
                if (c == '，' || c == ',' || c == '、' || c == '：' || c == ':' || c == '；' || c == ';') {
                    cut = i;
                    break;
                }
            }
            if (cut < 0) cut = idealEnd;
            String part = s.substring(start, cut).trim();
            if (!part.isEmpty()) out.add(part);
            start = cut;
        }
        return out;
    }

    private static boolean isSentenceEnd(char c) {
        return c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '；' || c == ';' || c == '…';
    }

    private static boolean isClosingQuote(char c) {
        return c == '”' || c == '’' || c == '」' || c == '』' || c == '）' || c == ')' || c == '"' || c == '\'';
    }

    private static char openingQuoteFor(char c) {
        if (c == '“') return '”';
        if (c == '「') return '」';
        if (c == '『') return '』';
        if (c == '"') return '"';
        return 0;
    }
}