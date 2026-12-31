package org.nobody.multitts.cloud;

import java.util.regex.Pattern;

/**
 * fix145：从 DialogueContextTracker 拆出的纯文本句形规则。
 * 不持有会话状态、不依赖 Android，方便单独回归和继续替换成更强的模型特征。
 */
final class DialogueTurnRules {

    private static final Pattern SHORT_REPLY_OPENING =
            Pattern.compile("^(?:是|好|嗯|啊|行|遵命|明白|知道了|对)[，,！!。？！? ]");
    private static final Pattern QUOTES_WHITESPACE =
            Pattern.compile("[“”\"「」『』\\s]");

    private static final String[] HYPOTHETICAL_HEADS =
            {"要是", "如果", "若是", "假如", "假设", "万一", "一旦"};

    private static final String[] REPORT_HEADS = {"启禀", "回禀", "启奏", "禀报", "禀告"};

    private static final String[] ADDRESS_TITLES = {
            "皇上", "皇帝", "陛下", "父皇", "母后", "皇后", "娘娘", "殿下",
            "太后", "贵妃", "爱卿", "将军", "大人", "公子", "小姐", "夫人", "老爷", "少爷"
    };

    private DialogueTurnRules() {}

    /** 句首为启禀/回禀类报告语或当面称呼（皇上/父皇/母后/爱卿/微臣…）时，前句旁白主语不可靠。 */
    static boolean isAddressOrReportOpening(String segText) {
        if (isEmpty(segText)) return false;
        String t = segText.trim();
        while (!t.isEmpty() && "“\"「『".indexOf(t.charAt(0)) >= 0) t = t.substring(1).trim();
        if (t.isEmpty()) return false;
        for (String h : REPORT_HEADS) {
            if (t.startsWith(h)) return true;
        }
        // fix143：不再在第一个逗号处截断——“这，皇上，微臣没试过…”的称呼在第二个分句里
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

    /** 条件假设旁白（“要是李世民…”）不构成换人边界，下句通常还是上一位在说。 */
    static boolean isHypotheticalNarration(String text) {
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
    static boolean looksLikeSameSpeakerExclamationRun(String prevText, String curText) {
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