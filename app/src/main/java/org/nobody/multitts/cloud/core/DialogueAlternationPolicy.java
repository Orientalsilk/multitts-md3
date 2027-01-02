package org.nobody.multitts.cloud.core;

import java.util.regex.Pattern;

/**
 * 对话 A↔B 交替切换的弃权与角色名边界策略（纯 Java）。
 */
public final class DialogueAlternationPolicy {

    private static final Pattern SINGLE_CHAR_KIN_OR_TITLE = Pattern.compile("^[姐哥弟妹叔姨伯婶总董局厅部处科]$");

    private DialogueAlternationPolicy() {
    }

    public static boolean shouldAbstainAlternation(int sceneSpeakerCount, boolean hasHighConfidencePrev) {
        return shouldAbstainAlternation(sceneSpeakerCount, hasHighConfidencePrev, false);
    }

    public static boolean shouldAbstainAlternation(int sceneSpeakerCount, boolean hasHighConfidencePrev,
                                                   boolean bothCandidatesConfirmed) {
        return shouldAbstainAlternation(sceneSpeakerCount, hasHighConfidencePrev,
                bothCandidatesConfirmed, false);
    }

    public static boolean shouldAbstainAlternation(int sceneSpeakerCount, boolean hasHighConfidencePrev,
                                                   boolean bothCandidatesConfirmed,
                                                   boolean pairInterruptedByThird) {
        if (!hasHighConfidencePrev) return true;
        if (pairInterruptedByThird) return true;
        if (sceneSpeakerCount >= 6) return true;
        return sceneSpeakerCount >= 3 && !bothCandidatesConfirmed;
    }

    public static boolean isDisallowedSingleCharSuffixRole(String name) {
        return name == null || name.isEmpty()
                || (name.length() == 1 && SINGLE_CHAR_KIN_OR_TITLE.matcher(name).matches());
    }

    /**
     * fix155：通用对话发音人轮换。flagA=false 且游标有效时沿用当前槽位；
     * flagA=true 或游标失效时前进一格取模。
     */
    public static int resolveGenericDialoguePoolIndex(int curK, boolean advance, int poolLen) {
        if (poolLen <= 0) return -1;
        if (!advance && curK >= 0 && curK < poolLen) return curK;
        return (curK < 0 ? 0 : (curK + 1) % poolLen);
    }

    /** fix155：通用对话兜底诊断标签，避免把通用音色反查成角色名。 */
    public static String genericDialogueDiagLabel(int poolLen) {
        return poolLen > 1 ? "通用对话轮换" : "通用对话";
    }

    /**
     * fix128：中文小说常把双字名缩成“名 + 哥儿/兄弟/妹妹”来称呼，如李恪→“恪哥儿”。
     * 旧逻辑只认姓+称谓，会把“恪哥儿，丽质……”误判成李恪本人说的。
     */
    public static boolean isGivenNameVocative(String quoteText, String candidateRole) {
        if (quoteText == null || quoteText.isEmpty() || candidateRole == null || candidateRole.isEmpty()) return false;
        String role = BookNameCodec.stripBookPrefix(candidateRole);
        if (role.length() < 2) return false;
        String t = quoteText.trim();
        while (!t.isEmpty() && "“”\"「」『』".indexOf(t.charAt(0)) >= 0) t = t.substring(1).trim();
        if (t.isEmpty()) return false;
        char surname = role.charAt(0);
        String given = role.substring(1);
        if (given.length() == 1) {
            if (t.length() >= 3 && t.charAt(0) == given.charAt(0)) {
                String rest = t.substring(1);
                String[] suffixes = {"哥儿", "姐儿", "兄弟", "妹子", "弟弟", "妹妹", "哥哥", "姐姐", "儿", "弟", "妹", "哥", "姐", "兄", "郎君", "公子", "姑娘", "少爷", "小姐", "大人", "将军", "殿下", "王爷"};
                for (String suf : suffixes) {
                    if (rest.startsWith(suf)) {
                        String after = rest.substring(suf.length());
                        if (after.isEmpty() || "，。？！、：；,.?!:; ".indexOf(after.charAt(0)) >= 0
                                || "呀啊呢吧您你咱这那请别快帮看听说来走坐既若虽因可要就还又怎何谁哪".indexOf(after.charAt(0)) >= 0) return true;
                    }
                }
            }
        } else if (t.length() > given.length() && t.startsWith(given)) {
            String after = t.substring(given.length());
            if (after.isEmpty() || "，。？！、：；,.?!:; ".indexOf(after.charAt(0)) >= 0) return true;
        }
        return false;
    }
}
