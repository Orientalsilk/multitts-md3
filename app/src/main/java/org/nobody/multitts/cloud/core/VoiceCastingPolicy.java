package org.nobody.multitts.cloud.core;

/**
 * fix134：音色分级共享策略（纯逻辑）。
 *
 * <p>小说几百个角色时，“全书零撞音”既不现实也会逼着系统给只出现一两次的虾米角色
 * 独占音色并挤压核心角色。策略改为：
 * 1) 核心角色（男女主 + 高戏份主要角色）独占音色，不与非核心共享；
 * 2) 配角/龙套可有界共享同一音色池，优先复用非核心已占用音色，不再消耗新音色；
 * 3) 真正要避免的是“同一场戏里两个核心角色撞音”，纯龙套共享只作为提示，不再当故障。
 */
public final class VoiceCastingPolicy {

    /** 高戏份 major 才按核心对待，避免把全部 supporting 都当成必须独占。 */
    public static final int CORE_MAJOR_EVIDENCE = 10;
    public static final int EXTRA_EVIDENCE = 15;

    private VoiceCastingPolicy() {
    }

    public static int dialogueEvidence(int attributed, int dialogueHits) {
        return Math.max(attributed, dialogueHits);
    }

    /** 候选角色侧：男女主 + 高戏份主要角色必须独占音色。 */
    public static boolean isCandidateCore(String roleTier, int attributed, int dialogueHits, int mentions) {
        String tier = roleTier == null ? "" : roleTier;
        if ("male_lead".equals(tier) || "female_lead".equals(tier)) return true;
        if ("major".equals(tier)) {
            return dialogueEvidence(attributed, dialogueHits) >= CORE_MAJOR_EVIDENCE || mentions >= 80;
        }
        return false;
    }

    /** 角色表行侧：protagonist 或 lead/core 等级视为核心。 */
    public static boolean isRowCore(boolean isProtagonist, String roleTier, int evidence) {
        if (isProtagonist) return true;
        String t = roleTier == null ? "" : roleTier.trim();
        if ("male_lead".equalsIgnoreCase(t) || "female_lead".equalsIgnoreCase(t)
                || "lead".equalsIgnoreCase(t) || "core".equalsIgnoreCase(t)
                || "protagonist".equalsIgnoreCase(t)) return true;
        if ("major".equalsIgnoreCase(t)) return evidence >= CORE_MAJOR_EVIDENCE;
        return false;
    }

    public static boolean isTierCore(String roleTier, boolean protagonist) {
        if (protagonist) return true;
        if (roleTier == null) return false;
        String t = roleTier.trim();
        return "protagonist".equalsIgnoreCase(t) || "lead".equalsIgnoreCase(t)
                || "core".equalsIgnoreCase(t) || "male_lead".equalsIgnoreCase(t)
                || "female_lead".equalsIgnoreCase(t);
    }

    public static boolean isCandidateExtra(String roleTier, int attributed, int dialogueHits) {
        String tier = roleTier == null ? "" : roleTier;
        return "minor".equals(tier) || dialogueEvidence(attributed, dialogueHits) < EXTRA_EVIDENCE;
    }

    public static boolean isRowExtra(String roleTier, int evidence) {
        String tier = roleTier == null ? "" : roleTier.trim();
        return "minor".equalsIgnoreCase(tier) || evidence < EXTRA_EVIDENCE;
    }

    public static boolean sharingAllowed(boolean coreA, boolean coreB) {
        return !coreA && !coreB;
    }

    public static boolean preferOfflineForExtra(int strategy, boolean extra) {
        return strategy == 0 && extra;
    }
}
