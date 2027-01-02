package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import org.junit.Test;

public class ProbeSamplingPolicyTest {

    @Test
    public void stripsCloudPrefix() {
        assertNull(ProbeSamplingPolicy.stripCloudPrefix(null));
        assertEquals("volc", ProbeSamplingPolicy.stripCloudPrefix("cloud:volc"));
        assertEquals("volc_1", ProbeSamplingPolicy.stripCloudPrefix("volc_1"));
        assertEquals("cloud", ProbeSamplingPolicy.stripCloudPrefix("cloud"));
    }

    @Test
    public void normalizesProbeTextAndDuration() {
        assertEquals(ProbeSamplingPolicy.PROBE_TEXT, ProbeSamplingPolicy.normalizeProbeText(null));
        assertEquals("", ProbeSamplingPolicy.normalizeProbeText("   "));
        assertEquals("你好", ProbeSamplingPolicy.normalizeProbeText("  你好  "));
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 80; i++) longText.append('字');
        assertEquals(60, ProbeSamplingPolicy.normalizeProbeText(longText.toString()).length());
        assertEquals(1500, ProbeSamplingPolicy.clampProbeMs(0));
        assertEquals(1500, ProbeSamplingPolicy.clampProbeMs(-5));
        assertEquals(800, ProbeSamplingPolicy.clampProbeMs(800));
        assertEquals(4000, ProbeSamplingPolicy.clampProbeMs(9999));
    }

    @Test
    public void trimsProbePcmAndFormatsHeadBytes() {
        byte[] pcm = new byte[1000];
        // 24000Hz * 2B * 10ms / 1000 = 480 bytes
        byte[] cut = ProbeSamplingPolicy.trimProbePcm(pcm, 24000, 10);
        assertEquals(480, cut.length);
        assertArrayEquals(new byte[480], cut);
        byte[] shortPcm = new byte[100];
        assertSame(shortPcm, ProbeSamplingPolicy.trimProbePcm(shortPcm, 24000, 10));
        assertSame(pcm, ProbeSamplingPolicy.trimProbePcm(pcm, 24000, 1000));
        assertEquals("-", ProbeSamplingPolicy.headOf(null));
        assertEquals("-", ProbeSamplingPolicy.headOf(new byte[0]));
        assertEquals("{\"error\":\"bad", ProbeSamplingPolicy.headOf("{\"error\":\"bad".getBytes()));
        assertEquals("................", ProbeSamplingPolicy.headOf(new byte[]{0, 1, 2, 31, 127, (byte) 128, 10, 13, 9, 0, 0, 0, 0, 0, 0, 0}));
    }
}
