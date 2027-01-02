package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class EngineHealthPolicyTest {

    @Test
    public void circuitOpensAfterThresholdAndClosesOnSuccess() {
        EngineHealthPolicy.Status s = new EngineHealthPolicy.Status();
        long t = 1_000L;
        assertTrue(EngineHealthPolicy.tryAcquireRequest(s, null, t));
        EngineHealthPolicy.recordFailure(s, "timeout", null, false, t);
        EngineHealthPolicy.recordFailure(s, "timeout", null, false, t);
        assertFalse(EngineHealthPolicy.isCircuitOpen(s, t));
        EngineHealthPolicy.recordFailure(s, "timeout", null, false, t);
        assertTrue(EngineHealthPolicy.isCircuitOpen(s, t));
        assertEquals(15L, EngineHealthPolicy.getRemainingCooldownSeconds(s, t));
        assertTrue(EngineHealthPolicy.isInSoftCooldown(s, t));
        // 半开探测：冷却结束后只放行一个请求
        long later = t + 16_000L;
        assertTrue(EngineHealthPolicy.tryAcquireRequest(s, "owner", later));
        assertFalse(EngineHealthPolicy.tryAcquireRequest(s, "other", later));
        EngineHealthPolicy.recordSuccess(s, 120L, "owner", false, later);
        assertFalse(EngineHealthPolicy.isCircuitOpen(s, later));
        assertEquals(120L, s.lastLatencyMs);
        assertEquals(1, s.successCount);
    }

    @Test
    public void rateLimitAndServerErrorsUseFasterCircuit() {
        EngineHealthPolicy.Status s = new EngineHealthPolicy.Status();
        long t = 5_000L;
        EngineHealthPolicy.recordFailure(s, "HTTP 429 rate limit", null, false, t);
        assertFalse(EngineHealthPolicy.isCircuitOpen(s, t));
        EngineHealthPolicy.recordFailure(s, "HTTP 502 bad gateway", null, false, t);
        assertTrue(EngineHealthPolicy.isCircuitOpen(s, t));
        assertEquals(60L, EngineHealthPolicy.getRemainingCooldownSeconds(s, t));
    }

    @Test
    public void previewAndBenignFailuresDoNotTripCircuit() {
        EngineHealthPolicy.Status s = new EngineHealthPolicy.Status();
        long t = 2_000L;
        EngineHealthPolicy.recordFailure(s, "timeout", null, true, t);
        assertEquals(0, s.failCount);
        EngineHealthPolicy.recordFailure(s, "Cancelled by user", null, false, t);
        assertEquals(0, s.failCount);
        assertTrue(EngineHealthPolicy.isBenignFailure("已取消合成"));
        assertFalse(EngineHealthPolicy.isBenignFailure("HTTP 502"));
    }

    @Test
    public void ewmaAndAdaptiveSoftTimeout() {
        EngineHealthPolicy.Status s = new EngineHealthPolicy.Status();
        long t = 10_000L;
        EngineHealthPolicy.recordSuccess(s, 2_000L, null, false, t);
        EngineHealthPolicy.recordSuccess(s, 2_000L, null, false, t);
        // 少于 3 次成功样本：直接回退到 configured（且不低于 6s）
        assertEquals(10_000L, EngineHealthPolicy.getRecommendedSoftTimeoutMs(s, 10_000L));
        assertEquals(6_000L, EngineHealthPolicy.getRecommendedSoftTimeoutMs(s, 4_000L));
        EngineHealthPolicy.recordSuccess(s, 2_000L, null, false, t);
        assertEquals(2_000L, s.ewmaLatencyMs);
        assertEquals(10_000L, EngineHealthPolicy.getRecommendedSoftTimeoutMs(s, 20_000L));
        // EWMA 走高后：min(fallback, max(10s, ewma*3))
        EngineHealthPolicy.Status slow = new EngineHealthPolicy.Status();
        EngineHealthPolicy.recordSuccess(slow, 5_000L, null, false, t);
        EngineHealthPolicy.recordSuccess(slow, 5_000L, null, false, t);
        EngineHealthPolicy.recordSuccess(slow, 5_000L, null, false, t);
        assertEquals(15_000L, EngineHealthPolicy.getRecommendedSoftTimeoutMs(slow, 30_000L));
        assertEquals(12_000L, EngineHealthPolicy.getRecommendedSoftTimeoutMs(slow, 12_000L));
    }

    @Test
    public void formatsBadgeStates() {
        EngineHealthPolicy.Status s = new EngineHealthPolicy.Status();
        assertEquals("未测试", EngineHealthPolicy.formatBadge(s, 0L));
        EngineHealthPolicy.recordFailure(s, "timeout", null, false, 1_000L);
        assertEquals("异常重试 (1)", EngineHealthPolicy.formatBadge(s, 0L));
        assertEquals("熔断冷却 (60s)", EngineHealthPolicy.formatBadge(s, 60L));
        EngineHealthPolicy.recordSuccess(s, 150L, null, false, 2_000L);
        assertEquals("正常 · 150ms", EngineHealthPolicy.formatBadge(s, 0L));
    }
}
