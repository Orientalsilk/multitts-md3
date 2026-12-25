package org.nobody.multitts.cloud;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * fix149：自称身份/别名的纯文本解析。
 *
 * <p>只处理“我是/我乃/在下/本人 + 身份”这种强自称结构，输出候选身份词；
 * 具体映射到哪本书的哪个角色由调用方查别名表、角色库和场景记忆。
 * 不在这里猜角色，也不依赖 Android。
 */
final class SelfIdentityResolver {

    private SelfIdentityResolver() {
    }

    private static final String[] TITLE_SUFFIXES = {
            "村长", "乡长", "镇长", "县长", "市长", "省长", "族长", "帮主", "门主", "堂主",
            "寨主", "宗主", "掌门", "掌柜", "将军", "都督", "刺史", "太守", "县令", "里正",
            "亭长", "保长", "甲长", "大人", "老爷", "先生", "公子", "小姐", "姑娘", "夫人",
            "王妃", "皇后", "皇帝", "太子", "公主", "郡主", "师父", "师傅", "师兄", "师姐",
            "师弟", "师妹", "长老", "舵主", "统领", "校尉", "都尉", "郎中", "员外", "员外郎"
    };

    private static final String[] REJECT_PREFIXES = {
            "你", "您", "他", "她", "它", "我", "咱", "俺", "这", "那", "哪", "谁", "啥",
            "什么", "怎么", "为什么", "不", "没", "别", "就", "还", "也", "都", "很", "太",
            "最", "更", "能", "会", "敢", "肯", "愿", "要", "想", "说", "来", "去", "做",
            "干", "看", "听", "知道", "觉得", "认为", "赞成", "同意", "反对", "佩服", "找",
            "请", "给", "跟", "和", "被", "把", "让", "从", "到", "在", "有", "无", "真",
            "假", "好", "坏", "开", "关", "吃", "喝", "玩", "打", "骂", "问", "答", "回"
    };

    private static final String[] REJECT_CONTAINS = {
            "是不是", "不是", "什么", "怎么", "为什么", "真的", "假的", "一个", "这个", "那个"
    };

    private static final java.util.regex.Pattern SELF_INTRO = java.util.regex.Pattern.compile(
            "(?:我(?:就|便|正|可|本)?(?:是|乃)|我本名|我名叫|我叫|"
                    + "俺(?:就|便|是|乃)?|咱(?:就|便|是|乃)?|"
                    + "本人(?:是|乃|便是|就是)?|在下(?:是|乃|便是|就是)?|吾乃|吾是)"
                    + "([\\u4e00-\\u9fa5]{2,12})"
    );

    private static final java.util.regex.Pattern LOCALITY_PREFIX = java.util.regex.Pattern.compile(
            "^[\\u4e00-\\u9fa5]{2,6}?(?:省|市|县|乡|镇|村|州|府|郡|城)([\\u4e00-\\u9fa5]{2,6})$"
    );

    private static final java.util.regex.Pattern VILLAGE_CHIEF_VARIANT = java.util.regex.Pattern.compile(
            "([村镇乡县市省州府郡])掌"
    );

    /** 古白话自称「某」：秦某/张某/李某，只提取姓，是否唯一角色由调用方结合当前场景判定。 */
    private static final java.util.regex.Pattern SURNAME_SELF_REFERENCE = java.util.regex.Pattern.compile(
            "([\\u4e00-\\u9fa5])某"
    );
    /** 「某」后接这些字通常是泛指（某地/某人/某事），不是自称。 */
    private static final String SURNAME_REFERENCE_BLOCK_NEXT = "某地人氏物事处时国城村东西南北";

    /**
     * 提取“我是/我乃/在下/本人…”后的身份候选词。
     * 例：{@code 大家好，我是长乐乡村掌！ -> ["长乐乡村掌"]}。
     */
    static List<String> extractIdentityCandidates(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        String text = raw.replace('“', ' ').replace('”', ' ')
                .replace('"', ' ').replace('「', ' ').replace('」', ' ')
                .replace('『', ' ').replace('』', ' ');
        java.util.regex.Matcher m = SELF_INTRO.matcher(text);
        while (m.find()) {
            String cand = cleanCandidate(m.group(1));
            if (isPlausibleIdentity(cand) && !out.contains(cand)) out.add(cand);
        }
        return out;
    }

    /**
     * 提取对话里「姓+某」的自称候选姓（如“秦某感谢诸位”→“秦”）。
     * 只处理有前边界、且“某”后不是泛指名词的片段；排除“某某”和“赵秦某”这类复合。
     */
    static List<String> extractSurnameSelfReferences(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null || raw.trim().isEmpty()) return new ArrayList<>();
        String text = raw.replace('“', ' ').replace('”', ' ')
                .replace('"', ' ').replace('「', ' ').replace('」', ' ')
                .replace('『', ' ').replace('』', ' ');
        java.util.regex.Matcher m = SURNAME_SELF_REFERENCE.matcher(text);
        while (m.find()) {
            int surnamePos = m.start(1);
            char surname = m.group(1).charAt(0);
            if (surname == '某') continue;
            if (surnamePos > 0) {
                char prev = text.charAt(surnamePos - 1);
                if (isHanChar(prev) && "我俺咱".indexOf(prev) < 0) continue;
            }
            int after = m.end();
            if (after < text.length() && SURNAME_REFERENCE_BLOCK_NEXT.indexOf(text.charAt(after)) >= 0) continue;
            out.add(String.valueOf(surname));
        }
        return new ArrayList<>(out);
    }

    private static boolean isHanChar(char c) {
        return c >= '\u4e00' && c <= '\u9fa5';
    }

    /**
     * 把一个身份词展开成可查别名表的键：
     * 原词、异体字归一后的词、去掉地名前缀后的词、两者组合。
     * 例：长乐乡村掌 -> [长乐乡村掌, 长乐乡村长, 村掌, 村长]。
     */
    static List<String> candidateKeys(String identity) {
        Set<String> out = new LinkedHashSet<>();
        if (identity == null) return new ArrayList<>();
        String raw = cleanCandidate(identity);
        if (raw.isEmpty()) return new ArrayList<>();
        addKey(out, raw);
        addKey(out, normalizeVariants(raw));
        addKey(out, toZhangVariant(raw));
        addKey(out, stripLocality(raw));
        addKey(out, normalizeVariants(stripLocality(raw)));
        addKey(out, toZhangVariant(normalizeVariants(stripLocality(raw))));
        addKey(out, stripLocality(normalizeVariants(raw)));
        addKey(out, normalizeVariants(stripLocality(normalizeVariants(raw))));
        addKey(out, toZhangVariant(stripLocality(normalizeVariants(raw))));
        return new ArrayList<>(out);
    }

    /** 同一称谓的常见异体/同义写法：村掌=村长，乡掌=乡长，師傅=师父等。 */
    static String normalizeVariants(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replace('長', '长').replace('師', '师');
        s = VILLAGE_CHIEF_VARIANT.matcher(s).replaceAll("$1长");
        s = s.replace("师傅", "师父").replace("师付", "师父");
        return s;
    }

    /** 去掉“长乐乡/长安城/某县”等前缀，只保留后面的身份/称谓。 */
    static String stripLocality(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        java.util.regex.Matcher m = LOCALITY_PREFIX.matcher(s);
        if (m.matches()) return m.group(1);
        return "";
    }

    /**
     * 从别名（如“神奇村长”）提取可作呼语的称谓尾（“村长”“村掌”）。
     * 只返回已知称谓后缀，避免把普通别名截成两字乱匹配。
     */
    static List<String> titleSuffixVariants(String alias) {
        Set<String> out = new LinkedHashSet<>();
        if (alias == null) return new ArrayList<>();
        String s = alias.trim();
        if (s.length() < 2) return new ArrayList<>();
        for (String title : TITLE_SUFFIXES) {
            if (title.length() < s.length() && s.endsWith(title)) {
                addKey(out, title);
                addKey(out, normalizeVariants(title));
                addKey(out, toZhangVariant(normalizeVariants(title)));
            }
        }
        return new ArrayList<>(out);
    }

    private static String toZhangVariant(String raw) {
        if (raw == null) return "";
        return raw.trim().replaceFirst("([村镇乡县市省州府郡])长$", "$1掌");
    }

    private static String cleanCandidate(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        String[] tails = {"是也", "啊", "呀", "呢", "吧", "嘛", "哦", "了"};
        for (String tail : tails) {
            if (s.endsWith(tail) && s.length() > tail.length() + 1) {
                s = s.substring(0, s.length() - tail.length());
                break;
            }
        }
        int cut = s.indexOf("也是");
        if (cut > 1) s = s.substring(0, cut);
        cut = s.indexOf("乃是");
        if (cut > 1) s = s.substring(0, cut);
        return s.trim();
    }

    private static boolean isPlausibleIdentity(String cand) {
        if (cand == null) return false;
        String s = cand.trim();
        if (s.length() < 2 || s.length() > 10) return false;
        for (String p : REJECT_PREFIXES) {
            if (s.startsWith(p)) return false;
        }
        for (String p : REJECT_CONTAINS) {
            if (s.contains(p)) return false;
        }
        return true;
    }

    private static void addKey(Set<String> out, String key) {
        if (key == null) return;
        String k = key.trim();
        if (k.length() >= 2 && !out.contains(k)) out.add(k);
    }
}