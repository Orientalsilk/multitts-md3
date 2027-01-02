package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.AnchorCastEngine;
import static org.junit.Assert.assertEquals;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/** perf178：多线程下摘要实例复用与缓存键/指纹结果保持完全一致。 */
public class PerformanceHotPathFix178Test {

    private static String hex(byte[] data, int maxBytes) {
        char[] table = "0123456789abcdef".toCharArray();
        int n = Math.min(maxBytes, data.length);
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) {
            int v = data[i] & 0xFF;
            sb.append(table[v >>> 4]).append(table[v & 0x0F]);
        }
        return sb.toString();
    }

    private static String independentSha256(String text, int maxBytes) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8));
        return hex(d, maxBytes);
    }

    private static String independentSha1(String text, int maxBytes) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-1")
                .digest(text.getBytes(StandardCharsets.UTF_8));
        return hex(d, maxBytes);
    }

    @Test
    public void digestKeysStayIdenticalAcrossThreadsAndRepeatedCalls() throws Exception {
        final String text = "林墨：这事我来办。";
        final String expectedParagraph = independentSha1(text, 10);
        final String expectedAnchor = text.length() + "-" + independentSha256(text, 12);
        final String expectedSpeakerKey = "speaker_gain_v2_"
                + independentSha256(text, 16);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                final int seed = t;
                tasks.add(() -> {
                    for (int i = 0; i < 200; i++) {
                        String s = seed % 2 == 0 ? text : text + i;
                        assertEquals(independentSha1(s, 10), SlidingWindowSpeakerCache.paragraphHash(s));
                        assertEquals(s.length() + "-" + independentSha256(s, 12),
                                AnchorCastEngine.fingerprint(s));
                        assertEquals("speaker_gain_v2_" + independentSha256(s, 16),
                                AudioPostProcessCallback.speakerGainPrefKey(s));
                    }
                    return null;
                });
            }
            List<Future<Void>> futures = pool.invokeAll(tasks);
            for (Future<Void> f : futures) f.get();
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertEquals(expectedParagraph, SlidingWindowSpeakerCache.paragraphHash(text));
        assertEquals(expectedAnchor, AnchorCastEngine.fingerprint(text));
        assertEquals(expectedSpeakerKey, AudioPostProcessCallback.speakerGainPrefKey(text));
    }
}
