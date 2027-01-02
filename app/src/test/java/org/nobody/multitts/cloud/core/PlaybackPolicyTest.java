package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PlaybackPolicyTest {

    @Test
    public void mergeLimitSplitsCloudAndLocal() {
        assertEquals(480, PlaybackPolicy.mergeCharLimit(true));
        assertEquals(1200, PlaybackPolicy.mergeCharLimit(false));
    }

    @Test
    public void breathPauseHonorsSwitchAndEnabledFlags() {
        assertEquals(0, PlaybackPolicy.breathPauseMs("你好。", false, true, false));
        assertEquals(0, PlaybackPolicy.breathPauseMs("你好。", true, false, false));
        assertEquals(0, PlaybackPolicy.breathPauseMs("  ", true, true, false));
        assertEquals(0, PlaybackPolicy.breathPauseMs(null, true, false, true));
    }

    @Test
    public void breathPauseClassifiesPunctuationAfterClosingQuotes() {
        assertEquals(180, PlaybackPolicy.breathPauseMs("等等……", true, false, true));
        assertEquals(180, PlaybackPolicy.breathPauseMs("等等...”", true, false, true));
        assertEquals(130, PlaybackPolicy.breathPauseMs("你好！", true, true, false));
        assertEquals(95, PlaybackPolicy.breathPauseMs("你好。", true, false, true));
        assertEquals(105, PlaybackPolicy.breathPauseMs("你好，", true, true, false));
        assertEquals(80, PlaybackPolicy.breathPauseMs("你好；", true, false, true));
        assertEquals(85, PlaybackPolicy.breathPauseMs("你好", true, false, true));
        assertEquals(85, PlaybackPolicy.breathPauseMs("（”", true, false, true));
    }
}
