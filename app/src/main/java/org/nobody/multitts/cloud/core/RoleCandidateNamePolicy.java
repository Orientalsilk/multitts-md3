package org.nobody.multitts.cloud.core;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 书本角色扫描时的候选名清洗策略（纯 Java）。
 */
public final class RoleCandidateNamePolicy {

    private static final Set<String> STOP_WORDS = new HashSet<>(Arrays.asList(
            "众人", "大家", "他们", "她们", "我们", "你们", "自己", "对方", "两人", "三人", "几人",
            "有人", "无人", "旁人", "众人", "此时", "此刻", "忽然", "突然", "连忙", "赶紧", "立刻",
            "马上", "随即", "随后", "然后", "接着", "但是", "可是", "不过", "只是", "虽然", "如果",
            "因为", "所以", "听到", "听见", "看到", "看见", "觉得", "感觉", "想到", "想起", "知道",
            "明白", "发现", "好像", "似乎", "应该", "可能", "一定", "绝对", "真的", "果然", "原来",
            "其实", "甚至", "而且", "于是", "因此", "这个", "那个", "这样", "那样", "这里", "那里",
            "什么", "怎么", "为什么", "如何", "哪里", "多少", "时候", "现在", "以前", "以后", "今天",
            "明天", "昨天", "一边", "一面", "心里", "心中", "暗暗", "默默", "微微", "轻轻", "淡淡",
            "冷冷", "缓缓", "渐渐", "慢慢", "突然间", "一会儿", "两个人", "一个人", "说话", "开口",
            "脸色", "神色", "眼神", "目光", "眉头", "嘴角", "声音", "语气", "态度", "表情", "身影",
            "房间", "屋里", "屋外", "门口", "外面", "里面", "前面", "后面", "上面", "下面", "手里",
            "身上", "脸上", "眼中", "耳边", "心头", "不禁", "不由", "无奈", "疑惑", "惊讶", "震惊",
            "开心", "高兴", "愤怒", "生气", "害怕", "担心", "紧张", "失望", "满意", "点头", "摇头",
            "叹气", "微笑", "冷笑", "苦笑", "大笑", "轻笑", "笑道", "说道", "问道", "答道", "喊道"
    ));

    private RoleCandidateNamePolicy() {
    }

    public static String cleanCandidateName(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        // 去掉常见动词/助词前缀，如 "听到秦寿" -> "秦寿"
        String[] stripPrefixes = {"听到", "听见", "看到", "看见", "却是", "只是", "正是", "对着", "朝向", "看着", "望着", "听着", "跟着", "向着"};
        for (String p : stripPrefixes) {
            if (s.startsWith(p) && s.length() - p.length() >= 2) {
                s = s.substring(p.length());
            }
        }
        while (s.length() > 2 && (s.startsWith("对") || s.startsWith("向") || s.startsWith("让") || s.startsWith("被") || s.startsWith("把") || s.startsWith("和") || s.startsWith("与") || s.startsWith("见") || s.startsWith("听") || s.startsWith("看"))) {
            s = s.substring(1);
        }
        while (s.length() > 2 && (s.endsWith("却") || s.endsWith("也") || s.endsWith("便") || s.endsWith("就") || s.endsWith("还") || s.endsWith("又") || s.endsWith("已") || s.endsWith("正") || s.endsWith("微") || s.endsWith("轻") || s.endsWith("低") || s.endsWith("冷") || s.endsWith("忽"))) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.length() < 2 || s.length() > 4) return null;
        if (STOP_WORDS.contains(s)) return null;
        if (s.contains("的") || s.contains("了") || s.contains("着") || s.contains("过") || s.contains("不") || s.contains("是") || s.contains("在")) {
            return null;
        }
        return s;
    }
}
