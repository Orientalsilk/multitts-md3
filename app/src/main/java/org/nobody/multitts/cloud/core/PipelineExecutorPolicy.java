package org.nobody.multitts.cloud.core;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 合成管线线程池纯工厂：宿主 JS、在线/云端预取、离线直通预取。
 * 离线预取单线程单元素级隔离，避免在线任务占满线程时拖慢下一句离线合成。
 */
public final class PipelineExecutorPolicy {

    public static final int PREFETCH_QUEUE_CAPACITY = 8;
    public static final int HOST_JS_MAX_THREADS = 6;
    public static final long HOST_JS_KEEPALIVE_SECONDS = 30L;

    private PipelineExecutorPolicy() {
    }

    public static ThreadPoolExecutor createHostJsExecutor(ThreadFactory factory) {
        return new ThreadPoolExecutor(0, HOST_JS_MAX_THREADS, HOST_JS_KEEPALIVE_SECONDS, TimeUnit.SECONDS,
                new SynchronousQueue<Runnable>(), factory, new ThreadPoolExecutor.AbortPolicy());
    }

    public static ThreadPoolExecutor createPrefetchExecutor(ThreadFactory factory) {
        return new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(PREFETCH_QUEUE_CAPACITY), factory,
                new ThreadPoolExecutor.AbortPolicy());
    }

    public static ThreadPoolExecutor createOfflinePrefetchExecutor(ThreadFactory factory) {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(4), factory, new ThreadPoolExecutor.AbortPolicy());
    }

    /** 取消预取任务，并在尚未开始执行时把它从队列移除，避免占住预取槽位。 */
    public static void cancelPrefetchFuture(ThreadPoolExecutor executor, Future<?> task) {
        if (task == null) return;
        try { task.cancel(true); } catch (Throwable ignored) {}
        if (executor != null && task instanceof Runnable) {
            try { executor.remove((Runnable) task); } catch (Throwable ignored) {}
        }
    }
}
