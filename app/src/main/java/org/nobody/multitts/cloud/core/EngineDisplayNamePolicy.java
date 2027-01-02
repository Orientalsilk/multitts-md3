package org.nobody.multitts.cloud.core;

/**
 * 合成诊断/健康概览里的引擎显示名归一化策略：
 * 把宿主内部引擎 code（bdetts、BDoTTS、xfpeiyin、volc_translate、EdgeV2 等）
 * 映射为与顶栏、声音池一致的界面引擎名；已是友好名称或未知键原样保留。
 */
public final class EngineDisplayNamePolicy {

    private EngineDisplayNamePolicy() {
    }

    public static String displayName(String raw) {
        if (raw == null) return "-";
        String s = raw.trim();
        if (s.isEmpty() || "-".equals(s)) return "-";
        int arrow = s.indexOf(" ↳ ");
        if (arrow > 0) {
            return displayName(s.substring(0, arrow)) + s.substring(arrow);
        }
        // 旧中文别名也必须走平台映射（如 微软语音 → 微软离线），
        // 未知中文/自定义引擎名会由 friendlyEngineName 原样返回。
        if ("EdgeV2".equalsIgnoreCase(s)) return "Edge";
        String mapped = VoicePlatformNaming.friendlyEngineName(s);
        if (mapped == null || mapped.isEmpty()) return s;
        return mapped;
    }
}
