package org.nobody.multitts.cloud.core;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * fix117：自有线程池 / 重载执行器。
 *
 * <p>原宿主 h7.e.k() 是固定 5 线程 + SynchronousQueue + AbortPolicy，重载数据时
 * 池满直接把 RejectedExecutionException 抛到 UI 线程。现在我们的异步、重载、TTS 调度
 * 全部走自己的池，不再借宿主 h7.e；池满也有兜底，不会崩进程。</p>
 */
public final class TtsRuntime {

    private static final int TTS_THREADS = 6;
    private static final int IO_THREADS = 2;
    private static final int RELOAD_THREADS = 2;
    private static final long KEEP_ALIVE_SEC = 30L;

    private static final ThreadFactory TTS_FACTORY = named("mt-tts-", false);
    private static final ThreadFactory IO_FACTORY = named("mt-io-", true);
    private static final ThreadFactory RELOAD_FACTORY = named("mt-reload-", true);

    /** 池满/池已关时：不再抛异常，改用守护线程兜底执行。 */
    public static final class SafeFallbackHandler implements RejectedExecutionHandler {
        @Override
        public void rejectedExecution(Runnable r, ThreadPoolExecutor executor) {
            if (r == null) return;
            if (executor == null || executor.isShutdown()) {
                spawn(r, "mt-rejected-fallback");
                return;
            }
            try {
                Thread t = new Thread(r, "mt-pool-fallback");
                t.setDaemon(true);
                t.start();
            } catch (Throwable ignored) {
                // 极端情况下连线程都起不了，直接静默丢弃，绝不把异常抛给 UI 线程
            }
        }
    }

    private static final ThreadPoolExecutor TTS_POOL = new ThreadPoolExecutor(
            TTS_THREADS, TTS_THREADS, KEEP_ALIVE_SEC, TimeUnit.SECONDS,
            new SynchronousQueue<Runnable>(), TTS_FACTORY, new SafeFallbackHandler());

    private static final ThreadPoolExecutor IO_POOL = new ThreadPoolExecutor(
            IO_THREADS, IO_THREADS, KEEP_ALIVE_SEC, TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>(256), IO_FACTORY, new SafeFallbackHandler());

    private static final ThreadPoolExecutor RELOAD_POOL = new ThreadPoolExecutor(
            RELOAD_THREADS, RELOAD_THREADS, KEEP_ALIVE_SEC, TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>(128), RELOAD_FACTORY, new SafeFallbackHandler());

    private static final ScheduledExecutorService WATCHDOG =
            new ScheduledThreadPoolExecutor(1, named("mt-watchdog-", true));

    private static final AtomicInteger SCHEDULED_SEQ = new AtomicInteger();

    private TtsRuntime() {}

    public static ThreadPoolExecutor ttsPool() {
        return TTS_POOL;
    }

    public static ThreadPoolExecutor ioPool() {
        return IO_POOL;
    }

    public static ThreadPoolExecutor reloadPool() {
        return RELOAD_POOL;
    }

    public static ScheduledExecutorService watchdog() {
        return WATCHDOG;
    }

    public static Future<?> submitTts(Runnable task) {
        if (task == null) return null;
        try {
            return TTS_POOL.submit(task);
        } catch (Throwable t) {
            FutureTask<Void> ft = new FutureTask<>(task, null);
            spawn(ft, "mt-tts-rejected");
            return ft;
        }
    }

    public static Future<?> submitIo(Runnable task) {
        if (task == null) return null;
        try {
            return IO_POOL.submit(task);
        } catch (Throwable t) {
            FutureTask<Void> ft = new FutureTask<>(task, null);
            spawn(ft, "mt-io-rejected");
            return ft;
        }
    }

    public static Future<?> submitReload(Runnable task) {
        if (task == null) return null;
        try {
            return RELOAD_POOL.submit(task);
        } catch (Throwable t) {
            FutureTask<Void> ft = new FutureTask<>(task, null);
            spawn(ft, "mt-reload-rejected");
            return ft;
        }
    }

    /** 延迟任务；返回可取消 Future。 */
    public static java.util.concurrent.ScheduledFuture<?> schedule(Runnable task, long delayMs) {
        if (task == null) return null;
        try {
            return WATCHDOG.schedule(task, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isOwnPool(ExecutorService pool) {
        return pool == TTS_POOL || pool == IO_POOL || pool == RELOAD_POOL;
    }

    /** 诊断：当前自有池状态。 */
    public static String status() {
        return "tts=" + TTS_POOL.getActiveCount() + "/" + TTS_POOL.getPoolSize()
                + " io=" + IO_POOL.getActiveCount() + "/" + IO_POOL.getPoolSize()
                + " reload=" + RELOAD_POOL.getActiveCount() + "/" + RELOAD_POOL.getPoolSize()
                + " queued=" + RELOAD_POOL.getQueue().size()
                + " rejectedFallback=" + SafeFallbackHandler.class.getSimpleName();
    }

    /** 测试/诊断：等待当前已提交任务排空，最多 timeoutMs。 */
    public static boolean awaitIdle(long timeoutMs) {
        long end = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        while (System.currentTimeMillis() < end) {
            if (TTS_POOL.getActiveCount() == 0 && IO_POOL.getActiveCount() == 0
                    && RELOAD_POOL.getActiveCount() == 0 && RELOAD_POOL.getQueue().isEmpty()
                    && IO_POOL.getQueue().isEmpty()) {
                return true;
            }
            try { Thread.sleep(10L); } catch (InterruptedException ignored) { return false; }
        }
        return false;
    }

    private static ThreadFactory named(final String prefix, final boolean daemon) {
        return new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, prefix + SCHEDULED_SEQ.incrementAndGet());
                t.setDaemon(daemon);
                return t;
            }
        };
    }

    private static void spawn(Runnable r, String name) {
        try {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {}
    }
}