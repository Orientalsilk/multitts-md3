package org.nobody.multitts.cloud.core;

import java.util.Locale;

/**
 * 角色抽象分组标签的纯文本规则：性别/年龄 → 标准分组标签，以及历史 emoji 前缀剥离。
 */
public final class RoleAbstractLabelPolicy {

    private RoleAbstractLabelPolicy() {
    }

    /** 根据性别、年龄与是否主角生成标准抽象分组标签；缺省信息时返回通用标签。 */
    public static String formatAbstractRoleLabel(String gender, String age, boolean isProtagonist) {
        String g = gender == null ? "" : gender.trim().toLowerCase(Locale.ROOT);
        String a = age == null ? "" : age.trim().toLowerCase(Locale.ROOT);
        boolean fem = "female".equals(g) || g.contains("女");
        boolean male = "male".equals(g) || g.contains("男");
        if (isProtagonist) {
            if (fem) return "女性主角";
            if (male) return "男性主角";
        }
        if ("elder".equals(a) || a.contains("老")) {
            if (fem) return "女性老年";
            if (male) return "男性老年";
            return "老年角色";
        }
        if ("middle".equals(a) || a.contains("中")) {
            if (fem) return "女性中年";
            if (male) return "男性中年";
            return "中年角色";
        }
        if ("teen".equals(a) || "child".equals(a) || a.contains("少") || a.contains("童")) {
            if (fem) return "女性少年";
            if (male) return "男性少年";
            return "少年角色";
        }
        if (fem) return "女性青年";
        if (male) return "男性青年";
        return "通用角色";
    }

    /** 剥离历史写入的 emoji 前缀（含变体选择符/零宽连接符），只保留纯文本分组名。 */
    public static String stripEmojiPrefix(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        while (!s.isEmpty()) {
            int cp = s.codePointAt(0);
            if ((cp >= 0x1F000 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF)
                    || cp == 0xFE0F || cp == 0x200D || cp == 0x20E3) {
                s = s.substring(Character.charCount(cp)).trim();
                continue;
            }
            break;
        }
        return s;
    }
}
