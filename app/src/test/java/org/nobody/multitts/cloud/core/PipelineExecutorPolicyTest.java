package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class PipelineExecutorPolicyTest {

    private static final ThreadFactory DAEMON = new ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "test-pool");
            t.setDaemon(true);
            return t;
        }
    };

    @Test
    public void hostJsExecutorUsesDirectHandoffAndSixThreadCeiling() {
        ThreadPoolExecutor ex = PipelineExecutorPolicy.createHostJsExecutor(DAEMON);
        try {
            assertEquals(0, ex.getCorePoolSize());
            assertEquals(PipelineExecutorPolicy.HOST_JS_MAX_THREADS, ex.getMaximumPoolSize());
            assertEquals(PipelineExecutorPolicy.HOST_JS_KEEPALIVE_SECONDS,
                    ex.getKeepAliveTime(TimeUnit.SECONDS));
            assertEquals(0, ex.getQueue().remainingCapacity());
            assertEquals(0, ex.getQueue().size());
        } finally {
            ex.shutdownNow();
        }
    }

    @Test
    public void prefetchExecutorsAreBoundedAndIsolated() {
        ThreadPoolExecutor online = PipelineExecutorPolicy.createPrefetchExecutor(DAEMON);
        ThreadPoolExecutor offline = PipelineExecutorPolicy.createOfflinePrefetchExecutor(DAEMON);
        try {
            assertEquals(4, online.getCorePoolSize());
            assertEquals(4, online.getMaximumPoolSize());
            assertEquals(PipelineExecutorPolicy.PREFETCH_QUEUE_CAPACITY, online.getQueue().remainingCapacity());
            assertEquals(1, offline.getCorePoolSize());
            assertEquals(1, offline.getMaximumPoolSize());
            assertEquals(4, offline.getQueue().remainingCapacity());
        } finally {
            online.shutdownNow();
            offline.shutdownNow();
        }
    }

    @Test
    public void cancelsAndRemovesQueuedPrefetchTask() throws Exception {
        ThreadPoolExecutor ex = PipelineExecutorPolicy.createOfflinePrefetchExecutor(DAEMON);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch queuedRan = new CountDownLatch(1);
        try {
            ex.execute(new Runnable() {
                @Override public void run() {
                    started.countDown();
                    try { release.await(); } catch (InterruptedException ignored) {}
                }
            });
            assertEquals(true, started.await(2, java.util.concurrent.TimeUnit.SECONDS));
            Future<?> queued = ex.submit(new Runnable() {
                @Override public void run() { queuedRan.countDown(); }
            });
            assertEquals(1, ex.getQueue().size());
            PipelineExecutorPolicy.cancelPrefetchFuture(ex, queued);
            assertEquals(0, ex.getQueue().size());
            assertEquals(true, queued.isCancelled());
            release.countDown();
            assertEquals(false, queuedRan.await(200, java.util.concurrent.TimeUnit.MILLISECONDS));
            PipelineExecutorPolicy.cancelPrefetchFuture(null, null);
        } finally {
            release.countDown();
            ex.shutdownNow();
        }
    }
}
