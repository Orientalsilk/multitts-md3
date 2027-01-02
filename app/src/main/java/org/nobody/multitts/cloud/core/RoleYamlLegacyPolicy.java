package org.nobody.multitts.cloud.core;

import java.util.List;

/**
 * roles.yaml 角色分类键与旧版主角抽象规则块的纯文本归并策略
 * （从 RoleTemplateHelper 抽离）：分类名归一化、保守判定旧版自动生成的男女主角抽象规则、
 * 原地修正为非抽象并清空宽泛正则，不涉及文件或 Android 状态。
 */
public final class RoleYamlLegacyPolicy {

    private RoleYamlLegacyPolicy() {
    }

    public static String normalizeCategoryKey(String name) {
        if (name == null) return "";
        String s = name.replaceAll("[^\\u4e00-\\u9fa5A-Za-z0-9]", "").trim();
        if ("男主角".equals(s)) return "男性主角";
        if ("女主角".equals(s)) return "女性主角";
        return s;
    }

    public static boolean isLeadCategoryName(String name) {
        String key = normalizeCategoryKey(name);
        return "男性主角".equals(key) || "女性主角".equals(key);
    }

    public static boolean isLegacyLeadAbstractRoleBlock(List<String> block) {
        if (block == null || block.isEmpty()) return false;
        boolean isAbstract = false;
        String name = "";
        for (String line : block) {
            if (line == null) continue;
            String t = line.trim();
            if (t.startsWith("isAbstract:")) {
                String v = unquoteYaml(t.substring("isAbstract:".length()).trim());
                isAbstract = "true".equalsIgnoreCase(v) || "1".equals(v);
            } else if (t.startsWith("name:")) {
                name = unquoteYaml(t.substring("name:".length()).trim());
            }
        }
        return isAbstract && isLeadCategoryName(name);
    }

    /**
     * 旧版自动生成的男女主角抽象规则不再删除，而是原地改成非抽象角色 + 清空宽泛正则：
     * 保留用户已经选好的 speakerId，同时避免抽象角色自动抢台词。
     *
     * @return 被修正的规则块数量
     */
    public static int normalizeLegacyLeadAbstractRoleBlocks(List<String> lines) {
        if (lines == null || lines.isEmpty()) return 0;
        int normalized = 0;
        int i = 0;
        while (i < lines.size()) {
            String line = lines.get(i);
            String t = line == null ? "" : line.trim();
            boolean blockStart = t.startsWith("- ") || "-".equals(t);
            if (!blockStart) {
                i++;
                continue;
            }
            int end = i + 1;
            while (end < lines.size()) {
                String nt = lines.get(end) == null ? "" : lines.get(end).trim();
                if (nt.startsWith("- ") || "-".equals(nt)) break;
                end++;
            }
            List<String> block = lines.subList(i, end);
            if (isLegacyLeadAbstractRoleBlock(block)) {
                for (int j = i; j < end; j++) {
                    String raw = lines.get(j);
                    String trimmed = raw == null ? "" : raw.trim();
                    int indent = 0;
                    while (raw != null && indent < raw.length()
                            && (raw.charAt(indent) == ' ' || raw.charAt(indent) == '\t')) indent++;
                    String pad = raw != null ? raw.substring(0, indent) : "";
                    if (trimmed.startsWith("isAbstract:")) {
                        lines.set(j, pad + "isAbstract: false");
                    } else if (trimmed.startsWith("regex:")) {
                        lines.set(j, pad + "regex: \"\"");
                    }
                }
                normalized++;
            }
            i = end;
        }
        return normalized;
    }

    public static String unquoteYaml(String v) {
        if (v == null) return "";
        if ((v.startsWith("'") && v.endsWith("'")) || (v.startsWith("\"") && v.endsWith("\""))) {
            if (v.length() >= 2) return v.substring(1, v.length() - 1);
        }
        return v;
    }

    public static String quoteYamlIfNeeded(String v) {
        if (v == null) return "''";
        if (v.contains(":") || v.contains("#") || v.contains(" ")) {
            return "'" + v.replace("'", "''") + "'";
        }
        return v;
    }
}
