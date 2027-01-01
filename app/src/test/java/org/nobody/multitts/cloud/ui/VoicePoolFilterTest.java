package org.nobody.multitts.cloud.ui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 纯 Java 逻辑回归：说话人副行规范化（不依赖 Android 类，可在 JVM 单测直接跑）。 */
public class VoicePoolFilterTest {

    @Test
    public void normalizesSpeakerDescCommaSpacing() {
        assertEquals("zh-CN, Xiaoxiao", VoicePoolFilter.normalizeSpeakerDesc("zh-CN,Xiaoxiao"));
        assertEquals("zh-CN, Xiaobei", VoicePoolFilter.normalizeSpeakerDesc("zh-CN, Xiaobei"));
        assertEquals("zh-CN, Xiaoxiao, 女", VoicePoolFilter.normalizeSpeakerDesc("zh-CN,Xiaoxiao，女"));
        assertEquals("zh-CN-XiaoXiaoNaturalHD, 女",
                VoicePoolFilter.normalizeSpeakerDesc(" zh-CN-XiaoXiaoNaturalHD ,  女 "));
        assertEquals("", VoicePoolFilter.normalizeSpeakerDesc(null));
        assertEquals("单段", VoicePoolFilter.normalizeSpeakerDesc("单段"));
    }

    @Test
    public void normalizesQueryForSearch() {
        assertEquals("百度离线", VoicePoolFilter.normalize("  百度离线 "));
        assertEquals("bdetts", VoicePoolFilter.normalize("BDETTS"));
    }
}
