package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.PcmCaptureBuffer;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

import org.junit.Test;

/** fix159：分段 PCM 暂存器一次拼出 MPC1 缓存格式，避免多次整段拷贝。 */
public class PcmCaptureBufferFix159Test {

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    @Test
    public void chunksAssembleExactlyAndTrimOddTail() {
        byte[] a = new byte[] {1, 2, 3, 4};
        byte[] b = new byte[] {5, 6, 7};
        PcmCaptureBuffer buf = new PcmCaptureBuffer(1024);
        assertTrue(buf.append(a, 0, a.length));
        assertTrue(buf.append(b, 0, b.length));
        assertEquals(7L, buf.size());
        assertArrayEquals(concat(a, b), buf.toByteArray());

        byte[] wrapped = buf.toNativeWrapped(24000);
        assertNotNull(wrapped);
        assertEquals(8 + 6, wrapped.length);
        assertEquals('M', wrapped[0]);
        assertEquals('P', wrapped[1]);
        assertEquals('C', wrapped[2]);
        assertEquals('1', wrapped[3]);
        int rate = ((wrapped[4] & 0xFF) << 24) | ((wrapped[5] & 0xFF) << 16)
                | ((wrapped[6] & 0xFF) << 8) | (wrapped[7] & 0xFF);
        assertEquals(24000, rate);
        assertArrayEquals(concat(new byte[] {1, 2, 3, 4, 5, 6}), Arrays.copyOfRange(wrapped, 8, wrapped.length));
    }

    @Test
    public void overflowIsRejectedWithoutPartialPublish() {
        PcmCaptureBuffer buf = new PcmCaptureBuffer(8);
        assertTrue(buf.append(new byte[] {1, 2, 3, 4}, 0, 4));
        assertFalse(buf.append(new byte[] {5, 6, 7, 8, 9}, 0, 5));
        assertTrue(buf.isOverflowed());
        assertNull(buf.toNativeWrapped(24000));
        assertEquals(0, new PcmCaptureBuffer(8).toNativeWrapped(24000) == null ? 0 : 1);
    }

    @Test
    public void wrappedCaptureIsByteIdenticalToAsyncNativeCache() throws Exception {
        byte[] pcm = new byte[] {10, 20, 30, 40, 50, 60, 70, 80};
        PcmCaptureBuffer buf = new PcmCaptureBuffer(1024);
        assertTrue(buf.append(pcm, 0, 4));
        assertTrue(buf.append(pcm, 4, 4));
        byte[] wrapped = buf.toNativeWrapped(16000);
        assertNotNull(wrapped);

        File dir = Files.createTempDirectory("mt-capture-cache-").toFile();
        try {
            long gen = CloudPcmCache.cacheGeneration();
            CloudPcmCache.clear(null);
            gen = CloudPcmCache.cacheGeneration();
            String keyA = CloudPcmCache.buildKey("spk_a", 1f, 1f, 16000, "", "", "capture-wrap");
            String keyB = CloudPcmCache.buildKey("spk_b", 1f, 1f, 16000, "", "", "capture-native");
            assertTrue(CloudPcmCache.putWrappedNativeAsyncToDir(dir, keyA, wrapped, gen));
            assertTrue(CloudPcmCache.putNativeAsyncToDir(dir, keyB, 16000, pcm, gen));
            File fa = new File(dir, keyA + ".pcm");
            File fb = new File(dir, keyB + ".pcm");
            long deadline = System.currentTimeMillis() + 3000L;
            while ((!fa.exists() || !fb.exists()) && System.currentTimeMillis() < deadline) Thread.sleep(10L);
            assertTrue(fa.exists());
            assertTrue(fb.exists());
            assertArrayEquals(Files.readAllBytes(fb.toPath()), Files.readAllBytes(fa.toPath()));
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
            CloudPcmCache.clear(null);
        }
    }
}