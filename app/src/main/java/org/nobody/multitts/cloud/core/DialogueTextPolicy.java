package org.nobody.multitts.cloud.core;

/**
 * 对话归属用的纯文本处理：引号剥离、前后截取、只取叙述部分与说话动作后缀剥离。
 */
public final class DialogueTextPolicy {

    private static final char[] OPEN_QUOTES = {'“', '「', '『', '"', '＂'};
    private static final char[] CLOSE_QUOTES = {'”', '」', '』', '"', '＂'};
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
}
