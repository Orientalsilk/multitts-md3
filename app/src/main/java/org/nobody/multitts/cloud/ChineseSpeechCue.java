package org.nobody.multitts.cloud;

import java.util.ArrayList;
import java.util.List;

/**
 * 中文「说话」标记的唯一词表来源。
 *
 * <p>以前 {@code BackgroundRoleAnalyzer.SPEECH_VERBS} 和 {@code DialogueAttributor.CUES} 各维护一份，
 * 网文里每冒出一个"嗤笑道""接口道"就要在两处各补一次，越补越长还容易漏。
 * 现在统一放这里：归属器拿数组，取名字的正则由数组拼出来，只改一处。
 *
 * <p>顺序规则：长词在前（"低声道" 必须排在 "道" 之前），否则单字会把前面的副词吃掉。
 */
public final class ChineseSpeechCue {

    /** 完整说话标记，长词在前。归属候选名时也用它。 */
    public static final String[] CUES = {
            // 副词 + 道/说（网文高频，长词必须在前）
            "淡淡道", "冷冷道", "冷笑道", "嗤笑道", "讥笑道", "冷哼道", "沉声道", "低声道", "轻声道",
            "柔声道", "缓声道", "正色道", "接口道", "插嘴道", "嘟囔道", "嘀咕道", "喃喃道", "自语道",
            "失声道", "惊道", "喜道", "忙道", "附和道", "嗔怪道", "娇嗔道", "笑骂道", "干笑道",
            "赔笑道", "陪笑道", "颔首道", "摇头道", "点头道", "撇嘴道", "咧嘴道", "怒喝道",
            "咆哮道", "嚷道", "吼道", "大声道", "冷笑道", "苦笑道", "笑着道",
            // 副词 + 说
            "轻声说", "小声说", "笑着说", "淡淡道来",
            // 副词 + 其他动词
            "回答说", "反问道", "接着道", "又说", "再说",
            // 声音类（只用于对白判定，不用于抓名字）
            "的声音传来", "声音响起", "出声道", "喊了一声", "叫了一声",
            // 常见双字/单字收尾
            "说道", "问道", "笑道", "答道", "回道", "应道", "喊道", "叫道", "喝道", "叹道",
            "怒道", "骂道", "哭道", "乐道", "哼道", "沉声", "低声", "轻声", "冷声",
            "传来", "响起", "出声", "补充", "开口", "回答", "反问", "回答",
            "道", "说", "问", "答", "喊", "叫", "嚷", "吼", "叹", "喝"
    };

    /**
     * 抓名字时用的收尾词：只保留"XX道/XX说"这一族，
     * "传来/响起"这类不含主语动作的不能进，否则会把上一句的物件当人名。
     */
    private static final String[] NAME_CUE_TAILS = {
            "淡淡道", "冷冷道", "冷笑道", "嗤笑道", "讥笑道", "冷哼道", "沉声道", "低声道", "轻声道",
            "柔声道", "缓声道", "正色道", "接口道", "插嘴道", "嘟囔道", "嘀咕道", "喃喃道", "自语道",
            "失声道", "惊道", "喜道", "忙道", "附和道", "嗔怪道", "娇嗔道", "笑骂道", "干笑道",
            "赔笑道", "陪笑道", "颔首道", "摇头道", "点头道", "撇嘴道", "咧嘴道", "怒喝道",
            "咆哮道", "嚷道", "吼道", "大声道", "苦笑道", "笑着道", "轻声说", "小声说", "笑着说",
            "回答说", "反问道", "接着道", "又说", "再说",
            "说道", "问道", "笑道", "答道", "回道", "应道", "喊道", "叫道", "喝道", "叹道",
            "怒道", "骂道", "哭道", "乐道", "哼道",
            "道", "说", "问", "喊", "叫", "叹", "喝"
    };

    /** 身份称谓：不是具体人名，但确实在说话，应该进"匿名称谓池"而不是黑名单。 */
    private static final String[] ANONYMOUS_TITLES = {
            "师兄", "师姐", "师弟", "师妹", "师父", "师尊", "师叔", "师伯", "师祖", "师娘",
            "长老", "掌门", "宗主", "堂主", "帮主", "殿下", "娘娘", "陛下", "王爷",
            "父皇", "母后", "皇兄", "皇姐", "掌柜", "小二", "伙计", "大夫", "郎中"
    };

    private ChineseSpeechCue() {
    }

    /** 拼成正则里的 alternation，已按长度降序，避免单字抢先。 */
    public static String nameCueRegex() {
        List<String> sorted = new ArrayList<>();
        for (String s : NAME_CUE_TAILS) sorted.add(s);
        sorted.sort((a, b) -> b.length() - a.length());
        StringBuilder sb = new StringBuilder();
        for (String s : sorted) {
            if (sb.length() > 0) sb.append('|');
            sb.append(java.util.regex.Pattern.quote(s));
        }
        return sb.toString();
    }

    public static boolean isAnonymousTitle(String name) {
        if (name == null) return false;
        String n = name.trim();
        for (String t : ANONYMOUS_TITLES) {
            if (t.equals(n)) return true;
        }
        return false;
    }
}
