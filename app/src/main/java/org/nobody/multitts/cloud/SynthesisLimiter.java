package org.nobody.multitts.cloud;

import android.os.Process;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 并发与限流调度器：
 * 1. 预合成线程池（8~16 线程，有界队列 64，AbortPolicy + 同步工作线程兜底）避免主线程网络 I/O。
 * 2. 关键后台线程池（2~4 线程，有界队列 32，AbortPolicy + 调用方显式恢复状态/提示）。
 * 3. 每个引擎复用稳定 PermitPool（60s 超时等待），动态缩放时不产生新旧信号量并行超限。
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
                        } catch (Exception ignored) {
                        }
                        r.run();
                    }, "CloudTts-Worker-" + THREAD_ID.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
        exec.allowCoreThreadTimeOut(true);
        PRE_SYNTHESIS_EXECUTOR = exec;
    }

    private static final AtomicInteger BG_THREAD_ID = new AtomicInteger(1);
    private static final ThreadPoolExecutor BACKGROUND_EXECUTOR;
    static {
        ThreadPoolExecutor bg = new ThreadPoolExecutor(
                2, 6, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(128),
                r -> {
                    Thread t = new Thread(r, "CloudTts-BG-" + BG_THREAD_ID.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                (r, executor) -> {
                    if (r instanceof Future<?>) {
                        ((Future<?>) r).cancel(false);
                    }
                    TtsDiagnostics.recordRuntimeWarning("SynthesisLimiter", "BACKGROUND_EXECUTOR saturated, task dropped");
                });
        bg.allowCoreThreadTimeOut(true);
        BACKGROUND_EXECUTOR = bg;
    }

    public static Future<?> submitBackground(Runnable task) {
        if (task == null) return null;
        return BACKGROUND_EXECUTOR.submit(task);
    }

    private static final AtomicInteger CRITICAL_BG_THREAD_ID = new AtomicInteger(1);
    private static final ThreadPoolExecutor CRITICAL_BACKGROUND_EXECUTOR;
    static {
        ThreadPoolExecutor crit = new ThreadPoolExecutor(
                2, 4, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(32),
                r -> {
                    Thread t = new Thread(r, "CloudTts-CritBG-" + CRITICAL_BG_THREAD_ID.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
        crit.allowCoreThreadTimeOut(true);
        CRITICAL_BACKGROUND_EXECUTOR = crit;
    }

    public static void runBackground(Runnable task) {
        if (task == null) return;
        BACKGROUND_EXECUTOR.execute(task);
    }

    /**
     * 关键后台任务（WebDAV 备份/恢复、模板补全、多音字保存）：独立 2~4 线程 + 有界队列(32) + AbortPolicy。
     */
    public static Future<?> submitCriticalBackground(Runnable task) {
        if (task == null) return null;
        return CRITICAL_BACKGROUND_EXECUTOR.submit(task);
    }

    public static boolean runCriticalBackground(Runnable task) {
        if (task == null) return false;
        try {
            CRITICAL_BACKGROUND_EXECUTOR.execute(task);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException rex) {
            TtsDiagnostics.recordRuntimeWarning("SynthesisLimiter", "CRITICAL_BACKGROUND_EXECUTOR saturated");
            return false;
        }
    }

    static int getCriticalBackgroundQueueRemainingCapacityForTest() {
        return CRITICAL_BACKGROUND_EXECUTOR.getQueue().remainingCapacity();
    }

    private SynthesisLimiter() {
    }

    public static final class PermitPool {
        private int maxPermits;
        private int inUse;

        PermitPool(int maxPermits) {
            this.maxPermits = maxPermits;
        }

        synchronized void setLimit(int limit) {
            maxPermits = limit;
            notifyAll();
        }

        static final long DEFAULT_ACQUIRE_TIMEOUT_MS = 60_000L;

        synchronized void acquire() throws InterruptedException {
            acquire(DEFAULT_ACQUIRE_TIMEOUT_MS);
        }

        synchronized void acquire(long timeoutMs) throws InterruptedException {
            long timeoutNs = TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));
            long deadlineNs = System.nanoTime() + timeoutNs;
            while (inUse >= maxPermits) {
                long remainingNs = deadlineNs - System.nanoTime();
                if (remainingNs <= 0L) {
                    throw new IllegalStateException("PermitPool acquire timeout after " + timeoutMs + "ms");
                }
                long waitMs = remainingNs / 1_000_000L;
                int waitNs = (int) (remainingNs % 1_000_000L);
                if (waitMs == 0L && waitNs == 0) waitNs = 1;
                wait(waitMs, waitNs);
            }
            inUse++;
        }

        synchronized void release() {
            if (inUse > 0) {
                inUse--;
                notifyAll();
            }
        }
    }

    public static PermitPool acquirePool(String engineKey, int maxConcurrency) throws InterruptedException {
        int clamped = Math.max(1, Math.min(8, maxConcurrency));
        String key = engineKey != null ? engineKey : "default";
        PermitPool pool = ENGINE_POOLS.compute(key, (k, existing) -> {
            PermitPool current = existing != null ? existing : new PermitPool(clamped);
            current.setLimit(clamped);
            return current;
        });
        pool.acquire();
        return pool;
    }

    public static void releasePool(PermitPool pool) {
        if (pool != null) {
            pool.release();
        }
    }

    public static void acquire(String engineKey, int maxConcurrency) throws InterruptedException {
        acquirePool(engineKey, maxConcurrency);
    }

    public static void release(String engineKey) {
        String key = engineKey != null ? engineKey : "default";
        PermitPool pool = ENGINE_POOLS.get(key);
        if (pool != null) {
            pool.release();
        }
    }

    static boolean cancelAndRemove(Future<?> task, ThreadPoolExecutor executor) {
        if (task == null) return false;
        task.cancel(true);
        return task instanceof Runnable && executor != null
                && executor.remove((Runnable) task);
    }

    static java.util.concurrent.RejectedExecutionHandler getPreSynthesisRejectionHandlerForTest() {
        return PRE_SYNTHESIS_EXECUTOR.getRejectedExecutionHandler();
    }

    static java.util.concurrent.RejectedExecutionHandler getBackgroundRejectionHandlerForTest() {
        return BACKGROUND_EXECUTOR.getRejectedExecutionHandler();
    }

    public static void cancelPreSynthesis(Future<?> task) {
        cancelAndRemove(task, PRE_SYNTHESIS_EXECUTOR);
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
