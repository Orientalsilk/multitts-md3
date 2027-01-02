package org.nobody.multitts.cloud.core;

import java.util.regex.Pattern;

/**
 * 对话句形规则：报告/称呼开头、假设旁白、连续短感叹同人说判定。
 * 不持有会话状态、不依赖 Android。
 */
public final class DialogueTurnPolicy {

    private DialogueTurnPolicy() {}

    private static final Pattern SHORT_REPLY_OPENING =
            Pattern.compile("^(?:是|好|嗯|啊|行|遵命|明白|知道了|对)[，,！!。？！? ]");
    private static final Pattern QUOTES_WHITESPACE =
            Pattern.compile("[“”\"「」『』\\s]");
    private static final Pattern DEFERENTIAL_REPLY_PATTERN = Pattern.compile(
            "^(?:是|遵命|诺|明白|知道了|好的|多谢|谢过|参见|拜见|弟子遵命|谨遵|小的明白|属下明白)(?:[！!，,。\\s]*)(?:师父|师傅|师兄|师姐|师叔|师伯|师祖|宗主|掌门|大人|殿下|陛下|王爷|将军|老爷|夫人|小姐|公子|前辈|长老)?[！!。.]*$"
    );
    private static final Pattern THOUGHT_CUE = Pattern.compile(
            ".*(?:心想|暗想|暗道|暗忖|心道|思忖|默念|嘀咕|心下|心中|脑中|心头|暗自|不禁想|想道)(?:道)?\\s*[，,：:]?$");

    private static final String[] HYPOTHETICAL_HEADS =
            {"要是", "如果", "若是", "假如", "假设", "万一", "一旦"};

    private static final String[] REPORT_HEADS = {"启禀", "回禀", "启奏", "禀报", "禀告"};

    private static final String[] ADDRESS_TITLES = {
            "皇上", "皇帝", "陛下", "父皇", "母后", "皇后", "娘娘", "殿下",
            "太后", "贵妃", "爱卿", "将军", "大人", "公子", "小姐", "夫人", "老爷", "少爷"
    };

    /** 句首为启禀/回禀类报告语或当面称呼（皇上/父皇/母后/爱卿/微臣…）时，前句旁白主语不可靠。 */
    public static boolean isAddressOrReportOpening(String segText) {
        if (isEmpty(segText)) return false;
        String t = segText.trim();
        while (!t.isEmpty() && "“\"「『".indexOf(t.charAt(0)) >= 0) t = t.substring(1).trim();
        if (t.isEmpty()) return false;
        for (String h : REPORT_HEADS) {
            if (t.startsWith(h)) return true;
        }
        // 不再在第一个逗号处截断——“这，皇上，微臣没试过…”的称呼在第二个分句里
        String lead = t.substring(0, Math.min(t.length(), 22));
        for (String title : ADDRESS_TITLES) {
            int ti = lead.indexOf(title);
            while (ti >= 0) {
                if (ti == 0) return true;
                char before = lead.charAt(ti - 1);
                if (!isHanChar(before) || "~～，,。！？!?：:、 ".indexOf(before) >= 0) return true;
                // “秦爱卿”“李将军”：姓+称谓在句首前 6 字内
                if (ti <= 6 && isHanChar(before)) {
                    char prev2 = ti >= 2 ? lead.charAt(ti - 2) : '，';
                    if (!isHanChar(prev2) || "~～，,。！？!?：:、 ".indexOf(prev2) >= 0) return true;
                }
                ti = lead.indexOf(title, ti + title.length());
            }
        }
        return false;
    }

    /** 简短恭敬应答（是/遵命/参见…），一般为听者回应而非旁白主语自语。 */
    public static boolean isDeferentialReply(String text) {
        if (text == null) return false;
        String t = text.replace('“', ' ').replace('”', ' ').replace('"', ' ')
                .replace('「', ' ').replace('」', ' ').replace('『', ' ').replace('』', ' ').trim();
        return !t.isEmpty() && t.length() <= 16 && DEFERENTIAL_REPLY_PATTERN.matcher(t).matches();
    }

    /** 前句结尾是否为“心想/暗道/默念…”等内心独白引导语（只看末尾 24 字）。 */
    public static boolean isInnerThoughtCue(String prevText) {
        if (prevText == null) return false;
        String t = prevText.trim();
        if (t.isEmpty()) return false;
        String tail = t.length() > 24 ? t.substring(t.length() - 24) : t;
        return THOUGHT_CUE.matcher(tail).matches();
    }

    /** 条件假设旁白（“要是李世民…”）不构成换人边界，下句通常还是上一位在说。 */
    public static boolean isHypotheticalNarration(String text) {
        if (isEmpty(text)) return false;
        String t = text.trim();
        while (!t.isEmpty() && "“\"「『".indexOf(t.charAt(0)) >= 0) t = t.substring(1).trim();
        for (String h : HYPOTHETICAL_HEADS) {
            if (t.startsWith(h)) return true;
        }
        return false;
    }

    /**
     * 连续短感叹/反问（“120丈高度！”“200多丈爆炸范围！”“比炼铁炉还高的温度？”）
     * 大多是同一个人连说，不能按双人交替一人一句翻。
     */
    public static boolean looksLikeSameSpeakerExclamationRun(String prevText, String curText) {
        String a = stripQuotesAndSpace(prevText);
        String b = stripQuotesAndSpace(curText);
        // 含句末标点总长至少 7（“120丈高度！”=7），排除“臣回家自尽！”这种 6 字短句
        if (a.length() < 7 || a.length() > 18 || b.length() < 7 || b.length() > 18) return false;
        if (a.indexOf('，') >= 0 || a.indexOf(',') >= 0 || b.indexOf('，') >= 0 || b.indexOf(',') >= 0) return false;
        if (!endsWithExclamation(a) || !endsWithExclamation(b)) return false;
        if (SHORT_REPLY_OPENING.matcher(b).find()) return false;
        return true;
    }

    private static String stripQuotesAndSpace(String s) {
        if (s == null) return "";
        return QUOTES_WHITESPACE.matcher(s).replaceAll("").trim();
    }

    private static boolean endsWithExclamation(String s) {
        for (int i = s.length() - 1; i >= 0; i--) {
            char c = s.charAt(i);
            if (c == '。' || c == '.' || c == '…') continue;
            return c == '！' || c == '!' || c == '？' || c == '?';
        }
        return false;
    }

    private static boolean isHanChar(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF);
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }
}
