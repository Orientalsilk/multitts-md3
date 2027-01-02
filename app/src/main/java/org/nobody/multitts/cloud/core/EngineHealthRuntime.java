package org.nobody.multitts.cloud.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 引擎健康度运行时：按引擎键维护并发状态表，所有状态转换委托
 * {@link EngineHealthPolicy}，时钟由调用方注入，便于纯 JVM 测试与确定性回归。
 */
public final class EngineHealthRuntime {

    public interface Clock {
        long nowMs();
    }

    private final ConcurrentHashMap<String, EngineHealthPolicy.Status> stats = new ConcurrentHashMap<>();
    private final Clock clock;

    public EngineHealthRuntime(Clock clock) {
        this.clock = clock == null ? new Clock() {
            @Override
            public long nowMs() {
                return System.currentTimeMillis();
            }
        } : clock;
    }

    private static String normKey(String key) {
        if (key == null) return "default";
        String trimmed = key.trim();
        return trimmed.isEmpty() ? "default" : trimmed;
    }

    private EngineHealthPolicy.Status getOrCreate(String key) {
        String k = normKey(key);
        EngineHealthPolicy.Status s = stats.get(k);
        if (s == null) {
            EngineHealthPolicy.Status created = new EngineHealthPolicy.Status();
            EngineHealthPolicy.Status existing = stats.putIfAbsent(k, created);
            s = existing != null ? existing : created;
        }
        return s;
    }

    public boolean isCircuitOpen(String key) {
        EngineHealthPolicy.Status s = stats.get(normKey(key));
        if (s == null) return false;
        synchronized (s) {
            return EngineHealthPolicy.isCircuitOpen(s, clock.nowMs());
        }
    }

    public boolean tryAcquireRequest(String key, Object requestOwner) {
        EngineHealthPolicy.Status s = stats.get(normKey(key));
        if (s == null) return true;
        synchronized (s) {
            return EngineHealthPolicy.tryAcquireRequest(s, requestOwner, clock.nowMs());
        }
    }

    public long getRemainingCooldownSeconds(String key) {
        EngineHealthPolicy.Status s = stats.get(normKey(key));
        if (s == null) return 0L;
        synchronized (s) {
            return EngineHealthPolicy.getRemainingCooldownSeconds(s, clock.nowMs());
        }
    }

    public void releaseProbe(String key, Object requestOwner) {
        EngineHealthPolicy.Status s = stats.get(normKey(key));
        if (s == null) return;
        synchronized (s) {
            EngineHealthPolicy.releaseProbe(s, requestOwner);
        }
    }

    public void recordSuccess(String key, long latencyMs, Object requestOwner, boolean isPreview) {
        EngineHealthPolicy.Status s = getOrCreate(key);
        synchronized (s) {
            EngineHealthPolicy.recordSuccess(s, latencyMs, requestOwner, isPreview, clock.nowMs());
        }
    }

    public void recordFailure(String key, String errorMsg, Object requestOwner, boolean isPreview) {
        EngineHealthPolicy.Status s = getOrCreate(key);
        synchronized (s) {
            EngineHealthPolicy.recordFailure(s, errorMsg, requestOwner, isPreview, clock.nowMs());
        }
    }

    public boolean isInSoftCooldown(String key) {
        EngineHealthPolicy.Status s = stats.get(normKey(key));
        if (s == null) return false;
        synchronized (s) {
            return EngineHealthPolicy.isInSoftCooldown(s, clock.nowMs());
        }
    }

    public long getRecommendedSoftTimeoutMs(String key, long configuredTimeoutMs) {
        EngineHealthPolicy.Status s = stats.get(normKey(key));
        if (s == null) return Math.max(6_000L, configuredTimeoutMs);
        synchronized (s) {
            return EngineHealthPolicy.getRecommendedSoftTimeoutMs(s, configuredTimeoutMs);
        }
    }

    public long getRemainingSoftCooldownSeconds(String key) {
        EngineHealthPolicy.Status s = stats.get(normKey(key));
        if (s == null) return 0L;
        synchronized (s) {
            return EngineHealthPolicy.getRemainingSoftCooldownSeconds(s, clock.nowMs());
        }
    }

    public void resetAll() {
        stats.clear();
    }

    public EngineHealthPolicy.Status getStatus(String key) {
        return stats.get(normKey(key));
    }

    /** 返回当前状态的不可变快照，供展示、诊断与汇总使用。 */
    public Map<String, EngineHealthPolicy.Status> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(stats));
    }
}
