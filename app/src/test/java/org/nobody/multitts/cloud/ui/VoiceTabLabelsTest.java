package org.nobody.multitts.cloud.ui;


import org.nobody.multitts.cloud.core.VoicePlatformNaming;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 首页 Tab 统一显示名回归：确认复用 VoicePlatformNaming 后覆盖历史别名。 */
public class VoiceTabLabelsTest {

    @Test
    public void normalizesKnownTabAliasesAndLabels() {
        assertEquals("微软离线", VoiceTabLabels.tabLabel("微软语音"));
        assertEquals("微软离线", VoiceTabLabels.tabLabel("ms"));
        assertEquals("微软离线", VoiceTabLabels.tabLabel("msctts"));
        assertEquals("微软翻译", VoiceTabLabels.tabLabel("mstrans"));
        assertEquals("百度离线", VoiceTabLabels.tabLabel("bdetts"));
        assertEquals("百度在线", VoiceTabLabels.tabLabel("BDoTTS"));
        assertEquals("字节离线", VoiceTabLabels.tabLabel("字节离线"));
        assertEquals("字节离线", VoiceTabLabels.tabLabel("bytedance"));
        assertEquals("Edge", VoiceTabLabels.tabLabel("edgetts"));
        assertEquals("火山翻译", VoiceTabLabels.tabLabel("volc_translate"));
        assertEquals("讯飞配音", VoiceTabLabels.tabLabel("xfpeiyin"));
        assertEquals("小米语音", VoiceTabLabels.tabLabel("xiaomi"));
    }

    @Test
    public void preservesUnknownAndEmptyValues() {
        assertEquals("", VoiceTabLabels.tabLabel(null));
        assertEquals("", VoiceTabLabels.tabLabel("   "));
        assertEquals("自定义引擎", VoiceTabLabels.tabLabel("自定义引擎"));
    }

    @Test
    public void engineCodeWinsOverStaleDuplicateName() {
        assertEquals("小米 MiMo", VoiceTabLabels.tabLabel("cloud_mimo", "小米语音"));
        assertEquals("小米语音", VoiceTabLabels.tabLabel("xiaomi", "小米语音"));
        assertEquals("微软 Azure", VoiceTabLabels.tabLabel("cloud_azure", "微软离线"));
        assertEquals("小米 MiMo", VoiceTabLabels.tabLabel("cloud_mimo", "小米 MiMo"));
        assertEquals("", VoiceTabLabels.tabLabel(null, null));
        assertEquals("", VoiceTabLabels.tabLabel(" ", " "));
    }
}
