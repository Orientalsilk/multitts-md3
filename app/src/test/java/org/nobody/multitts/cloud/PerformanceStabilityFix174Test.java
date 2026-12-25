package org.nobody.multitts.cloud;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** fix174：预取与缓存热路径的稳定性和延迟修补（不依赖真机 Context）。 */
public class PerformanceStabilityFix174Test {

    private static final ThreadFactory SIMPLE_FACTORY = new ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "fix174-test");
            t.setDaemon(true);
            return t;
        }
    };

    @Test
    public void containsSeesMemoryEntryWithoutCountingHitsOrMisses() {
        CloudPcmCache.clear(null);
        long gen = CloudPcmCache.cacheGeneration();
        String key = CloudPcmCache.buildKey("spk_contains", 1f, 1f, 24000, "", "", "缓存探测");
        byte[] pcm = new byte[] {1, 2, 3, 4, 5, 6};

        assertFalse("未写入前应判定不存在", CloudPcmCache.contains(null, key, gen));
        assertTrue(CloudPcmCache.putNative(null, key, 24000, pcm, gen));

        long hitsBefore = CloudPcmCache.getSessionHits();
        long missesBefore = CloudPcmCache.getSessionMisses();
        assertTrue("仅检查存在，不能触发整段读取", CloudPcmCache.contains(null, key, gen));
        assertEquals("contains 不应增加命中计数", hitsBefore, CloudPcmCache.getSessionHits());
        assertEquals("contains 不应增加未命中计数", missesBefore, CloudPcmCache.getSessionMisses());

        assertFalse("旧代际不应判定为存在",
                CloudPcmCache.contains(null, key, gen - 1L));
        CloudPcmCache.clear(null);
    }

    @Test
    public void getNativeParsesMemoryEntryWithSinglePayloadCopy() {
        CloudPcmCache.clear(null);
        long gen = CloudPcmCache.cacheGeneration();
        String key = CloudPcmCache.buildKey("spk_native", 1f, 1f, 24000, "", "", "原生缓存解析");
        byte[] pcm = new byte[8192];
        for (int i = 0; i < pcm.length; i++) pcm[i] = (byte) (i * 17 + 3);
        assertTrue(CloudPcmCache.putNative(null, key, 24000, pcm, gen));

        CloudPcmCache.NativeEntry entry = CloudPcmCache.getNative(null, key, gen);
        assertNotNull(entry);
        assertEquals(24000, entry.sampleRate);
        assertArrayEquals(pcm, entry.pcm);

        // 返回给播放路径的 PCM 是独立副本，修改它不能污染下一句命中缓存。
        entry.pcm[0] ^= 0x55;
        CloudPcmCache.NativeEntry again = CloudPcmCache.getNative(null, key, gen);
        assertNotNull(again);
        assertEquals(pcm[0], again.pcm[0]);

        // 普通 get() 仍返回完整 MPC1 封装的副本，改它不能污染缓存。
        byte[] copy = CloudPcmCache.get(null, key, gen);
        assertNotNull(copy);
        assertTrue(copy.length > 8);
        assertArrayEquals(pcm, java.util.Arrays.copyOfRange(copy, 8, copy.length));
        copy[8] ^= 0x33;
        byte[] fresh = CloudPcmCache.get(null, key, gen);
        assertNotNull(fresh);
        assertArrayEquals(pcm, java.util.Arrays.copyOfRange(fresh, 8, fresh.length));
        CloudPcmCache.clear(null);
    }

    @Test
    public void getNativeRejectsStaleGenerationOrBadFormat() {
        CloudPcmCache.clear(null);
        long gen = CloudPcmCache.cacheGeneration();
        String key = CloudPcmCache.buildKey("spk_bad", 1f, 1f, 24000, "", "", "坏格式");
        assertTrue(CloudPcmCache.put(null, key, new byte[] {9, 8, 7, 6, 5, 4, 3, 2, 1}, gen));

        assertNull(CloudPcmCache.getNative(null, key, gen));
        assertNull(CloudPcmCache.getNative(null, key, gen - 1L));
        CloudPcmCache.clear(null);
    }

    @Test
    public void offlinePrefetchExecutorIsIsolatedFromCloudPrefetchPool() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch cloudBlocked = new CountDownLatch(1);
        ThreadPoolExecutor offline = DirectTtsPipeline.createOfflinePrefetchExecutor(SIMPLE_FACTORY);
        Thread cloudBlocker = new Thread(new Runnable() {
            @Override public void run() {
                cloudBlocked.countDown();
                try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            }
        });
        cloudBlocker.setDaemon(true);
        try {
            cloudBlocker.start();
            assertTrue(cloudBlocked.await(2, TimeUnit.SECONDS));

            Future<String> offlineTask = offline.submit(new java.util.concurrent.Callable<String>() {
                @Override public String call() { return "offline-ok"; }
            });
            // 在线预取池被阻塞时，离线预取线程仍应立即执行，不排在云端请求后面。
            assertEquals("offline-ok", offlineTask.get(2, TimeUnit.SECONDS));
            assertEquals(1, offline.getMaximumPoolSize());
            assertEquals(1, offline.getCorePoolSize());
            assertEquals(4, offline.getQueue().remainingCapacity());
        } finally {
            release.countDown();
            offline.shutdownNow();
            cloudBlocker.join(1000L);
        }
    }

    @Test
    public void offlinePrefetchExecutorRejectsOverflowInsteadOfUnboundedQueueing() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch running = new CountDownLatch(1);
        ThreadPoolExecutor offline = DirectTtsPipeline.createOfflinePrefetchExecutor(SIMPLE_FACTORY);
        try {
            offline.submit(new Runnable() {
                @Override public void run() {
                    running.countDown();
                    try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                }
            });
            assertTrue(running.await(2, TimeUnit.SECONDS));

            int accepted = 0;
            for (int i = 0; i < 4; i++) {
                Future<?> queued = offline.submit(new Runnable() {
                    @Override public void run() {}
                });
                assertNotNull(queued);
                accepted++;
            }
            assertEquals(4, accepted);
            boolean rejected = false;
            try {
                offline.submit(new Runnable() {
                    @Override public void run() {}
                });
            } catch (java.util.concurrent.RejectedExecutionException expected) {
                rejected = true;
            }
            assertTrue("队列满后应拒绝，避免无限堆积拖长延迟", rejected);
        } finally {
            release.countDown();
            offline.shutdownNow();
        }
    }
}