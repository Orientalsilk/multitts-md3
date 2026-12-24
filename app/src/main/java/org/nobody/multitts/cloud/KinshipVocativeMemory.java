package org.nobody.multitts.cloud;

import java.util.concurrent.ConcurrentHashMap;

/**
 * fix145 从 DialogueContextTracker 拆出的第一块高内聚状态：亲属称谓记忆。
 *
 * 职责只做一件事：记住“谁会这样称呼”（如李丽质自报后记住“父皇→李丽质”），
 * 供短句“啊！父皇你…”回指。语音解析仍由 tracker 负责，避免这里依赖 Android Context。
 */
final class KinshipVocativeMemory {

    private static final String[] TERMS = {
            "父皇", "母后", "父王", "母妃", "太后", "皇兄", "皇姐", "皇弟", "皇妹",
            "阿玛", "额娘", "父汗", "母汗", "儿臣", "臣女", "皇儿"
    };

    private static final ConcurrentHashMap<String, String> TERM_ROLE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> TERM_VOICE = new ConcurrentHashMap<>();

    private KinshipVocativeMemory() {}

    static void note(String quoteText, String role, String voice) {
        if (isEmpty(quoteText) || isEmpty(role) || isEmpty(voice)) return;
        String r = DialogueContextTracker.stripBookPrefix(role);
        if (isEmpty(r) || r.length() < 2) return;
        for (String term : TERMS) {
            if (quoteText.contains(term)) {
                TERM_ROLE.put(term, r);
                TERM_VOICE.put(term, voice);
            }
        }
    }

    /** 返回台词里可回指的亲属称呼对应的角色；普通提及、长者自称句返回 null。 */
    static String roleFor(String quoteText) {
        if (isEmpty(quoteText)) return null;
        // “父皇，朕…”这类明显是皇帝本人在说，不能回指成皇子/公主
        if (quoteText.contains("朕") || quoteText.contains("寡人")
                || quoteText.contains("本王") || quoteText.contains("本宫")) {
            return null;
        }
        String term = findVocativeTerm(quoteText);
        if (isEmpty(term)) return null;
        String role = TERM_ROLE.get(term);
        return isEmpty(role) ? null : role;
    }

    /** 记住的对应音色；没有则返回 null，由调用方走角色映射/缓存。 */
    static String voiceFor(String quoteText) {
        if (isEmpty(quoteText)) return null;
        String term = findVocativeTerm(quoteText);
        return isEmpty(term) ? null : TERM_VOICE.get(term);
    }

    static void clear() {
        TERM_ROLE.clear();
        TERM_VOICE.clear();
    }

    /** 提取句首附近的亲属呼语；要求后面紧接标点或第二人称/语气词，避免把“父皇驾崩”当呼唤。 */
    private static String findVocativeTerm(String quoteText) {
        String t = quoteText.trim();
        while (!t.isEmpty() && (t.charAt(0) == '“' || t.charAt(0) == '"' || t.charAt(0) == '「' || t.charAt(0) == '『')) {
            t = t.substring(1).trim();
        }
        for (String term : TERMS) {
            int idx = t.indexOf(term);
            if (idx < 0 || idx > 18) continue;
            int end = idx + term.length();
            if (end >= t.length()) return term;
            char next = t.charAt(end);
            if ("，,。！？!?…；;：:、~～ 　".indexOf(next) >= 0) return term;
            if ("你您我啊呀呢吧且可不快别要请".indexOf(next) >= 0) return term;
            // “父皇母后”连呼
            if (next == '母' || next == '父') return term;
        }
        return null;
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }
}