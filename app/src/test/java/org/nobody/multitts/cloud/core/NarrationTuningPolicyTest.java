package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class NarrationTuningPolicyTest {

    @Test
    public void clampsInvalidAndOutOfRangeValuesToSafeBounds() {
        assertEquals(0.95f, NarrationTuningPolicy.clampSpeed(Float.NaN), 0.0001f);
        assertEquals(0.95f, NarrationTuningPolicy.clampSpeed(0f), 0.0001f);
        assertEquals(0.75f, NarrationTuningPolicy.clampSpeed(0.1f), 0.0001f);
        assertEquals(1.15f, NarrationTuningPolicy.clampSpeed(2f), 0.0001f);

        assertEquals(0.90f, NarrationTuningPolicy.clampVolume(Float.NaN), 0.0001f);
        assertEquals(0.90f, NarrationTuningPolicy.clampVolume(-1f), 0.0001f);
        assertEquals(0.60f, NarrationTuningPolicy.clampVolume(0.1f), 0.0001f);
        assertEquals(1.10f, NarrationTuningPolicy.clampVolume(2f), 0.0001f);
    }

    @Test
    public void appliesFactorsOnlyToNarrationWhenEnabled() {
        assertEquals(0.95f, NarrationTuningPolicy.speedFactor(true, 0.95f, true), 0.0001f);
        assertEquals(0.90f, NarrationTuningPolicy.volumeFactor(true, 0.90f, true), 0.0001f);
        assertEquals(1.0f, NarrationTuningPolicy.speedFactor(true, 0.95f, false), 0.0001f);
        assertEquals(1.0f, NarrationTuningPolicy.volumeFactor(true, 0.90f, false), 0.0001f);
        assertEquals(1.0f, NarrationTuningPolicy.speedFactor(false, 0.80f, true), 0.0001f);
        assertEquals(1.0f, NarrationTuningPolicy.volumeFactor(false, 0.80f, true), 0.0001f);
    }

    @Test
    public void describesDisabledAndFormattedPercentages() {
        assertEquals("已关闭", NarrationTuningPolicy.describe(false, 0.95f, 0.90f));
        assertEquals("旁白 95% 语速 / 90% 音量",
                NarrationTuningPolicy.describe(true, 0.95f, 0.90f));
        assertEquals("旁白 115% 语速 / 60% 音量",
                NarrationTuningPolicy.describe(true, 5f, 0.1f));
    }
}
