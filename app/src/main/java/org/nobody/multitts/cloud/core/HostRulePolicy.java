package org.nobody.multitts.cloud.core;

/**
 * 宿主角色规则 → 内核 {@link RoleRuleStore.Rule} 的纯映射规则。
 *
 * <p>只处理字段归一化与有效性判断，不触碰反射、数据库或宿主类；
 * HostBridge 负责读取宿主对象字段并调用这里。</p>
 */
public final class HostRulePolicy {

    public static final String DEFAULT_VOICE = "HOST_MANUAL";

    private HostRulePolicy() {
    }

    public static RoleRuleStore.Rule create(
            String name,
            String voice,
            String regex,
            boolean isAbstract,
            boolean active) {
        String n = name == null ? "" : name;
        String r = regex == null ? "" : regex;
        if (n.trim().isEmpty() && r.trim().isEmpty()) return null;
        String v = voice == null || voice.isEmpty() ? DEFAULT_VOICE : voice;
        RoleRuleStore.Rule rule = new RoleRuleStore.Rule(n, v, r, isAbstract);
        rule.enabled = active;
        return rule;
    }

    /**
     * 宿主 RoleRule 反射兜底：当正则字段缺失时，判断某个字符串字段是否像正则表达式。
     * 忽略空值、过短文本以及恰好等于角色名/音色名的字段，只接受包含 | ( [ 的候选。
     */
    public static boolean looksLikeRegex(String value, String voice, String name) {
        if (value == null) return false;
        String t = value.trim();
        if (t.length() <= 6) return false;
        if (t.equals(voice) || t.equals(name)) return false;
        return t.contains("|") || t.contains("(") || t.contains("[");
    }
}
