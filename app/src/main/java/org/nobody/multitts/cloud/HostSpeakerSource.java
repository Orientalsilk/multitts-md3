package org.nobody.multitts.cloud;

/**
 * fix147：给宿主写入 S6.c 的显式说话人（f 角色标签 / e 音色）标注来源。
 *
 * <p>宿主在调用 tryHandleSegments 之前可能把三类东西写进 f/e：
 * <ul>
 *   <li>语种标签 {@code lang:xx}（不是角色）；</li>
 *   <li>角色管理/正则规则匹配出的宿主用户规则（应优先保留）；</li>
 *   <li>Ner 识别或前探后填写入的角色（只是候选，不能和用户规则同等权威）。</li>
 * </ul>
 *
 * <p>本类只做纯分类，不读宿主、不改字段；接入方根据 Source 决定保留、降级或覆盖。
 */
public final class HostSpeakerSource {

    private HostSpeakerSource() {
    }

    public enum Source {
        /** f/e 都为空，宿主没有给显式说话人。 */
        NONE,
        /** f 是 lang:xx 语种标签；即使 e 非空也不能当角色。 */
        LANGUAGE_TAG,
        /** 命中当前启用的宿主角色规则，且规则带有明确音色。 */
        HOST_RULE,
        /** 非空 f/e，但不是语种标签，也没有命中当前宿主规则：通常是宿主 Ner/回填。 */
        HOST_NER,
        /** 只有无法解释的字段组合，保留来源未知。 */
        UNKNOWN
    }

    /**
     * @param roleTag       宿主 S6.c.f（角色标签，可能为 null/空）
     * @param speakerId     宿主 S6.c.e（音色 id，可能为 null/空）
     * @param matchesHostRule 当前宿主规则表是否命中该 roleTag，并给出非空 speakerId
     */
    public static Source classify(String roleTag, String speakerId, boolean matchesHostRule) {
        String role = roleTag == null ? "" : roleTag.trim();
        String voice = speakerId == null ? "" : speakerId.trim();
        if (HostNlpBridge.isLanguageTag(role)) return Source.LANGUAGE_TAG;
        if (role.isEmpty() && voice.isEmpty()) return Source.NONE;
        if (matchesHostRule && !role.isEmpty() && !voice.isEmpty()) return Source.HOST_RULE;
        if (!role.isEmpty() || !voice.isEmpty()) return Source.HOST_NER;
        return Source.UNKNOWN;
    }

    /** 该来源是否算“用户明确规则”，可在没有更强本地证据时直接保留。 */
    public static boolean isUserRule(Source source) {
        return source == Source.HOST_RULE;
    }

    /** 该来源是否只是可被更强证据覆盖的候选（宿主 Ner/回填）。 */
    public static boolean isCandidateOnly(Source source) {
        return source == Source.HOST_NER || source == Source.UNKNOWN;
    }

    /** 该来源是否应完全忽略，不参与角色/音色判断。 */
    public static boolean isIgnored(Source source) {
        return source == Source.NONE || source == Source.LANGUAGE_TAG;
    }
}