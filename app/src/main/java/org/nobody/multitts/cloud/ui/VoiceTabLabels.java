package org.nobody.multitts.cloud.ui;

import org.nobody.multitts.cloud.VoicePlatformNaming;

/** 首页/声音池页动态 Tab 的统一显示名：直接复用 {@link VoicePlatformNaming}，避免维护第二份平台表。 */
public final class VoiceTabLabels {

    private VoiceTabLabels() {}

    public static String tabLabel(String rawName) {
        if (rawName == null) return "";
        String s = rawName.trim();
        if (s.isEmpty()) return "";
        String label = VoicePlatformNaming.platformLabel(s, "");
        return label.isEmpty() ? s : label;
    }
}
