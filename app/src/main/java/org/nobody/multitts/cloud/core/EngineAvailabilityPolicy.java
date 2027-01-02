package org.nobody.multitts.cloud.core;

import java.util.Map;
import java.util.Set;

/**
 * 顶栏引擎下拉过滤的纯领域判定规则。
 *
 * <p>宿主侧只负责反射读取 PairItem/Speaker 表并回写显示名；这里统一决定
 * 「自有目录是否命中」「自有目录未命中时是否回退保留」「YAML 权威名是否覆盖」
 * 以及「宿主可用引擎集合是否命中」，避免两套过滤分支口径漂移。</p>
 */
public final class EngineAvailabilityPolicy {

    private EngineAvailabilityPolicy() {
    }

    /** 自有目录是否命中：按 code 或显示名任一命中即可。 */
    public static boolean matchesOwnCatalog(String itemCode, String itemLabel,
                                            Set<String> ownCodes, Set<String> ownNames) {
        if (itemCode != null && ownCodes != null && ownCodes.contains(itemCode)) return true;
        return itemLabel != null && ownNames != null && ownNames.contains(itemLabel);
    }

    /**
     * 自有目录未命中时是否回退保留：仅当能拿到 code 且宿主 Q6.c 查询不是「明确空列表」时保留。
     * hostSpk 为 null 表示当前判断不了（缓存重建中），必须保留，不能当空引擎误删。
     */
    public static boolean keepWhenOwnMiss(String itemCode, boolean hostSpeakersKnownEmpty) {
        if (itemCode == null || itemCode.trim().isEmpty()) return false;
        return !hostSpeakersKnownEmpty;
    }

    /** YAML 权威名需要覆盖当前显示名时返回新名，否则返回 null。 */
    public static String authoritativeOverride(String itemCode, String currentLabel,
                                               Map<String, String> authNames) {
        if (itemCode == null || authNames == null) return null;
        String auth = authNames.get(itemCode);
        if (auth == null || auth.isEmpty()) return null;
        if (auth.equals(currentLabel)) return null;
        return auth;
    }

    /** 宿主可用引擎集合是否命中：按 code 或 name 任一命中即可。 */
    public static boolean matchesHostCatalog(String itemCode, String itemLabel,
                                             Set<String> availableCodes, Set<String> availableNames) {
        if (itemCode != null && availableCodes != null && availableCodes.contains(itemCode)) return true;
        return itemLabel != null && availableNames != null && availableNames.contains(itemLabel);
    }
}
