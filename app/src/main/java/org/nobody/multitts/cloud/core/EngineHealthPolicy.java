package org.nobody.multitts.cloud.core;

import java.util.Locale;

/**
 * 引擎健康度与轻量熔断纯状态机（不依赖 Android，时钟由调用方传入）：
 * 错误分类、半开探测所有权、熔断/软冷却、EWMA 延迟与自适应超时建议。
 */
public final class EngineHealthPolicy {

    public static final int FAIL_THRESHOLD = 3;
    public static final int RATE_LIMIT_THRESHOLD = 2;
    public static final long COOLDOWN_MS = 15_000L;
    public static final long RATE_LIMIT_COOLDOWN_MS = 60_000L;
    public static final long SOFT_COOLDOWN_MS = 20_000L;

    public static class Status {
        public long lastLatencyMs = -1L;
        public long ewmaLatencyMs = -1L;
        public long lastSuccessAtMs = 0L;
        public long lastFailAtMs = 0L;
        public long circuitOpenUntilMs = 0L;
        public long softCooldownUntilMs = 0L;
        public int consecutiveFails = 0;
        public boolean halfOpenProbeInFlight = false;
        Object halfOpenProbeOwner;
        public int successCount = 0;
        public int failCount = 0;
        public String lastError = "";
    }

    private EngineHealthPolicy() {}

    public static boolean isTimeoutError(String errorMsg) {
        if (errorMsg == null) return false;
        String m = errorMsg.toLowerCase(Locale.US);
        return m.contains("timeout") || m.contains("timed out") || m.contains("超时");
    }

    public static boolean isRateLimitOrServerError(String errorMsg) {
        if (errorMsg == null) return false;
        String m = errorMsg.toLowerCase(Locale.US);
        return m.contains("429") || m.contains("rate limit") || m.contains("too many")
                || m.contains("quota") || m.contains("500") || m.contains("502")
                || m.contains("503") || m.contains("504") || m.contains("http 5");
    }

    /** Cancel / interrupt / epoch-preempt errors must not trip the circuit breaker. */
    public static boolean isBenignFailure(String errorMsg) {
        if (errorMsg == null) return false;
        String m = errorMsg.toLowerCase(Locale.US);
        return m.contains("cancel") || m.contains("interrupted") || m.contains("中断")
                || m.contains("已取消") || m.contains("preempt") || m.contains("epoch");
    }

    public static boolean isCircuitOpen(Status s, long nowMs) {
        if (s == null) return false;
        return s.circuitOpenUntilMs > nowMs || s.halfOpenProbeInFlight;
    }

    public static boolean tryAcquireRequest(Status s, Object requestOwner, long nowMs) {
        if (s == null) return true;
        if (s.circuitOpenUntilMs > nowMs) return false;
        if (s.circuitOpenUntilMs > 0L) {
            if (s.halfOpenProbeInFlight) return false;
            s.consecutiveFails = Math.max(s.consecutiveFails, FAIL_THRESHOLD - 1);
            s.halfOpenProbeInFlight = true;
            s.halfOpenProbeOwner = requestOwner;
            return true;
        }
        return !s.halfOpenProbeInFlight;
    }

    public static long getRemainingCooldownSeconds(Status s, long nowMs) {
        if (s == null) return 0L;
        long diff = s.circuitOpenUntilMs - nowMs;
        return diff > 0 ? ((diff + 999L) / 1000L) : 0L;
    }

    public static void releaseProbe(Status s, Object requestOwner) {
        if (s == null) return;
        if (s.halfOpenProbeInFlight && s.halfOpenProbeOwner == requestOwner) {
            s.halfOpenProbeInFlight = false;
            s.halfOpenProbeOwner = null;
        }
    }

    public static void recordSuccess(Status s, long latencyMs, Object requestOwner,
                                     boolean isPreview, long nowMs) {
        if (isPreview) {
            releaseProbe(s, requestOwner);
            return;
        }
        if (s == null) return;
        if (s.halfOpenProbeInFlight && s.halfOpenProbeOwner != requestOwner) return;
        long lat = Math.max(1L, latencyMs);
        s.lastLatencyMs = lat;
        s.ewmaLatencyMs = (s.ewmaLatencyMs <= 0L)
                ? lat
                : Math.round(s.ewmaLatencyMs * 0.7 + lat * 0.3);
        s.lastSuccessAtMs = nowMs;
        s.consecutiveFails = 0;
        s.circuitOpenUntilMs = 0L;
        s.softCooldownUntilMs = 0L;
        s.halfOpenProbeInFlight = false;
        s.halfOpenProbeOwner = null;
        s.successCount++;
        s.lastError = "";
    }

    public static void recordFailure(Status s, String errorMsg, Object requestOwner,
                                     boolean isPreview, long nowMs) {
        if (isPreview) {
            releaseProbe(s, requestOwner);
            return;
        }
        if (s == null) return;
        if (s.halfOpenProbeInFlight && s.halfOpenProbeOwner != requestOwner) return;
        if (isBenignFailure(errorMsg)) {
            s.halfOpenProbeInFlight = false;
            s.halfOpenProbeOwner = null;
            return;
        }
        s.lastFailAtMs = nowMs;
        s.failCount++;
        s.consecutiveFails++;
        s.lastError = errorMsg != null ? errorMsg : "error";
        s.halfOpenProbeInFlight = false;
        s.halfOpenProbeOwner = null;
        boolean severe = isRateLimitOrServerError(errorMsg);
        int threshold = severe ? RATE_LIMIT_THRESHOLD : FAIL_THRESHOLD;
        long cooldown = severe ? RATE_LIMIT_COOLDOWN_MS : COOLDOWN_MS;
        if (isTimeoutError(errorMsg)) {
            s.softCooldownUntilMs = nowMs + SOFT_COOLDOWN_MS;
        }
        if (s.consecutiveFails >= threshold) {
            s.circuitOpenUntilMs = nowMs + cooldown;
        }
    }

    public static boolean isInSoftCooldown(Status s, long nowMs) {
        return s != null && s.softCooldownUntilMs > nowMs;
    }

    /** 基于该引擎近期 EWMA 耗时的建议软超时阈值（至少 3 次成功样本才收紧，避免冷启动误杀）。 */
    public static long getRecommendedSoftTimeoutMs(Status s, long configuredTimeoutMs) {
        long fallback = Math.max(6_000L, configuredTimeoutMs);
        if (s == null || s.successCount < 3 || s.ewmaLatencyMs <= 0L) return fallback;
        long adaptive = Math.max(10_000L, s.ewmaLatencyMs * 3L);
        return Math.min(fallback, adaptive);
    }

    public static long getRemainingSoftCooldownSeconds(Status s, long nowMs) {
        if (s == null) return 0L;
        long diff = s.softCooldownUntilMs - nowMs;
        return diff > 0 ? ((diff + 999L) / 1000L) : 0L;
    }

    public static String formatBadge(Status s, long remainingCooldownSec) {
        if (s == null || (s.successCount == 0 && s.failCount == 0)) {
            return "未测试";
        }
        if (remainingCooldownSec > 0) {
            return "熔断冷却 (" + remainingCooldownSec + "s)";
        }
        if (s.consecutiveFails > 0) {
            return "异常重试 (" + s.consecutiveFails + ")";
        }
        if (s.lastLatencyMs > 0) {
            return "正常 · " + s.lastLatencyMs + "ms";
        }
        return "正常";
    }
}
