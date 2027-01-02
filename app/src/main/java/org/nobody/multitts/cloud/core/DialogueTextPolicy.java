package org.nobody.multitts.cloud.core;

import java.util.regex.Pattern;

/**
 * 对话归属用的纯文本处理：引号剥离、前后截取、只取叙述部分与说话动作后缀剥离。
 */
public final class DialogueTextPolicy {

    private static final char[] OPEN_QUOTES = {'“', '「', '『', '"', '＂'};
    private static final char[] CLOSE_QUOTES = {'”', '」', '』', '"', '＂'};
    private static final Pattern QUOTES_WHITESPACE = Pattern.compile("[“”\"「」『』\\s]");
    private static final Pattern HAS_SENTENCE_PUNC = Pattern.compile(".*[。！？…!?].*");
    private static final Pattern CHAPTER_BREAK = Pattern.compile("^(?:第[一二三四五六七八九十百千万零0-9]+[章节回卷集篇].*|序章.*|序言.*|楔子.*|引子.*|前言.*|后记.*|尾声.*|番外.*|完本感言.*|作者的话.*|(?i)Chapter\\s*\\d+.*|[*=\\-—]{3,})$");
    private static final String[] NAME_SUFFIXES = {
            "冷笑", "苦笑", "讥笑", "嗤笑", "哼笑", "笑道", "笑着", "笑问",
            "冷声", "低声", "轻声", "大声", "高声", "沉声", "柔声", "厉声",
            "开口", "回答", "反问", "接着", "续道", "又说", "忙问",
            "说", "道", "问", "答", "喊", "叫", "嚷", "笑"
    };

    private DialogueTextPolicy() {
    }

    /** 去掉成对引号及其内部内容，保留引号外文本。 */
    public static String stripQuotes(String t) {
        if (t == null) return "";
        StringBuilder sb = new StringBuilder(t.length());
        int i = 0;
        while (i < t.length()) {
            int k = -1;
            for (int j = 0; j < OPEN_QUOTES.length; j++) {
                if (t.charAt(i) == OPEN_QUOTES[j]) {
                    k = j;
                    break;
                }
            }
            if (k < 0) {
                sb.append(t.charAt(i));
                i++;
                continue;
            }
            char cc = CLOSE_QUOTES[k];
            int close = t.indexOf(cc, i + 1);
            i = (close < 0) ? t.length() : close + 1;
        }
        return sb.toString();
    }

    public static String tail(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(s.length() - n);
    }

    public static String head(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }

    /** 只留冒号/引号之前的叙述部分。 */
    public static String narrationOnly(String t) {
        if (t == null) return "";
        int cut = t.length();
        for (char c : new char[]{'：', ':', '“', '「', '『', '"', '＂'}) {
            int p = t.indexOf(c);
            if (p >= 0 && p < cut) cut = p;
        }
        return t.substring(0, cut);
    }

    /** 去掉常见引号与空白；null 归一为空串。 */
    public static String stripQuotesAndWhitespace(String s) {
        return s == null ? "" : QUOTES_WHITESPACE.matcher(s).replaceAll("");
    }

    /**
     * 冒号前瞻防串音：
     * 文本以冒号结尾且冒号前没有句末标点时，说明它是在引导下一句对白，
     * 不能被上一句误用作后置归因。
     */
    public static boolean introducesNextNarration(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        char last = t.charAt(t.length() - 1);
        if (last != '：' && last != ':') return false;
        String body = t.substring(0, t.length() - 1);
        return !HAS_SENTENCE_PUNC.matcher(body).matches();
    }

    /** 是否为章节标题/分隔线等结构性断章文本。 */
    public static boolean isChapterBreak(String text) {
        if (text == null) return false;
        String t = text.trim();
        return !t.isEmpty() && t.length() <= 45 && CHAPTER_BREAK.matcher(t).matches();
    }

    /** 【系统提示】【属性面板】（作者注）（本章完）这类内容按旁白处理。 */
    public static boolean isSystemNoticeText(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.isEmpty()) return false;
        if (t.startsWith("【") && (t.contains("】") || t.length() < 80)) return true;
        if (t.startsWith("〖") || t.startsWith("〔")) return true;
        if (t.startsWith("（") && t.contains("本章") && t.length() <= 20) return true;
        if (t.startsWith("(") && t.contains("本章") && t.length() <= 20) return true;
        if (t.contains("作者的话") || t.contains("作者注") || t.contains("求月票") || t.contains("求推荐票")) return true;
        return false;
    }

    /** 文本开头是否为开引号（全角/直角/ASCII 双引号）。 */
    public static boolean startsWithOpenQuote(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        char c = t.charAt(0);
        for (char q : OPEN_QUOTES) {
            if (c == q) return true;
        }
        return false;
    }

    /** 文本结尾是否为闭引号（全角/直角/ASCII 双引号）。 */
    public static boolean endsWithCloseQuote(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        char c = t.charAt(t.length() - 1);
        for (char q : CLOSE_QUOTES) {
            if (c == q) return true;
        }
        return false;
    }

    /** 统计开引号数量；ASCII 双引号与全角双引号按开关交替计入。 */
    public static int countOpenQuotes(String s) {
        if (s == null) return 0;
        int n = 0;
        boolean asciiOpen = false;
        boolean fullWidthOpen = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '“' || c == '「' || c == '『') {
                n++;
            } else if (c == '"') {
                if (!asciiOpen) n++;
                asciiOpen = !asciiOpen;
            } else if (c == '\uff02') {
                if (!fullWidthOpen) n++;
                fullWidthOpen = !fullWidthOpen;
            }
        }
        return n;
    }

    /** 统计闭引号数量；ASCII 双引号与全角双引号按开关交替计入。 */
    public static int countCloseQuotes(String s) {
        if (s == null) return 0;
        int n = 0;
        boolean asciiOpen = false;
        boolean fullWidthOpen = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '”' || c == '」' || c == '』') {
                n++;
            } else if (c == '"') {
                if (asciiOpen) n++;
                asciiOpen = !asciiOpen;
            } else if (c == '\uff02') {
                if (fullWidthOpen) n++;
                fullWidthOpen = !fullWidthOpen;
            }
        }
        return n;
    }

    /**
     * 成对栈式引号平衡检测：
     * 返回 >0 表示存在未闭合开引号层数，<0 表示出现段首孤立闭引号，0 表示引号成对闭合。
     */
    public static int computeQuoteStackBalance(String s) {
        if (s == null || s.isEmpty()) return 0;
        char[] stack = new char[16];
        int top = 0;
        int leadingClose = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '“' || c == '「' || c == '『') {
                char expectedClose = (c == '“') ? '”' : (c == '「' ? '」' : '』');
                if (top < stack.length) stack[top++] = expectedClose;
            } else if (c == '”' || c == '」' || c == '』') {
                if (top > 0 && stack[top - 1] == c) {
                    top--;
                } else if (top > 0) {
                    // 跨层容错：向栈内查找匹配
                    int found = -1;
                    for (int j = top - 1; j >= 0; j--) {
                        if (stack[j] == c) { found = j; break; }
                    }
                    if (found >= 0) top = found;
                    else leadingClose++;
                } else {
                    leadingClose++;
                }
            } else if (c == '"' || c == '\uff02') {
                if (top > 0 && stack[top - 1] == c) {
                    top--;
                } else if (top < stack.length) {
                    stack[top++] = c;
                }
            }
        }
        return top > 0 ? top : -leadingClose;
    }

    /** 反复剥掉「冷笑/说道/问道…」等说话动作后缀，但保持名字至少 2 字。 */
    public static String stripNameSuffix(String s) {
        if (s == null) return "";
        String n = s;
        boolean changed = true;
        while (changed) {
            changed = false;
            if (n.length() <= 2) break;
            for (String suf : NAME_SUFFIXES) {
                if (n.endsWith(suf) && n.length() - suf.length() >= 2) {
                    n = n.substring(0, n.length() - suf.length());
                    changed = true;
                    break;
                }
            }
        }
        return n;
    }

    private static final int SCENE_BREAK_NARRATION_LEN = 80;
    private static final int SCENE_BREAK_HARD_LEN = 400;
    private static final Pattern SCENE_TIME_JUMP = Pattern.compile(
            "^(?:第[二三四五六七八九十百]+天|次日|翌日|隔天|第二天|三天后|数日后|半月后|一个月后|半年后|一年后|多年后|转眼|光阴似箭|与此同时|另一边|另外一边|同一时间)");

    /** 是否真的"换场景"：只有超长旁白，或"次日/三天后"这类时间跳跃才清空 A/B 交替对。 */
    public static boolean isSceneBreakNarration(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        if (t.length() >= SCENE_BREAK_HARD_LEN) return true;
        return t.length() >= SCENE_BREAK_NARRATION_LEN && SCENE_TIME_JUMP.matcher(t).find();
    }
}
