package org.nobody.multitts.cloud;

import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 并发与限流调度器（v15 升级版）：
 * 1. 按引擎 ID 与 API Key 双层限流（1..8 路），同一 Key 下多个音色/引擎共享配额防止 429。
 * 2. 6 线程守护预合成池，支持多引擎混用与长段落并发流式合成。
 */
public final class SynthesisLimiter {

    private static final ConcurrentHashMap<String, PermitPool> ENGINE_POOLS = new ConcurrentHashMap<>();
    private static final AtomicInteger THREAD_ID = new AtomicInteger(1);
    private static final ExecutorService PRE_SYNTHESIS_EXECUTOR = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "CloudTts-Worker-" + THREAD_ID.getAndIncrement());
        t.setDaemon(true);
        return t;
    });

    private SynthesisLimiter() {
    }

    private static final class PermitPool {
        final int maxPermits;
        final Semaphore semaphore;

        PermitPool(int maxPermits) {
            this.maxPermits = maxPermits;
            this.semaphore = new Semaphore(maxPermits, true);
        }
    }

    public static void acquire(String engineKey, int maxConcurrency) throws InterruptedException {
        int clamped = Math.max(1, Math.min(8, maxConcurrency));
        String key = engineKey != null ? engineKey : "default";
        PermitPool pool = ENGINE_POOLS.compute(key, (k, existing) ->
                (existing == null || existing.maxPermits != clamped) ? new PermitPool(clamped) : existing);
        pool.semaphore.acquire();
    }

    public static void release(String engineKey) {
        String key = engineKey != null ? engineKey : "default";
        PermitPool pool = ENGINE_POOLS.get(key);
        if (pool != null) {
            pool.semaphore.release();
        }
    }

    public static <T> Future<T> submitPreSynthesis(final String engineKey, final int maxConcurrency, final Callable<T> task) {
        return PRE_SYNTHESIS_EXECUTOR.submit(() -> {
            acquire(engineKey, maxConcurrency);
            try {
                return task.call();
            } finally {
                release(engineKey);
            }
        });
    }
}
