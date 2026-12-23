package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

/** fix111：直连试听语速/音量口径 + 角色音色名去引擎前缀统一展示。 */
public class RolePreviewAndDisplayFix111Test {

    @Test
    public void directProbeUsesHostPercentProsodyInsteadOfMultiplierOne() {
        Speaker xf = new Speaker();
        xf.id = "xfpeiyin_sunhanhou_1";
        xf.code = "sunhanhou_1";
        float[] p = DirectTtsPipeline.probeProsodyFor(null, new Engine("xfpeiyin", "讯飞配音"), xf);
        assertEquals("正常语速应为 50，不是 1", 50.0f, p[0], 0.01f);
        assertEquals("正常音调应为 50，不是 1", 50.0f, p[1], 0.01f);
        float xfGain = AudioGainProfile.getDefault("xfpeiyin");
        assertEquals(50.0f * xfGain, p[2], 0.05f);

        Speaker volc = new Speaker();
        volc.id = "huoshan_tts.other.BV022";
        volc.speed = 1.2f;
        volc.volume = 0.5f;
        float[] vp = DirectTtsPipeline.probeProsodyFor(null, new Engine("huoshan_tts", "火山翻译"), volc);
        assertEquals(60.0f, vp[0], 0.01f);
        assertEquals(50.0f * 0.5f * AudioGainProfile.getDefault("huoshan"), vp[2], 0.05f);
        assertTrue("试听音量不能掉到 1.0 那种几乎静音值", vp[2] > 20f);
    }

    @Test
    public void displayNameStripsEnginePrefixAndEngineIsShownSeparately() {
        assertEquals("男童-云亦", RoleCastingStore.cleanVoiceDisplayName("火山翻译•男童-云亦"));
        assertEquals("火山翻译", RoleCastingStore.engineLabelFor("huoshan_tts.other.BV063_streaming", "火山翻译•男童-云亦"));
        assertEquals("老年孙憨厚", RoleCastingStore.cleanVoiceDisplayName("讯飞配音•老年孙憨厚"));
        assertEquals("讯飞配音", RoleCastingStore.engineLabelFor("xfpeiyin_sunhanhou_1", "讯飞配音•老年孙憨厚"));
        // 离线音色本来没有引擎前缀：保持不变，同时按 id 给出引擎标签
        assertEquals("男童-萌宝 · 活泼", RoleCastingStore.cleanVoiceDisplayName("男童-萌宝 · 活泼"));
        assertEquals("Edge", RoleCastingStore.engineLabelFor("edgetts_zh-CN-YunxiNeural", "云希"));
        assertEquals("讯飞配音", RoleCastingStore.engineLabelFor("xfpeiyin_yifeng_16", "一峰"));
        assertEquals("", RoleCastingStore.engineLabelFor("custom_unknown", "自定义音色"));
    }
}
