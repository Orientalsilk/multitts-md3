package org.nobody.multitts.cloud;

import android.os.Process;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 并发与限流调度器（v25 性能调优版）：
 * 1. 弹性线程池（4~16 线程，音频优先调度，CallerRunsPolicy 防拒绝）解决低并发阻塞饥饿死锁。
 * 2. acquirePool / releasePool 严格配对同一个 PermitPool 实例，消除动态调并发时的信号量超发竞态。
 */
public final class SynthesisLimiter {

    private static final ConcurrentHashMap<String, PermitPool> ENGINE_POOLS = new ConcurrentHashMap<>();
    private static final AtomicInteger THREAD_ID = new AtomicInteger(1);
    private static final ThreadPoolExecutor PRE_SYNTHESIS_EXECUTOR;
    static {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                8, 16, 45L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(64),
                r -> {
                    Thread t = new Thread(() -> {
                        try {
                            Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE);
                        } catch (Throwable ignored) {
                        }
                        r.run();
                    }, "CloudTts-Worker-" + THREAD_ID.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.CallerRunsPolicy());
        exec.allowCoreThreadTimeOut(true);
        PRE_SYNTHESIS_EXECUTOR = exec;
    }

    private SynthesisLimiter() {
    }

    public static final class PermitPool {
        final int maxPermits;
        final Semaphore semaphore;

        PermitPool(int maxPermits) {
            this.maxPermits = maxPermits;
            this.semaphore = new Semaphore(maxPermits, true);
        }
    }

    public static PermitPool acquirePool(String engineKey, int maxConcurrency) throws InterruptedException {
        int clamped = Math.max(1, Math.min(8, maxConcurrency));
        String key = engineKey != null ? engineKey : "default";
        PermitPool pool = ENGINE_POOLS.compute(key, (k, existing) ->
                (existing == null || existing.maxPermits != clamped) ? new PermitPool(clamped) : existing);
        pool.semaphore.acquire();
        return pool;
    }

    public static void releasePool(PermitPool pool) {
        if (pool != null) {
            pool.semaphore.release();
        }
    }

    public static void acquire(String engineKey, int maxConcurrency) throws InterruptedException {
        acquirePool(engineKey, maxConcurrency);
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
            PermitPool pool = acquirePool(engineKey, maxConcurrency);
            try {
                return task.call();
            } finally {
                releasePool(pool);
            }
        });
    }
}
