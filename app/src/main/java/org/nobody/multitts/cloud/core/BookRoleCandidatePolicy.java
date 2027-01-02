package org.nobody.multitts.cloud.core;

/**
 * 书本角色扫描的候选收敛策略：保留阈值、评分、性别/年龄推断与主配角层级（纯 Java）。
 */
public final class BookRoleCandidatePolicy {

    private BookRoleCandidatePolicy() {
    }

    public static int score(int dialogue, int mentions) {
        return dialogue * 10 + mentions * 3;
    }

    public static boolean shouldKeep(int dialogue, int mentions) {
        return dialogue >= 2 || (dialogue >= 1 && mentions >= 5) || mentions >= 12;
    }

    public static String inferGender(int femaleHits, int maleHits) {
        if (femaleHits > maleHits + 1) return "female";
        if (maleHits > femaleHits + 1) return "male";
        return "";
    }

    public static String inferAgeGroup(int elderHits, int middleHits, int teenHits, int childHits) {
        if (elderHits >= 3 && elderHits >= middleHits) return "elder";
        if (middleHits >= 3 && middleHits >= teenHits) return "middle";
        if (childHits >= 3) return "child";
        if (teenHits >= 3) return "teen";
        return "young";
    }

    public static String rolePriorityToImportance(String roleTier) {
        if ("male_lead".equals(roleTier) || "female_lead".equals(roleTier)) return "protagonist";
        if ("major".equals(roleTier)) return "supporting";
        return "minor";
    }

    public static String importanceToRolePriority(String importance) {
        if ("protagonist".equalsIgnoreCase(importance)) return "major";
        if ("minor".equalsIgnoreCase(importance)) return "minor";
        return "major";
    }

    public static String roleTier(int index, String gender, boolean maleLeadAssigned, boolean femaleLeadAssigned) {
        if (index < 3 && "male".equals(gender) && !maleLeadAssigned) return "male_lead";
        if (index < 4 && "female".equals(gender) && !femaleLeadAssigned) return "female_lead";
        if (index < 12) return "major";
        return "minor";
    }
}
