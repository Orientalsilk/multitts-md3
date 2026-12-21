package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Set;

/**
 * fix36：批量可采样判定必须"取不到宿主就返回空"，绝不能在 UI 线程路径上抛。
 * JVM 里没有宿主 Engine/Room，正好验证降级分支。
 */
public class ProbeabilityTest {

    @Test
    public void testEmptyInput() {
        assertTrue(VoiceProbeSampler.probeableCloudIds(null).isEmpty());
        assertTrue(VoiceProbeSampler.probeableCloudIds(Collections.<String>emptyList()).isEmpty());
    }

    @Test
    public void testNoHostEnginesDoesNotThrow() {
        Set<String> r = VoiceProbeSampler.probeableCloudIds(Arrays.asList("a", "cloud:b", ""));
        assertTrue(r.isEmpty());
    }

    /** fix42：`cloud:<引擎 code>` 必须能剥成引擎 code，否则 findSpeaker 永远匹配不到 → 每条都采样失败。 */
    @Test
    public void testStripCloudPrefix() {
        assertEquals("cloud_7fc25b7c", VoiceProbeSampler.stripCloudPrefix("cloud:cloud_7fc25b7c"));
        assertEquals("xfpeiyin_Alice_1", VoiceProbeSampler.stripCloudPrefix("xfpeiyin_Alice_1"));
        assertEquals("", VoiceProbeSampler.stripCloudPrefix("cloud:"));
        assertNull(VoiceProbeSampler.stripCloudPrefix(null));
    }
}
