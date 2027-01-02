package org.nobody.multitts.cloud.core;

import java.util.regex.Pattern;

/**
 * 对话说话人归属中的指称/受事边界规则（纯 Java）：
 * 宾语/介宾标记、定语受事判定、提及动词、旁白主语位置与短应答/实质旁白识别。
 */
public final class DialogueReferencePolicy {

    private static final String OBJECT_MARKERS = "对把将跟给向被让叫请令使找喊唤骂瞪盯拉推扶抱拍抓碰摸拦挡追随陪替从与和同朝冲问看望求劝等听信怕怪恨爱帮救带见谢打杀骗欺";
    private static final String POSSESSIVE_OR_ATTR_MARKERS = "他她它的之其像比如似";
    private static final String[] OBJECT_PREFIXES_2 = {
            "对着", "向着", "朝着", "冲着", "看着", "盯着", "望着", "拉着", "扶着", "陪着", "跟着",
            "介绍", "告诉", "通知", "提醒", "询问", "提起", "想起", "问起", "说到", "谈到", "想到",
            "吩咐", "嘱咐", "叮嘱", "交代", "交待", "安排", "命令", "喝令"
    };
    private static final Pattern DIRECTIVE_CLAUSE_VERB = Pattern.compile(
            "(?:吩咐|嘱咐|叮嘱|交代|交待|命令|喝令|告诉|通知|提醒|询问|对着|向着|朝着|冲着)");
    private static final String[] MENTION_VERBS = {
            "想起", "想到", "提起", "提到", "说起", "说到", "问起", "念起", "回忆", "记起", "念叨", "听说", "梦见", "得知"
    };

    private DialogueReferencePolicy() {
    }

    public static boolean isObjectMarkerChar(char c) {
        return OBJECT_MARKERS.indexOf(c) >= 0;
    }

    public static boolean isDirectiveClauseVerb(String clause) {
        return clause != null && DIRECTIVE_CLAUSE_VERB.matcher(clause).find();
    }

    public static boolean hasObjectMarkerBefore(String s, int pos) {
        if (s == null || pos <= 0 || pos > s.length()) return false;
        char prevCh = s.charAt(pos - 1);
        if (OBJECT_MARKERS.indexOf(prevCh) >= 0 || POSSESSIVE_OR_ATTR_MARKERS.indexOf(prevCh) >= 0) return true;
        // 顿号并列宾语/受话人传递（如「请殷鹏、赵臻」「与殷鹏、赵臻」）：跳过前一项人名（2~4字）再检查前置介词/动词，避免把「张向、李明」里的名字尾字误判为介词
        if (prevCh == '、') {
            int commaIdx = pos - 1;
            int minCheck = Math.max(0, commaIdx - 10);
            int charsAfterComma = 0;
            for (int k = commaIdx - 1; k >= minCheck; k--) {
                char c = s.charAt(k);
                if (c == '、') {
                    charsAfterComma = 0;
                    continue;
                }
                if (c < '\u4e00' || c > '\u9fa5') break;
                charsAfterComma++;
                if (charsAfterComma >= 3 && OBJECT_MARKERS.indexOf(c) >= 0) {
                    return true;
                }
            }
        }
        // Prefixes include both two- and three-character constructions (e.g. "告诉" and "对着").
        // Compare each complete suffix; truncating every candidate to two chars makes all
        // three-character markers impossible to match and can misattribute an object as speaker.
        for (String marker : OBJECT_PREFIXES_2) {
            int markerLength = marker.length();
            if (pos >= markerLength && s.regionMatches(pos - markerLength, marker, 0, markerLength)) {
                return true;
            }
        }
        if (pos >= 2) {
            String two = s.substring(pos - 2, pos);
            if ("没有".equals(two) || "不如".equals(two) || "不像".equals(two)) return true;
        }
        // 同子句内若出现「吩咐/嘱咐/告诉/对着...」等指向受话人的动词（如「韩谦又吩咐...的林胜、何柳锋：」），
        // 即使中间隔着修饰语或顿号，其后紧邻冒号的人名也属于受话对象而非说话人。
        int clauseStart = Math.max(0, pos - 28);
        for (int i = pos - 1; i >= clauseStart; i--) {
            char ch = s.charAt(i);
            if (ch == '。' || ch == '！' || ch == '？' || ch == '；' || ch == '，' || ch == ','
                    || ch == '：' || ch == ':' || ch == '\n' || ch == '“' || ch == '”'
                    || ch == '「' || ch == '」' || ch == '『' || ch == '』') {
                clauseStart = i + 1;
                break;
            }
        }
        if (pos > clauseStart) {
            String clausePrefix = s.substring(clauseStart, pos);
            if (DIRECTIVE_CLAUSE_VERB.matcher(clausePrefix).find()) {
                return true;
            }
        }
        return false;
    }

    /** "想起/提到/说起/问起 X" 里的 X 是被提及者，不是说话人，不能抢话。 */
    public static boolean isMentionObject(String text, int nameStart) {
        if (text == null || nameStart <= 0) return false;
        int from = Math.max(0, nameStart - 4);
        String pre = text.substring(from, nameStart);
        for (String v : MENTION_VERBS) {
            if (pre.endsWith(v)) return true;
        }
        return false;
    }

    /**
     * fix133：后置旁白主语专用过滤。
     * 「不明所以的李漱」中「的」前的定语修饰的是主语李漱，不能当受事标记；
     * 但「他的朋友张三」「他拍了拍张三」里的张三仍是宾语/被提及对象。
     */
    public static boolean isNarrationSubjectObjectPosition(String t, int idx) {
        if (t == null || idx < 0 || idx > t.length()) return false;
        if (idx > 0) {
            char prev = t.charAt(idx - 1);
            if (prev == '的' || prev == '之' || prev == '其') {
                int limit = Math.max(0, idx - 6);
                for (int k = idx - 2; k >= limit; k--) {
                    char c = t.charAt(k);
                    if ("，,。；;：:！？".indexOf(c) >= 0) break;
                    if (c == '他' || c == '她' || c == '它') return true;
                }
                return false;
            }
            if (POSSESSIVE_OR_ATTR_MARKERS.indexOf(prev) >= 0) return true;
        }
        return hasObjectMarkerBefore(t, idx);
    }

    public static boolean isSubstantiveNarration(String s) {
        if (s == null || s.isEmpty()) return false;
        int meaningful = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '\u4e00' && c <= '\u9fff') || Character.isLetter(c)) {
                meaningful++;
                if (meaningful >= 2) return true;
            }
        }
        return false;
    }

    /** fix120：短应答（“这…”“啊？”“嗯”等）没有足够信息时不应被 AI 滑窗拉到配对外的第三音色。 */
    public static boolean isShortNeutralReply(String segText) {
        if (segText == null) return false;
        int meaningful = 0;
        for (int i = 0; i < segText.length(); i++) {
            char c = segText.charAt(i);
            if ((c >= '\u4e00' && c <= '\u9fff') || Character.isLetterOrDigit(c)) {
                meaningful++;
                if (meaningful > 4) return false;
            }
        }
        return meaningful > 0;
    }
}
