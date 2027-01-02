package org.nobody.multitts.cloud.core;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 书籍角色导入/落池相关的纯规则：性别归一、角色优先级、分组年龄推断、
 * 角色池分组匹配、丢弃摘要格式化、book_roles.yaml 头部书名提取。
 */
public final class BookRoleImportPolicy {

    // fix68：死亡/高龄强线索，用于 description 里没有显式 age 字段时补年龄
    private static final Set<String> DEATH_AGE_CUES = new HashSet<>(Arrays.asList(
            "病逝", "临终", "逝世", "去世", "年事已高", "暮年", "高龄", "年老", "白发苍苍"));

    private BookRoleImportPolicy() {
    }

    /** fix68：把外部人物表的 role_type（主角/核心配角/反派配角…）映射成内部 tier。 */
    public static String mapRoleTier(String raw, String gender) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return "major";
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.equals("male_lead") || lower.equals("female_lead") || lower.equals("major") || lower.equals("minor")) {
            return lower;
        }
        if (s.contains("主角")) {
            if ("male".equals(gender)) return "male_lead";
            if ("female".equals(gender)) return "female_lead";
            return "major";
        }
        if (s.contains("核心") || s.contains("主要") || s.contains("重要")) return "major";
        if (s.contains("配角") || s.contains("反派") || s.contains("龙套") || s.contains("次要") || s.contains("群众")) return "minor";
        return "major";
    }

    /** fix68：age 缺失时从 name + description 的关键词线索推断年龄段，推不出返回空串。 */
    public static String inferAgeGroup(String name, String description) {
        String text = (name == null ? "" : name) + " " + (description == null ? "" : description);
        int elder = cueHits(text, RoleCueVocabulary.ELDER_CUES);
        int middle = cueHits(text, RoleCueVocabulary.MIDDLE_CUES);
        int teen = cueHits(text, RoleCueVocabulary.TEEN_CUES);
        int child = cueHits(text, RoleCueVocabulary.CHILD_CUES);
        for (String c : DEATH_AGE_CUES) {
            if (text.contains(c)) elder += 2;
        }
        // 「老X」名字前缀（老村长/老管家/老将军）通常偏年长
        if (name != null && name.startsWith("老") && name.length() <= 4) elder += 2;
        // fix80：亲属称谓只在角色自身名字出现时才判中年，避免描述提到别人误判。
        if (name != null && (name.contains("夫人") || name.contains("母亲") || name.contains("父亲")
                || name.contains("老爹") || name.contains("娘亲") || name.contains("亲娘"))) {
            middle += 2;
        }
        if (elder >= 2 && elder >= middle && elder >= teen && elder >= child) return "elder";
        if (middle >= 2 && middle >= teen && middle >= child) return "middle";
        if (child >= 2) return "child";
        if (teen >= 2) return "teen";
        return "";
    }

    private static int cueHits(String text, Set<String> cues) {
        int n = 0;
        for (String c : cues) {
            if (text.contains(c)) n += 2;
        }
        return n;
    }

    public static String normalizeGender(String g) {
        String s = g == null ? "" : g.trim().toLowerCase(Locale.ROOT);
        if (s.equals("male") || s.equals("m") || s.contains("男")) return "male";
        if (s.equals("female") || s.equals("f") || s.contains("女")) return "female";
        return "";
    }

    public static String normalizeAge(String a) {
        String s = a == null ? "" : a.trim().toLowerCase(Locale.ROOT);
        if (s.equals("child") || s.contains("童") || s.contains("娃") || s.contains("幼")) return "child";
        if (s.equals("teen") || s.contains("少") || s.contains("萝莉")) return "teen";
        if (s.equals("young") || s.contains("青")) return "young";
        if (s.equals("middle") || s.contains("中")) return "middle";
        if (s.equals("elder") || s.contains("老")) return "elder";
        return "";
    }

    public static int rolePriority(String tier) {
        if ("male_lead".equals(tier) || "female_lead".equals(tier)) return 0;
        if ("major".equals(tier)) return 1;
        return 2;
    }

    public static String inferAgeFromGroup(String group) {
        if (group == null) return "";
        String norm = VoiceGroupPolicy.normalizeSingleGroup(group);
        if (norm.isEmpty()) return "";
        switch (norm) {
            case "儿童":
            case "男童":
            case "女童":
                return "child";
            case "男性少年":
            case "女性少年":
                return "teen";
            case "男性青年":
            case "女性青年":
            case "男性主角":
            case "女性主角":
                return "young";
            case "男性中年":
            case "女性中年":
                return "middle";
            case "男性老年":
            case "女性老年":
                return "elder";
            default:
                return "";
        }
    }

    public static boolean matchesPoolGroup(String pvGroup, String wantGroup) {
        if (pvGroup == null || wantGroup == null) return false;
        String pg = VoiceGroupPolicy.normalizeSingleGroup(pvGroup);
        String wg = VoiceGroupPolicy.normalizeSingleGroup(wantGroup);
        if (pg.isEmpty() || wg.isEmpty()) return false;
        return pg.equalsIgnoreCase(wg);
    }

    public static String formatDroppedSummary(int total, List<String> missing, List<String> ambiguous) {
        if (total <= 0) return "";
        StringBuilder parts = new StringBuilder();
        if (missing != null && !missing.isEmpty()) {
            appendPart(parts, "缺失:" + join(missing, ","));
        }
        if (ambiguous != null && !ambiguous.isEmpty()) {
            appendPart(parts, "重名:" + join(ambiguous, ","));
        }
        return " 丢弃=" + total + (parts.length() == 0 ? "" : "(" + parts + ")");
    }

    private static void appendPart(StringBuilder sb, String part) {
        if (sb.length() > 0) sb.append("; ");
        sb.append(part);
    }

    private static String join(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    public static String unquote(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.length() >= 2 && ((t.startsWith("\"") && t.endsWith("\""))
                || (t.startsWith("'") && t.endsWith("'")))) {
            return t.substring(1, t.length() - 1).trim();
        }
        return t;
    }

    /** 从 book_roles.yaml 头部的 {@code book: 《书名》} 读书名。 */
    public static String extractBookNameFromYaml(String text) {
        if (text == null || text.isEmpty()) return "";
        String[] lines = text.split("\r?\n");
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("book:") || t.startsWith("书名:") || t.startsWith("book_title:")) {
                String v = unquote(t.substring(t.indexOf(':') + 1).trim());
                v = v.replace("《", "").replace("》", "").trim();
                return BookNameCodec.cleanBookName(v);
            }
            if (t.startsWith("- ") || t.startsWith("roles:") || t.startsWith("characters:")) break;
        }
        return "";
    }
}
