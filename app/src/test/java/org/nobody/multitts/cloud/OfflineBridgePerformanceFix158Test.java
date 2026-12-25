package org.nobody.multitts.cloud;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import org.junit.Test;

/** fix158：离线桥接不再固定 100ms 轮询，缓存落盘异步化。 */
public class OfflineBridgePerformanceFix158Test {

    @Test
    public void asyncNativeCacheMemoryFirstThenDisk() throws Exception {
        CloudPcmCache.clear(null);
        File dir = Files.createTempDirectory("multi-tts-pcm-async-").toFile();
        try {
            long gen = CloudPcmCache.cacheGeneration();
            String key = CloudPcmCache.buildKey("spk_async", 1.0f, 1.0f, 0, "", "", "异步缓存测试");
            byte[] pcm = new byte[4096];
            for (int i = 0; i < pcm.length; i++) pcm[i] = (byte) (i * 31);

            assertTrue(CloudPcmCache.putNativeAsyncToDir(dir, key, 24000, pcm, gen));

            // 内存命中必须立即可用，不能等磁盘写完。
            CloudPcmCache.NativeEntry mem = CloudPcmCache.getNative(null, key, gen);
            assertNotNull(mem);
            assertEquals(24000, mem.sampleRate);
            assertArrayEquals(pcm, mem.pcm);

            File disk = new File(dir, key + ".pcm");
            long deadline = System.currentTimeMillis() + 3000L;
            while (!disk.exists() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            assertTrue("异步磁盘缓存应在后台落盘", disk.exists());
            assertTrue(disk.length() >= pcm.length + 8);
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
            CloudPcmCache.clear(null);
        }
    }

    @Test
    public void asyncNativeCacheRejectsStaleGeneration() throws Exception {
        CloudPcmCache.clear(null);
        File dir = Files.createTempDirectory("multi-tts-pcm-stale-").toFile();
        try {
            long oldGen = CloudPcmCache.cacheGeneration();
            CloudPcmCache.clear(null);
            byte[] pcm = new byte[] {1, 2, 3, 4};
            String key = CloudPcmCache.buildKey("spk_stale", 1.0f, 1.0f, 0, "", "", "旧代际");
            assertFalse(CloudPcmCache.putNativeAsyncToDir(dir, key, 24000, pcm, oldGen));
            assertFalse(new File(dir, key + ".pcm").exists());
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
            CloudPcmCache.clear(null);
        }
    }
}