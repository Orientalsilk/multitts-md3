package org.nobody.multitts.cloud.ui;

import java.util.Locale;

/** 首页/声音池页动态 Tab 的统一显示名：把宿主混用的中英文/别名口径收成统一中文短标签。 */
public final class VoiceTabLabels {

    private VoiceTabLabels() {}

    public static String tabLabel(String rawName) {
        if (rawName == null) return "";
        String s = rawName.trim();
        if (s.isEmpty()) return "";
        String low = s.toLowerCase(Locale.ROOT);
        if (low.equals("bdetts") || low.equals("百度离线")) return "百度离线";
        if (low.equals("bdotts") || low.equals("bdotts") || low.equals("百度在线")) return "百度在线";
        if (low.equals("微软语音") || low.equals("微软离线") || low.equals("microsoft")
                || low.equals("msctts") || low.equals("ms")) return "微软离线";
        if (low.equals("微软翻译") || low.equals("mstrans") || low.equals("microsoft_translate")) return "微软翻译";
        if (low.equals("edge") || low.equals("edgetts")) return "Edge";
        if (low.equals("bytedance") || low.equals("字节在线") || low.equals("字节离线")) return "字节在线";
        if (low.equals("volc_translate") || low.equals("火山翻译")) return "火山翻译";
        if (low.equals("xfpeiyin") || low.equals("讯飞配音")) return "讯飞配音";
        if (low.equals("xiaomi") || low.equals("小米语音")) return "小米语音";
        return s;
    }
}
