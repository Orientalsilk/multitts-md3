package org.nobody.multitts.cloud;

/**
 * fix134：音色分级共享策略。
 *
 * <p>小说几百个角色时，“全书零撞音”既不现实也会逼着系统给只出现一两次的虾米角色
 * 独占音色并挤压核心角色。策略改为：
 * 1) 核心角色（男女主 + 高戏份主要角色）独占音色，不与非核心共享；
 * 2) 配角/龙套可有界共享同一音色池，优先复用非核心已占用音色，不再消耗新音色；
 * 3) 真正要避免的是“同一场戏里两个核心角色撞音”，纯龙套共享只作为提示，不再当故障。
 */
public final class VoiceCastingPolicy {

    /** 高戏份 major 才按核心对待，避免把全部 supporting 都当成必须独占。 */
    private static final int CORE_MAJOR_EVIDENCE = 10;
    private static final int EXTRA_EVIDENCE = 15;

    private VoiceCastingPolicy() {}

    public static int dialogueEvidence(BookRoleScanner.RoleCandidate rc) {
        if (rc == null) return 0;
        return Math.max(rc.attributed, rc.dialogueHits);
    }

    /** 男女主 + 高戏份主要角色：必须独占音色，优先离线音色。 */
    public static boolean isCore(BookRoleScanner.RoleCandidate rc) {
        if (rc == null) return false;
        String tier = rc.roleTier == null ? "" : rc.roleTier;
        if ("male_lead".equals(tier) || "female_lead".equals(tier)) return true;
        if ("major".equals(tier)) {
            return dialogueEvidence(rc) >= CORE_MAJOR_EVIDENCE || rc.mentions >= 80;
        }
        return false;
    }

    public static boolean isCore(RoleCastingStore.RoleRow row) {
        if (row == null) return false;
        if (row.isProtagonist || "protagonist".equalsIgnoreCase(row.roleTier)) return true;
        String t = row.roleTier == null ? "" : row.roleTier.trim();
        if ("male_lead".equalsIgnoreCase(t) || "female_lead".equalsIgnoreCase(t) || "lead".equalsIgnoreCase(t)
                || "core".equalsIgnoreCase(t)) return true;
        if ("major".equalsIgnoreCase(t)) return row.evidence >= CORE_MAJOR_EVIDENCE;
        return false;
    }

    public static boolean isCore(String roleTier, boolean protagonist) {
        if (protagonist) return true;
        if (roleTier == null) return false;
        String t = roleTier.trim();
        return "protagonist".equalsIgnoreCase(t) || "lead".equalsIgnoreCase(t)
                || "core".equalsIgnoreCase(t) || "male_lead".equalsIgnoreCase(t)
                || "female_lead".equalsIgnoreCase(t);
    }

    /** 龙套/低戏份配角：允许复用共享音色池，优先离线、避免无谓强化在线请求。 */
    public static boolean isExtra(BookRoleScanner.RoleCandidate rc) {
        if (rc == null || isCore(rc)) return false;
        String tier = rc.roleTier == null ? "" : rc.roleTier;
        return "minor".equals(tier) || dialogueEvidence(rc) < EXTRA_EVIDENCE;
    }

    public static boolean isExtra(RoleCastingStore.RoleRow row) {
        if (row == null || isCore(row)) return false;
        String tier = row.roleTier == null ? "" : row.roleTier.trim();
        return "minor".equalsIgnoreCase(tier) || row.evidence < EXTRA_EVIDENCE;
    }

    /** 两个角色是否允许共享音色（双方都不是核心才允许）。 */
    public static boolean sharingAllowed(BookRoleScanner.RoleCandidate a, BookRoleScanner.RoleCandidate b) {
        return !isCore(a) && !isCore(b);
    }

    public static boolean sharingAllowed(String tierA, boolean protA, String tierB, boolean protB) {
        return !isCore(tierA, protA) && !isCore(tierB, protB);
    }

    /** 混合策略下，龙套优先选本地/离线音色以减少云端请求与延迟。 */
    public static boolean preferOfflineForExtra(BookRoleScanner.RoleCandidate rc, int strategy) {
        return strategy == 0 && isExtra(rc);
    }
}