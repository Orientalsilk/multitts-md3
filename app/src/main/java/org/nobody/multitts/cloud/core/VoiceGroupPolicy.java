package org.nobody.multitts.cloud.core;

import java.util.LinkedHashSet;
import java.util.Locale;

/**
 * 音色词典/角色分组名的纯归一化与元数据约束校验。
 *
 * <p>不依赖 Android 或词典存储；CustomVoiceDictStore 与 VoiceMetaStore 共用这里的口径。</p>
 */
public final class VoiceGroupPolicy {

    private VoiceGroupPolicy() {
    }

    /** 单个分组标签归一化：主角/年龄/儿童/旁白别名统一到标准分组名。 */
    public static String normalizeSingleGroup(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return "";
        String lower = s.toLowerCase(Locale.ROOT);
        if (s.equals("男主") || s.equals("男主角") || s.equals("男性主角") || lower.equals("male_lead")) return "男性主角";
        if (s.equals("女主") || s.equals("女主角") || s.equals("女性主角") || lower.equals("female_lead")) return "女性主角";
        if (s.equals("女少年") || s.equals("女性少年") || s.equals("少女") || lower.equals("female_teen")) return "女性少年";
        if (s.equals("男少年") || s.equals("男性少年") || s.equals("少年") || lower.equals("male_teen")) return "男性少年";
        if (s.equals("女青年") || s.equals("女性青年") || lower.equals("female_young")) return "女性青年";
        if (s.equals("男青年") || s.equals("男性青年") || lower.equals("male_young")) return "男性青年";
        if (s.equals("女中年") || s.equals("女性中年") || s.equals("女中") || lower.equals("female_middle")) return "女性中年";
        if (s.equals("男中年") || s.equals("男性中年") || s.equals("男中") || lower.equals("male_middle")) return "男性中年";
        if (s.equals("女老年") || s.equals("女性老年") || s.equals("女老") || lower.equals("female_elder")) return "女性老年";
        if (s.equals("男老年") || s.equals("男性老年") || s.equals("男老") || lower.equals("male_elder")) return "男性老年";
        if (s.contains("童") || s.contains("娃") || lower.equals("child")) return "儿童";
        if (s.contains("旁白") || s.contains("解说") || lower.equals("narrator")) return "旁白";
        return s;
    }

    /** 把逗号/斜杠/顿号/分号/空白分隔的分组列表归一、去重并用逗号连接。 */
    public static String normalizeGroups(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return "";
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String part : s.split("[,，/、;；\\s]+")) {
            String norm = normalizeSingleGroup(unquote(part));
            if (!norm.isEmpty()) out.add(norm);
        }
        if (out.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String g : out) {
            if (sb.length() > 0) sb.append(',');
            sb.append(g);
        }
        return sb.toString();
    }

    /** 分组标签的性别/年龄约束：空字段表示不约束；男女童等标签要求元数据不冲突。 */
    public static boolean groupAllowedByMeta(String group, String gender, String ageGroup) {
        if (group == null) return false;
        String g = gender == null ? "" : gender.trim().toLowerCase(Locale.ROOT);
        boolean reqMale = group.contains("男");
        boolean reqFemale = group.contains("女");
        if (reqMale && !reqFemale && !g.isEmpty() && !"male".equals(g)) return false;
        if (reqFemale && !reqMale && !g.isEmpty() && !"female".equals(g)) return false;
        String reqAge = "";
        if (group.contains("童")) reqAge = "child";
        else if (group.contains("少年")) reqAge = "teen";
        else if (group.contains("青年")) reqAge = "young";
        else if (group.contains("中年")) reqAge = "middle";
        else if (group.contains("老年")) reqAge = "elder";
        String a = ageGroup == null ? "" : ageGroup.trim().toLowerCase(Locale.ROOT);
        return reqAge.isEmpty() || a.isEmpty() || reqAge.equals(a);
    }

    private static String unquote(String s) {
        if (s.length() >= 2) {
            if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
                return s.substring(1, s.length() - 1).trim();
            }
        }
        return s;
    }
}
