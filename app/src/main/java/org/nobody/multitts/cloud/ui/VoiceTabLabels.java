package org.nobody.multitts.cloud.ui;

import org.nobody.multitts.cloud.core.VoicePlatformNaming;

/** 首页/声音池页动态 Tab 的统一显示名：直接复用 {@link VoicePlatformNaming}，避免维护第二份平台表。 */
public final class VoiceTabLabels {

    private VoiceTabLabels() {}

    public static String tabLabel(String rawName) {
        return tabLabel("", rawName);
    }

    /**
     * 引擎 code + 名称一起决定顶部 Tab 文本：历史库里 name 可能被写成同厂通用名
     * （如 cloud_mimo 的 name 也是「小米语音」），此时必须让权威 code 优先，
     * 否则「小米语音」与「小米 MiMo」会显示成两个同名 Tab。
     */
    public static String tabLabel(String engineCode, String rawName) {
        String code = VoicePlatformNaming.resolveEngineCode(engineCode == null ? "" : engineCode);
        if (!code.isEmpty()) {
            String label = VoicePlatformNaming.platformDisplayName(code);
            if (!label.isEmpty()) return label;
        }
        if (rawName == null) return "";
        String s = rawName.trim();
        if (s.isEmpty()) return "";
        String label = VoicePlatformNaming.platformLabel(s, "");
        return label.isEmpty() ? s : label;
    }
}
