package org.nobody.multitts.cloud.core;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 合成管线中的纯身份/文本规则：引擎与音色身份比较、相邻段拼接、
 * 不可朗读文本判定、短句缓存提示屏蔽、小米离线直通音色识别。
 */
public final class PipelineIdentityPolicy {

    private static final Pattern NON_SPEAKABLE_CHARS = Pattern.compile("[\\s\\p{P}\\p{S}]");

    private PipelineIdentityPolicy() {
    }

    public static boolean sameEngineFamily(String codeA, String nameA, String codeB, String nameB) {
        String ac = codeA != null ? codeA.trim().toLowerCase(Locale.US) : "";
        String bc = codeB != null ? codeB.trim().toLowerCase(Locale.US) : "";
        if (!ac.isEmpty() && ac.equals(bc)) return true;
        String an = nameA != null ? nameA.trim().toLowerCase(Locale.US) : "";
        String bn = nameB != null ? nameB.trim().toLowerCase(Locale.US) : "";
        return !an.isEmpty() && an.equals(bn);
    }

    public static boolean sameSpeakerIdentity(String idA, String nameA, String groupA,
                                              String idB, String nameB, String groupB) {
        if (idA != null && !idA.isEmpty() && idB != null && !idB.isEmpty()) {
            return idA.equals(idB);
        }
        return strEq(nameA, nameB) && strEq(groupA, groupB);
    }

    public static boolean sameEngineIdentity(String codeA, String nameA, String typeA,
                                             String codeB, String nameB, String typeB) {
        if (codeA != null && !codeA.isEmpty() && codeB != null && !codeB.isEmpty()) {
            return codeA.equals(codeB);
        }
        return strEq(nameA, nameB) && strEq(typeA, typeB);
    }

    private static boolean strEq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    public static String joinMergedSegmentText(String prevText, String curText) {
        String a = prevText != null ? prevText : "";
        String b = curText != null ? curText : "";
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        char last = a.charAt(a.length() - 1);
        char first = b.charAt(0);
        // Segment boundaries are implementation details, not punctuation boundaries.
        // Preserve source text exactly for CJK and never invent a comma between clauses.
        // Add a separator only for adjacent ASCII word characters, where concatenation
        // would otherwise change two independently supplied English tokens.
        if (!Character.isWhitespace(last) && !Character.isWhitespace(first)
                && last <= 0x7F && first <= 0x7F
                && (Character.isLetterOrDigit(last) || last == '_')
                && (Character.isLetterOrDigit(first) || first == '_')) {
            return a + " " + b;
        }
        return a + b;
    }

    public static boolean isBlankSpeakText(String text) {
        return text == null || NON_SPEAKABLE_CHARS.matcher(text).replaceAll("").isEmpty();
    }

    public static boolean isGenericRoleLabel(String label) {
        return label == null || label.isEmpty() || "对话".equals(label) || "旁白".equals(label);
    }

    /** 音色增益持久化键：各段带长度前缀，避免 id/name 中的分隔符导致键碰撞。 */
    public static String buildSpeakerGainKey(String engineType, String engineCode,
                                             boolean hasSpeaker, String speakerId, String speakerCode,
                                             String speakerName, int speakerType, String speakerGroup) {
        StringBuilder key = new StringBuilder(96);
        appendGainKeyPart(key, engineType != null ? engineType : "");
        appendGainKeyPart(key, engineCode != null ? engineCode : "");
        if (hasSpeaker) {
            String id = speakerId != null && !speakerId.isEmpty() ? speakerId
                    : (speakerCode != null && !speakerCode.isEmpty() ? speakerCode : speakerName);
            appendGainKeyPart(key, id);
            appendGainKeyPart(key, String.valueOf(speakerType));
            appendGainKeyPart(key, speakerGroup);
        } else {
            appendGainKeyPart(key, "default");
        }
        return key.toString();
    }

    private static void appendGainKeyPart(StringBuilder target, String value) {
        String safe = value != null ? value : "";
        target.append(safe.length()).append(':').append(safe).append('|');
    }

    /**
     * fix105：四家宿主内置离线直通引擎分类（微软离线/字节/小米/百度离线）。
     * 云端/直连内置引擎和带 HTTP/WS URL 的在线引擎由调用方先排除。
     */
    public static boolean isHostBridgeOfflineCandidate(String codeRaw, String nameRaw, String groupRaw,
                                                       String speakerIdRaw, boolean hasSpeaker, int speakerType,
                                                       String urlRaw) {
        String code = codeRaw != null ? codeRaw.trim().toLowerCase(Locale.US) : "";
        String name = nameRaw != null ? nameRaw.trim().toLowerCase(Locale.US) : "";
        String grp = groupRaw != null ? groupRaw.trim().toLowerCase(Locale.US) : "";
        String id = speakerIdRaw != null ? speakerIdRaw.trim().toLowerCase(Locale.US) : "";
        String url = urlRaw != null ? urlRaw.toLowerCase(Locale.US) : "";
        // 带 HTTP/WS URL 的是在线 JS 引擎，不属于离线直通
        if (url.contains("http://") || url.contains("https://") || url.contains("ws://") || url.contains("wss://")) {
            return false;
        }
        // 百度离线
        if (code.contains("bdetts") || name.contains("bdetts") || grp.contains("bdetts") || id.startsWith("bdetts_")) {
            return true;
        }
        // 字节跳动（宿主 type==0 的内置离线音色）
        if (hasSpeaker && speakerType == 0
                && (code.contains("bytedance") || grp.contains("bytedance") || id.startsWith("bytedance_"))) {
            return true;
        }
        // 小米语音
        if (code.contains("xiaomi") || code.contains("xinghe")
                || name.contains("小米") || name.contains("星河")
                || grp.contains("xiaomi") || grp.contains("小米") || grp.contains("星河")
                || id.startsWith("xiaomi_") || id.startsWith("xinghe_")) {
            return true;
        }
        // 微软离线（MS）
        if (code.equals("ms") || code.contains("microsoft")
                || name.equals("ms") || name.contains("微软")
                || grp.equals("ms") || grp.contains("微软")
                || id.startsWith("microsoft_")) {
            return true;
        }
        return false;
    }

    /** 离线内置引擎判定（含 local/sherpa/vits/espeak/ekho；微软离线排除显式 HTTP URL）。 */
    public static boolean isOfflineBuiltInCandidate(String codeRaw, String nameRaw, String groupRaw,
                                                    String speakerIdRaw, boolean hasSpeaker, int speakerType,
                                                    String urlRaw) {
        String code = codeRaw != null ? codeRaw.toLowerCase(Locale.US) : "";
        String name = nameRaw != null ? nameRaw.toLowerCase(Locale.US) : "";
        String grp = groupRaw != null ? groupRaw.toLowerCase(Locale.US) : "";
        String id = speakerIdRaw != null ? speakerIdRaw.toLowerCase(Locale.US) : "";
        String url = urlRaw != null ? urlRaw.toLowerCase(Locale.US) : "";
        if (code.contains("bdetts") || name.contains("bdetts") || grp.contains("bdetts") || id.startsWith("bdetts_")) {
            return true;
        }
        if (hasSpeaker && speakerType == 0
                && (code.contains("bytedance") || grp.contains("bytedance") || id.startsWith("bytedance_"))) {
            return true;
        }
        if (code.contains("xiaomi") || code.contains("xinghe")
                || name.contains("小米") || name.contains("星河")
                || grp.contains("xiaomi") || grp.contains("小米") || grp.contains("星河")
                || id.startsWith("xiaomi_") || id.startsWith("xinghe_")) {
            return true;
        }
        if ((code.equals("ms") || code.contains("microsoft")
                || name.equals("ms") || name.contains("微软")
                || grp.equals("ms") || grp.contains("微软")
                || id.startsWith("microsoft_"))
                && !url.contains("http://") && !url.contains("https://")) {
            return true;
        }
        if (code.contains("local") || code.contains("sherpa") || code.contains("vits")
                || code.contains("espeak") || code.contains("ekho")) {
            return true;
        }
        return false;
    }

    /** 旧版短句 filler 缓存优化只适用于非从属模式；从属模式必须保留情绪/表演差异。 */
    public static boolean shouldBlankShortCacheHints(boolean slave, String text) {
        return !slave && text != null && text.trim().length() <= 6;
    }

    /** fix107：小米语音（星河）离线直通音色的起播防咔哒判定（只对这家做首段淡入，其他引擎不动）。 */
    public static boolean isXiaomiVoiceSpeaker(String group, String id, String name) {
        String grp = group != null ? group.trim().toLowerCase(Locale.US) : "";
        String vid = id != null ? id.trim().toLowerCase(Locale.US) : "";
        String vname = name != null ? name.trim().toLowerCase(Locale.US) : "";
        return grp.contains("xiaomi") || grp.contains("小米") || grp.contains("星河")
                || vid.startsWith("xiaomi_") || vid.startsWith("xinghe_")
                || vname.contains("小米") || vname.contains("星河");
    }
}
