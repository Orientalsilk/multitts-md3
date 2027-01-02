package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import org.junit.Test;

/** 引擎健康度运行时：注入时钟、键归一、并发状态委托与快照隔离。 */
public class EngineHealthRuntimeTest {

    private static final class ManualClock implements EngineHealthRuntime.Clock {
        long now;

        @Override
        public long nowMs() {
            return now;
        }
    }

    @Test
    public void failureThresholdAndCooldownUseInjectedClock() {
        ManualClock clock = new ManualClock();
        clock.now = 1_000L;
        EngineHealthRuntime runtime = new EngineHealthRuntime(clock);

        runtime.recordFailure("EdgeTTS", "timeout", "req", false);
        assertEquals(1, runtime.getStatus("EdgeTTS").consecutiveFails);
        assertTrue(runtime.isInSoftCooldown("EdgeTTS"));

        clock.now = 22_000L;
        // 软冷却（20s）应已过期，但普通超时仍未达到 3 次熔断阈值
        assertFalse(runtime.isInSoftCooldown("EdgeTTS"));
        assertFalse(runtime.isCircuitOpen("EdgeTTS"));

        runtime.recordFailure("EdgeTTS", "timeout", "req", false);
        runtime.recordFailure("EdgeTTS", "timeout", "req", false);
        assertTrue(runtime.isCircuitOpen("EdgeTTS"));
        assertEquals(15L, runtime.getRemainingCooldownSeconds("EdgeTTS"));

        clock.now = 38_000L;
        assertFalse(runtime.isCircuitOpen("EdgeTTS"));
        assertTrue(runtime.tryAcquireRequest("EdgeTTS", "probe-owner"));
        assertFalse(runtime.tryAcquireRequest("EdgeTTS", "another"));
    }

    @Test
    public void probeOwnerAndSuccessResetState() {
        ManualClock clock = new ManualClock();
        clock.now = 1_000L;
        EngineHealthRuntime runtime = new EngineHealthRuntime(clock);
        runtime.recordFailure("xf", "HTTP 429 rate limit", "owner", false);
        runtime.recordFailure("xf", "HTTP 502 bad gateway", "owner", false);
        assertEquals(60L, runtime.getRemainingCooldownSeconds("xf"));

        clock.now = 61_000L;
        assertTrue(runtime.tryAcquireRequest("xf", "owner"));
        // 探针所有权不匹配的 release 不能释放别人的探针
        runtime.releaseProbe("xf", "other");
        assertFalse(runtime.tryAcquireRequest("xf", "other"));
        runtime.recordSuccess("xf", 120L, "owner", false);
        EngineHealthPolicy.Status status = runtime.getStatus("xf");
        assertNotNull(status);
        assertEquals(0, status.consecutiveFails);
        assertEquals(1, status.successCount);
        assertFalse(runtime.isCircuitOpen("xf"));
    }

    @Test
    public void keyNormalizationConnectsNullAndBlankToDefault() {
        ManualClock clock = new ManualClock();
        clock.now = 0L;
        EngineHealthRuntime runtime = new EngineHealthRuntime(clock);
        runtime.recordSuccess(null, 50L, null, false);
        runtime.recordSuccess("   ", 70L, null, false);
        assertEquals(2, runtime.getStatus("default").successCount);
        assertNull(runtime.getStatus("edge"));

        runtime.recordSuccess(" edge ", 80L, null, false);
        assertEquals(1, runtime.getStatus("edge").successCount);
        assertTrue(runtime.getStatus(" edge ") == runtime.getStatus("edge"));
    }

    @Test
    public void snapshotIsReadOnlyAndResetClearsAll() {
        ManualClock clock = new ManualClock();
        clock.now = 0L;
        EngineHealthRuntime runtime = new EngineHealthRuntime(clock);
        runtime.recordSuccess("a", 10L, null, false);
        Map<String, EngineHealthPolicy.Status> snapshot = runtime.snapshot();
        assertTrue(snapshot.containsKey("a"));
        try {
            snapshot.put("b", new EngineHealthPolicy.Status());
            throw new AssertionError("snapshot should be unmodifiable");
        } catch (UnsupportedOperationException expected) {
            // expected
        }
        runtime.resetAll();
        assertTrue(runtime.snapshot().isEmpty());
        assertNull(runtime.getStatus("a"));
    }
}
