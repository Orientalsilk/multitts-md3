package org.nobody.multitts.cloud.core;

import java.util.Locale;

/**
 * 音色 → 引擎/书分组路由的纯领域规则。
 *
 * <p>从 HostBridge 抽出的第一层边界：这里不依赖 Android、反射或宿主类，
 * 可在 JVM 上直接单测；HostBridge 只负责把宿主表数据喂给这些规则并执行副作用。</p>
 */
public final class VoiceRoutingPolicy {

    private VoiceRoutingPolicy() {
    }

    /** voiceId 是否属于给定引擎 code（兼容 cloud: 前缀与 :/_ 分隔）。 */
    public static boolean matchesEngineCode(String voiceId, String code) {
        if (voiceId == null || code == null) return false;
        String id = voiceId.trim();
        String c = code.trim();
        if (c.isEmpty()) return false;
        if (id.equals(c) || id.startsWith(c + "_") || id.startsWith(c + ":")) return true;
        if (id.startsWith("cloud:")) {
            String bare = id.substring("cloud:".length());
            return bare.equals(c) || bare.startsWith(c + "_");
        }
        return false;
    }

    /** 在一组宿主引擎 code 中找最匹配 voiceId 的一项；没有命中返回空串。 */
    public static String matchEngineCodeInList(String voiceId, java.util.List<String> engineCodes) {
        if (voiceId == null || engineCodes == null) return "";
        for (String code : engineCodes) {
            if (matchesEngineCode(voiceId, code)) return code;
        }
        return "";
    }

    /** 从 cloud:cloud_<code>_... 或 cloud_<code>_... 提取云端引擎 code；不是云端 id 时返回空串。 */
    public static String extractCloudEngineCode(String voiceId) {
        if (voiceId == null) return "";
        String id = voiceId.trim();
        if (id.startsWith("cloud:")) id = id.substring("cloud:".length());
        if (!id.startsWith("cloud_")) return "";
        int second = id.indexOf('_', "cloud_".length());
        if (second > "cloud_".length()) {
            String code = id.substring(0, second);
            if (code.length() > "cloud_".length()) return code;
        }
        return id;
    }

    /** 按常见音色 id 前缀快速推断引擎 code；无法推断时返回空串。 */
    public static String guessEngineCode(String voiceId) {
        if (voiceId == null) return "";
        String low = voiceId.trim().toLowerCase(Locale.ROOT);
        if (low.startsWith("xfpeiyin")) return "xfpeiyin";
        if (low.startsWith("volc") || low.contains("huoshan")) return "volc_translate";
        if (low.startsWith("bdotts")) return "bdotts";
        if (low.startsWith("bdetts")) return "bdetts";
        if (low.startsWith("microsoft") || low.startsWith("msctts")) return "microsoft";
        if (low.startsWith("xiaomi") || low.startsWith("xinghe")) return "xiaomi";
        if (low.startsWith("edgetts")) return "edgetts";
        if (low.startsWith("bytedance")) return "bytedance";
        if (low.startsWith("baidu")) return "baidu";
        return "";
    }

    /**
     * 宿主按书分组只对“真实角色”启用：
     * 非空、非已有《书名》前缀、非旁白/对话/默认等保留名。
     */
    public static boolean isGroupableRolePersonPair(String roleGroup, String personName) {
        if (roleGroup == null || personName == null) return false;
        String rg = roleGroup.trim();
        String pn = personName.trim();
        if (rg.isEmpty() || pn.isEmpty()) return false;
        if (rg.startsWith("《")) return false;
        return !("旁白".equals(pn) || "旁白音".equals(pn) || "对话".equals(pn) || "默认".equals(pn));
    }
}
