package org.nobody.multitts.cloud;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * fix31：PoolGuard 的可用性——宿主类不在（单测环境就是这么个情况）时不能抛，
 * 池已关闭时 submit 必须自己起线程把活干完，绝不把异常扔回调用方。
 */
public class PoolGuardTest {

    @Test
    public void testStatusAndInstalledNeverThrowWithoutHost() {
        String status = PoolGuard.status();
        assertNotNull(status);
        assertFalse(status.isEmpty());
        // 测试 classpath 里没有 h7.e，必须是"取不到"而不是抛异常
        assertTrue(status.startsWith("取不到") || status.startsWith("非ThreadPoolExecutor"));
        assertFalse(PoolGuard.installed());
    }

    @Test
    public void testSubmitWithNullPoolRunsTask() throws Exception {
        final CountDownLatch done = new CountDownLatch(1);
        PoolGuard.submit(null, new Runnable() {
            @Override
            public void run() {
                done.countDown();
            }
        });
        assertTrue(done.await(3, TimeUnit.SECONDS));
    }

    @Test
    public void testSubmitOnShutdownPoolFallsBackToThread() throws Exception {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                1, 1, 1, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>());
        pool.shutdown();
        final AtomicBoolean ran = new AtomicBoolean(false);
        final CountDownLatch done = new CountDownLatch(1);
        PoolGuard.submit(pool, new Runnable() {
            @Override
            public void run() {
                ran.set(true);
                done.countDown();
            }
        });
        assertTrue(done.await(3, TimeUnit.SECONDS));
        assertTrue(ran.get());
    }
}
