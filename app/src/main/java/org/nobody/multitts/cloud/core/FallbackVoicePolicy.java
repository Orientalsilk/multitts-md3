package org.nobody.multitts.cloud.core;

import java.util.List;

/**
 * 引擎失败/熔断回退离线时，按角色名稳定挑选离线音色。
 *
 * <p>旧逻辑永远取数据库里第一个同性别离线音色，导致多个男角色在降级时共用同一音色；
 * 这里用角色名的稳定哈希做确定性分散：同一角色每次落到同一音色，不同角色尽量错开。
 */
public final class FallbackVoicePolicy {

    private FallbackVoicePolicy() {}

    public static String pick(List<String> candidates, String roleName) {
        if (candidates == null || candidates.isEmpty()) return null;
        if (roleName == null || roleName.trim().isEmpty()) return candidates.get(0);
        int idx = Math.floorMod(stableHash(roleName.trim()), candidates.size());
        return candidates.get(idx);
    }

    /** 不依赖 String.hashCode 的平台稳定性，避免不同 JDK/版本落入不同槽位。 */
    public static int stableHash(String s) {
        int h = 0;
        for (int i = 0; i < s.length(); i++) {
            h = 31 * h + s.charAt(i);
        }
        return h;
    }
}
