package org.nobody.multitts.cloud.core;

import java.util.Locale;

/**
 * 自定义音色词典条目的分组/推荐场景/声学数据匹配策略（纯 Java）。
 */
public final class VoiceDictMatchPolicy {

    private VoiceDictMatchPolicy() {
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    public static boolean matchesGroup(String groups, String target, String gender, String ageGroup) {
        String raw = safe(target);
        String t = VoiceGroupPolicy.normalizeSingleGroup(raw);
        String gs = safe(groups);
        if (t.isEmpty() || gs.isEmpty()) return false;
        // fix121：normalizeSingleGroup 会把男童/女童统一成“儿童”，这里先用原值做性别校验，
        // 避免男童音色被女童组误命中。
        if (raw.contains("童") && !VoiceGroupPolicy.groupAllowedByMeta(raw, gender, ageGroup)) return false;
        for (String g : gs.split("[,，]+")) {
            String ng = VoiceGroupPolicy.normalizeSingleGroup(g);
            // fix123：目标标签和词典里存的分组都要过元数据校验，脏 YAML 的整体冲突组不能借别名混过。
            if (t.equals(ng)
                    && VoiceGroupPolicy.groupAllowedByMeta(raw, gender, ageGroup)
                    && VoiceGroupPolicy.groupAllowedByMeta(g, gender, ageGroup)) {
                return true;
            }
        }
        return false;
    }

    public static boolean matchesScene(String scenes, String target) {
        String t = safe(target).toLowerCase(Locale.ROOT);
        String scs = safe(scenes);
        if (t.isEmpty() || scs.isEmpty()) return false;
        for (String sc : scs.split(",")) {
            if (t.equals(sc.trim().toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    public static boolean hasAcoustic(float quality, float hnr, float rateCps, String scenes) {
        return quality >= 0f || hnr >= 0f || rateCps >= 0f || !safe(scenes).isEmpty();
    }
}
