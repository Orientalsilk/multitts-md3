package org.nobody.multitts.cloud;

import java.util.Map;
import org.nobody.multitts.cloud.core.EngineDisplayNamePolicy;
import org.nobody.multitts.cloud.core.EngineHealthPolicy;
import org.nobody.multitts.cloud.core.EngineHealthRuntime;

/**
 * 引擎健康度展示与兼容入口：并发状态表与状态转换已收口到
 * {@link EngineHealthRuntime} 与 {@link EngineHealthPolicy}，本类只保留既有静态 API 与展示文案。
 */
public final class EngineHealthMonitor {

    private static final EngineHealthRuntime RUNTIME = new EngineHealthRuntime(new EngineHealthRuntime.Clock() {
        @Override
        public long nowMs() {
            return System.currentTimeMillis();
        }
    });

    private EngineHealthMonitor() {}

    public static boolean isTimeoutError(String errorMsg) {
        return EngineHealthPolicy.isTimeoutError(errorMsg);
    }

    public static boolean isRateLimitOrServerError(String errorMsg) {
        return EngineHealthPolicy.isRateLimitOrServerError(errorMsg);
    }

    /** Cancel / interrupt / epoch-preempt errors must not trip the circuit breaker. */
    public static boolean isBenignFailure(String errorMsg) {
        return EngineHealthPolicy.isBenignFailure(errorMsg);
    }

    public static boolean isCircuitOpen(String key) {
        return RUNTIME.isCircuitOpen(key);
    }

    public static boolean tryAcquireRequest(String key) {
        return tryAcquireRequest(key, null);
    }

    public static boolean tryAcquireRequest(String key, Object requestOwner) {
        return RUNTIME.tryAcquireRequest(key, requestOwner);
    }

    public static long getRemainingCooldownSeconds(String key) {
        return RUNTIME.getRemainingCooldownSeconds(key);
    }

    public static void releaseProbe(String key) {
        releaseProbe(key, null);
    }

    public static void releaseProbe(String key, Object requestOwner) {
        RUNTIME.releaseProbe(key, requestOwner);
    }

    public static void recordSuccess(String key, long latencyMs) {
        recordSuccess(key, latencyMs, null);
    }

    public static void recordSuccess(String key, long latencyMs, Object requestOwner) {
        recordSuccess(key, latencyMs, requestOwner, false);
    }

    public static void recordSuccess(String key, long latencyMs, Object requestOwner, boolean isPreview) {
        RUNTIME.recordSuccess(key, latencyMs, requestOwner, isPreview);
    }

    public static void recordFailure(String key, String errorMsg) {
        recordFailure(key, errorMsg, null, false);
    }

    public static void recordFailure(String key, String errorMsg, Object requestOwner) {
        recordFailure(key, errorMsg, requestOwner, false);
    }

    public static void recordFailure(String key, String errorMsg, Object requestOwner, boolean isPreview) {
        RUNTIME.recordFailure(key, errorMsg, requestOwner, isPreview);
    }

    /** 单次超时后的短时软冷却（20s），避免紧接着的下一句重复撞向刚超时的引擎。 */
    public static boolean isInSoftCooldown(String key) {
        return RUNTIME.isInSoftCooldown(key);
    }

    public static long getRecommendedSoftTimeoutMs(String key, long configuredTimeoutMs) {
        return RUNTIME.getRecommendedSoftTimeoutMs(key, configuredTimeoutMs);
    }

    public static long getRemainingSoftCooldownSeconds(String key) {
        return RUNTIME.getRemainingSoftCooldownSeconds(key);
    }

    public static void resetAll() {
        RUNTIME.resetAll();
    }

    public static EngineHealthPolicy.Status getStatus(String key) {
        return RUNTIME.getStatus(key);
    }

    public static String formatBadge(String key) {
        return EngineHealthPolicy.formatBadge(
                RUNTIME.getStatus(key), RUNTIME.getRemainingCooldownSeconds(key));
    }

    /**
     * 当任意引擎处于熔断冷却或软冷却时，返回面向用户的可读降级提示；健康时返回空串。
     */
    public static String buildActiveFallbackBanner() {
        String bestKey = null;
        long bestRemain = 0L;
        for (Map.Entry<String, EngineHealthPolicy.Status> e : RUNTIME.snapshot().entrySet()) {
            String k = e.getKey();
            long cool = RUNTIME.getRemainingCooldownSeconds(k);
            if (cool <= 0L) cool = RUNTIME.getRemainingSoftCooldownSeconds(k);
            if (cool > bestRemain) {
                bestRemain = cool;
                bestKey = k;
            }
        }
        if (bestKey == null || bestRemain <= 0L) return "";
        return "引擎冷却中，朗读时将自动用离线兜底 · "
                + EngineDisplayNamePolicy.displayName(bestKey)
                + "（约 " + bestRemain + " 秒后自动探测恢复）";
    }

    public static String buildSummaryReport() {
        Map<String, EngineHealthPolicy.Status> snapshot = RUNTIME.snapshot();
        if (snapshot.isEmpty()) {
            return "暂无引擎运行记录（开始朗读或试听后自动统计耗时与健康状态）。";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, EngineHealthPolicy.Status> e : snapshot.entrySet()) {
            EngineHealthPolicy.Status s = e.getValue();
            sb.append("• ").append(EngineDisplayNamePolicy.displayName(e.getKey()))
                    .append("：")
                    .append(formatBadge(e.getKey()))
                    .append("（成功 ").append(s.successCount)
                    .append(" / 失败 ").append(s.failCount);
            if (s.ewmaLatencyMs > 0L) {
                sb.append(" · 均值 ").append(s.ewmaLatencyMs).append("ms");
            }
            sb.append("）");
            if (s.lastError != null && !s.lastError.isEmpty() && s.consecutiveFails > 0) {
                sb.append("\n  最近错误：").append(s.lastError);
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }
}
