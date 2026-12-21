package org.nobody.multitts.cloud;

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
}
