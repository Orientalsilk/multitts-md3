package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class EngineDisplayNamePolicyTest {

    @Test
    public void mapsInternalCodesToUiEngineNames() {
        assertEquals("百度离线", EngineDisplayNamePolicy.displayName("bdetts"));
        assertEquals("百度离线", EngineDisplayNamePolicy.displayName("BDeTTS"));
        assertEquals("百度在线", EngineDisplayNamePolicy.displayName("bdotts"));
        assertEquals("百度在线", EngineDisplayNamePolicy.displayName("BDoTTS"));
        assertEquals("讯飞配音", EngineDisplayNamePolicy.displayName("xfpeiyin"));
        assertEquals("火山翻译", EngineDisplayNamePolicy.displayName("volc_translate"));
        assertEquals("Edge", EngineDisplayNamePolicy.displayName("EdgeV2"));
        assertEquals("Edge", EngineDisplayNamePolicy.displayName("EdgeTTS"));
        assertEquals("Edge", EngineDisplayNamePolicy.displayName("edgetts"));
        assertEquals("Edge", EngineDisplayNamePolicy.displayName("Edge接口"));
        assertEquals("微软离线", EngineDisplayNamePolicy.displayName("MS"));
        assertEquals("微软离线", EngineDisplayNamePolicy.displayName("microsoft"));
        assertEquals("微软离线", EngineDisplayNamePolicy.displayName("msctts"));
        assertEquals("微软翻译", EngineDisplayNamePolicy.displayName("mstrans"));
        assertEquals("微软翻译", EngineDisplayNamePolicy.displayName("ms_translate"));
        assertEquals("微软翻译", EngineDisplayNamePolicy.displayName("微软翻译"));
    }

    @Test
    public void legacyChineseMicrosoftNamesDoNotCollapseOnlineIntoOffline() {
        // 老库里的“微软语音”是 microsoft 离线引擎的旧显示名。
        assertEquals("微软离线", EngineDisplayNamePolicy.displayName("微软语音"));
        // “微软在线”不是具体引擎，不能误标成微软离线。
        assertEquals("微软在线", EngineDisplayNamePolicy.displayName("微软在线"));
    }

    @Test
    public void preservesFriendlyAndUnknownNamesAndFallbackSuffix() {
        assertEquals("微软离线", EngineDisplayNamePolicy.displayName("微软语音"));
        assertEquals("小米语音", EngineDisplayNamePolicy.displayName("小米语音"));
        assertEquals("Google Gemini", EngineDisplayNamePolicy.displayName("Google Gemini"));
        assertEquals("自定义引擎", EngineDisplayNamePolicy.displayName("自定义引擎"));
        assertEquals("百度离线 ↳ 备用音色", EngineDisplayNamePolicy.displayName("bdetts ↳ 备用音色"));
        assertEquals("-", EngineDisplayNamePolicy.displayName(null));
        assertEquals("-", EngineDisplayNamePolicy.displayName("  "));
        assertEquals("-", EngineDisplayNamePolicy.displayName("-"));
    }
}
