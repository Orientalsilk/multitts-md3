package org.nobody.multitts.cloud;




import org.nobody.multitts.cloud.core.SonicPcmProcessor;
import org.nobody.multitts.cloud.core.Pcm16Framer;
import org.nobody.multitts.cloud.core.ContextProsodyAnalyzer;
import org.junit.Test;
import org.nobody.multitts.tts.engine.Engine;

import java.net.HttpURLConnection;
import java.net.URL;
import java.io.IOException;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.net.Socket;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.SynchronousQueue;

import static org.junit.Assert.*;

public class CloudTtsCoreTest {


    @Test
    public void testBufferedStreamAudioRejectsInvalidAndOversizedInput() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] small = new byte[] {1, 2, 3, 4};
        CloudAiTtsEngine.writeBoundedStreamAudio(out, small, 1, 2);
        assertArrayEquals(new byte[] {2, 3}, out.toByteArray());
        try {
            CloudAiTtsEngine.writeBoundedStreamAudio(out, small, -1, 2);
            fail("negative offset must be rejected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Invalid"));
        }
        java.io.ByteArrayOutputStream full = new java.io.ByteArrayOutputStream(
                CloudAiTtsEngine.MAX_BUFFERED_STREAM_AUDIO_BYTES);
        full.write(new byte[CloudAiTtsEngine.MAX_BUFFERED_STREAM_AUDIO_BYTES]);
        try {
            CloudAiTtsEngine.writeBoundedStreamAudio(full, new byte[] {1}, 0, 1);
            fail("oversized stream must be rejected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("32 MiB"));
        }
    }

    @Test
    public void testCancelledPreSynthesisTaskIsRemovedFromQueue() throws Exception {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(4));
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        try {
            executor.execute(() -> {
                workerStarted.countDown();
                try {
                    releaseWorker.await();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(workerStarted.await(5, TimeUnit.SECONDS));
            FutureTask<Void> queued = new FutureTask<>(() -> null);
            executor.execute(queued);
            assertEquals(1, executor.getQueue().size());

            assertTrue(SynthesisLimiter.cancelAndRemove(queued, executor));
            assertTrue(queued.isCancelled());
            assertEquals(0, executor.getQueue().size());
        } finally {
            releaseWorker.countDown();
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    public void testHalfOpenCircuitAllowsOnlyOneConcurrentProbe() throws Exception {
        EngineHealthMonitor.resetAll();
        EngineHealthMonitor.recordFailure("HalfOpen", "timeout");
        EngineHealthMonitor.recordFailure("HalfOpen", "timeout");
        org.nobody.multitts.cloud.core.EngineHealthPolicy.Status status = EngineHealthMonitor.getStatus("HalfOpen");
        assertNotNull(status);
        synchronized (status) {
            status.circuitOpenUntilMs = System.currentTimeMillis() - 1L;
        }

        final int workers = 24;
        final java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(workers);
        final java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        final AtomicInteger acquired = new AtomicInteger();
        java.util.List<Thread> threads = new java.util.ArrayList<>();
        for (int i = 0; i < workers; i++) {
            Thread thread = new Thread(() -> {
                ready.countDown();
                try {
                    start.await();
                    if (EngineHealthMonitor.tryAcquireRequest("HalfOpen")) acquired.incrementAndGet();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            threads.add(thread);
            thread.start();
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        for (Thread thread : threads) thread.join(5000L);
        assertEquals(1, acquired.get());
        assertTrue(EngineHealthMonitor.isCircuitOpen("HalfOpen"));

        EngineHealthMonitor.recordFailure("HalfOpen", "probe failed");
        assertTrue(EngineHealthMonitor.isCircuitOpen("HalfOpen"));
        assertTrue(EngineHealthMonitor.getRemainingCooldownSeconds("HalfOpen") > 0L);
    }

    @Test
    public void testStaleRequestCannotReleaseAnotherHalfOpenProbe() {
        EngineHealthMonitor.resetAll();
        EngineHealthMonitor.recordFailure("ProbeOwner", "timeout");
        EngineHealthMonitor.recordFailure("ProbeOwner", "timeout");
        org.nobody.multitts.cloud.core.EngineHealthPolicy.Status status = EngineHealthMonitor.getStatus("ProbeOwner");
        synchronized (status) {
            status.circuitOpenUntilMs = System.currentTimeMillis() - 1L;
        }

        Object staleRequest = new Object();
        Object activeProbe = new Object();
        assertTrue(EngineHealthMonitor.tryAcquireRequest("ProbeOwner", activeProbe));
        EngineHealthMonitor.releaseProbe("ProbeOwner", staleRequest);
        EngineHealthMonitor.recordFailure("ProbeOwner", "Cancelled", staleRequest);
        EngineHealthMonitor.recordSuccess("ProbeOwner", 80L, staleRequest);

        assertTrue(EngineHealthMonitor.isCircuitOpen("ProbeOwner"));
        assertFalse(EngineHealthMonitor.tryAcquireRequest("ProbeOwner", new Object()));
        EngineHealthMonitor.releaseProbe("ProbeOwner", activeProbe);
        assertTrue(EngineHealthMonitor.tryAcquireRequest("ProbeOwner", new Object()));
    }

    @Test
    public void testHalfOpenProbeSuccessClosesCircuitAndBenignFailureReleasesProbe() {
        EngineHealthMonitor.resetAll();
        EngineHealthMonitor.recordFailure("HalfOpenSuccess", "timeout");
        EngineHealthMonitor.recordFailure("HalfOpenSuccess", "timeout");
        org.nobody.multitts.cloud.core.EngineHealthPolicy.Status status = EngineHealthMonitor.getStatus("HalfOpenSuccess");
        synchronized (status) {
            status.circuitOpenUntilMs = System.currentTimeMillis() - 1L;
        }
        assertTrue(EngineHealthMonitor.tryAcquireRequest("HalfOpenSuccess"));
        assertFalse(EngineHealthMonitor.tryAcquireRequest("HalfOpenSuccess"));
        EngineHealthMonitor.recordFailure("HalfOpenSuccess", "Cancelled");
        assertFalse(EngineHealthMonitor.isCircuitOpen("HalfOpenSuccess"));
        assertTrue(EngineHealthMonitor.tryAcquireRequest("HalfOpenSuccess"));
        EngineHealthMonitor.recordSuccess("HalfOpenSuccess", 120L);
        assertFalse(EngineHealthMonitor.isCircuitOpen("HalfOpenSuccess"));
    }

    @Test
    public void testCloudTtsConfigCacheReturnsIndependentSnapshotsAndTracksEngineMutation() {
        Engine engine = new Engine("config-cache", "Cache test");
        engine.type = "http";
        engine.url = "https://api.example.test/v1";
        engine.param = "{\"providerType\":\"cloud_openai\",\"apiKey\":\"first-key\",\"model\":\"model-a\"}";

        CloudTtsConfig first = CloudTtsConfig.fromEngine(engine);
        assertEquals("first-key", first.apiKey);
        first.apiKey = "mutated-caller-value";
        first.model = "mutated-caller-model";

        CloudTtsConfig second = CloudTtsConfig.fromEngine(engine);
        assertEquals("first-key", second.apiKey);
        assertEquals("model-a", second.model);
        assertNotSame(first, second);

        engine.param = "{\"providerType\":\"cloud_openai\",\"apiKey\":\"second-key\",\"model\":\"model-b\"}";
        CloudTtsConfig updated = CloudTtsConfig.fromEngine(engine);
        assertEquals("second-key", updated.apiKey);
        assertEquals("model-b", updated.model);
    }

    @Test
    public void testPcmCacheStatsIgnoreTemporaryAndLegacyFiles() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "pcm-cache-stats-" + System.nanoTime());
        assertTrue(dir.mkdirs());
        try {
            writeTestFile(new File(dir, "a.pcm"), new byte[12]);
            writeTestFile(new File(dir, "b.pcm"), new byte[20]);
            writeTestFile(new File(dir, "active.tmp"), new byte[99]);
            writeTestFile(new File(dir, "legacy.bin"), new byte[50]);

            CloudPcmCache.DiskStats stats = CloudPcmCache.getDiskStats(dir);
            assertEquals(2, stats.entries);
            assertEquals(32L, stats.bytes);
        } finally {
            deleteTestTree(dir);
        }
    }

    @Test
    public void testPcmCacheRejectsReadAfterGenerationChanges() {
        String key = "generation-read-test";
        long beforeClear = CloudPcmCache.cacheGeneration();
        assertTrue(CloudPcmCache.put(null, key, new byte[]{1, 2, 3, 4}, beforeClear));
        assertNotNull(CloudPcmCache.get(null, key, beforeClear));

        CloudPcmCache.clear(null);

        assertFalse(CloudPcmCache.isGenerationCurrent(beforeClear));
        assertNull(CloudPcmCache.get(null, key, beforeClear));
        assertTrue(CloudPcmCache.isGenerationCurrent(CloudPcmCache.cacheGeneration()));
        assertNull(CloudPcmCache.get(null, key));
    }

    @Test
    public void testPcmCacheRejectsWriterStartedBeforeClear() {
        long oldGeneration = CloudPcmCache.cacheGeneration();
        CloudPcmCache.clear(null);
        assertFalse(CloudPcmCache.put(null, "stale-generation-key", new byte[]{1, 2}, oldGeneration));
        assertNull(CloudPcmCache.get(null, "stale-generation-key"));
        long currentGeneration = CloudPcmCache.cacheGeneration();
        assertTrue(CloudPcmCache.put(null, "current-generation-key", new byte[]{3, 4}, currentGeneration));
        assertArrayEquals(new byte[]{3, 4}, CloudPcmCache.get(null, "current-generation-key"));
        CloudPcmCache.clear(null);
    }

    @Test
    public void testPcmCacheRejectsStaleWriterEvictionAfterClear() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "pcm-cache-trim-generation-" + System.nanoTime());
        assertTrue(dir.mkdirs());
        try {
            long publishedGeneration = CloudPcmCache.cacheGeneration();
            CloudPcmCache.clear(null);

            // Publication may finish before clear(), while the same writer reaches
            // disk eviction only after clear() has completed.
            assertFalse(CloudPcmCache.trimDiskIfNeededIfCurrent(dir, publishedGeneration));
            assertTrue(CloudPcmCache.trimDiskIfNeededIfCurrent(
                    dir, CloudPcmCache.cacheGeneration()));
        } finally {
            deleteTestTree(dir);
        }
    }

    @Test
    public void testPcmCacheClearRejectsOlderInFlightWriter() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "pcm-cache-generation-" + System.nanoTime());
        assertTrue(dir.mkdirs());
        try {
            long oldGeneration = CloudPcmCache.cacheGeneration();
            File tmp = new File(dir, "pending.tmp");
            File target = new File(dir, "stale.pcm");
            writeTestFile(tmp, new byte[] {1, 2, 3, 4});

            CloudPcmCache.clear(null);
            assertFalse(CloudPcmCache.publishTempFileIfCurrent(tmp, target, oldGeneration));
            assertTrue(tmp.exists());
            assertFalse(target.exists());

            long currentGeneration = CloudPcmCache.cacheGeneration();
            assertTrue(CloudPcmCache.publishTempFileIfCurrent(tmp, target, currentGeneration));
            assertFalse(tmp.exists());
            assertTrue(target.exists());
        } finally {
            deleteTestTree(dir);
        }
    }

    @Test
    public void testPcmCacheClearPreservesActiveTemporaryFiles() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "pcm-cache-clear-" + System.nanoTime());
        assertTrue(dir.mkdirs());
        try {
            File pcm = new File(dir, "finished.pcm");
            File tmp = new File(dir, "active.tmp");
            File legacy = new File(dir, "legacy.bin");
            writeTestFile(pcm, new byte[8]);
            writeTestFile(tmp, new byte[8]);
            writeTestFile(legacy, new byte[8]);

            assertEquals(1, CloudPcmCache.clearDiskFiles(dir));
            assertFalse(pcm.exists());
            assertTrue(tmp.exists());
            assertTrue(legacy.exists());
        } finally {
            deleteTestTree(dir);
        }
    }

    private static void writeTestFile(File file, byte[] data) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(data);
        }
    }

    private static void deleteTestTree(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isDirectory()) deleteTestTree(file);
                else file.delete();
            }
        }
        dir.delete();
    }


    @Test
    public void testDialogueSegmentReflectionMetadataIsReused() {
        DialogueContextTracker.SegmentFields first =
                DialogueContextTracker.getSegmentFields(FakeSeg.class);
        DialogueContextTracker.SegmentFields second =
                DialogueContextTracker.getSegmentFields(FakeSeg.class);
        assertNotNull(first);
        assertSame(first, second);
        assertEquals("b", first.dialogue.getName());
        assertEquals("d", first.text.getName());
        assertEquals("f", first.hostRoleTag.getName());
    }

    @Test
    public void testSonicPcmProcessorChunkedAndOffsetInputMatchWholeBuffer() throws Exception {
        int sampleCount = 24000;
        byte[] source = new byte[sampleCount * 2];
        for (int i = 0; i < sampleCount; i++) {
            short sample = (short) (Math.sin(2.0 * Math.PI * 220.0 * i / 24000.0) * 12000.0);
            source[i * 2] = (byte) (sample & 0xFF);
            source[i * 2 + 1] = (byte) ((sample >>> 8) & 0xFF);
        }

        byte[] expected = new SonicPcmProcessor(24000, 1.35f, 1.1f)
                .processBytes(source, 0, source.length, true);

        byte[] wrapped = new byte[source.length + 6];
        System.arraycopy(source, 0, wrapped, 3, source.length);
        SonicPcmProcessor chunked = new SonicPcmProcessor(24000, 1.35f, 1.1f);
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        int offset = 3;
        int remaining = source.length;
        while (remaining > 0) {
            int length = Math.min(2048, remaining);
            byte[] part = chunked.processBytes(wrapped, offset, length, false);
            output.write(part);
            offset += length;
            remaining -= length;
        }
        output.write(chunked.processBytes(null, 0, 0, true));
        assertArrayEquals(expected, output.toByteArray());
    }

    @Test
    public void testRoleProsodyComparisonUsesOneResolvedOverrideSnapshot() {
        java.util.Map<String, RoleProsodyManager.Override> overrides = new java.util.HashMap<>();
        overrides.put("角色甲", new RoleProsodyManager.Override(5.0f, -2.0f, 80));
        overrides.put("角色乙", new RoleProsodyManager.Override(5.0f, -2.0f, 80));
        assertTrue(RoleProsodyManager.hasSameEffectiveProsody(
                overrides, "角色甲", "角色乙", "voice-a", 50.0f, 50.0f));

        overrides.put("角色乙", new RoleProsodyManager.Override(5.0f, -2.0f, 120));
        assertFalse(RoleProsodyManager.hasSameEffectiveProsody(
                overrides, "角色甲", "角色乙", "voice-a", 50.0f, 50.0f));

        overrides.remove("角色乙");
        overrides.put("voice-a", new RoleProsodyManager.Override(0.0f, 0.0f, 0));
        assertFalse(RoleProsodyManager.hasSameEffectiveProsody(
                overrides, "角色甲", "角色乙", "voice-a", 50.0f, 50.0f));
    }

    @Test
    public void testSpeakerGainKeySeparatesSameNamedVoicesAcrossEngines() {
        Engine engineA = new Engine("engine-a", "Cloud A");
        engineA.type = "cloud";
        Engine engineB = new Engine("engine-b", "Cloud B");
        engineB.type = "cloud";
        org.nobody.multitts.tts.speaker.Speaker voiceA =
                new org.nobody.multitts.tts.speaker.Speaker();
        voiceA.id = "voice-1";
        voiceA.name = "同名音色";
        org.nobody.multitts.tts.speaker.Speaker voiceB =
                new org.nobody.multitts.tts.speaker.Speaker();
        voiceB.id = "voice-2";
        voiceB.name = "同名音色";

        String keyA = DirectTtsPipeline.buildSpeakerGainKey(engineA, voiceA);
        String keyB = DirectTtsPipeline.buildSpeakerGainKey(engineB, voiceA);
        String keyC = DirectTtsPipeline.buildSpeakerGainKey(engineA, voiceB);
        assertNotEquals(keyA, keyB);
        assertNotEquals(keyA, keyC);

        org.nobody.multitts.tts.speaker.Speaker sameVoice =
                new org.nobody.multitts.tts.speaker.Speaker();
        sameVoice.id = "voice-1";
        sameVoice.name = "renamed display label";
        assertEquals(keyA, DirectTtsPipeline.buildSpeakerGainKey(engineA, sameVoice));
    }

    @Test
    public void testSpeakerGainCacheEvictsOnlyLeastRecentlyUsedVoice() {
        AudioPostProcessCallback.SpeakerGainCache cache =
                new AudioPostProcessCallback.SpeakerGainCache(2);
        cache.put("engine-a:voice-1", 0.8f);
        cache.put("engine-b:voice-1", 1.1f);
        assertEquals(Float.valueOf(0.8f), cache.get("engine-a:voice-1"));
        cache.put("engine-c:voice-1", 0.9f);

        assertEquals(2, cache.size());
        assertEquals(Float.valueOf(0.8f), cache.get("engine-a:voice-1"));
        assertNull(cache.get("engine-b:voice-1"));
        assertEquals(Float.valueOf(0.9f), cache.get("engine-c:voice-1"));

        cache.clear();
        assertEquals(0, cache.size());
    }

    @Test
    public void testInsertedSilenceFadesOutPreviousPcmSampleWithoutHardCut() {
        int sampleRate = 24000;
        int channels = 2;
        int totalBytes = sampleRate * 12 / 1000 * channels * 2;
        byte[] silence = AudioPostProcessCallback.buildFadeOutSilence(
                sampleRate, channels, totalBytes, 12000, -8000);

        int firstLeft = (short) ((silence[0] & 0xFF) | ((silence[1] & 0xFF) << 8));
        int firstRight = (short) ((silence[2] & 0xFF) | ((silence[3] & 0xFF) << 8));
        assertTrue("first left sample should remain close to the previous sample",
                firstLeft > 11000 && firstLeft < 12000);
        assertTrue("first right sample should remain close to the previous sample",
                firstRight < -7300 && firstRight > -8000);

        int lastFadeFrame = (sampleRate * 6 / 1000) - 1;
        int lastFadeOffset = lastFadeFrame * channels * 2;
        assertEquals(0, silence[lastFadeOffset]);
        assertEquals(0, silence[lastFadeOffset + 1]);
        assertEquals(0, silence[lastFadeOffset + 2]);
        assertEquals(0, silence[lastFadeOffset + 3]);
        for (int i = sampleRate * 6 / 1000 * channels * 2; i < silence.length; i++) {
            assertEquals("remaining pause must be digital silence", 0, silence[i]);
        }
    }

    @Test
    public void testRmsGainSmoothingIsIndependentOfCallbackChunkSize() {
        float tenMs = applyGainChunks(1.0f, 0.70f, 240, 20);
        float twentyMs = applyGainChunks(1.0f, 0.70f, 480, 10);
        float fortyMs = applyGainChunks(1.0f, 0.70f, 960, 5);
        assertEquals(twentyMs, tenMs, 0.00001f);
        assertEquals(twentyMs, fortyMs, 0.00001f);

        float risingTenMs = applyGainChunks(0.80f, 1.30f, 240, 20);
        float risingFortyMs = applyGainChunks(0.80f, 1.30f, 960, 5);
        assertEquals(risingTenMs, risingFortyMs, 0.00001f);
    }

    private static float applyGainChunks(float initialGain, float desiredGain,
                                         int sampleValuesPerChunk, int chunks) {
        float gain = initialGain;
        for (int i = 0; i < chunks; i++) {
            gain = AudioPostProcessCallback.smoothRmsGain(
                    gain, desiredGain, sampleValuesPerChunk, 24000, 1, true);
        }
        return gain;
    }


    private static final class TestHttpConnection extends HttpURLConnection {
        final AtomicBoolean disconnected = new AtomicBoolean(false);

        TestHttpConnection() throws Exception {
            super(new URL("http://127.0.0.1/"));
        }

        @Override public void disconnect() { disconnected.set(true); }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() throws IOException {}
    }

    @Test
    public void testConnectionRegisteredBeforeCancellationIsDisconnected() throws Exception {
        Set<HttpURLConnection> active = ConcurrentHashMap.newKeySet();
        TestHttpConnection conn = new TestHttpConnection();
        assertTrue(CloudAiTtsEngine.registerConnection(active, conn, false, 0L, 0L));
        for (HttpURLConnection pending : active) pending.disconnect();
        active.clear();
        assertTrue(conn.disconnected.get());
    }

    @Test
    public void testConnectionRegisteredAfterCancellationIsImmediatelyDisconnected() throws Exception {
        Set<HttpURLConnection> active = ConcurrentHashMap.newKeySet();
        TestHttpConnection conn = new TestHttpConnection();
        assertFalse(CloudAiTtsEngine.registerConnection(active, conn, true, 1L, 0L));
        assertTrue(conn.disconnected.get());
        assertTrue(active.isEmpty());
    }

    @Test
    public void testConnectionRegisteredWithWildcardEpochSucceedsWhenNotCancelled() throws Exception {
        Set<HttpURLConnection> active = ConcurrentHashMap.newKeySet();
        TestHttpConnection conn = new TestHttpConnection();
        assertTrue(CloudAiTtsEngine.registerConnection(active, conn, false, 0L, -1L));
        assertFalse(conn.disconnected.get());
        assertEquals(1, active.size());
    }


    @Test
    public void testEdgeSocketRegisteredBeforeCancelIsClosed() throws Exception {
        EdgeFreeTtsClient client = new EdgeFreeTtsClient();
        Socket socket = new Socket();
        assertTrue(client.registerActiveSocket(socket));
        client.cancel();
        assertTrue(socket.isClosed());
    }

    @Test
    public void testEdgeSocketRegisteredAfterCancelIsClosedImmediately() throws Exception {
        EdgeFreeTtsClient client = new EdgeFreeTtsClient();
        client.cancel();
        Socket socket = new Socket();
        assertFalse(client.registerActiveSocket(socket));
        assertTrue(socket.isClosed());
    }


    @Test
    public void testPrefetchExecutorHasBoundedQueue() {
        ThreadPoolExecutor executor = DirectTtsPipeline.createPrefetchExecutor(new ThreadFactory() {
            @Override public Thread newThread(Runnable r) { return new Thread(r); }
        });
        try {
            assertEquals(4, executor.getCorePoolSize());
            assertEquals(4, executor.getMaximumPoolSize());
            assertEquals(8, executor.getQueue().remainingCapacity());
            assertTrue(executor.getRejectedExecutionHandler() instanceof ThreadPoolExecutor.AbortPolicy);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void testHostJsExecutorHasHardThreadLimitAndNoBacklogQueue() {
        ThreadPoolExecutor executor = DirectTtsPipeline.createHostJsExecutor(new ThreadFactory() {
            @Override public Thread newThread(Runnable r) { return new Thread(r); }
        });
        try {
            // fix106：在线 JS 4 路预取 + 主段 + 离线直通段，上限 6 仍是无排队硬上限
            assertEquals(6, executor.getMaximumPoolSize());
            assertTrue(executor.getQueue() instanceof SynchronousQueue);
            assertTrue(executor.getRejectedExecutionHandler() instanceof ThreadPoolExecutor.AbortPolicy);
        } finally {
            executor.shutdownNow();
        }
    }


    @Test
    public void testHostInvocationRestoresOriginalSampleRate() {
        class RuntimeWithRate {
            public int f = 44100;
        }
        RuntimeWithRate runtime = new RuntimeWithRate();
        AtomicBoolean invoked = new AtomicBoolean(false);

        DirectTtsPipeline.runHostInvocationWithSampleRate(runtime, new AtomicBoolean(false), 24000, () -> {
            assertEquals(24000, runtime.f);
            invoked.set(true);
        });

        assertTrue(invoked.get());
        assertEquals("runtime sample rate must be restored after host synthesis", 44100, runtime.f);
    }

    @Test
    public void testHostInvocationDoesNotChangeSampleRateWhenAlreadyCancelled() {
        class RuntimeWithRate {
            public int f = 48000;
        }
        RuntimeWithRate runtime = new RuntimeWithRate();
        AtomicBoolean invoked = new AtomicBoolean(false);

        DirectTtsPipeline.runHostInvocationWithSampleRate(runtime, new AtomicBoolean(true), 22050,
                () -> invoked.set(true));

        assertFalse(invoked.get());
        assertEquals(48000, runtime.f);
    }

    @Test
    public void testCloudSinkCallbackEpochRejectsCancelledAndStaleRequests() {
        assertTrue(CloudAiTtsEngine.isRequestCallbackCurrent(false, 7L, 7L));
        assertFalse(CloudAiTtsEngine.isRequestCallbackCurrent(true, 7L, 7L));
        assertFalse(CloudAiTtsEngine.isRequestCallbackCurrent(false, 8L, 7L));
    }

    @Test
    public void testHostInvocationsOnSameRuntimeObjectAreSerialized() throws Exception {
        final Object runtime = new Object();
        final AtomicInteger active = new AtomicInteger(0);
        final AtomicInteger maxActive = new AtomicInteger(0);
        final CountDownLatch start = new CountDownLatch(2);
        Runnable invocation = () -> DirectTtsPipeline.runHostInvocationLocked(runtime, new AtomicBoolean(false), () -> {
            int now = active.incrementAndGet();
            maxActive.updateAndGet(previous -> Math.max(previous, now));
            start.countDown();
            try { Thread.sleep(80L); } catch (InterruptedException ignored) {}
            active.decrementAndGet();
        });
        Thread first = new Thread(invocation);
        Thread second = new Thread(invocation);
        first.start();
        second.start();
        first.join(2000L);
        second.join(2000L);
        assertFalse(first.isAlive());
        assertFalse(second.isAlive());
        assertEquals(1, maxActive.get());
        assertEquals(0, active.get());
    }

    @Test
    public void testCancelledHostInvocationWaitingForRuntimeLockIsSkipped() throws Exception {
        final Object runtime = new Object();
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicBoolean invoked = new AtomicBoolean(false);
        final CountDownLatch waiting = new CountDownLatch(1);
        Thread holder = new Thread(() -> DirectTtsPipeline.runHostInvocationLocked(
                runtime, new AtomicBoolean(false), () -> {
                    waiting.countDown();
                    try { Thread.sleep(150L); } catch (InterruptedException ignored) {}
                }));
        holder.start();
        assertTrue(waiting.await(1, TimeUnit.SECONDS));
        Thread queued = new Thread(() -> DirectTtsPipeline.runHostInvocationLocked(
                runtime, cancelled, () -> invoked.set(true)));
        queued.start();
        Thread.sleep(30L);
        cancelled.set(true);
        holder.join(1000L);
        queued.join(1000L);
        assertFalse(holder.isAlive());
        assertFalse(queued.isAlive());
        assertFalse("cancelled invocation must not start after acquiring the runtime lock", invoked.get());
    }

    @Test
    public void testInterruptedHostInvocationWaitingForRuntimeLockExitsPromptly() throws Exception {
        final Object runtime = new Object();
        final CountDownLatch holderStarted = new CountDownLatch(1);
        final CountDownLatch releaseHolder = new CountDownLatch(1);
        final CountDownLatch waiterFinished = new CountDownLatch(1);
        final AtomicBoolean waiterInvoked = new AtomicBoolean(false);
        Thread holder = new Thread(() -> DirectTtsPipeline.runHostInvocationLocked(
                runtime, new AtomicBoolean(false), () -> {
                    holderStarted.countDown();
                    try { releaseHolder.await(2, TimeUnit.SECONDS); }
                    catch (InterruptedException ignored) {}
                }));
        holder.start();
        assertTrue(holderStarted.await(1, TimeUnit.SECONDS));
        Thread waiter = new Thread(() -> {
            try {
                DirectTtsPipeline.runHostInvocationLocked(runtime, new AtomicBoolean(false),
                        () -> waiterInvoked.set(true));
            } finally {
                waiterFinished.countDown();
            }
        });
        waiter.start();
        Thread.sleep(40L);
        waiter.interrupt();
        assertTrue("cancelled lock waiter must exit without waiting for host call", waiterFinished.await(500, TimeUnit.MILLISECONDS));
        assertFalse(waiterInvoked.get());
        releaseHolder.countDown();
        holder.join(1000L);
        waiter.join(1000L);
        assertFalse(holder.isAlive());
        assertFalse(waiter.isAlive());
    }

    @Test
    public void testCancelledQueuedHostTaskIsRemovedAndUnregistered() throws Exception {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(2));
        Set<Object> active = ConcurrentHashMap.newKeySet();
        Object marker = new Object();
        CountDownLatch release = new CountDownLatch(1);
        executor.execute(() -> {
            try { release.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        });
        FutureTask<Void> queued = new FutureTask<>(() -> null);
        active.add(marker);
        executor.execute(queued);

        DirectTtsPipeline.cancelHostTask(executor, queued, active, marker);

        assertTrue(queued.isCancelled());
        assertTrue(executor.getQueue().isEmpty());
        assertFalse(active.contains(marker));
        release.countDown();
        executor.shutdownNow();
    }

    @Test
    public void testCancelledRunningHostTaskStaysRegisteredUntilWorkerExits() throws Exception {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(1));
        Set<Object> active = ConcurrentHashMap.newKeySet();
        Object marker = new Object();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FutureTask<Void> running = new FutureTask<>(new Runnable() {
            @Override public void run() {
                started.countDown();
                try {
                    // Model a host/JS call that does not stop merely because its worker is interrupted.
                    while (release.getCount() > 0L) {
                        try { release.await(100, TimeUnit.MILLISECONDS); }
                        catch (InterruptedException ignored) {}
                    }
                } finally {
                    active.remove(marker);
                }
            }
        }, null);
        active.add(marker);
        executor.execute(running);
        assertTrue(started.await(1, TimeUnit.SECONDS));

        DirectTtsPipeline.cancelHostTask(executor, running, active, marker);

        assertTrue(running.isCancelled());
        assertTrue("running host call must remain globally abortable until it exits", active.contains(marker));
        release.countDown();
        long deadline = System.currentTimeMillis() + 1000L;
        while (active.contains(marker) && System.currentTimeMillis() < deadline) Thread.sleep(10L);
        assertFalse(active.contains(marker));
        executor.shutdownNow();
    }

    @Test
    public void testCancelledPrefetchFutureIsRemovedFromQueue() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(2));
        try {
            FutureTask<Void> queued = new FutureTask<>(new Callable<Void>() {
                @Override public Void call() { return null; }
            });
            assertTrue(executor.getQueue().offer(queued));
            DirectTtsPipeline.cancelPrefetchFuture(executor, queued);
            assertTrue(queued.isCancelled());
            assertTrue(executor.getQueue().isEmpty());
        } finally {
            executor.shutdownNow();
        }
    }


    @Test
    public void testPcmCacheKeyPreservesHundredthSpeedAndPitchPrecision() {
        String base = CloudPcmCache.buildKey("speaker", 1.00f, 1.00f, 24000, "", "", "测试文本");
        String speed = CloudPcmCache.buildKey("speaker", 1.04f, 1.00f, 24000, "", "", "测试文本");
        String pitch = CloudPcmCache.buildKey("speaker", 1.00f, 1.04f, 24000, "", "", "测试文本");
        String same = CloudPcmCache.buildKey("speaker", 1.00f, 1.00f, 24000, "", "", "测试文本");
        assertNotNull(base);
        assertNotEquals(base, speed);
        assertNotEquals(base, pitch);
        assertEquals(base, same);
    }

    @Test
    public void testNormalizeHttpSpeedAndPitch() {
        assertEquals(1.0f, CloudAiTtsEngine.normalizeHttpSpeed(50.0f), 0.001f);
        assertEquals(1.5f, CloudAiTtsEngine.normalizeHttpSpeed(75.0f), 0.001f);
        assertEquals(1.0f, CloudAiTtsEngine.normalizeHttpSpeed(1.0f), 0.001f);
        assertEquals(0.25f, CloudAiTtsEngine.normalizeHttpSpeed(0.1f), 0.001f);

        assertEquals(1.0f, CloudAiTtsEngine.normalizePitchRatio(50.0f), 0.001f);
        assertEquals(1.5f, CloudAiTtsEngine.normalizePitchRatio(75.0f), 0.001f);
        assertEquals(0.5f, CloudAiTtsEngine.normalizePitchRatio(25.0f), 0.001f);
        assertEquals(1.0f, CloudAiTtsEngine.normalizePitchRatio(1.0f), 0.001f);
    }

    @Test
    public void testPlainHttpRouting() {
        Engine getEng = new Engine("http_1", "CloneTTS");
        getEng.type = "http";
        getEng.url = "http://127.0.0.1:8080/api/tts?text={{speakText}}&voice={{voiceCode}}";
        assertTrue(CloudAiTtsEngine.isPlainHttpEngine(getEng));
        assertTrue(CloudAiTtsEngine.shouldUseCloudEngine(getEng));
        assertTrue(CloudAiTtsEngine.isLocalLoopbackUrl(getEng.url));

        Engine jsEng = new Engine("http_2", "JS");
        jsEng.type = "http";
        jsEng.url = "http://127.0.0.1:8080/api/tts<js>eval()</js>";
        assertFalse(CloudAiTtsEngine.isPlainHttpEngine(jsEng));
    }

    @Test
    public void testEdgeFadeOnlyTouchesEdges() {
        byte[] pcm = new byte[4800];
        for (int i = 0; i < pcm.length; i += 2) {
            pcm[i] = 0x10;
            pcm[i + 1] = 0x27;
        }
        CloudAiTtsEngine.applyEdgeFadePcm16Mono(pcm, 24000, true, false);
        assertEquals(0, pcm[0]);
        assertEquals(0, pcm[1]);
        assertEquals(0x10, pcm[pcm.length - 2]);
        assertEquals(0x27, pcm[pcm.length - 1]);
    }

    @Test
    public void testMultiApiKeyListAndQuotaDetection() {
        CloudTtsConfig cfg = new CloudTtsConfig();
        cfg.apiKey = "  sk-key-1 \n\n sk-key-2 \r\n sk-key-3 ";
        java.util.List<String> keys = cfg.getApiKeyList();
        assertEquals(3, keys.size());
        assertEquals("sk-key-1", keys.get(0));
        assertEquals("sk-key-3", keys.get(2));

        assertTrue(CloudAiTtsEngine.isQuotaOrAuthError(new Exception("HTTP 429: Rate limit exceeded")));
        assertTrue(CloudAiTtsEngine.isQuotaOrAuthError(new Exception("HTTP 401: invalid_api_key")));
        assertFalse(CloudAiTtsEngine.isQuotaOrAuthError(new Exception("HTTP 500: Internal server error")));
        assertFalse(CloudAiTtsEngine.isQuotaOrAuthError(new Exception("request-401 deadline exceeded")));

        CloudTtsConfig gemini = new CloudTtsConfig();
        gemini.providerType = CloudTtsProviderType.GEMINI;
        assertEquals(80f, CloudAiTtsEngine.cacheKeySpeed(null, gemini, 80f), 0.001f);
        assertEquals(80f, CloudAiTtsEngine.cacheKeyPitch(null, gemini, 80f), 0.001f);
        CloudTtsConfig fish = new CloudTtsConfig();
        fish.providerType = CloudTtsProviderType.FISHAUDIO;
        assertEquals(80f, CloudAiTtsEngine.cacheKeySpeed(null, fish, 80f), 0.001f);
        assertEquals(80f, CloudAiTtsEngine.cacheKeyPitch(null, fish, 80f), 0.001f);
        CloudTtsConfig azure = new CloudTtsConfig();
        azure.providerType = CloudTtsProviderType.AZURE;
        assertEquals(80f, CloudAiTtsEngine.cacheKeyPitch(null, azure, 80f), 0.001f);

        assertTrue(SonicPcmProcessor.isIdentity(1.0f, 1.0f));
        assertFalse(SonicPcmProcessor.isIdentity(1.0f, 1.2f));
        byte[] testPcm = new byte[24000 * 2];
        for (int i = 0; i < 24000; i++) {
            short v = (short) (Math.sin(2.0 * Math.PI * 200.0 * i / 24000.0) * 10000.0);
            testPcm[i * 2] = (byte) (v & 0xFF);
            testPcm[i * 2 + 1] = (byte) ((v >>> 8) & 0xFF);
        }
        byte[] sped = new SonicPcmProcessor(24000, 1.5f, 1.0f).processBytes(testPcm, 0, testPcm.length, true);
        assertTrue(sped.length > 0 && sped.length < testPcm.length);
        byte[] pitched = new SonicPcmProcessor(24000, 1.0f, 1.25f).processBytes(testPcm, 0, testPcm.length, true);
        assertTrue(pitched.length > testPcm.length / 2);
    }

    @Test
    public void testAllZeroSilenceDetection() {
        assertTrue(CloudAiTtsEngine.isAllZeroPcm16(new byte[1024]));
        byte[] spikeInSilence = new byte[2048];
        spikeInSilence[100] = 50; // single tiny spike should still count as silence
        assertTrue(CloudAiTtsEngine.isAllZeroPcm16(spikeInSilence));
        byte[] speech = new byte[2048];
        for (int i = 0; i < speech.length; i += 2) {
            speech[i] = 0x10;
            speech[i + 1] = 0x05; // 1296 across whole buffer
        }
        assertFalse(CloudAiTtsEngine.isAllZeroPcm16(speech));
    }

    @Test
    public void testStreamingWavWithNegativeOneDataSize() {
        byte[] wav = new byte[44 + 64];
        wav[0] = 'R'; wav[1] = 'I'; wav[2] = 'F'; wav[3] = 'F';
        wav[4] = -1; wav[5] = -1; wav[6] = -1; wav[7] = -1;
        wav[8] = 'W'; wav[9] = 'A'; wav[10] = 'V'; wav[11] = 'E';
        wav[12] = 'f'; wav[13] = 'm'; wav[14] = 't'; wav[15] = ' ';
        wav[16] = 16; // fmt size
        wav[20] = 1;  // PCM
        wav[22] = 1;  // mono
        // 24000 Hz LE = 0x00005DC0
        wav[24] = (byte) 0xC0; wav[25] = 0x5D;
        wav[34] = 16; // bits per sample
        wav[36] = 'd'; wav[37] = 'a'; wav[38] = 't'; wav[39] = 'a';
        wav[40] = -1; wav[41] = -1; wav[42] = -1; wav[43] = -1; // 0xFFFFFFFF streaming size
        wav[44] = 0x10; wav[45] = 0x05;

        CloudAiTtsEngine.WavData wd = CloudAiTtsEngine.tryParseWavToPcm16Mono(wav);
        assertNotNull(wd);
        assertEquals(24000, wd.sampleRate);
        assertEquals(64, wd.pcm.length);
        assertEquals(0x10, wd.pcm[0]);
        assertEquals(0x05, wd.pcm[1]);
    }

    @Test
    public void testDirectTtsPipelineFallbackGuard() {
        assertEquals(DirectTtsPipeline.UNHANDLED, DirectTtsPipeline.tryHandle(null, null, null));
        assertEquals(DirectTtsPipeline.UNHANDLED, DirectTtsPipeline.tryHandleSegments(null, null, null));
        Engine offline = new Engine("local", "local");
        offline.url = "";
        assertFalse(CloudAiTtsEngine.shouldUseCloudEngine(offline));
        Engine jsHttp = new Engine("js_http", "js_http");
        jsHttp.url = "https://example.com/tts,@js:build()";
        assertFalse(CloudAiTtsEngine.shouldUseCloudEngine(jsHttp));
        Engine plainGet = new Engine("plain_get", "plain_get");
        plainGet.url = "http://127.0.0.1:8080/tts?text={{speakText}}";
        assertTrue(CloudAiTtsEngine.shouldUseCloudEngine(plainGet));
    }

    @Test
    public void testBlankSpeakDetection() {
        assertTrue(DirectTtsPipeline.isBlankSpeakText(null));
        assertTrue(DirectTtsPipeline.isBlankSpeakText(""));
        assertTrue(DirectTtsPipeline.isBlankSpeakText("  ，。！？……—（）【】  "));
        assertFalse(DirectTtsPipeline.isBlankSpeakText("你好，世界！"));
        assertFalse(DirectTtsPipeline.isBlankSpeakText("Hello."));
    }

    @Test
    public void testSplitBySentenceStrategy() {
        String medium = "第一句话有点长，包含几个逗号，用来验证流式引擎不会在三百五十字以内被切碎，"
                + "而且非流式引擎也只在句末标点切分，绝不在九十字硬切。"
                + "第二句话紧接着出现，同样包含逗号，测试按句切分的边界表现。";
        // Streaming: <= 350 chars should stay 1 single chunk
        java.util.List<String> streamChunks = CloudAiTtsEngine.splitBySentence(medium, 350, false, 350);
        assertEquals(1, streamChunks.size());

        // Non-streaming: cut only at hard sentence breaks under 150 chars
        java.util.List<String> batchChunks = CloudAiTtsEngine.splitBySentence(medium, 150, true, 150);
        assertEquals(2, batchChunks.size());
        assertTrue(batchChunks.get(0).endsWith("。"));
        assertTrue(batchChunks.get(1).endsWith("。"));

        // Non-streaming single long sentence > 150 chars with commas: allows comma fallback instead of 90-char hard cut
        String longCommaSentence = "这段话没有任何句号只有逗号，用来模拟中文网文里经常出现的一长串动作描写，如果完全不允许在逗号处切开，非流式引擎就必须等整整一百七十多个字全部合成完毕才出声，不仅首字延迟会明显变差，而且一旦超过后台二十秒预取窗口还会触发超时重打，所以在单句超过一百五十字之后允许在逗号处安全切分一次，既保留了句内韵律又兼顾首字速度，让长句播报更加顺畅自然。";
        java.util.List<String> commaFallback = CloudAiTtsEngine.splitBySentence(longCommaSentence, 150, true, 150);
        assertEquals(2, commaFallback.size());
        assertTrue(commaFallback.get(0).length() >= 150);

        // Streaming > 350 chars: 4 sentences of ~128 chars (~512 chars total) should pack into 2 chunks <= 350 chars each
        String s130 = "这是一段用来测试流式贪心合并的完整句子，长度大约一百三十个字左右，里面包含了一些日常叙事和逗号分隔，用来确保切分器不会在刚过一百二十字时就急着切开，而是尽量把多句完整的话拼在一起，直到接近三百五十字上限再于句号处切分完成，从而减少请求次数。";
        String fourSentences = s130 + s130 + s130 + s130;
        java.util.List<String> packedStream = CloudAiTtsEngine.splitBySentence(fourSentences, 350, false, 350);
        assertEquals(2, packedStream.size());
        assertTrue(packedStream.get(0).length() <= 350);
        assertTrue(packedStream.get(1).length() <= 350);
    }

    @Test
    public void testSplitLongTextNeverEmitsPunctuationOnlyChunk() {
        String text = "第一句话很长很长用来触发分段逻辑，后面跟着一个引号。”"
                + "……"
                + "然后这里还有一段非常长的正常朗读文本用来测试切分边界。";
        java.util.List<String> chunks = CloudAiTtsEngine.splitLongTextForConcurrency(text, 40);
        assertFalse(chunks.isEmpty());
        for (String c : chunks) {
            boolean hasAlnum = false;
            for (int i = 0; i < c.length(); i++) {
                if (Character.isLetterOrDigit(c.charAt(i))) {
                    hasAlnum = true;
                    break;
                }
            }
            assertTrue("Chunk must contain speakable characters: " + c, hasAlnum);
        }
    }

    @org.junit.Test
    public void testEdgeSecMsGecV2Vector() {
        String token = EdgeFreeTtsClient.generateSecMsGecV2(1700000000L);
        assertEquals("2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2", token);
    }

    @org.junit.Test
    public void testHealthMonitorCircuitBreaker() {
        EngineHealthMonitor.resetAll();
        EngineHealthMonitor.recordFailure("TestEng", "timeout");
        assertFalse(EngineHealthMonitor.isCircuitOpen("TestEng"));
        EngineHealthMonitor.recordFailure("TestEng", "timeout");
        assertFalse(EngineHealthMonitor.isCircuitOpen("TestEng"));
        EngineHealthMonitor.recordFailure("TestEng", "timeout");
        assertTrue(EngineHealthMonitor.isCircuitOpen("TestEng"));
        EngineHealthMonitor.recordSuccess("TestEng", 210L);
        assertFalse(EngineHealthMonitor.isCircuitOpen("TestEng"));
        assertTrue(EngineHealthMonitor.isBenignFailure("Cancelled by user"));
        assertTrue(EngineHealthMonitor.isBenignFailure("已取消合成"));
        assertFalse(EngineHealthMonitor.isBenignFailure("HTTP 502 Bad Gateway"));
    }

    @org.junit.Test
    public void testPatchVersionComparison() {
        assertTrue(AppUpdateChecker.isRemotePatchNewer("v59", 58));
        assertFalse(AppUpdateChecker.isRemotePatchNewer("v58", 58));
        assertFalse(AppUpdateChecker.isRemotePatchNewer("v54", 58));
        assertFalse(AppUpdateChecker.isRemotePatchNewer("MultiTTS-v1.8.4-V1.9", 58));
    }

    @Test
    public void testDialogueTrackerCuesAndChapterReset() {
        assertTrue(DialogueContextTracker.isChapterBreak("第一百二十章 决战"));
        assertTrue(DialogueContextTracker.isChapterBreak("***"));
        assertFalse(DialogueContextTracker.isChapterBreak("赵明远冷笑一声，挥手向前。"));

        assertTrue(DialogueContextTracker.isInnerThoughtCue("他心中暗道："));
        assertTrue(DialogueContextTracker.isInnerThoughtCue("赵明远心想，"));
        assertFalse(DialogueContextTracker.isInnerThoughtCue("赵明远说道："));

        assertEquals("赵明远", DialogueContextTracker.extractSpeakerNameFromPrev("赵明远冷声说道："));
        assertEquals("赵明远", DialogueContextTracker.extractSpeakerNameFromPrev("赵明远轻声问道，"));
    }

    @Test
    public void testTtsDiagnosticsRingBuffer() {
        TtsDiagnostics.clear();
        for (int i = 0; i < 60; i++) {
            TtsDiagnostics.record("单音色", "测试文本 " + i, "旁白 → 晓晓", "EdgeV2", 120L, true, "");
        }
        assertEquals(50, TtsDiagnostics.size());
        String report = TtsDiagnostics.buildReport();
        assertTrue(report.contains("测试文本 59"));
        assertFalse(report.contains("测试文本 0\n"));
    }

    @Test
    public void testZhipuProviderTypeAndConfig() {
        assertEquals(CloudTtsProviderType.ZHIPU, CloudTtsProviderType.fromEngineType("cloud_zhipu"));
        assertEquals("https://open.bigmodel.cn/api/paas/v4", CloudTtsProviderType.ZHIPU.defaultBaseUrl);
        assertEquals("glm-tts", CloudTtsProviderType.ZHIPU.defaultModel);
        assertEquals("tongtong", CloudTtsProviderType.ZHIPU.defaultVoice);
    }

    @Test
    public void testContextProsodyAnalyzer() {
        ContextProsodyAnalyzer.EmotionProfile tense = ContextProsodyAnalyzer.analyze("快跑，来不及了！", "他怒吼一声：", false);
        assertEquals("紧张", tense.label);
        assertTrue(tense.speedDelta > 0);

        ContextProsodyAnalyzer.EmotionProfile whisper = ContextProsodyAnalyzer.analyze("（轻声）千万别出声。", "她道：", false);
        assertEquals("轻声", whisper.label);
        assertTrue(whisper.speedDelta < 0);

        ContextProsodyAnalyzer.EmotionProfile sad = ContextProsodyAnalyzer.analyze("真是令人悲伤，一切都结束了……", "他道：", false);
        assertEquals("悲伤", sad.label);
        assertTrue(sad.speedDelta < 0);
    }

    @Test
    public void testStreamingTimeoutRetryPolicy() {
        long now = 10_000L;
        long deadline = 30_000L;
        // 首块 PCM 输出前超时且有备用 Key：允许切换 Key 重试
        assertTrue(CloudAiTtsEngine.shouldRetryStreamTimeout(false, false, 1, now, deadline, 0, 3));
        // 首块 PCM 输出后超时：严禁整段重试，防止重复播放句首
        assertFalse(CloudAiTtsEngine.shouldRetryStreamTimeout(true, false, 1, now, deadline, 0, 3));
        // 用户主动取消：严禁重试
        assertFalse(CloudAiTtsEngine.shouldRetryStreamTimeout(false, true, 1, now, deadline, 0, 3));
        // 超过最多 2 次超时或超过总截止时间：停止重试
        assertFalse(CloudAiTtsEngine.shouldRetryStreamTimeout(false, false, 2, now, deadline, 0, 3));
        assertFalse(CloudAiTtsEngine.shouldRetryStreamTimeout(false, false, 1, deadline + 1, deadline, 0, 3));
        // 最后一个 Key：不再重试
        assertFalse(CloudAiTtsEngine.shouldRetryStreamTimeout(false, false, 1, now, deadline, 2, 3));
    }

    @Test
    public void testEndpointChangeProducesDistinctCacheFingerprint() {
        Engine eng = new Engine("fish_1", "FishAudio");
        org.nobody.multitts.tts.speaker.Speaker spk = new org.nobody.multitts.tts.speaker.Speaker();
        spk.param = "voice_abc";

        CloudTtsConfig cfgA = new CloudTtsConfig();
        cfgA.providerType = CloudTtsProviderType.FISHAUDIO;
        cfgA.baseUrl = "https://api.fish.audio/v1";
        cfgA.model = "s3-pro-free";
        cfgA.voice = "voice_abc";

        CloudTtsConfig cfgASlash = new CloudTtsConfig();
        cfgASlash.providerType = CloudTtsProviderType.FISHAUDIO;
        cfgASlash.baseUrl = "https://api.fish.audio/v1/";
        cfgASlash.model = "s3-pro-free";
        cfgASlash.voice = "voice_abc";

        CloudTtsConfig cfgB = new CloudTtsConfig();
        cfgB.providerType = CloudTtsProviderType.FISHAUDIO;
        cfgB.baseUrl = "https://custom-mirror.example.com/v1";
        cfgB.model = "s3-pro-free";
        cfgB.voice = "voice_abc";

        String fpA = DirectTtsPipeline.buildEngineFingerprint(eng, spk, cfgA);
        String fpASlash = DirectTtsPipeline.buildEngineFingerprint(eng, spk, cfgASlash);
        String fpB = DirectTtsPipeline.buildEngineFingerprint(eng, spk, cfgB);

        assertEquals(fpA, fpASlash);
        assertNotEquals(fpA, fpB);
        assertTrue(fpB.contains("custom-mirror.example.com"));
    }

    @Test
    public void testTtsDiagnosticsDetailedMetricsFormatting() {
        TtsDiagnostics.clear();
        TtsDiagnostics.recordDetailed(
                "多角色分段",
                "一段测试失败文本",
                "旁白 → 赵明远",
                "Fish Audio",
                4320L,
                false,
                "Read timed out",
                380L,
                16384L,
                true,
                410L,
                "AFTER_FIRST_PCM",
                "TIMEOUT"
        );
        String report = TtsDiagnostics.buildReport();
        assertTrue(report.contains("首块PCM 380ms"));
        assertTrue(report.contains("输出 16384B"));
        assertTrue(report.contains("预取等待 410ms"));
        assertTrue(report.contains("切换Key:是"));
        assertTrue(report.contains("失败阶段:首块PCM后"));
        assertTrue(report.contains("结束:TIMEOUT"));
    }

    @Test
    public void testPcm16ChunkAlignerPreservesSamplesAcrossOddHostCallbacks() {
        final java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        DirectTtsPipeline.Pcm16ChunkAligner aligner = new DirectTtsPipeline.Pcm16ChunkAligner();
        DirectTtsPipeline.Pcm16ChunkConsumer sink = new DirectTtsPipeline.Pcm16ChunkConsumer() {
            @Override public void onPcm(byte[] pcm, int offset, int length) {
                assertEquals(0, length & 1);
                output.write(pcm, offset, length);
            }
        };
        byte[] first = { 10, 11, 12 };
        byte[] second = { 13, 14, 15, 16, 17 };
        byte[] third = { 18 };
        aligner.push(first, 0, first.length, sink);
        assertEquals(2, output.size());
        aligner.push(second, 0, second.length, sink);
        assertEquals(8, output.size());
        aligner.push(third, 0, third.length, sink);
        aligner.finish();
        byte[] actual = output.toByteArray();
        assertArrayEquals(new byte[] {10, 11, 12, 13, 14, 15, 16, 17}, actual);
        // The final unmatched byte is discarded rather than shifting PCM sample boundaries.
    }

    @Test
    public void testHostPcmCachePreparationDoesNotApplyAnExtraFade() {
        byte[] pcm = new byte[128];
        for (int i = 0; i < pcm.length; i++) pcm[i] = (byte) (i * 3);
        byte[] prepared = DirectTtsPipeline.prepareHostPcmForCache(pcm);
        assertSame("even-length host PCM should be cached unchanged", pcm, prepared);
        assertArrayEquals(pcm, prepared);

        byte[] oddPcm = new byte[129];
        System.arraycopy(pcm, 0, oddPcm, 0, pcm.length);
        oddPcm[128] = 99;
        byte[] trimmed = DirectTtsPipeline.prepareHostPcmForCache(oddPcm);
        assertEquals(128, trimmed.length);
        assertArrayEquals(pcm, trimmed);
        assertNull(DirectTtsPipeline.prepareHostPcmForCache(null));
        assertEquals(0, DirectTtsPipeline.prepareHostPcmForCache(new byte[1]).length);
    }

    @Test
    public void testSpeakerKeyChangeDetectionNormalizesKeys() {
        assertFalse(AudioPostProcessCallback.hasSpeakerKeyChanged("Alice", " Alice "));
        assertFalse(AudioPostProcessCallback.hasSpeakerKeyChanged(null, "default"));
        assertTrue(AudioPostProcessCallback.hasSpeakerKeyChanged("Alice", "Bob"));
        assertTrue(AudioPostProcessCallback.hasSpeakerKeyChanged("default", "Alice"));
    }

    @Test
    public void testAudioPostProcessSerializesSpeakerSwitchWithPcmCallback() throws Exception {
        final CountDownLatch audioEntered = new CountDownLatch(1);
        final CountDownLatch releaseAudio = new CountDownLatch(1);
        final CountDownLatch speakerSwitchFinished = new CountDownLatch(1);
        android.speech.tts.SynthesisCallback delegate =
                (android.speech.tts.SynthesisCallback) java.lang.reflect.Proxy.newProxyInstance(
                        android.speech.tts.SynthesisCallback.class.getClassLoader(),
                        new Class<?>[] { android.speech.tts.SynthesisCallback.class },
                        (proxy, method, args) -> {
                            if ("audioAvailable".equals(method.getName())) {
                                audioEntered.countDown();
                                if (!releaseAudio.await(5, TimeUnit.SECONDS)) {
                                    throw new AssertionError("timed out waiting to release audio callback");
                                }
                                return android.speech.tts.TextToSpeech.SUCCESS;
                            }
                            if (method.getReturnType() == int.class) {
                                return android.speech.tts.TextToSpeech.SUCCESS;
                            }
                            if (method.getReturnType() == boolean.class) return false;
                            return null;
                        });
        java.lang.reflect.Constructor<AudioPostProcessCallback> constructor =
                AudioPostProcessCallback.class.getDeclaredConstructor(
                        android.content.Context.class,
                        android.speech.tts.SynthesisRequest.class,
                        android.speech.tts.SynthesisCallback.class);
        constructor.setAccessible(true);
        final AudioPostProcessCallback callback = constructor.newInstance(null, null, delegate);
        assertEquals(android.speech.tts.TextToSpeech.SUCCESS,
                callback.start(24000, android.media.AudioFormat.ENCODING_PCM_16BIT, 1));

        Thread audioThread = new Thread(() ->
                callback.audioAvailable(new byte[256], 0, 256), "test-audio-callback");
        Thread switchThread = new Thread(() -> {
            callback.setActiveSpeakerKey("speaker-b");
            speakerSwitchFinished.countDown();
        }, "test-speaker-switch");
        try {
            audioThread.start();
            assertTrue("audio callback did not enter delegate",
                    audioEntered.await(5, TimeUnit.SECONDS));
            switchThread.start();
            assertFalse("speaker switch must wait until PCM callback completes",
                    speakerSwitchFinished.await(100, TimeUnit.MILLISECONDS));
        } finally {
            releaseAudio.countDown();
        }
        audioThread.join(5000L);
        switchThread.join(5000L);
        assertFalse("audio callback thread must finish", audioThread.isAlive());
        assertFalse("speaker switch thread must finish", switchThread.isAlive());
        java.lang.reflect.Field speakerKey = AudioPostProcessCallback.class.getDeclaredField("activeSpeakerKey");
        speakerKey.setAccessible(true);
        assertEquals("speaker-b", speakerKey.get(callback));
    }

    @Test
    public void testTrailingSilenceChunksPreservePcm16Alignment() {
        int[] limits = { 1024, 2049, 4097, 8191, 8192, 1 };
        for (int limit : limits) {
            int remaining = 11466;
            int emitted = 0;
            while (remaining >= 2) {
                int chunk = AudioPostProcessCallback.alignedSilenceChunkSize(
                        Math.max(1024, Math.min(8192, limit)) & ~1, remaining);
                assertTrue("silence chunk must be positive", chunk > 0);
                assertEquals("silence chunk must preserve PCM16 alignment", 0, chunk & 1);
                assertTrue("silence chunk must not exceed aligned limit",
                        chunk <= (Math.max(1024, Math.min(8192, limit)) & ~1));
                emitted += chunk;
                remaining -= chunk;
            }
            assertEquals(11466, emitted);
            assertEquals(0, remaining);
        }
        assertEquals(0, AudioPostProcessCallback.alignedSilenceChunkSize(4096, 1));
    }

    @Test
    public void testPcmCallbackChunkSizesAlwaysPreserve16BitSampleAlignment() {
        int[] preferred = { 2049, 4097, 8191, 8192, 1 };
        for (int configured : preferred) {
            int remaining = 20003;
            int total = 0;
            while (remaining >= 2) {
                int chunk = DirectTtsPipeline.alignedPcmChunkSize(configured, remaining, 2048);
                assertTrue("chunk must be positive", chunk > 0);
                assertEquals("chunk must preserve PCM16 alignment", 0, chunk & 1);
                assertTrue("chunk must not exceed callback limit", chunk <= (Math.max(2048, Math.min(8192, configured)) & ~1));
                total += chunk;
                remaining -= chunk;
            }
            assertEquals(20002, total);
            assertEquals(1, remaining);
        }
        assertEquals(0, DirectTtsPipeline.alignedPcmChunkSize(4096, 1, 2));
    }

    @Test
    public void testLocalServerSocketOddByteChunkedPcmStream() throws Exception {
        final byte[] expected = new byte[1024];
        for (int i = 0; i < expected.length; i += 2) {
            short val = (short) (2000 + (i % 1000));
            expected[i] = (byte) (val & 0xFF);
            expected[i + 1] = (byte) ((val >> 8) & 0xFF);
        }
        try (java.net.ServerSocket server = new java.net.ServerSocket(0)) {
            int port = server.getLocalPort();
            Thread t = new Thread(() -> {
                try (java.net.Socket client = server.accept();
                     java.io.OutputStream out = client.getOutputStream()) {
                    String hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: "
                            + expected.length + "\r\nConnection: close\r\n\r\n";
                    out.write(hdr.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    int[] splits = {17, 101, 255, 651};
                    int pos = 0;
                    for (int len : splits) {
                        out.write(expected, pos, len);
                        out.flush();
                        pos += len;
                        Thread.sleep(10);
                    }
                } catch (Throwable ignored) {}
            });
            t.start();

            java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                    new java.net.URL("http://127.0.0.1:" + port + "/tts").openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            assertEquals(200, conn.getResponseCode());

            final Pcm16Framer framer = new Pcm16Framer(24000, 24000);
            final java.io.ByteArrayOutputStream assembled = new java.io.ByteArrayOutputStream();
            final int[] startCount = {0};
            final Pcm16Framer.Output out = new Pcm16Framer.Output() {
                @Override public void onFirstChunk(int rate) {
                    startCount[0]++;
                }
                @Override public void onPcm(byte[] pcm, int off, int len) {
                    assertEquals(0, len & 1);
                    assembled.write(pcm, off, len);
                }
            };
            byte[] readBuf = new byte[64];
            try (java.io.InputStream is = conn.getInputStream()) {
                int n;
                while ((n = is.read(readBuf)) >= 0) {
                    if (n > 0) framer.push(readBuf, 0, n, out);
                }
            }
            assertTrue(framer.finish(out));
            conn.disconnect();
            t.join(2000);
            assertEquals(1, startCount[0]);
            byte[] actual = assembled.toByteArray();
            assertEquals(expected.length, actual.length);
            // 24kHz 4ms fade window = 96 samples = 192 bytes at start and end; interior bytes must match 1:1
            int fadeBytes = 192;
            for (int i = fadeBytes; i < expected.length - fadeBytes; i++) {
                assertEquals("Interior PCM byte mismatch at " + i, expected[i], actual[i]);
            }
        }
    }

    @Test
    public void testPcmFramerHonorsInputOffsetAndOddChunkBoundaries() {
        byte[] expected = new byte[1024];
        for (int i = 0; i < expected.length; i += 2) {
            short sample = (short) (1800 + (i % 700));
            expected[i] = (byte) (sample & 0xFF);
            expected[i + 1] = (byte) ((sample >>> 8) & 0xFF);
        }
        byte[] padded = new byte[expected.length + 11];
        System.arraycopy(expected, 0, padded, 5, expected.length);

        final java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        Pcm16Framer framer = new Pcm16Framer(24000, 24000);
        Pcm16Framer.Output sink = new Pcm16Framer.Output() {
            @Override public void onFirstChunk(int rate) {
                assertEquals(24000, rate);
            }
            @Override public void onPcm(byte[] pcm, int offset, int length) {
                assertTrue(offset >= 0);
                assertTrue(length >= 0);
                assertTrue(offset + length <= pcm.length);
                assertEquals(0, length & 1);
                output.write(pcm, offset, length);
            }
        };

        // Deliberately split on odd byte boundaries and use a non-zero source offset.
        framer.push(padded, 5, 17, sink);
        framer.push(padded, 22, 255, sink);
        framer.push(padded, 277, expected.length - 272, sink);
        assertTrue(framer.finish(sink));

        byte[] actual = output.toByteArray();
        assertEquals(expected.length, actual.length);
        for (int i = 192; i < expected.length - 192; i++) {
            assertEquals("PCM mismatch at " + i, expected[i], actual[i]);
        }
    }

    @Test
    public void testAudioIdentityIncludesInstructionsStyleAndReference() {
        Engine eng = new Engine("fish_1", "FishAudio");
        org.nobody.multitts.tts.speaker.Speaker spk = new org.nobody.multitts.tts.speaker.Speaker();
        spk.param = "voice_abc";

        CloudTtsConfig cfg1 = new CloudTtsConfig();
        cfg1.providerType = CloudTtsProviderType.FISHAUDIO;
        cfg1.baseUrl = "https://api.fish.audio/v1";
        cfg1.model = "s3-pro-free";
        cfg1.voice = "voice_abc";
        cfg1.instructions = "calm";

        CloudTtsConfig cfg2 = new CloudTtsConfig();
        cfg2.providerType = CloudTtsProviderType.FISHAUDIO;
        cfg2.baseUrl = "https://api.fish.audio/v1";
        cfg2.model = "s3-pro-free";
        cfg2.voice = "voice_abc";
        cfg2.instructions = "excited";

        assertNotEquals(
                CloudAiTtsEngine.buildAudioIdentity(eng, spk, cfg1),
                CloudAiTtsEngine.buildAudioIdentity(eng, spk, cfg2)
        );
    }



    @Test
    public void testAudioIdentityIncludesCloudRegionAndAppId() {
        Engine eng = new Engine("volc_1", "Volcengine");
        org.nobody.multitts.tts.speaker.Speaker spk = new org.nobody.multitts.tts.speaker.Speaker();
        spk.param = "voice-a";
        CloudTtsConfig cfg = new CloudTtsConfig();
        cfg.providerType = CloudTtsProviderType.VOLCENGINE;
        cfg.baseUrl = "https://openspeech.example.com";
        cfg.model = "seed-tts";
        cfg.voice = "voice-a";
        cfg.region = "cn-north";
        cfg.appId = "app-1";
        String base = CloudAiTtsEngine.buildAudioIdentity(eng, spk, cfg);

        cfg.region = "cn-east";
        assertNotEquals(base, CloudAiTtsEngine.buildAudioIdentity(eng, spk, cfg));
        cfg.region = "cn-north";
        cfg.appId = "app-2";
        assertNotEquals(base, CloudAiTtsEngine.buildAudioIdentity(eng, spk, cfg));
    }

    @Test
    public void testAudioIdentityIncludesGenericEngineAndSpeakerAudioSettings() {
        Engine eng = new Engine("online_js", "Online JS");
        eng.type = "javascript";
        eng.param = "script-v1";
        eng.header = "X-Voice: A";
        org.nobody.multitts.tts.speaker.Speaker spk = new org.nobody.multitts.tts.speaker.Speaker();
        spk.param = "voice-1";
        spk.locale = "zh-CN";
        String base = CloudAiTtsEngine.buildAudioIdentity(eng, spk, null);

        eng.header = "X-Voice: B";
        assertNotEquals(base, CloudAiTtsEngine.buildAudioIdentity(eng, spk, null));
        eng.header = "X-Voice: A";
        eng.param = "script-v2";
        assertNotEquals(base, CloudAiTtsEngine.buildAudioIdentity(eng, spk, null));
        eng.param = "script-v1";
        spk.locale = "en-US";
        assertNotEquals(base, CloudAiTtsEngine.buildAudioIdentity(eng, spk, null));
    }



    @Test
    public void testAudioIdentityIncludesSpeakerType() {
        Engine eng = new Engine("edge", "EdgeTTS");
        org.nobody.multitts.tts.speaker.Speaker spk = new org.nobody.multitts.tts.speaker.Speaker();
        spk.id = "same-speaker";
        spk.type = 1;
        String cloudIdentity = CloudAiTtsEngine.buildAudioIdentity(eng, spk, null);
        spk.type = 0;
        assertNotEquals(cloudIdentity, CloudAiTtsEngine.buildAudioIdentity(eng, spk, null));
    }

    @Test
    public void testAudioIdentityIncludesSpeakerCodeAndNameWhenIdIsStable() {
        Engine eng = new Engine("edgetts", "EdgeTTS");
        org.nobody.multitts.tts.speaker.Speaker spk = new org.nobody.multitts.tts.speaker.Speaker();
        spk.id = "edgetts_voice_id";
        spk.code = "zh-CN-XiaoxiaoNeural";
        spk.name = "Xiaoxiao";
        String base = CloudAiTtsEngine.buildAudioIdentity(eng, spk, null);

        spk.code = "zh-CN-YunxiNeural";
        assertNotEquals(base, CloudAiTtsEngine.buildAudioIdentity(eng, spk, null));
        spk.code = "zh-CN-XiaoxiaoNeural";
        spk.name = "Yunxi";
        assertNotEquals(base, CloudAiTtsEngine.buildAudioIdentity(eng, spk, null));
    }

    @Test
    public void testSoftWhisperNotDroppedBySilenceDetector() {
        byte[] whisper = new byte[2048];
        // ~1% samples at amplitude 160 -> low RMS (<48) but clearly audible whisper peaks
        for (int i = 0; i < whisper.length; i += 200) {
            whisper[i] = (byte) 160;
            whisper[i + 1] = 0;
        }
        assertFalse(Pcm16Framer.isAllZeroPcm16(whisper));
    }

    @Test
    public void testRetiredGeminiModelAutoMigration() {
        assertEquals("gemini-3.8-flash-tts", CloudTtsConfig.migrateRetiredGeminiModel("gemini-2.5-flash-preview-tts"));
        assertEquals("gemini-3.8-flash-tts", CloudTtsConfig.migrateRetiredGeminiModel("gemini-2.5-pro-preview-tts"));
        assertEquals("gemini-3.8-flash-tts", CloudTtsConfig.migrateRetiredGeminiModel("gemini-3.1-flash-tts-preview"));
        assertEquals("gemini-3.8-flash-lite-tts", CloudTtsConfig.migrateRetiredGeminiModel("gemini-3.8-flash-lite-tts"));
    }

    @Test
    public void testDialogueTrackerStripsActionTailsAndQuoteCounts() {
        assertEquals("林若川", DialogueContextTracker.extractSpeakerNameFromPrev("林若川撇嘴笑问道，"));
        assertEquals("林若川", DialogueContextTracker.extractSpeakerNameFromPrev("林若川摇摇头说道："));
        assertEquals("赵明远", DialogueContextTracker.extractSpeakerNameFromPrev("赵明远冷声说道："));
        assertEquals("周景行", DialogueContextTracker.extractSpeakerNameFromPrev("周景行说道："));
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("周景行"));
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("赵明远"));
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("林若川"));
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("周景行"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("向他"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("和他"));
        assertTrue(DialogueContextTracker.startsWithOpenQuote("“爹爹有幸趣"));
        assertFalse(DialogueContextTracker.startsWithOpenQuote("系吗？”"));
        assertEquals(1, DialogueContextTracker.countOpenQuotes("“爹爹有幸趣"));
        assertEquals(0, DialogueContextTracker.countCloseQuotes("“爹爹有幸趣"));
        assertEquals(1, DialogueContextTracker.countCloseQuotes("系吗？”"));
    }

    @Test
    public void testMimoEffectiveModelRouting() {
        assertEquals("mimo-v2.5-tts",
                CloudAiTtsEngine.resolveMimoEffectiveModel("mimo-v2.5-tts-voiceclone", "白桦", ""));
        assertEquals("mimo-v2.5-tts-voiceclone",
                CloudAiTtsEngine.resolveMimoEffectiveModel("mimo-v2.5-tts", "cloud_file:clone_123.txt", ""));
        assertEquals("mimo-v2.5-tts-voicedesign",
                CloudAiTtsEngine.resolveMimoEffectiveModel("mimo-v2.5-tts-voicedesign", "温柔青年音", ""));
        assertEquals("mimo-v2.5-tts-voicedesign",
                CloudAiTtsEngine.resolveMimoEffectiveModel("mimo-v2.5-tts", "design:温柔青年音", ""));
    }



    @Test
    public void testPrefetchResultRejectedAfterCancelOrPipelineChange() {
        assertTrue(DirectTtsPipeline.isPrefetchResultCurrent(false, 7L, 7L, false, false));
        assertFalse(DirectTtsPipeline.isPrefetchResultCurrent(true, 7L, 7L, false, false));
        assertFalse(DirectTtsPipeline.isPrefetchResultCurrent(false, 7L, 8L, false, false));
        assertFalse(DirectTtsPipeline.isPrefetchResultCurrent(false, 7L, 7L, true, false));
        assertFalse(DirectTtsPipeline.isPrefetchResultCurrent(false, 7L, 7L, false, true));
    }

    @Test
    public void testPrefetchCancelBeforeHookRegistrationRunsLateHook() {
        final DirectTtsPipeline.PrefetchHandle handle = new DirectTtsPipeline.PrefetchHandle();
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        handle.cancelAll();
        handle.setCancelHook(calls::incrementAndGet);
        handle.cancelAll();
        assertEquals(1, calls.get());
        assertTrue(handle.isCancelled());
    }

    @Test
    public void testPrefetchCancelAfterHookRegistrationRunsHookOnce() {
        final DirectTtsPipeline.PrefetchHandle handle = new DirectTtsPipeline.PrefetchHandle();
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        handle.setCancelHook(calls::incrementAndGet);
        handle.cancelAll();
        handle.cancelAll();
        assertEquals(1, calls.get());
    }

    @Test
    public void testPermitPoolShrinkingWaitsForActiveTasks() throws Exception {
        final SynthesisLimiter.PermitPool pool = new SynthesisLimiter.PermitPool(2);
        pool.acquire();
        pool.acquire();
        pool.setLimit(1);

        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<?> waiting = executor.submit(() -> {
                try {
                    pool.acquire();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            });
            try {
                waiting.get(100, java.util.concurrent.TimeUnit.MILLISECONDS);
                fail("A third task must wait while two permits are active and the limit is one");
            } catch (java.util.concurrent.TimeoutException expected) {
                // Expected: shrinking does not revoke permits already held.
            }
            pool.release();
            try {
                waiting.get(100, java.util.concurrent.TimeUnit.MILLISECONDS);
                fail("A new task must still wait until active work falls below the new limit");
            } catch (java.util.concurrent.TimeoutException expected) {
                // One active task remains, exactly at the new limit.
            }
            pool.release();
            waiting.get(2, java.util.concurrent.TimeUnit.SECONDS);
            pool.release();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void testPermitPoolIncreasingLimitWakesWaitingTask() throws Exception {
        final SynthesisLimiter.PermitPool pool = new SynthesisLimiter.PermitPool(1);
        pool.acquire();

        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<?> waiting = executor.submit(() -> {
                try {
                    pool.acquire();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            });
            try {
                waiting.get(100, java.util.concurrent.TimeUnit.MILLISECONDS);
                fail("Second task must wait at a limit of one");
            } catch (java.util.concurrent.TimeoutException expected) {
                // Expected.
            }
            pool.setLimit(2);
            waiting.get(2, java.util.concurrent.TimeUnit.SECONDS);
            pool.release();
            pool.release();
        } finally {
            executor.shutdownNow();
        }
    }

    public static final class FakeSeg {
        public boolean a;
        public boolean b;
        public boolean c;
        public String d;
        public String e;
        public String f;

        public FakeSeg(boolean a, boolean b, boolean c, String d, String e) {
            this.a = a;
            this.b = b;
            this.c = c;
            this.d = d;
            this.e = e;
        }
    }

    @Test
    public void testPrefetchEngineCancellationDoesNotResetDialogueMemory() {
        DialogueContextTracker.reset();
        java.util.List<FakeSeg> segs = new java.util.ArrayList<>();
        segs.add(new FakeSeg(true, true, false, "“先走。”", "speaker-a"));
        segs.add(new FakeSeg(true, true, false, "“我随后就到。”", "speaker-b"));
        DialogueContextTracker.enhanceSegments(null, segs);
        String beforeCancel = DialogueContextTracker.getTrackerSummary();
        assertFalse(beforeCancel.startsWith("当前无活跃对话记忆"));

        CloudAiTtsEngine prefetchEngine = new CloudAiTtsEngine(null, null, null);
        prefetchEngine.cancelWithoutReset();
        assertEquals(beforeCancel, DialogueContextTracker.getTrackerSummary());

        // 翻页/停播 cancelAll() 保留跨页对话记忆；显式 reset() 才清空。
        DirectTtsPipeline.cancelAll();
        assertEquals(beforeCancel, DialogueContextTracker.getTrackerSummary());

        DialogueContextTracker.reset();
        assertTrue(DialogueContextTracker.getTrackerSummary().startsWith("当前无活跃对话记忆"));
    }

    @Test
    public void testRoleRuleExplicitSpeakerPreservedOnNarrationAndDialogue() throws Exception {
        DialogueContextTracker.reset();
        TtsDiagnostics.clear();
        java.util.List<FakeSeg> segs = new java.util.ArrayList<>();
        // Simulate host RoleRule S6/c(String, Pair): b=false, c=false, e="云希"
        FakeSeg roleRuleNar = new FakeSeg(true, false, false, "林若川冷哼一声，转身离去。", "云希");
        FakeSeg normalNar = new FakeSeg(false, false, true, "夜色渐深。", null);
        // Simulate host explicit dialogue binding: b=true, c=false, e="沉稳"
        FakeSeg explicitDlg = new FakeSeg(true, true, false, "“走吧。”", "沉稳");
        segs.add(roleRuleNar);
        segs.add(normalNar);
        segs.add(explicitDlg);

        DialogueContextTracker.enhanceSegments(null, segs);
        assertFalse(roleRuleNar.c);
        assertEquals("云希", roleRuleNar.e);
        assertTrue(normalNar.c);
        assertNull(normalNar.e);
        assertFalse(explicitDlg.c);
        assertEquals("沉稳", explicitDlg.e);
    }

    @Test
    public void testNarrationDialogueMergeAndBreathPause() {
        org.nobody.multitts.tts.speaker.Speaker spk = new org.nobody.multitts.tts.speaker.Speaker();
        spk.id = "spk_1";
        spk.name = "云希";
        spk.group = "Edge";
        Engine eng = new Engine("edge", "EdgeTTS");

        DirectTtsPipeline.SegmentPlan nar1 = new DirectTtsPipeline.SegmentPlan("清晨的庭院", spk, eng, "旁白", "旁白", "多角色分段", true);
        DirectTtsPipeline.SegmentPlan nar2 = new DirectTtsPipeline.SegmentPlan("赵明远睁开眼睛。", spk, eng, "旁白", "旁白", "多角色分段", true);
        DirectTtsPipeline.SegmentPlan dlgA = new DirectTtsPipeline.SegmentPlan("“你确定？”", spk, eng, "陈予安", "对话(陈予安)", "多角色分段", false);
        DirectTtsPipeline.SegmentPlan dlgB = new DirectTtsPipeline.SegmentPlan("“我当然确定。”", spk, eng, "顾知远", "对话(顾知远)", "多角色分段", false);

        java.util.List<DirectTtsPipeline.SegmentPlan> plans = java.util.Arrays.asList(nar1, nar2, dlgA, dlgB);
        java.util.List<DirectTtsPipeline.SegmentPlan> merged = DirectTtsPipeline.mergeAdjacentSameVoicePlans(null, plans);
        assertEquals(3, merged.size());
        assertEquals("清晨的庭院赵明远睁开眼睛。", merged.get(0).text);
        assertEquals("陈予安", merged.get(1).roleName);
        assertEquals("顾知远", merged.get(2).roleName);

        // A synthetic split inside a Chinese word/clause must not gain punctuation.
        DirectTtsPipeline.SegmentPlan splitA = new DirectTtsPipeline.SegmentPlan("这段文字完全", spk, eng, "旁白", "旁白", "测试", true);
        DirectTtsPipeline.SegmentPlan splitB = new DirectTtsPipeline.SegmentPlan("没有结束", spk, eng, "旁白", "旁白", "测试", true);
        java.util.List<DirectTtsPipeline.SegmentPlan> splitMerged = DirectTtsPipeline.mergeAdjacentSameVoicePlans(null, java.util.Arrays.asList(splitA, splitB));
        assertEquals(1, splitMerged.size());
        assertEquals("这段文字完全没有结束", splitMerged.get(0).text);

        // Offline/local engines may merge a paragraph-sized unit (up to the conservative cap).
        Engine localEng = new Engine("local_ms", "Microsoft Offline");
        String longA = new String(new char[500]).replace('\0', '甲');
        String longB = new String(new char[500]).replace('\0', '乙');
        DirectTtsPipeline.SegmentPlan localA = new DirectTtsPipeline.SegmentPlan(longA, spk, localEng, "旁白", "旁白", "测试", true);
        DirectTtsPipeline.SegmentPlan localB = new DirectTtsPipeline.SegmentPlan(longB, spk, localEng, "旁白", "旁白", "测试", true);
        assertEquals(1, DirectTtsPipeline.mergeAdjacentSameVoicePlans(null, java.util.Arrays.asList(localA, localB)).size());

        assertEquals(130, DirectTtsPipeline.computeInterSegmentBreathPauseMs(null, nar2, dlgA));
        assertEquals(95, DirectTtsPipeline.computeInterSegmentBreathPauseMs(null, dlgA, dlgB));
        DirectTtsPipeline.SegmentPlan narCue = new DirectTtsPipeline.SegmentPlan("陈予安说道：", spk, eng, "旁白", "旁白", "多角色分段", true);
        assertEquals(105, DirectTtsPipeline.computeInterSegmentBreathPauseMs(null, narCue, dlgA));
        DirectTtsPipeline.SegmentPlan ellipsisCn = new DirectTtsPipeline.SegmentPlan("他沉默了……”", spk, eng, "陈予安", "对话(陈予安)", "多角色分段", false);
        DirectTtsPipeline.SegmentPlan ellipsisAscii = new DirectTtsPipeline.SegmentPlan("I don't know...”", spk, eng, "陈予安", "对话(陈予安)", "多角色分段", false);
        assertEquals(180, DirectTtsPipeline.computeInterSegmentBreathPauseMs(null, ellipsisCn, dlgB));
        assertEquals(180, DirectTtsPipeline.computeInterSegmentBreathPauseMs(null, ellipsisAscii, dlgB));
    }

    @Test
    public void testWsContinuationFragmentationAndErrorCap() throws Exception {
        java.io.ByteArrayOutputStream wire = new java.io.ByteArrayOutputStream();
        // Fragment 1: FIN=0, opcode=2 ("AB")
        wire.write(0x02);
        wire.write(0x02);
        wire.write(new byte[] {'A', 'B'});
        // Interleaved Ping: FIN=1, opcode=9 ("hi")
        wire.write(0x89);
        wire.write(0x02);
        wire.write(new byte[] {'h', 'i'});
        // Fragment 2 (continuation): FIN=1, opcode=0 ("CD")
        wire.write(0x80);
        wire.write(0x02);
        wire.write(new byte[] {'C', 'D'});

        java.io.ByteArrayInputStream in = new java.io.ByteArrayInputStream(wire.toByteArray());
        java.io.ByteArrayOutputStream pongOut = new java.io.ByteArrayOutputStream();
        EdgeFreeTtsClient.WsFrame msg = EdgeFreeTtsClient.readWsMessage(in, pongOut);
        assertNotNull(msg);
        assertTrue(msg.fin);
        assertEquals(2, msg.opcode);
        assertArrayEquals(new byte[] {'A', 'B', 'C', 'D'}, msg.payload);
        assertTrue(pongOut.size() > 2);
        assertEquals((byte) 0x8A, pongOut.toByteArray()[0]);

        byte[] big = new byte[1024];
        java.util.Arrays.fill(big, (byte) 'x');
        byte[] capped = CloudAiTtsEngine.readAllBytesLimited(new java.io.ByteArrayInputStream(big), 256);
        assertEquals(256, capped.length);
    }

    @Test
    public void testSpeakerAttributionPossessiveAndRoleValidation() {
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("小子"));
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("韩道勋"));
        String line = "林若川没有长辈那么多顾虑，笑了一声，说道：";
        assertFalse(DialogueContextTracker.hasObjectMarkerBefore(line, line.indexOf("林若川")));
        String possessiveLine = "父亲的林若川并没有因此退让。";
        assertTrue(DialogueContextTracker.hasObjectMarkerBefore(
                possessiveLine, possessiveLine.indexOf("林若川")));

        // Two- and three-character object markers must both be recognized.
        String directedLine = "他对着林若川说道：";
        assertTrue(DialogueContextTracker.hasObjectMarkerBefore(
                directedLine, directedLine.indexOf("林若川")));
        String towardLine = "众人朝着林若川看去。";
        assertTrue(DialogueContextTracker.hasObjectMarkerBefore(
                towardLine, towardLine.indexOf("林若川")));
        String gazeLine = "他盯着林若川，没有说话。";
        assertTrue(DialogueContextTracker.hasObjectMarkerBefore(
                gazeLine, gazeLine.indexOf("林若川")));
    }

    public static final class FakeHostSegmentForReflection {
        public boolean a;
        public boolean b;
        public boolean c;
        public String d;
        public String e;
        public String f;
    }

    @Test
    public void testDirectPipelineHostSegmentReflectionMetadataIsReused() throws Exception {
        DirectTtsPipeline.HostSegmentFields first =
                DirectTtsPipeline.hostSegmentFieldsFor(FakeHostSegmentForReflection.class);
        DirectTtsPipeline.HostSegmentFields second =
                DirectTtsPipeline.hostSegmentFieldsFor(FakeHostSegmentForReflection.class);
        assertSame(first, second);
        assertEquals("a", first.a.getName());
        assertEquals("b", first.b.getName());
        assertEquals("c", first.c.getName());
        assertEquals("d", first.d.getName());
        assertEquals("e", first.e.getName());
        assertEquals("f", first.f.getName());
    }

    @Test
    public void testFallbackCloudRequiresAudioAndSuccessfulTerminalCallback() {
        assertTrue(DirectTtsPipeline.isFallbackCloudComplete(true, true, null));
        assertFalse(DirectTtsPipeline.isFallbackCloudComplete(false, true, null));
        assertFalse(DirectTtsPipeline.isFallbackCloudComplete(true, false, null));
        assertFalse(DirectTtsPipeline.isFallbackCloudComplete(true, true, "late provider error"));
    }

    @Test
    public void testGeminiMp3CodecIsRejectedWithoutTreatingItAsPcm() {
        assertTrue(CloudAiTtsEngine.isUnsupportedGeminiCodec("audio/mpeg"));
        assertTrue(CloudAiTtsEngine.isUnsupportedGeminiCodec("audio/mp3"));
        assertFalse(CloudAiTtsEngine.isUnsupportedGeminiCodec("audio/pcm;rate=24000"));
        assertFalse(CloudAiTtsEngine.isUnsupportedGeminiCodec("audio/L16"));
        assertFalse(CloudAiTtsEngine.isUnsupportedGeminiCodec(null));
    }

    @Test
    public void testGeminiUnsupportedCodecFallbackStopsAfterPartialPcm() {
        assertTrue(CloudAiTtsEngine.canFallbackAfterUnsupportedGeminiCodec(false));
        assertFalse(CloudAiTtsEngine.canFallbackAfterUnsupportedGeminiCodec(true));
    }

    @Test
    public void testStreamedFirstChunkMustContainPcmBeforeLaterChunksPlay() {
        assertTrue(CloudAiTtsEngine.isUsableStreamedFirstChunk(true, 2L, false));
        assertTrue(CloudAiTtsEngine.isUsableStreamedFirstChunk(true, 4096L, false));
        assertFalse(CloudAiTtsEngine.isUsableStreamedFirstChunk(false, 4096L, false));
        assertFalse(CloudAiTtsEngine.isUsableStreamedFirstChunk(true, 0L, false));
        assertFalse(CloudAiTtsEngine.isUsableStreamedFirstChunk(true, 4096L, true));
    }

    @Test
    public void testPrefetchRequiresCompleteNonEmptyAudio() {
        assertTrue(DirectTtsPipeline.isPrefetchAudioComplete(true, false, true));
        assertFalse(DirectTtsPipeline.isPrefetchAudioComplete(false, false, true));
        assertFalse(DirectTtsPipeline.isPrefetchAudioComplete(true, true, true));
        assertFalse(DirectTtsPipeline.isPrefetchAudioComplete(true, false, false));
    }

    @Test
    public void testOfflineFallbackRequiresSuccessfulHostCompletion() {
        assertTrue(DirectTtsPipeline.isOfflineFallbackComplete(true, true, null, false, true));
        assertFalse(DirectTtsPipeline.isOfflineFallbackComplete(false, true, null, false, true));
        assertFalse(DirectTtsPipeline.isOfflineFallbackComplete(true, false, null, false, true));
        assertFalse(DirectTtsPipeline.isOfflineFallbackComplete(true, true, "late host error", false, true));
        assertFalse(DirectTtsPipeline.isOfflineFallbackComplete(true, true, null, true, true));
        assertFalse(DirectTtsPipeline.isOfflineFallbackComplete(true, true, null, false, false));
    }

    @Test
    public void testEdgeHostCallbackFailureDoesNotCountAsProviderFailure() {
        assertTrue(EdgeFreeTtsClient.shouldCountAsProviderFailure(false, false));
        assertFalse(EdgeFreeTtsClient.shouldCountAsProviderFailure(true, false));
        assertFalse(EdgeFreeTtsClient.shouldCountAsProviderFailure(false, true));
        assertFalse(EdgeFreeTtsClient.shouldCountAsProviderFailure(true, true));
    }

    public static final class FakeHostEngineResolver {
        public static Engine e(String group) { return null; }
    }

    @Test
    public void testHostEngineResolverReflectionMethodIsReused() throws Exception {
        java.lang.reflect.Method first =
                DirectTtsPipeline.engineResolverMethodFor(FakeHostEngineResolver.class);
        java.lang.reflect.Method second =
                DirectTtsPipeline.engineResolverMethodFor(FakeHostEngineResolver.class);
        assertSame(first, second);
        assertEquals("e", first.getName());
        assertArrayEquals(new Class<?>[]{String.class}, first.getParameterTypes());
    }

    @Test
    public void testHostBridgeAndBackgroundExecutor() throws Exception {
        String status = HostBridge.verifyHostContract();
        assertNotNull(status);
        assertTrue(status.contains("0/10") || status.contains("宿主契约"));

        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicReference<String> threadName = new java.util.concurrent.atomic.AtomicReference<>();
        SynthesisLimiter.runBackground(() -> {
            threadName.set(Thread.currentThread().getName());
            latch.countDown();
        });
        assertTrue(latch.await(2, java.util.concurrent.TimeUnit.SECONDS));
        assertNotNull(threadName.get());
        assertTrue(threadName.get().startsWith("CloudTts-BG-"));

        byte[] wav = CloudAudioDecoder.pcm16MonoToWav(new byte[160], 16000);
        CloudAiTtsEngine.WavData parsed = CloudAudioDecoder.tryParseWavToPcm16Mono(wav);
        assertNotNull(parsed);
        assertEquals(16000, parsed.sampleRate);
        assertEquals(160, parsed.pcm.length);
    }

    @Test
    public void testCloudPrefsSecretAndHttpHelper() throws Exception {
        String enc = CloudPrefs.encryptSecret("sk-test-secret-123");
        assertNotNull(enc);
        assertFalse(enc.contains("sk-test-secret-123"));
        assertEquals("sk-test-secret-123", CloudPrefs.decryptSecret(enc));
        assertEquals("legacy-plain-key", CloudPrefs.decryptSecret("legacy-plain-key"));
        assertEquals("", CloudPrefs.decryptSecret(""));

        assertEquals("&lt;a&amp;b&gt;", CloudHttpHelper.escapeXml("<a&b>"));
        assertTrue(CloudHttpHelper.isLocalLoopbackUrl("http://127.0.0.1:8080/tts"));
        assertFalse(CloudHttpHelper.isLocalLoopbackUrl("https://api.openai.com/v1"));
        assertEquals("00ff", CloudHttpHelper.bytesToHex(new byte[]{0, (byte) 0xff}));
    }

    @Test
    public void testAudioPostProcessBypassPreservesLoudSpeechWithoutClipping() throws Exception {
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        android.speech.tts.SynthesisCallback delegate = (android.speech.tts.SynthesisCallback)
                java.lang.reflect.Proxy.newProxyInstance(
                        android.speech.tts.SynthesisCallback.class.getClassLoader(),
                        new Class<?>[]{android.speech.tts.SynthesisCallback.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getMaxBufferSize".equals(name)) return 8192;
                            if ("audioAvailable".equals(name)) {
                                out.write((byte[]) args[0], (Integer) args[1], (Integer) args[2]);
                                return android.speech.tts.TextToSpeech.SUCCESS;
                            }
                            if ("start".equals(name) || "done".equals(name)) return android.speech.tts.TextToSpeech.SUCCESS;
                            if (method.getReturnType() == boolean.class) return false;
                            return null;
                        });
        java.lang.reflect.Constructor<AudioPostProcessCallback> ctor =
                AudioPostProcessCallback.class.getDeclaredConstructor(
                        android.content.Context.class,
                        android.speech.tts.SynthesisRequest.class,
                        android.speech.tts.SynthesisCallback.class);
        ctor.setAccessible(true);
        AudioPostProcessCallback cb = ctor.newInstance(null, null, delegate);
        // 1) Auto-loudness OFF + volumeScale=1.0f => bit-exact bypass
        cb.setVolumeScale(1.0f);
        cb.start(24000, android.media.AudioFormat.ENCODING_PCM_16BIT, 1);

        byte[] input = new byte[64];
        for (int i = 0; i < input.length; i += 2) {
            short val = (short) ((i % 4 == 0) ? 26000 : -25000);
            input[i] = (byte) (val & 0xFF);
            input[i + 1] = (byte) ((val >>> 8) & 0xFF);
        }
        cb.audioAvailable(input, 0, input.length);
        cb.done();
        assertArrayEquals(input, out.toByteArray());

        // 2) Auto-loudness OFF + volumeScale=2.0f => still scales & soft-limits without hard clip
        out.reset();
        AudioPostProcessCallback cbScaled = ctor.newInstance(null, null, delegate);
        cbScaled.setVolumeScale(2.0f);
        cbScaled.start(24000, android.media.AudioFormat.ENCODING_PCM_16BIT, 1);
        cbScaled.audioAvailable(input, 0, input.length);
        cbScaled.done();
        byte[] scaled = out.toByteArray();
        assertEquals(input.length, scaled.length);
        for (int i = 0; i < scaled.length; i += 2) {
            short s = (short) ((scaled[i] & 0xFF) | ((scaled[i + 1] & 0xFF) << 8));
            assertTrue("Should boost & soft-limit without hard clip: " + s,
                    Math.abs((int) s) > 26000 && Math.abs((int) s) < 32767);
        }
    }
    @Test
    public void testFix42OnlineAndCloudAudioIntegrity() {
        // 1. SonicPcmProcessor 48kHz high-amplitude pitch period search must not int-overflow
        int sr = 48000;
        byte[] highAmp = new byte[sr * 2];
        for (int i = 0; i < sr; i++) {
            short v = (short) (Math.sin(2.0 * Math.PI * 100.0 * i / sr) * 30000.0);
            highAmp[i * 2] = (byte) (v & 0xFF);
            highAmp[i * 2 + 1] = (byte) ((v >>> 8) & 0xFF);
        }
        byte[] sonicOut = new SonicPcmProcessor(sr, 1.15f, 1.1f).processBytes(highAmp, 0, highAmp.length, true);
        assertTrue(sonicOut.length > 0 && (sonicOut.length & 1) == 0);

        // 2. alignedPcmChunkSize must respect callback maxBufferSize < 2048
        assertEquals(1024, DirectTtsPipeline.alignedPcmChunkSize(1024, 8192, 2));

        // 3. HostPcmNormalizer downmixes 48kHz stereo to 24kHz mono cleanly
        DirectTtsPipeline.HostPcmNormalizer norm = new DirectTtsPipeline.HostPcmNormalizer(24000);
        norm.configure(48000, android.media.AudioFormat.ENCODING_PCM_16BIT, 2);
        final java.io.ByteArrayOutputStream normOut = new java.io.ByteArrayOutputStream();
        DirectTtsPipeline.Pcm16ChunkConsumer consumer = (pcm, off, len) -> normOut.write(pcm, off, len);
        byte[] stereo48 = new byte[4800 * 4]; // 100ms @ 48kHz stereo
        for (int i = 0; i < 4800; i++) {
            short s = (short) (Math.sin(2.0 * Math.PI * 440.0 * i / 48000.0) * 12000.0);
            stereo48[i * 4] = (byte) (s & 0xFF);
            stereo48[i * 4 + 1] = (byte) ((s >>> 8) & 0xFF);
            stereo48[i * 4 + 2] = (byte) (s & 0xFF);
            stereo48[i * 4 + 3] = (byte) ((s >>> 8) & 0xFF);
        }
        norm.push(stereo48, 0, stereo48.length, consumer);
        norm.finish(consumer);
        byte[] mono24 = normOut.toByteArray();
        assertTrue(mono24.length > 4000 && mono24.length <= 4800 * 2 && (mono24.length & 1) == 0);

        // 4. CloudAudioDecoder.resamplePcm16Mono doubles length when 24k -> 48k
        byte[] mono24In = new byte[2400 * 2];
        byte[] up48 = CloudAudioDecoder.resamplePcm16Mono(mono24In, 24000, 48000);
        assertEquals(4800 * 2, up48.length);
    }
    @Test
    public void testFix43NativeRateCacheAndZeroResampleCapture() {
        long gen = CloudPcmCache.cacheGeneration();
        String key = CloudPcmCache.buildKey("spk_native", 1.0f, 1.0f, 0, "", "", "native-rate-test");
        byte[] raw = new byte[] { 10, 20, 30, 40, 50, 60 };
        assertTrue(CloudPcmCache.putNative(null, key, 48000, raw, gen));
        CloudPcmCache.NativeEntry entry = CloudPcmCache.getNative(null, key, gen);
        assertNotNull(entry);
        assertEquals(48000, entry.sampleRate);
        assertArrayEquals(raw, entry.pcm);
        CloudPcmCache.clear(null);

        DirectTtsPipeline.HostPcmNormalizer nativeNorm = new DirectTtsPipeline.HostPcmNormalizer(0);
        nativeNorm.configure(44100, android.media.AudioFormat.ENCODING_PCM_16BIT, 2);
        final java.io.ByteArrayOutputStream cap = new java.io.ByteArrayOutputStream();
        byte[] stereo = new byte[400];
        nativeNorm.push(stereo, 0, stereo.length, (pcm, off, len) -> cap.write(pcm, off, len));
        nativeNorm.finish((pcm, off, len) -> cap.write(pcm, off, len));
        assertEquals(44100, nativeNorm.getSrcRate());
        assertEquals(200, cap.toByteArray().length);
    }

    @Test
    public void testUnifiedPcmNormalizerConversionsSplitFramesAndRejection() {
        TtsDiagnostics.clear();

        // 1. ENCODING_PCM_FLOAT stereo split across odd chunk boundaries (5 bytes + 3 bytes = 1 frame)
        DirectTtsPipeline.HostPcmNormalizer floatNorm = new DirectTtsPipeline.HostPcmNormalizer(0);
        assertTrue(floatNorm.configure(24000, android.media.AudioFormat.ENCODING_PCM_FLOAT, 2));
        java.nio.ByteBuffer floatBuf = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        floatBuf.putFloat(0.5f);
        floatBuf.putFloat(-0.5f);
        byte[] floatBytes = floatBuf.array();
        final java.io.ByteArrayOutputStream floatOut = new java.io.ByteArrayOutputStream();
        DirectTtsPipeline.Pcm16ChunkConsumer floatConsumer = (pcm, off, len) -> floatOut.write(pcm, off, len);
        floatNorm.push(floatBytes, 0, 5, floatConsumer);
        assertEquals(0, floatOut.size());
        floatNorm.push(floatBytes, 5, 3, floatConsumer);
        floatNorm.finish(floatConsumer);
        byte[] monoFromFloat = floatOut.toByteArray();
        assertEquals(2, monoFromFloat.length);
        short floatSample = (short) ((monoFromFloat[0] & 0xFF) | ((monoFromFloat[1] & 0xFF) << 8));
        assertTrue(Math.abs(floatSample) <= 2);

        // 2. ENCODING_PCM_8BIT mono conversion (0x00 -> -32768, 0x80 -> 0, 0xFF -> 32512)
        DirectTtsPipeline.HostPcmNormalizer pcm8Norm = new DirectTtsPipeline.HostPcmNormalizer(0);
        assertTrue(pcm8Norm.configure(16000, android.media.AudioFormat.ENCODING_PCM_8BIT, 1));
        final java.io.ByteArrayOutputStream pcm8Out = new java.io.ByteArrayOutputStream();
        byte[] pcm8In = new byte[] { 0x00, (byte) 0x80, (byte) 0xFF };
        pcm8Norm.push(pcm8In, 0, pcm8In.length, (pcm, off, len) -> pcm8Out.write(pcm, off, len));
        pcm8Norm.finish((pcm, off, len) -> pcm8Out.write(pcm, off, len));
        byte[] pcm8Converted = pcm8Out.toByteArray();
        assertEquals(6, pcm8Converted.length);
        java.nio.ByteBuffer bb8 = java.nio.ByteBuffer.wrap(pcm8Converted).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        assertEquals((short) -32768, bb8.getShort(0));
        assertEquals((short) 0, bb8.getShort(2));
        assertEquals((short) 32512, bb8.getShort(4));

        // 3. Unsupported encoding or channel count must be rejected and drop nothing as PCM16
        DirectTtsPipeline.HostPcmNormalizer badNorm = new DirectTtsPipeline.HostPcmNormalizer(0);
        assertFalse(badNorm.configure(24000, 999, 1));
        assertFalse(badNorm.isFormatSupported());
        final java.io.ByteArrayOutputStream badOut = new java.io.ByteArrayOutputStream();
        badNorm.push(new byte[] { 1, 2, 3, 4 }, 0, 4, (pcm, off, len) -> badOut.write(pcm, off, len));
        assertEquals(0, badOut.size());
        assertFalse(badNorm.configure(24000, android.media.AudioFormat.ENCODING_PCM_16BIT, 6));
    }

    @Test
    public void testCloudAudioDecoderWavBitDepthAndChannelValidation() {
        // Build minimal WAV helper
        // 1. 24-bit mono WAV: sample 0x400000 -> 0x4000 (16384)
        byte[] pcm24 = new byte[] { 0x00, 0x00, 0x40, 0x00, 0x00, (byte) 0xC0 };
        byte[] wav24 = buildTestWav(1, 1, 24000, 24, pcm24);
        CloudAiTtsEngine.WavData parsed24 = CloudAudioDecoder.tryParseWavToPcm16Mono(wav24);
        assertNotNull(parsed24);
        assertEquals(24000, parsed24.sampleRate);
        assertEquals(4, parsed24.pcm.length);
        java.nio.ByteBuffer bb24 = java.nio.ByteBuffer.wrap(parsed24.pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        assertEquals((short) 16384, bb24.getShort(0));
        assertEquals((short) -16384, bb24.getShort(2));

        // 2. 32-bit IEEE float stereo WAV: (+0.5f, +0.5f) -> ~16384 mono
        java.nio.ByteBuffer f32 = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        f32.putFloat(0.5f);
        f32.putFloat(0.5f);
        byte[] wavFloat = buildTestWav(3, 2, 48000, 32, f32.array());
        CloudAiTtsEngine.WavData parsedFloat = CloudAudioDecoder.tryParseWavToPcm16Mono(wavFloat);
        assertNotNull(parsedFloat);
        assertEquals(48000, parsedFloat.sampleRate);
        assertEquals(2, parsedFloat.pcm.length);
        short floatMono = java.nio.ByteBuffer.wrap(parsedFloat.pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(0);
        assertTrue(Math.abs(floatMono - 16384) <= 1);

        // 3. Unsupported 12-bit integer WAV and 6-channel WAV must be rejected (empty PCM)
        byte[] wav12 = buildTestWav(1, 1, 24000, 12, new byte[] { 1, 2, 3, 4 });
        CloudAiTtsEngine.WavData parsed12 = CloudAudioDecoder.tryParseWavToPcm16Mono(wav12);
        assertNotNull(parsed12);
        assertEquals(0, parsed12.pcm.length);

        byte[] wav6ch = buildTestWav(1, 6, 24000, 16, new byte[24]);
        CloudAiTtsEngine.WavData parsed6ch = CloudAudioDecoder.tryParseWavToPcm16Mono(wav6ch);
        assertNotNull(parsed6ch);
        assertEquals(0, parsed6ch.pcm.length);
    }

    private static byte[] buildTestWav(int audioFormat, int channels, int sampleRate, int bitsPerSample, byte[] data) {
        int blockAlign = channels * Math.max(1, bitsPerSample / 8);
        int byteRate = sampleRate * blockAlign;
        java.nio.ByteBuffer header = java.nio.ByteBuffer.allocate(44 + data.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        header.put("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        header.putInt(36 + data.length);
        header.put("WAVE".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        header.put("fmt ".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        header.putInt(16);
        header.putShort((short) audioFormat);
        header.putShort((short) channels);
        header.putInt(sampleRate);
        header.putInt(byteRate);
        header.putShort((short) blockAlign);
        header.putShort((short) bitsPerSample);
        header.put("data".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        header.putInt(data.length);
        header.put(data);
        return header.array();
    }

    @Test
    public void testUpwardSampleRateAlignmentAndSonicOddByteCarry() {
        // Single segment always preserves detected native rate
        assertEquals(24000, DirectTtsPipeline.resolveUpwardTargetRate(24000, 48000, false));
        assertEquals(48000, DirectTtsPipeline.resolveUpwardTargetRate(48000, 24000, false));

        // Multi-segment aligns upward to maxKnownPlanRate, never downsampling high-rate voices
        assertEquals(48000, DirectTtsPipeline.resolveUpwardTargetRate(24000, 48000, true));
        assertEquals(48000, DirectTtsPipeline.resolveUpwardTargetRate(48000, 24000, true));
        assertEquals(24000, DirectTtsPipeline.resolveUpwardTargetRate(24000, 24000, true));

        // SonicPcmProcessor with odd-byte split chunks matches even-chunk processing
        int sr = 24000;
        byte[] pcm = new byte[4800];
        for (int i = 0; i < 2400; i++) {
            short v = (short) (Math.sin(2.0 * Math.PI * 300.0 * i / sr) * 10000.0);
            pcm[i * 2] = (byte) (v & 0xFF);
            pcm[i * 2 + 1] = (byte) ((v >>> 8) & 0xFF);
        }
        byte[] wholeOut = new SonicPcmProcessor(sr, 1.2f, 1.0f).processBytes(pcm, 0, pcm.length, true);

        SonicPcmProcessor splitSonic = new SonicPcmProcessor(sr, 1.2f, 1.0f);
        java.io.ByteArrayOutputStream splitOut = new java.io.ByteArrayOutputStream();
        int pos = 0;
        int[] steps = new int[] { 333, 555, 777, 999 };
        int si = 0;
        while (pos < pcm.length) {
            int n = Math.min(steps[si % steps.length], pcm.length - pos);
            byte[] part = splitSonic.processBytes(pcm, pos, n, false);
            splitOut.write(part, 0, part.length);
            pos += n;
            si++;
        }
        byte[] tail = splitSonic.processBytes(null, 0, 0, true);
        splitOut.write(tail, 0, tail.length);
        assertArrayEquals(wholeOut, splitOut.toByteArray());
    }

    @Test
    public void testDecodeCompressedAudioRespectsPreCancelledFlag() {
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean(true);
        assertNull(CloudAudioDecoder.decodeCompressedAudioToPcm(null, new byte[] { 1, 2, 3 }, new int[] { 24000 }, cancelled));
    }

    @Test
    public void testAutoLoudnessLevelsQuietAndLoudSpeakersWithoutClipping() throws Exception {
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        android.speech.tts.SynthesisCallback delegate = (android.speech.tts.SynthesisCallback)
                java.lang.reflect.Proxy.newProxyInstance(
                        android.speech.tts.SynthesisCallback.class.getClassLoader(),
                        new Class<?>[]{android.speech.tts.SynthesisCallback.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getMaxBufferSize".equals(name)) return 8192;
                            if ("audioAvailable".equals(name)) {
                                out.write((byte[]) args[0], (Integer) args[1], (Integer) args[2]);
                                return android.speech.tts.TextToSpeech.SUCCESS;
                            }
                            if ("start".equals(name) || "done".equals(name)) return android.speech.tts.TextToSpeech.SUCCESS;
                            if (method.getReturnType() == boolean.class) return false;
                            return null;
                        });
        java.lang.reflect.Constructor<AudioPostProcessCallback> ctor =
                AudioPostProcessCallback.class.getDeclaredConstructor(
                        android.content.Context.class,
                        android.speech.tts.SynthesisRequest.class,
                        android.speech.tts.SynthesisCallback.class);
        ctor.setAccessible(true);
        AudioPostProcessCallback cb = ctor.newInstance(null, null, delegate);
        cb.setAutoLoudnessForTest(true);
        cb.setActiveSpeakerKey("test_quiet_speaker");
        cb.start(24000, android.media.AudioFormat.ENCODING_PCM_16BIT, 1);

        // 1. Quiet speaker (amp=1000) should be gently boosted (> 1000) without distortion
        byte[] quiet = new byte[480];
        for (int i = 0; i < 240; i++) {
            short v = (short) Math.round(Math.sin(2.0 * Math.PI * 300.0 * i / 24000.0) * 1000.0);
            quiet[i * 2] = (byte) (v & 0xFF);
            quiet[i * 2 + 1] = (byte) ((v >>> 8) & 0xFF);
        }
        cb.audioAvailable(quiet, 0, quiet.length);
        byte[] quietOut = out.toByteArray();
        assertEquals(quiet.length, quietOut.length);
        int quietOutPeak = 0;
        for (int i = 0; i < quietOut.length; i += 2) {
            short s = (short) ((quietOut[i] & 0xFF) | ((quietOut[i + 1] & 0xFF) << 8));
            quietOutPeak = Math.max(quietOutPeak, Math.abs((int) s));
        }
        assertTrue("Quiet voice should be boosted", quietOutPeak > 1100 && quietOutPeak <= 1700);

        // 2. Loud speaker (amp=32000) must be attenuated/soft-limited below 32761 (no hard clip)
        out.reset();
        cb.setActiveSpeakerKey("test_loud_speaker");
        byte[] loud = new byte[480];
        for (int i = 0; i < 240; i++) {
            short v = (short) Math.round(Math.sin(2.0 * Math.PI * 300.0 * i / 24000.0) * 32000.0);
            loud[i * 2] = (byte) (v & 0xFF);
            loud[i * 2 + 1] = (byte) ((v >>> 8) & 0xFF);
        }
        cb.audioAvailable(loud, 0, loud.length);
        byte[] loudOut = out.toByteArray();
        assertEquals(loud.length, loudOut.length);
        int loudOutPeak = 0;
        for (int i = 0; i < loudOut.length; i += 2) {
            short s = (short) ((loudOut[i] & 0xFF) | ((loudOut[i + 1] & 0xFF) << 8));
            loudOutPeak = Math.max(loudOutPeak, Math.abs((int) s));
        }
        assertTrue("Loud voice peak must stay below 32761", loudOutPeak < 32761);
        cb.done();
    }

    @Test
    public void testAutoLoudnessAppliesVolumeScale() throws Exception {
        final java.io.ByteArrayOutputStream outFull = new java.io.ByteArrayOutputStream();
        final java.io.ByteArrayOutputStream outHalf = new java.io.ByteArrayOutputStream();
        java.lang.reflect.Constructor<AudioPostProcessCallback> ctor =
                AudioPostProcessCallback.class.getDeclaredConstructor(
                        android.content.Context.class,
                        android.speech.tts.SynthesisRequest.class,
                        android.speech.tts.SynthesisCallback.class);
        ctor.setAccessible(true);

        byte[] pcm = new byte[480];
        for (int i = 0; i < 240; i++) {
            short v = (short) Math.round(Math.sin(2.0 * Math.PI * 300.0 * i / 24000.0) * 6000.0);
            pcm[i * 2] = (byte) (v & 0xFF);
            pcm[i * 2 + 1] = (byte) ((v >>> 8) & 0xFF);
        }

        for (int run = 0; run < 2; run++) {
            final java.io.ByteArrayOutputStream target = (run == 0) ? outFull : outHalf;
            android.speech.tts.SynthesisCallback delegate = (android.speech.tts.SynthesisCallback)
                    java.lang.reflect.Proxy.newProxyInstance(
                            android.speech.tts.SynthesisCallback.class.getClassLoader(),
                            new Class<?>[]{android.speech.tts.SynthesisCallback.class},
                            (proxy, method, args) -> {
                                String name = method.getName();
                                if ("getMaxBufferSize".equals(name)) return 8192;
                                if ("audioAvailable".equals(name)) {
                                    target.write((byte[]) args[0], (Integer) args[1], (Integer) args[2]);
                                    return android.speech.tts.TextToSpeech.SUCCESS;
                                }
                                if ("start".equals(name) || "done".equals(name)) return android.speech.tts.TextToSpeech.SUCCESS;
                                if (method.getReturnType() == boolean.class) return false;
                                return null;
                            });
            AudioPostProcessCallback cb = ctor.newInstance(null, null, delegate);
            cb.setAutoLoudnessForTest(true);
            cb.setActiveSpeakerKey(run == 0 ? "vol_scale_full" : "vol_scale_half");
            cb.setVolumeScale(run == 0 ? 1.0f : 0.5f);
            cb.start(24000, android.media.AudioFormat.ENCODING_PCM_16BIT, 1);
            cb.audioAvailable(pcm, 0, pcm.length);
            cb.done();
        }

        byte[] fullBytes = outFull.toByteArray();
        byte[] halfBytes = outHalf.toByteArray();
        assertEquals(pcm.length, fullBytes.length);
        assertEquals(pcm.length, halfBytes.length);
        int peakFull = 0;
        int peakHalf = 0;
        for (int i = 0; i < fullBytes.length; i += 2) {
            short sf = (short) ((fullBytes[i] & 0xFF) | ((fullBytes[i + 1] & 0xFF) << 8));
            short sh = (short) ((halfBytes[i] & 0xFF) | ((halfBytes[i + 1] & 0xFF) << 8));
            peakFull = Math.max(peakFull, Math.abs((int) sf));
            peakHalf = Math.max(peakHalf, Math.abs((int) sh));
        }
        assertTrue("volumeScale=0.5f should attenuate output vs 1.0f", peakHalf > 0 && peakHalf < peakFull * 0.65);
    }

    @Test
    public void testTryParseWavToPcm16MonoHandlesHugeChunkSizeWithoutOverflow() {
        byte[] malformedWav = new byte[44];
        // RIFF....WAVE
        malformedWav[0] = 'R'; malformedWav[1] = 'I'; malformedWav[2] = 'F'; malformedWav[3] = 'F';
        malformedWav[8] = 'W'; malformedWav[9] = 'A'; malformedWav[10] = 'V'; malformedWav[11] = 'E';
        // fmt  chunk with huge size near Integer.MAX_VALUE
        malformedWav[12] = 'f'; malformedWav[13] = 'm'; malformedWav[14] = 't'; malformedWav[15] = ' ';
        int huge = Integer.MAX_VALUE - 8;
        malformedWav[16] = (byte) (huge & 0xFF);
        malformedWav[17] = (byte) ((huge >>> 8) & 0xFF);
        malformedWav[18] = (byte) ((huge >>> 16) & 0xFF);
        malformedWav[19] = (byte) ((huge >>> 24) & 0xFF);
        // Should not throw IllegalArgumentException or IndexOutOfBoundsException
        CloudAiTtsEngine.WavData decoded = CloudAudioDecoder.tryParseWavToPcm16Mono(malformedWav);
        assertNotNull(decoded);
        assertEquals(0, decoded.pcm.length);
    }

    @Test
    public void testXfPeiyinClientProtocolHelpersAndRouting() throws Exception {
        org.nobody.multitts.tts.speaker.Speaker offlineSpk = new org.nobody.multitts.tts.speaker.Speaker();
        offlineSpk.id = "xfpeiyin_local";
        offlineSpk.group = "xfpeiyin";
        offlineSpk.type = 0;
        Engine xfEng = new Engine("xfpeiyin", "讯飞配音");
        assertFalse("Offline type=0 must never be intercepted", XfPeiyinTtsClient.isBuiltInXfPeiyinEngine(xfEng, offlineSpk));

        org.nobody.multitts.tts.speaker.Speaker onlineSpk = new org.nobody.multitts.tts.speaker.Speaker();
        onlineSpk.id = "xfpeiyin_60110";
        onlineSpk.group = "xfpeiyin";
        onlineSpk.type = 1;
        onlineSpk.code = "60110";
        onlineSpk.param = "60110,extra";
        assertTrue(XfPeiyinTtsClient.isBuiltInXfPeiyinEngine(xfEng, onlineSpk));
        assertEquals("60110", XfPeiyinTtsClient.resolveVid(onlineSpk));

        org.nobody.multitts.tts.speaker.Speaker extSpk = new org.nobody.multitts.tts.speaker.Speaker();
        extSpk.code = "fallback_code";
        extSpk.param = "@vid";
        extSpk.extendUI = "[{\"code\":\"vid\",\"name\":\"风格\",\"value\":\"65610\"}]";
        assertEquals("65610", XfPeiyinTtsClient.resolveVid(extSpk));

        Engine cloudEng = new Engine("cloud_openai", "OpenAI");
        cloudEng.url = "https://api.openai.com/v1/audio/speech";
        assertFalse(XfPeiyinTtsClient.isBuiltInXfPeiyinEngine(cloudEng, onlineSpk));

        assertEquals(0, XfPeiyinTtsClient.mapSpeed(50.0f));
        assertEquals(200, XfPeiyinTtsClient.mapSpeed(100.0f));
        assertEquals(-4, XfPeiyinTtsClient.mapVolume(50.0f));

        String signBody = XfPeiyinTtsClient.buildSignRequestBody(XfPeiyinTtsClient.md5Hex("测试"));
        assertTrue(signBody.contains("\"channel\":40000001"));
        assertTrue(signBody.contains("\"synth_text_hash_code\":\"" + XfPeiyinTtsClient.md5Hex("测试") + "\""));

        String sample = "{\"synth_text_hash_code\":\"" + XfPeiyinTtsClient.md5Hex("测试") + "\"}";
        byte[] enc = XfPeiyinTtsClient.aesEncrypt(sample.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] dec = XfPeiyinTtsClient.aesDecrypt(enc);
        assertEquals(sample, new String(dec, java.nio.charset.StandardCharsets.UTF_8));

        String url = XfPeiyinTtsClient.buildSynthUrl("12345", "abc", "60110", 0, 0, "你好");
        assertTrue(url.contains("https://peiyin.xunfei.cn/synth?ts=12345&sign=abc"));
        assertTrue(url.contains("&vid=60110&volume=0&speed=0&"));
        assertEquals(2, XfPeiyinTtsClient.splitSentences("第一句话比较长一点。第二句话也在这里！").size());
        java.util.List<String> quoted = XfPeiyinTtsClient.splitSentences("“芸娘的兄嫂以及幼弟，都赎回来了，大人要不要召他们来见。”");
        assertEquals("Closing quote must stay with previous sentence", 1, quoted.size());
        assertEquals("“芸娘的兄嫂以及幼弟，都赎回来了，大人要不要召他们来见。”", quoted.get(0));
        assertFalse(XfPeiyinTtsClient.hasSpeakableChar("”。！"));
    }

    @Test
    public void testVolcTranslateRoutingNeverInterceptsOfflineByteDance() {
        org.nobody.multitts.tts.speaker.Speaker offlineBd = new org.nobody.multitts.tts.speaker.Speaker();
        offlineBd.id = "bytedance_zh_01";
        offlineBd.group = "bytedance";
        offlineBd.type = 0;
        Engine bdOfflineEng = new Engine("bytedance", "字节跳动");
        assertFalse("Offline ByteDance type=0 must never be intercepted",
                VolcTranslateTtsClient.isBuiltInVolcTranslateEngine(bdOfflineEng, offlineBd));

        org.nobody.multitts.tts.speaker.Speaker volcSpk = new org.nobody.multitts.tts.speaker.Speaker();
        volcSpk.id = "volc_zh_female";
        volcSpk.group = "volcengine";
        volcSpk.type = 1;
        volcSpk.locale = "zh-CN";
        Engine volcEng = new Engine("volcengine", "火山翻译");
        assertTrue(VolcTranslateTtsClient.isBuiltInVolcTranslateEngine(volcEng, volcSpk));
        assertEquals("zh", VolcTranslateTtsClient.resolveLanguage(volcSpk));
        assertEquals(VolcTranslateTtsClient.CRX_ENDPOINT, VolcTranslateTtsClient.resolveEndpoint(volcSpk));

        volcSpk.param = "web";
        assertEquals(VolcTranslateTtsClient.WEB_ENDPOINT, VolcTranslateTtsClient.resolveEndpoint(volcSpk));
    }

    @Test
    public void testCloudConfigDefaultTimeoutAndBalancedVoiceGenderFallback() {
        CloudTtsConfig cfg = new CloudTtsConfig();
        assertEquals(25, cfg.timeoutSeconds);

        BackgroundRoleAnalyzer.PoolVoice maleVoice = new BackgroundRoleAnalyzer.PoolVoice();
        maleVoice.id = "male_1";
        maleVoice.gender = "male";
        maleVoice.ageGroup = "男性青年";

        BackgroundRoleAnalyzer.PoolVoice unclassifiedVoice = new BackgroundRoleAnalyzer.PoolVoice();
        unclassifiedVoice.id = "unclassified_1";
        unclassifiedVoice.gender = "unknown";
        unclassifiedVoice.ageGroup = "通用";

        java.util.List<BackgroundRoleAnalyzer.PoolVoice> pool = java.util.Arrays.asList(maleVoice, unclassifiedVoice);
        BackgroundRoleAnalyzer.PoolVoice picked = BackgroundRoleAnalyzer.pickBalancedVoice(
                pool, "female", new java.util.HashMap<>());
        assertNotNull(picked);
        assertEquals("For a known female character, an unclassified voice remains a safer fallback than a known male voice",
                "unclassified_1", picked.id);

        assertEquals("unknown", BackgroundRoleAnalyzer.inferVoiceGender("中性音色", "青年", 0));
        assertEquals("female", BackgroundRoleAnalyzer.inferVoiceGender("角色A", "少妇", 0));
        assertEquals("female", BackgroundRoleAnalyzer.inferVoiceGender("老奶奶", "", 0));
        assertEquals("male", BackgroundRoleAnalyzer.inferVoiceGender("青年男飞碟哥", "青年", 0));
    }

    @Test
    public void testBdoTtsRoutingLvtvAndCrossLineRoleExtraction() throws Exception {
        org.nobody.multitts.tts.speaker.Speaker bdSpk = new org.nobody.multitts.tts.speaker.Speaker();
        bdSpk.id = "bdotts_4100";
        bdSpk.type = 1;
        bdSpk.param = "4100,1337";
        Engine bdEng = new Engine("bdotts", "BDoTTS");
        assertTrue(BdoTtsClient.isBuiltInBdoTtsEngine(bdEng, bdSpk));
        assertEquals(4100, BdoTtsClient.resolvePer(bdSpk));
        assertEquals(1337, BdoTtsClient.resolvePdt(bdSpk));

        org.nobody.multitts.tts.speaker.Speaker offSpk = new org.nobody.multitts.tts.speaker.Speaker();
        offSpk.id = "bdetts_1";
        offSpk.type = 0;
        Engine offEng = new Engine("bdetts", "百度离线");
        assertFalse(BdoTtsClient.isBuiltInBdoTtsEngine(offEng, offSpk));

        byte[] payload = "{\"tex\":\"你好\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] lvtv = BdoTtsClient.buildLvtvFrame(1, payload, 3);
        BdoTtsClient.LvtvFrame parsed = BdoTtsClient.parseLvtvFrame(lvtv);
        assertEquals((byte) 3, parsed.seq);
        assertEquals((byte) 1, parsed.msgType);
        assertArrayEquals(payload, parsed.body);

        assertEquals(5.0f, BdoTtsClient.mapBaiduPitch(50.0f), 0.001f);
        assertEquals(0.0f, BdoTtsClient.mapBaiduPitch(0.0f), 0.001f);
        assertEquals(15.0f, BdoTtsClient.mapBaiduPitch(100.0f), 0.001f);
        String reqJson = BdoTtsClient.buildRequestJson("sn1", "cuid1", 1337, 4100, 7.0f, BdoTtsClient.mapBaiduPitch(50.0f), 5, "测试");
        assertTrue(reqJson.contains("\"per\":4100"));
        assertTrue(reqJson.contains("\"aue\":3"));

        String crossLine = "见韩谦沉默不语，冯文澜说道：\n“贤侄若能助冯家渡过此劫……”\n"
                + "冯文澜苦涩地说道，\n“而想必贤侄也知道。”";
        java.util.List<java.util.Map.Entry<String, Integer>> counts =
                BackgroundRoleAnalyzer.extractLocalRoleCounts(crossLine);
        boolean foundFeng = false;
        for (java.util.Map.Entry<String, Integer> e : counts) {
            if ("冯文澜".equals(e.getKey()) && e.getValue() >= 2) {
                foundFeng = true;
            }
        }
        assertTrue("Cross-line narration+dialogue should extract 冯文澜", foundFeng);
    }

    @Test
    public void testVolumeHeadroomAliasNormalizationCacheTrimAndDiagPerf() {
        assertEquals(4, BdoTtsClient.mapBaiduVolume(50.0f));
        assertEquals(0, BdoTtsClient.mapBaiduVolume(0.0f));
        assertEquals(13, BdoTtsClient.mapBaiduVolume(100.0f));

        java.util.List<String> boundRoles = java.util.Arrays.asList("韩谦", "冯文澜", "冯翊");
        assertEquals("韩谦", DialogueContextTracker.resolveTitleAliasRole("韩主事", boundRoles));
        assertEquals("韩谦", DialogueContextTracker.resolveTitleAliasRole("韩公子", boundRoles));
        assertNull("Ambiguous surname must not merge", DialogueContextTracker.resolveTitleAliasRole("冯大人", boundRoles));

        String k1 = CloudPcmCache.buildKey("spk", 1.0f, 1.0f, 24000, "", "", "  你好，世界  ");
        String k2 = CloudPcmCache.buildKey("spk", 1.0f, 1.0f, 24000, "", "", "你好，世界");
        assertNotNull(k1);
        assertEquals(k1, k2);

        java.util.List<TtsDiagnostics.Entry> diagEntries = java.util.Arrays.asList(
                new TtsDiagnostics.Entry(1L, "单音色", "a", "r", "BDoTTS", 200L, true, "", -1, -1, false, -1, "NONE", "OK"),
                new TtsDiagnostics.Entry(2L, "单音色", "b", "r", "BDoTTS", 600L, true, "", -1, -1, false, -1, "NONE", "OK"),
                new TtsDiagnostics.Entry(3L, "单音色", "c", "r", "讯飞配音", 1000L, false, "err", -1, -1, false, -1, "BEFORE_FIRST_PCM", "ERROR")
        );
        String perf = TtsDiagnostics.buildEnginePerfSummary(diagEntries);
        assertTrue(perf.contains("BDoTTS：2/2 成功 · 均值 400ms · P95 600ms"));
        assertTrue(perf.contains("讯飞配音：0/1 成功 · 均值 1000ms · P95 1000ms"));

        assertTrue(DialogueContextTracker.isAbstractHostRole(null));
        assertTrue(DialogueContextTracker.isAbstractHostRole(""));
        assertTrue(DialogueContextTracker.isAbstractHostRole("对话"));
        assertTrue(DialogueContextTracker.isAbstractHostRole("韩"));
        assertFalse(DialogueContextTracker.isAbstractHostRole("韩谦"));
        assertTrue(DialogueContextTracker.isAbstractHostRole("自动"));

        assertEquals("男性配角", BackgroundRoleAnalyzer.resolveLockedRolePrefix("male"));
        assertEquals("女性配角", BackgroundRoleAnalyzer.resolveLockedRolePrefix("female"));

        java.util.Map<String, String> roleMap = new java.util.HashMap<>();
        java.util.Map<String, Boolean> manualFlags = new java.util.HashMap<>();
        java.util.Set<String> pureSet = new java.util.LinkedHashSet<>();
        // 先加载手动，再加载自动：不能被自动覆盖
        DialogueContextTracker.mergeRoleEntryWithManualPrecedence(roleMap, manualFlags, pureSet, "男性主角+韩谦", "小爱星河", true);
        DialogueContextTracker.mergeRoleEntryWithManualPrecedence(roleMap, manualFlags, pureSet, "自动+韩谦", "老年孙憨厚", false);
        assertEquals("小爱星河", roleMap.get("韩谦"));
        // 先加载自动，再加载手动：手动必须覆盖自动
        DialogueContextTracker.mergeRoleEntryWithManualPrecedence(roleMap, manualFlags, pureSet, "自动+杨密", "老年磁性男声", false);
        DialogueContextTracker.mergeRoleEntryWithManualPrecedence(roleMap, manualFlags, pureSet, "男性配角+杨密", "中年男度小贤", true);
        assertEquals("中年男度小贤", roleMap.get("杨密"));
    }

    @Test
    public void testRoleCleaningAndInvalidPhraseFiltering() {
        java.util.List<String> known = java.util.Arrays.asList("韩谦", "沈鹤", "杨密", "冼寻樵");

        // 1. 状态副词尾（X然）与动作尾剥离及已知角色归并
        assertEquals("韩谦", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("韩谦谦然", known));
        assertEquals("沈鹤", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("沈鹤默然", known));
        assertEquals("杨密", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("杨密淡然", known));
        assertEquals("韩谦", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("韩谦拱手", known));

        // 2. 拦截含状态词或偏正/排行短语的假人名
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("韩谦谦然"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("沈鹤默然"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("冼寻樵口中的第七子"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("第七子"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("韩府中的管家"));

        // 3. 本地正则提取：从“韩谦谦然说道”中提取干净的韩谦，而非韩谦谦然
        String sample = "韩谦谦然说道：“陛下所思甚是。”\n沈鹤默然道：“老臣附议。”";
        java.util.List<java.util.Map.Entry<String, Integer>> extracted = BackgroundRoleAnalyzer.extractLocalRoleCounts(sample);
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (java.util.Map.Entry<String, Integer> e : extracted) {
            names.add(e.getKey());
        }
        assertTrue(names.contains("韩谦"));
        assertTrue(names.contains("沈鹤"));
        assertFalse(names.contains("韩谦谦然"));
        assertFalse(names.contains("沈鹤默然"));

        // 4. 跨句上下文提取：从前句剥离状态副词
        assertEquals("韩谦", DialogueContextTracker.extractSpeakerNameFromPrev("韩谦谦然说道："));
        assertEquals("杨密", DialogueContextTracker.extractSpeakerNameFromPrev("杨密淡然笑道："));

        // 5. 接入 assets/stopwords.txt（仅收 >=2 字整词，单字姓氏不误杀）
        try {
            BackgroundRoleAnalyzer.setAssetStopwordsForTest(
                    java.util.Arrays.asList("向", "于", "传闻", "急匆匆", "自各儿", "抽冷子"));
            assertFalse(BackgroundRoleAnalyzer.isValidRoleName("传闻"));
            assertFalse(BackgroundRoleAnalyzer.isValidRoleName("急匆匆"));
            assertFalse(BackgroundRoleAnalyzer.isValidRoleName("自各儿"));
            assertFalse(BackgroundRoleAnalyzer.isValidRoleName("抽冷子"));
            assertTrue(BackgroundRoleAnalyzer.isValidRoleName("向晚"));
            assertTrue(BackgroundRoleAnalyzer.isValidRoleName("于谦"));
        } finally {
            BackgroundRoleAnalyzer.setAssetStopwordsForTest(null);
        }
    }

    @Test
    public void testAgeBucketInferenceAndVoiceMatching() {
        assertEquals("elder", BackgroundRoleAnalyzer.inferRoleAgeFromContext("沈老白发苍苍说道：", "沈老"));
        assertEquals("elder", BackgroundRoleAnalyzer.inferRoleAgeFromContext("杨密已逾花甲之年。杨密白发苍苍叹道：", "杨密"));
        // 防“老谋深算”与邻句主语串扰误判成老年
        assertEquals("young", BackgroundRoleAnalyzer.inferRoleAgeFromContext("老谋深算的李明笑了笑。", "李明"));
        assertEquals("young", BackgroundRoleAnalyzer.inferRoleAgeFromContext("老臣参见李明，李明扶着白发苍苍的沈老。", "李明"));
        // 防跨句代词串性别
        assertEquals("unknown", BackgroundRoleAnalyzer.inferRoleGenderFromContext("韩谦走进去。她笑了笑。", "韩谦"));
        // 称谓别名自动归并到已知主名
        assertEquals("韩谦", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("韩主事", java.util.Arrays.asList("韩谦", "沈鹤")));
        assertEquals("child", BackgroundRoleAnalyzer.inferRoleAgeFromContext("小宝奶声奶气地问：", "小宝"));
        assertEquals("middle", BackgroundRoleAnalyzer.inferRoleAgeFromContext("刘掌柜蓄须笑道：", "刘掌柜"));
        assertEquals("young", BackgroundRoleAnalyzer.inferRoleAgeFromContext("韩谦年纪轻轻，英俊沉稳。", "韩谦"));

        BackgroundRoleAnalyzer.PoolVoice childM = new BackgroundRoleAnalyzer.PoolVoice();
        childM.id = "v_child_m"; childM.gender = "male"; childM.ageGroup = "男童";
        BackgroundRoleAnalyzer.PoolVoice youngM = new BackgroundRoleAnalyzer.PoolVoice();
        youngM.id = "v_young_m"; youngM.gender = "male"; youngM.ageGroup = "男性青年";
        BackgroundRoleAnalyzer.PoolVoice midM = new BackgroundRoleAnalyzer.PoolVoice();
        midM.id = "v_mid_m"; midM.gender = "male"; midM.ageGroup = "男性中年";
        BackgroundRoleAnalyzer.PoolVoice elderM = new BackgroundRoleAnalyzer.PoolVoice();
        elderM.id = "v_elder_m"; elderM.gender = "male"; elderM.ageGroup = "男性老年";

        java.util.List<BackgroundRoleAnalyzer.PoolVoice> pool =
                java.util.Arrays.asList(childM, youngM, midM, elderM);
        java.util.Map<String, Integer> usage = new java.util.HashMap<>();

        assertEquals("v_child_m", BackgroundRoleAnalyzer.pickBalancedVoice(pool, "male", "child", usage).id);
        assertEquals("v_young_m", BackgroundRoleAnalyzer.pickBalancedVoice(pool, "male", "young", usage).id);
        assertEquals("v_mid_m", BackgroundRoleAnalyzer.pickBalancedVoice(pool, "male", "middle", usage).id);
        assertEquals("v_elder_m", BackgroundRoleAnalyzer.pickBalancedVoice(pool, "male", "elder", usage).id);
    }

    @Test
    public void testVoicePoolNetworkPreferenceAndUnknownCharacterUsesRealVoices() {
        BackgroundRoleAnalyzer.PoolVoice offline = new BackgroundRoleAnalyzer.PoolVoice();
        offline.id = "offline_voice"; offline.gender = "female"; offline.ageGroup = "女性青年"; offline.isOnline = false;
        BackgroundRoleAnalyzer.PoolVoice online = new BackgroundRoleAnalyzer.PoolVoice();
        online.id = "online_voice"; online.gender = "female"; online.ageGroup = "女性青年"; online.isOnline = true;
        java.util.List<BackgroundRoleAnalyzer.PoolVoice> networkPool = java.util.Arrays.asList(online, offline);
        java.util.Map<String, Integer> usage = new java.util.HashMap<>();
        usage.put("offline_voice", 9);
        usage.put("online_voice", 0);
        assertEquals("offline-first must outrank lower usage on online voices", "offline_voice",
                BackgroundRoleAnalyzer.pickBalancedVoice(networkPool, "female", "young", usage, 1, false).id);
        assertEquals("online-first must outrank lower usage on offline voices", "online_voice",
                BackgroundRoleAnalyzer.pickBalancedVoice(networkPool, "female", "young", usage, 2, false).id);

        BackgroundRoleAnalyzer.PoolVoice male = new BackgroundRoleAnalyzer.PoolVoice();
        male.id = "male_voice"; male.gender = "male"; male.ageGroup = "男性青年";
        BackgroundRoleAnalyzer.PoolVoice female = new BackgroundRoleAnalyzer.PoolVoice();
        female.id = "female_voice"; female.gender = "female"; female.ageGroup = "女性青年";
        BackgroundRoleAnalyzer.PoolVoice unclassified = new BackgroundRoleAnalyzer.PoolVoice();
        unclassified.id = "unclassified_voice"; unclassified.gender = "unknown"; unclassified.ageGroup = "通用";
        java.util.Map<String, Integer> unknownUsage = new java.util.HashMap<>();
        unknownUsage.put("male_voice", 0);
        unknownUsage.put("female_voice", 3);
        unknownUsage.put("unclassified_voice", 8);
        assertEquals("unknown-gender characters must be assigned from real male/female voices by usage balance",
                "male_voice",
                BackgroundRoleAnalyzer.pickBalancedVoice(java.util.Arrays.asList(male, female, unclassified),
                        "unknown", "young", unknownUsage, 0, false).id);
        assertNotNull("unknown-gender characters must still receive a voice when only real gendered voices exist",
                BackgroundRoleAnalyzer.pickBalancedVoice(java.util.Arrays.asList(male, female),
                        "unknown", "young", new java.util.HashMap<>(), 0, false));
    }

    @Test
    public void testHostRegexRuleAndPoolProtection() {
        assertTrue(BackgroundRoleAnalyzer.isAutoGeneratedPersonKey("自动+张三"));
        assertTrue(BackgroundRoleAnalyzer.isAutoGeneratedPersonKey("女性配角+赵庭儿"));
        assertTrue(BackgroundRoleAnalyzer.isAutoGeneratedPersonKey("男性配角+李四"));
        assertTrue(BackgroundRoleAnalyzer.isAutoGeneratedPersonKey("配角+王五"));
        assertFalse(BackgroundRoleAnalyzer.isAutoGeneratedPersonKey("女性主角+赵庭儿"));

        java.util.regex.Pattern leadPat = BackgroundRoleAnalyzer.compileHostRoleRegex(
                "(?<![对把将跟给])(?:女主角|女主|赵庭儿)(?=(?:[，,\\s]*(?:说道|说|道))?[：:，,\\s]*$)");
        java.util.regex.Pattern catPat = BackgroundRoleAnalyzer.compileHostRoleRegex(
                "(?<!^(__ALLROLE__)[一-龥，。]{0,40})(?:少女|女少年|小姑娘)(?![们])");
        BackgroundRoleAnalyzer.HostRoleRule leadRule =
                new BackgroundRoleAnalyzer.HostRoleRule("女性主角", "ms_xiaoxiao", leadPat, true);
        BackgroundRoleAnalyzer.HostRoleRule catRule =
                new BackgroundRoleAnalyzer.HostRoleRule("女性少年", "ms_girl", catPat, true);
        assertTrue(leadRule.matchesRoleName("赵庭儿"));
        assertFalse(catRule.matchesRoleName("赵庭儿"));
        assertTrue(catRule.matchesRoleName("小姑娘"));

        BackgroundRoleAnalyzer.PoolVoice protF = new BackgroundRoleAnalyzer.PoolVoice();
        protF.id = "v_prot_f"; protF.gender = "female"; protF.ageGroup = "女性青年"; protF.isProtagonist = true;
        BackgroundRoleAnalyzer.PoolVoice childF = new BackgroundRoleAnalyzer.PoolVoice();
        childF.id = "v_child_f"; childF.gender = "female"; childF.ageGroup = "女童";
        BackgroundRoleAnalyzer.PoolVoice teenF = new BackgroundRoleAnalyzer.PoolVoice();
        teenF.id = "v_teen_f"; teenF.gender = "female"; teenF.ageGroup = "女性少年";
        BackgroundRoleAnalyzer.PoolVoice youngF = new BackgroundRoleAnalyzer.PoolVoice();
        youngF.id = "v_young_f"; youngF.gender = "female"; youngF.ageGroup = "女性青年";

        java.util.List<BackgroundRoleAnalyzer.PoolVoice> pool =
                java.util.Arrays.asList(protF, childF, teenF, youngF);
        java.util.Map<String, Integer> usage = new java.util.HashMap<>();
        assertEquals("v_young_f", BackgroundRoleAnalyzer.pickBalancedVoice(pool, "female", "young", usage).id);
        assertEquals("v_teen_f", BackgroundRoleAnalyzer.pickBalancedVoice(pool, "female", "teen", usage).id);
        assertEquals("v_child_f", BackgroundRoleAnalyzer.pickBalancedVoice(pool, "female", "child", usage).id);
    }

    @Test
    public void testRoleTemplateHelperNonDestructiveCompletion() throws Exception {
        java.io.File tmpDir = java.nio.file.Files.createTempDirectory("tpl_test").toFile();
        try {
            java.io.File rolesFile = new java.io.File(tmpDir, "roles.yaml");
            java.io.File poolFile = new java.io.File(tmpDir, "voice_pool.yaml");

            RoleTemplateHelper.SpeakerInfo spF = new RoleTemplateHelper.SpeakerInfo();
            spF.id = "sp_f_young"; spF.name = "女青年"; spF.gender = "female"; spF.ageGroup = "女性青年";
            RoleTemplateHelper.SpeakerInfo spM = new RoleTemplateHelper.SpeakerInfo();
            spM.id = "sp_m_young"; spM.name = "男青年"; spM.gender = "male"; spM.ageGroup = "男性青年";
            RoleTemplateHelper.SpeakerInfo spGirl = new RoleTemplateHelper.SpeakerInfo();
            spGirl.id = "sp_girl"; spGirl.name = "女童"; spGirl.gender = "female"; spGirl.ageGroup = "女童";
            java.util.List<RoleTemplateHelper.SpeakerInfo> speakers = java.util.Arrays.asList(spF, spM, spGirl);

            int added1 = RoleTemplateHelper.completeRolesYaml(rolesFile, speakers);
            assertTrue("Expected matched templates to be added, got " + added1,
                    added1 >= 3 && added1 <= RoleTemplateHelper.DEFAULT_ROLE_TEMPLATES.length);
            int added2 = RoleTemplateHelper.completeRolesYaml(rolesFile, speakers);
            assertEquals(0, added2);

            int poolAdded1 = RoleTemplateHelper.completeVoicePoolYaml(poolFile, speakers);
            assertEquals(3, poolAdded1);
            int poolAdded2 = RoleTemplateHelper.completeVoicePoolYaml(poolFile, speakers);
            assertEquals(0, poolAdded2);
        } finally {
            for (java.io.File f : tmpDir.listFiles()) f.delete();
            tmpDir.delete();
        }
    }

    @Test
    public void testRoleTemplateCompletionRespectsExistingBucketLimitAndUnknownGender() throws Exception {
        java.io.File tmpDir = java.nio.file.Files.createTempDirectory("tpl_bucket_test").toFile();
        try {
            java.io.File poolFile = new java.io.File(tmpDir, "voice_pool.yaml");
            String existing = "女性青年:\n"
                    + "  - activate: true\n"
                    + "    group: 女性青年\n"
                    + "    name: 已有音色\n"
                    + "    value: old_female\n"
                    + "  - value: disabled_female\n"
                    + "    activate: false\n"
                    + "    group: 女性青年\n";
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(poolFile)) {
                out.write(existing.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }

            RoleTemplateHelper.SpeakerInfo f1 = new RoleTemplateHelper.SpeakerInfo();
            f1.id = "new_f1"; f1.name = "女声一"; f1.gender = "female"; f1.ageGroup = "女性青年";
            RoleTemplateHelper.SpeakerInfo f2 = new RoleTemplateHelper.SpeakerInfo();
            f2.id = "new_f2"; f2.name = "女声二"; f2.gender = "female"; f2.ageGroup = "女性青年";
            RoleTemplateHelper.SpeakerInfo f3 = new RoleTemplateHelper.SpeakerInfo();
            f3.id = "new_f3"; f3.name = "女声三"; f3.gender = "female"; f3.ageGroup = "女性青年";
            assertEquals("first available female youth voice fills the empty lead slot; two remaining voices fill the youth bucket", 3,
                    RoleTemplateHelper.completeVoicePoolYaml(poolFile, java.util.Arrays.asList(f1, f2, f3)));

            java.io.File unknownPool = new java.io.File(tmpDir, "unknown_voice_pool.yaml");
            RoleTemplateHelper.SpeakerInfo unknown = new RoleTemplateHelper.SpeakerInfo();
            unknown.id = "unknown_elder"; unknown.name = "未知性别老年音色";
            unknown.gender = "unknown"; unknown.ageGroup = "女性老年";
            assertEquals(1, RoleTemplateHelper.completeVoicePoolYaml(
                    unknownPool, java.util.Collections.singletonList(unknown)));
            String unknownYaml = new String(java.nio.file.Files.readAllBytes(unknownPool.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertTrue("unknown gender must not be mislabeled as male", unknownYaml.contains("通用:"));
            assertFalse(unknownYaml.contains("男性老年:"));
        } finally {
            for (java.io.File f : tmpDir.listFiles()) f.delete();
            tmpDir.delete();
        }
    }

    @Test
    public void testStrictSameGenderAndFailureModeGuards() {
        // 1. 女童池为空且只有男童时，绝不能把男童分给女性角色
        BackgroundRoleAnalyzer.PoolVoice boyChild = new BackgroundRoleAnalyzer.PoolVoice();
        boyChild.id = "v_boy_child"; boyChild.gender = "male"; boyChild.ageGroup = "男童";
        java.util.Map<String, Integer> usage = new java.util.HashMap<>();
        assertNull(BackgroundRoleAnalyzer.pickBalancedVoice(
                java.util.Collections.singletonList(boyChild), "female", "child", usage));

        // 2. 唯一女声被标为主角时，女配绝不能落到男声上
        BackgroundRoleAnalyzer.PoolVoice onlyFemaleProt = new BackgroundRoleAnalyzer.PoolVoice();
        onlyFemaleProt.id = "v_f_prot"; onlyFemaleProt.gender = "female"; onlyFemaleProt.ageGroup = "女性青年"; onlyFemaleProt.isProtagonist = true;
        BackgroundRoleAnalyzer.PoolVoice maleVoice = new BackgroundRoleAnalyzer.PoolVoice();
        maleVoice.id = "v_m_young"; maleVoice.gender = "male"; maleVoice.ageGroup = "男性青年";
        BackgroundRoleAnalyzer.PoolVoice pickedF = BackgroundRoleAnalyzer.pickBalancedVoice(
                java.util.Arrays.asList(onlyFemaleProt, maleVoice), "female", "young", usage);
        assertNotNull(pickedF);
        assertEquals("v_f_prot", pickedF.id);

        // 3. 词表纠偏：梅长苏不判女；王爷/少爷/老六不判老年；少年可进 teen 桶
        assertEquals("unknown", BackgroundRoleAnalyzer.inferRoleGenderFromContext("梅长苏微微一笑。", "梅长苏"));
        assertEquals("young", BackgroundRoleAnalyzer.inferRoleAgeFromContext("王爷沉声说道：", "王爷"));
        assertEquals("young", BackgroundRoleAnalyzer.inferRoleAgeFromContext("少爷笑道：", "少爷"));
        assertEquals("young", BackgroundRoleAnalyzer.inferRoleAgeFromContext("老六低声问道：", "老六"));
        assertEquals("teen", BackgroundRoleAnalyzer.inferRoleAgeFromContext("少年林动笑道：", "林动"));

        // 4. 人名清洗不得把李明轩并进李明、不得把林晚晚并进林晚
        java.util.List<String> known = java.util.Arrays.asList("李明", "林晚");
        assertEquals("李明轩", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("李明轩", known));
        assertEquals("林晚晚", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("林晚晚", known));

        // 5. 含 + 且右侧为专名的宿主标签不再被当作抽象角色重猜
        assertFalse(DialogueContextTracker.isAbstractHostRole("女性配角+韩谦"));
        assertTrue(DialogueContextTracker.isAbstractHostRole("女性青年"));

        // 6. 模板正则必须完整编译且拒绝「对着他说道」
        java.util.regex.Pattern teenPat = BackgroundRoleAnalyzer.compileHostRoleRegex(
                RoleTemplateHelper.DEFAULT_ROLE_TEMPLATES[4].regex);
        assertNotNull(teenPat);
        assertTrue(teenPat.matcher("小姑娘").find());

        java.util.regex.Pattern maleYoungPat = BackgroundRoleAnalyzer.compileHostRoleRegex(
                RoleTemplateHelper.DEFAULT_ROLE_TEMPLATES[7].regex);
        assertNotNull(maleYoungPat);
        assertTrue(maleYoungPat.matcher("他说道：").find());
        assertFalse(maleYoungPat.matcher("对着他说道：").find());
    }

    @Test
    public void testSynthesisLimiterRejectsWithoutCallerRunsAndTimesOutPermitPool() throws Exception {
        assertTrue(SynthesisLimiter.getPreSynthesisRejectionHandlerForTest() instanceof ThreadPoolExecutor.AbortPolicy);

        FutureTask<Void> bgTask = new FutureTask<>(() -> null);
        long beforeWarn = TtsDiagnostics.getRuntimeWarningCount();
        SynthesisLimiter.getBackgroundRejectionHandlerForTest().rejectedExecution(bgTask, null);
        assertTrue(bgTask.isCancelled());
        assertTrue(TtsDiagnostics.getRuntimeWarningCount() > beforeWarn);

        SynthesisLimiter.PermitPool pool = new SynthesisLimiter.PermitPool(1);
        pool.acquire(100L);
        try {
            pool.acquire(40L);
            fail("PermitPool.acquire(timeout) must throw when saturated");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("timeout"));
        } finally {
            pool.release();
        }
    }

    @Test
    public void testCloudTtsConfigMalformedJsonLogsRuntimeWarning() {
        long beforeWarn = TtsDiagnostics.getRuntimeWarningCount();
        Engine broken = new Engine();
        broken.name = "BrokenOpenAI";
        broken.type = "openai";
        broken.param = "{not-valid-json";
        CloudTtsConfig cfg = CloudTtsConfig.fromEngine(broken);
        assertNotNull(cfg);
        assertTrue(TtsDiagnostics.getRuntimeWarningCount() > beforeWarn);
        assertTrue(TtsDiagnostics.getLastRuntimeWarning().contains("CloudTtsConfig.parseEngine"));
    }

    @Test
    public void testCloudPcmCacheIsolatesMemoryArraysFromExternalMutation() {
        CloudPcmCache.clear(null);
        String key = CloudPcmCache.buildKey("spk1", 1.0f, 1.0f, 24000, "", "", "测试缓存隔离");
        byte[] original = new byte[] {10, 20, 30, 40};
        CloudPcmCache.put(null, key, original);
        original[0] = 99;
        byte[] firstRead = CloudPcmCache.get(null, key);
        assertNotNull(firstRead);
        assertEquals(10, firstRead[0]);
        firstRead[1] = 88;
        byte[] secondRead = CloudPcmCache.get(null, key);
        assertNotNull(secondRead);
        assertEquals(20, secondRead[1]);
    }

    @Test
    public void testCloudTtsConfigHttpWithJsonProviderBackfillsDefaults() {
        Engine mimoHttp = new Engine();
        mimoHttp.name = "MiMoCustom";
        mimoHttp.type = "http";
        mimoHttp.param = "{\"providerType\":\"cloud_mimo\",\"apiKey\":\"k1\"}";
        CloudTtsConfig mimoCfg = CloudTtsConfig.fromEngine(mimoHttp);
        assertEquals(CloudTtsProviderType.MIMO, mimoCfg.providerType);
        assertEquals(CloudTtsProviderType.MIMO.defaultModel, mimoCfg.model);
        assertEquals(CloudTtsProviderType.MIMO.defaultVoice, mimoCfg.voice);

        Engine plainHttp = new Engine();
        plainHttp.name = "PlainHttp";
        plainHttp.type = "http";
        plainHttp.param = "{}";
        CloudTtsConfig plainCfg = CloudTtsConfig.fromEngine(plainHttp);
        assertEquals("", plainCfg.model);
        assertEquals("", plainCfg.voice);
    }

    @Test
    public void testCloudPcmCacheUnambiguousKeyAndMultithreadedContention() throws Exception {
        String k1 = CloudPcmCache.buildKey("a|b", 1.0f, 1.0f, 24000, "", "", "c");
        String k2 = CloudPcmCache.buildKey("a", 1.0f, 1.0f, 24000, "", "", "b|c");
        assertNotNull(k1);
        assertNotNull(k2);
        assertNotEquals(k1, k2);

        CloudPcmCache.clear(null);
        final int threads = 8;
        final int iters = 80;
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(threads);
        final java.util.concurrent.atomic.AtomicReference<Throwable> err = new java.util.concurrent.atomic.AtomicReference<>();
        for (int t = 0; t < threads; t++) {
            final int tid = t;
            new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iters; i++) {
                        String k = CloudPcmCache.buildKey("spk" + (i % 5), 1.0f, 1.0f, 24000, "", "", "seg" + i);
                        byte[] data = new byte[] {(byte) tid, (byte) i, 1, 2, 3, 4};
                        CloudPcmCache.put(null, k, data);
                        byte[] got = CloudPcmCache.get(null, k);
                        if (got != null && got.length != 6) {
                            throw new AssertionError("Corrupted length: " + got.length);
                        }
                        if (i % 25 == 0) CloudPcmCache.clear(null);
                    }
                } catch (Throwable th) {
                    err.compareAndSet(null, th);
                } finally {
                    done.countDown();
                }
            }).start();
        }
        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(err.get());
    }

    @Test
    public void testPcm16FramerContinuous44100To24000OddChunkResampling() {
        int srcRate = 44100;
        int dstRate = 24000;
        int totalSrcSamples = srcRate;
        byte[] srcBytes = new byte[totalSrcSamples * 2];
        for (int i = 0; i < totalSrcSamples; i++) {
            short s = (short) Math.round(12000.0 * Math.sin(2.0 * Math.PI * 440.0 * i / srcRate));
            srcBytes[i * 2] = (byte) (s & 0xFF);
            srcBytes[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
        }
        final java.io.ByteArrayOutputStream outBytes = new java.io.ByteArrayOutputStream();
        Pcm16Framer framer = new Pcm16Framer(srcRate, dstRate);
        Pcm16Framer.Output sink = new Pcm16Framer.Output() {
            @Override public void onFirstChunk(int targetRate) { assertEquals(dstRate, targetRate); }
            @Override public void onPcm(byte[] pcm, int offset, int length) { outBytes.write(pcm, offset, length); }
        };
        int pos = 0;
        int step = 777;
        while (pos < srcBytes.length) {
            int n = Math.min(step, srcBytes.length - pos);
            framer.push(srcBytes, pos, n, sink);
            pos += n;
        }
        assertTrue(framer.finish(sink));
        int outSamples = outBytes.size() / 2;
        assertEquals(0, outBytes.size() % 2);
        assertTrue("Expected ~24000 samples, got " + outSamples, Math.abs(outSamples - dstRate) < 120);
    }

    @Test
    public void testSynthesisLimiterCriticalBackgroundExecutesAllSubmittedTasks() throws Exception {
        assertTrue(SynthesisLimiter.getCriticalBackgroundQueueRemainingCapacityForTest() <= 32);
        int capacity = 36; // 4 max threads + 32 bounded queue
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(capacity);
        AtomicInteger executed = new AtomicInteger(0);
        try {
            for (int i = 0; i < capacity; i++) {
                assertTrue("Task " + i + " should be accepted", SynthesisLimiter.runCriticalBackground(() -> {
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    } finally {
                        executed.incrementAndGet();
                        done.countDown();
                    }
                }));
            }
            long beforeWarn = TtsDiagnostics.getRuntimeWarningCount();
            assertFalse("37th concurrent task must be rejected", SynthesisLimiter.runCriticalBackground(() -> {}));
            assertTrue(TtsDiagnostics.getRuntimeWarningCount() > beforeWarn);
        } finally {
            release.countDown();
        }
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals(capacity, executed.get());
    }

    @Test
    public void testDirectTtsPipelineCompleteCallbackSafelyHandlesErrorsAndExceptions() {
        AtomicBoolean stopped = new AtomicBoolean(false);
        AtomicBoolean failed = new AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicReference<String> err = new java.util.concurrent.atomic.AtomicReference<>();
        assertFalse(DirectTtsPipeline.completeCallbackSafely(null, stopped, failed, err));
        assertTrue(stopped.get());
        assertTrue(failed.get());
        assertNotNull(err.get());

        android.speech.tts.SynthesisCallback throwingCb = (android.speech.tts.SynthesisCallback)
                java.lang.reflect.Proxy.newProxyInstance(
                        android.speech.tts.SynthesisCallback.class.getClassLoader(),
                        new Class<?>[] { android.speech.tts.SynthesisCallback.class },
                        (proxy, method, args) -> {
                            if ("done".equals(method.getName())) {
                                throw new IllegalStateException("mock done crash");
                            }
                            if ("hasStarted".equals(method.getName())) return true;
                            if ("hasFinished".equals(method.getName())) return false;
                            return 0;
                        });
        AtomicBoolean stopped2 = new AtomicBoolean(false);
        AtomicBoolean failed2 = new AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicReference<String> err2 = new java.util.concurrent.atomic.AtomicReference<>();
        long beforeWarn = TtsDiagnostics.getRuntimeWarningCount();
        assertFalse(DirectTtsPipeline.completeCallbackSafely(throwingCb, stopped2, failed2, err2));
        assertTrue(stopped2.get());
        assertFalse("宿主回调异常按取消处理，不应标记为合成失败", failed2.get());
        assertNull("取消/回调拒绝不得生成宿主错误串", err2.get());
        assertTrue(TtsDiagnostics.getRuntimeWarningCount() > beforeWarn);

        android.speech.tts.SynthesisCallback rejectedCb = (android.speech.tts.SynthesisCallback)
                java.lang.reflect.Proxy.newProxyInstance(
                        android.speech.tts.SynthesisCallback.class.getClassLoader(),
                        new Class<?>[] { android.speech.tts.SynthesisCallback.class },
                        (proxy, method, args) -> {
                            if ("done".equals(method.getName())) return android.speech.tts.TextToSpeech.ERROR;
                            if ("hasStarted".equals(method.getName())) return true;
                            if ("hasFinished".equals(method.getName())) return false;
                            return 0;
                        });
        AtomicBoolean stopped3 = new AtomicBoolean(false);
        AtomicBoolean failed3 = new AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicReference<String> err3 = new java.util.concurrent.atomic.AtomicReference<>();
        assertFalse(DirectTtsPipeline.completeCallbackSafely(rejectedCb, stopped3, failed3, err3));
        assertTrue(stopped3.get());
        assertFalse("宿主已停止时 done() 返回 ERROR 属于正常抢占取消", failed3.get());
        assertNull(err3.get());
    }

    @Test
    public void testRoleNoiseAndAdverbTailFiltering() {
        java.util.List<String> known = java.util.Arrays.asList("韩谦", "郡主", "陈行墨");
        assertEquals("韩谦", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("韩谦又", known));
        assertEquals("赵阔", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("赵阔猜测", known));
        assertNull(BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("感慨", known));
        assertNull(BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("声音", known));
        assertNull(BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("当即跪头", known));
        assertNull(BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("厉色斥", known));
        assertNull(BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("附耳", known));

        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("韩谦又"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("赵阔猜测"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("感慨"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("声音"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("当即跪头"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("厉色斥"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("附耳"));

        String sample = "韩谦又说道：“先看看。”"
                + "赵阔猜测道：“莫非有变？”"
                + "赵阔猜测道：“再探。”"
                + "厉色斥道：“住口！”"
                + "当即跪头道：“饶命！”"
                + "感慨道：“世事难料。”"
                + "一个声音道：“是谁？”"
                + "附耳道：“小心。”";
        java.util.List<java.util.Map.Entry<String, Integer>> counts =
                BackgroundRoleAnalyzer.extractLocalRoleCounts(sample);
        java.util.Set<String> names = new java.util.HashSet<>();
        for (java.util.Map.Entry<String, Integer> e : counts) {
            names.add(e.getKey());
        }
        assertTrue(names.contains("韩谦"));
        assertTrue(names.contains("赵阔"));
        assertFalse(names.contains("韩谦又"));
        assertFalse(names.contains("赵阔猜测"));
        assertFalse(names.contains("厉色斥"));
        assertFalse(names.contains("当即跪头"));
        assertFalse(names.contains("感慨"));
        assertFalse(names.contains("声音"));
        assertFalse(names.contains("附耳"));
    }

    public static final class FakeAssignItem {
        public String a;
        public String b;
        public String c;
        public String d;

        public FakeAssignItem(String a, String b, String c, String d) {
            this.a = a;
            this.b = b;
            this.c = c;
            this.d = d;
        }
    }

    @Test
    public void testBookAssignUiHelperGroupsLargeListsAndRestoresAfterSearch() {
        for (int count : new int[]{30, 159, 500}) {
            java.util.ArrayList<Object> fullList = new java.util.ArrayList<>();
            java.util.ArrayList<Object> displayList = new java.util.ArrayList<>();
            for (int i = 0; i < count; i++) {
                String prefix = (i % 5 == 0) ? "男性青年" : "《楚臣》";
                fullList.add(new FakeAssignItem("角色" + i, prefix, "音色" + i, "id_" + i));
            }

            org.nobody.multitts.cloud.ui.BookAssignUiHelper.initGroups(fullList, displayList);

            int headerCount = 0;
            int totalFromHeaders = 0;
            for (Object row : displayList) {
                if (row instanceof org.nobody.multitts.cloud.ui.BookAssignUiHelper.BookHeader) {
                    headerCount++;
                    totalFromHeaders += ((org.nobody.multitts.cloud.ui.BookAssignUiHelper.BookHeader) row).count;
                }
            }
            assertEquals(2, headerCount);
            assertEquals(count, totalFromHeaders);

            // Search for one role, then clear search and verify all items are restored
            org.nobody.multitts.cloud.ui.BookAssignUiHelper.filterGroups(fullList, displayList, "角色12");
            int filteredItems = 0;
            for (Object row : displayList) {
                if (row instanceof FakeAssignItem) filteredItems++;
            }
            assertTrue(filteredItems > 0 && filteredItems < count);

            org.nobody.multitts.cloud.ui.BookAssignUiHelper.filterGroups(fullList, displayList, "");
            int restoredTotal = 0;
            for (Object row : displayList) {
                if (row instanceof org.nobody.multitts.cloud.ui.BookAssignUiHelper.BookHeader) {
                    restoredTotal += ((org.nobody.multitts.cloud.ui.BookAssignUiHelper.BookHeader) row).count;
                }
            }
            assertEquals(count, restoredTotal);
        }
    }

    @Test
    public void testHostBridgeBackfillVerifyChecksValueConsistencyAndRetry() {
        java.util.Map<String, String> empty = new java.util.HashMap<>();
        java.util.Map<String, String> mem = new java.util.HashMap<>();
        assertFalse(HostBridge.verifyBackfillValues(empty, mem));
        assertFalse(HostBridge.backfillMap(empty, mem));
        assertFalse(HostBridge.backfillMap(null, mem));

        java.util.Map<String, String> db = new java.util.LinkedHashMap<>();
        db.put("韩谦", "男声A");
        db.put("秦瑶", "女声A");
        mem.put("韩谦", "男声B");
        assertFalse(HostBridge.verifyBackfillValues(db, mem));

        assertTrue(HostBridge.backfillMap(db, mem));
        assertEquals("男声A", mem.get("韩谦"));
        assertEquals("女声A", mem.get("秦瑶"));
        assertTrue(HostBridge.verifyBackfillValues(db, mem));
    }

    @Test
    public void testBookAssignUiHelperRefreshDuringSearchPreservesFullList() {
        java.util.ArrayList<Object> fullList = new java.util.ArrayList<>();
        for (int i = 0; i < 500; i++) {
            fullList.add("《测试书》+角色" + i + "→音色" + (i % 5));
        }
        java.util.ArrayList<Object> displayList = new java.util.ArrayList<>(fullList);
        org.nobody.multitts.cloud.ui.BookAssignUiHelper.initGroups(fullList, displayList);
        org.nobody.multitts.cloud.ui.BookAssignUiHelper.filterGroups(fullList, displayList, "角色12");
        assertTrue(displayList.size() < fullList.size());

        // 模拟宿主重新创建了完整列表和显示列表引用，同时搜索条件仍然保留
        java.util.ArrayList<Object> recreatedFull = new java.util.ArrayList<>(fullList);
        java.util.ArrayList<Object> recreatedDisplay = new java.util.ArrayList<>();
        org.nobody.multitts.cloud.ui.BookAssignUiHelper.refreshGroupsPreservingFullList(recreatedFull, recreatedDisplay, "角色12");
        assertEquals(500, recreatedFull.size());
        assertTrue(recreatedDisplay.size() < recreatedFull.size());

        org.nobody.multitts.cloud.ui.BookAssignUiHelper.filterGroups(recreatedFull, recreatedDisplay, "");
        int restored = 0;
        for (Object row : recreatedDisplay) {
            if (row instanceof org.nobody.multitts.cloud.ui.BookAssignUiHelper.BookHeader) {
                restored += ((org.nobody.multitts.cloud.ui.BookAssignUiHelper.BookHeader) row).count;
            }
        }
        assertEquals(500, restored);
    }

    @Test
    public void testHostBridgeBackfillRemainsRetryableWhenHostCacheUnavailable() {
        HostBridge.ensureRoleCacheCapacity(null, 1000);
        assertFalse(HostBridge.isRoleCacheBackfilled());
    }

    @Test
    public void testHostBookGroupingEligibilityGuardsSpecialAndBookKeys() {
        assertTrue(HostBridge.isEligibleForHostBookGrouping("男性主角", "韩谦"));
        assertTrue(HostBridge.isEligibleForHostBookGrouping("女性青年", "小姐"));
        assertFalse(HostBridge.isEligibleForHostBookGrouping("旁白", "旁白"));
        assertFalse(HostBridge.isEligibleForHostBookGrouping("男性主角", "旁白"));
        assertFalse(HostBridge.isEligibleForHostBookGrouping("男性主角", "默认"));
        assertFalse(HostBridge.isEligibleForHostBookGrouping("男性主角", "对话"));
        assertFalse(HostBridge.isEligibleForHostBookGrouping("《楚臣》", "韩谦"));
        assertFalse(HostBridge.isEligibleForHostBookGrouping("", "韩谦"));
        assertFalse(HostBridge.isEligibleForHostBookGrouping("男性主角", ""));
        assertNull(HostBridge.resolveHostRoleVoice("男性主角", "旁白", null));
    }

    @Test
    public void testCrossBookAttributionAndProsodyCues() {
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("颇为"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("迫不及待"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("笑嘻嘻"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("只是"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("还是"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("妹"));
        assertFalse(HostBridge.isEligibleForHostBookGrouping("青年女", "只是"));
        assertFalse(HostBridge.isEligibleForHostBookGrouping("青年女", "妹"));
        assertEquals("王琳", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("王琳听到这", java.util.Collections.singletonList("王琳")));

        assertTrue(DialogueContextTracker.isDeferentialReply("“是！师父。”"));
        assertTrue(DialogueContextTracker.isDeferentialReply("“遵命！”"));
        assertFalse(DialogueContextTracker.isDeferentialReply("“是！师父今天有点晚了。”"));

        ContextProsodyAnalyzer.EmotionProfile laughCue = ContextProsodyAnalyzer.analyze("“哈哈，太好了！”", "", false);
        assertEquals("欢快", laughCue.label);
        ContextProsodyAnalyzer.EmotionProfile angryCue = ContextProsodyAnalyzer.analyze("“给我滚！休得怒喝！”", "", false);
        assertEquals("紧张", angryCue.label);
        ContextProsodyAnalyzer.EmotionProfile cleanNarration = ContextProsodyAnalyzer.analyze("他走出了门外。", "甘风怒喝道：", true);
        assertEquals("平稳", cleanNarration.label);
    }

    @Test
    public void testReaderBookDetectorFilteringAndExtraction() {
        assertTrue(ReaderBookDetector.isExcludedPackage("com.tencent.qqmusic"));
        assertTrue(ReaderBookDetector.isExcludedPackage("com.netease.cloudmusic"));
        assertTrue(ReaderBookDetector.isExcludedPackage("tv.danmaku.bili"));
        assertTrue(ReaderBookDetector.isExcludedPackage("com.tencent.mm"));
        assertTrue(ReaderBookDetector.isExcludedPackage("org.nobody.multitts"));
        assertTrue(ReaderBookDetector.isExcludedPackage("com.android.systemui"));
        assertFalse(ReaderBookDetector.isExcludedPackage("io.legado.app"));
        assertFalse(ReaderBookDetector.isExcludedPackage("com.tencent.weread"));

        assertTrue(ReaderBookDetector.isKnownReaderPackage("io.legado.app"));
        assertTrue(ReaderBookDetector.isKnownReaderPackage("com.tencent.weread"));
        assertTrue(ReaderBookDetector.isKnownReaderPackage("com.dragon.read"));
        assertTrue(ReaderBookDetector.isKnownReaderPackage("com.qidian.QDReader"));
        assertFalse(ReaderBookDetector.isKnownReaderPackage("com.example.unknown"));

        assertEquals("楚臣", ReaderBookDetector.extractCleanBookTitle(
                "io.legado.app", "正在朗读：《楚臣》", "第123章 惊变", "开源阅读", ""));
        assertEquals("猛卒", ReaderBookDetector.extractCleanBookTitle(
                "com.dragon.read", "猛卒 - 第45章 夜袭", "番茄小说", "", ""));
        assertEquals("诡秘之主", ReaderBookDetector.extractCleanBookTitle(
                "com.tencent.weread", "第10章 序幕", "爱潜水的乌贼", "", "诡秘之主"));
        assertEquals("", ReaderBookDetector.extractCleanBookTitle(
                "com.tencent.qqmusic", "《青花瓷》", "周杰伦", "", ""));
        assertEquals("", ReaderBookDetector.extractCleanBookTitle(
                "io.legado.app", "正在朗读", "第1章", "开源阅读", ""));
    }

    @Test
    public void testNormalizePoolGroupKeyMergesEmojiAndAliases() {
        assertEquals("男性青年", CloudBackupManager.normalizePoolGroupKey("👨 男性青年"));
        assertEquals("女性青年", CloudBackupManager.normalizePoolGroupKey("👩 女性青年"));
        assertEquals("女性老年", CloudBackupManager.normalizePoolGroupKey("♀️ 女性老年"));
        assertEquals("男性主角", CloudBackupManager.normalizePoolGroupKey("男主角"));
        assertEquals("女性主角", CloudBackupManager.normalizePoolGroupKey("女主角"));
        assertEquals("男童", CloudBackupManager.normalizePoolGroupKey("  男童 "));
        assertEquals("通用", CloudBackupManager.normalizePoolGroupKey("   "));
        assertEquals("通用", CloudBackupManager.normalizePoolGroupKey(null));
    }

    @Test
    public void testCloudErrorActionHelperClassification() {
        assertEquals(CloudErrorActionHelper.ACTION_EDIT_KEY,
                CloudErrorActionHelper.classify("HTTP 401 Unauthorized: invalid api key").actionId);
        assertEquals(CloudErrorActionHelper.ACTION_LOWER_CONCURRENCY,
                CloudErrorActionHelper.classify("HTTP 429 Too Many Requests").actionId);
        assertEquals(CloudErrorActionHelper.ACTION_COMPLETE_POOL,
                CloudErrorActionHelper.classify("原生声音池为空，请先添加音色").actionId);
        assertEquals(CloudErrorActionHelper.ACTION_OPEN_DIAG,
                CloudErrorActionHelper.classify("socket timeout").actionId);
    }

    @Test
    public void testEngineHealthMonitorFallbackBanner() {
        EngineHealthMonitor.resetAll();
        assertEquals("", EngineHealthMonitor.buildActiveFallbackBanner());
        EngineHealthMonitor.recordFailure("test_eng", "HTTP 429 rate limit");
        EngineHealthMonitor.recordFailure("test_eng", "HTTP 429 rate limit");
        String banner = EngineHealthMonitor.buildActiveFallbackBanner();
        assertTrue(banner.contains("离线兜底"));
        assertTrue(banner.contains("test_eng"));
        EngineHealthMonitor.resetAll();
    }

    @Test
    public void testCloudPrefsFailedDecryptKeyTracking() {
        CloudPrefs.getAndClearFailedDecryptKeys();
        CloudPrefs.recordFailedDecryptKey("openai_api_key");
        CloudPrefs.recordFailedDecryptKey("webdav_password");
        java.util.List<String> keys = CloudPrefs.getAndClearFailedDecryptKeys();
        assertEquals(2, keys.size());
        assertTrue(keys.contains("openai_api_key"));
        assertTrue(CloudPrefs.getAndClearFailedDecryptKeys().isEmpty());
    }

    @Test
    public void testSlidingWindowSpeakerCacheWhitelistAndHash() {
        String h1 = SlidingWindowSpeakerCache.paragraphHash("“你来了。”");
        String h2 = SlidingWindowSpeakerCache.paragraphHash("  “你来了。”  \n");
        assertEquals(h1, h2);
        assertFalse(h1.isEmpty());

        java.util.Set<String> known = new java.util.HashSet<>();
        known.add("张三");
        known.add("李四");
        String llmOut = "```json\n{\"1\":\"张三\",\"2\":\"我\",\"3\":\"旁白\",\"4\":\"不确定\",\"5\":\"幻觉角色XYZ\"}\n```";
        java.util.Map<Integer, String> parsed = SlidingWindowSpeakerCache.parseAttributionJson(llmOut, known);
        assertEquals("张三", parsed.get(1));
        assertEquals("我", parsed.get(2));
        assertEquals("旁白", parsed.get(3));
        assertEquals("不确定", parsed.get(4));
        assertFalse(parsed.containsKey(5));
    }

    @Test
    public void testDialogueAbstainAlternationRule() {
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(3, true));
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(4, true));
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(2, false));
        assertFalse(DialogueContextTracker.shouldAbstainAlternation(2, true));
    }

    /** 群戏不再一刀切：A/B 都确认过（能反查到角色名）就允许交替，人数多到 6 才彻底放弃。 */
    @Test
    public void testDialogueGroupSceneAlternationWithConfirmedPair() {
        assertFalse(DialogueContextTracker.shouldAbstainAlternation(3, true, true));
        assertFalse(DialogueContextTracker.shouldAbstainAlternation(5, true, true));
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(6, true, true));
        // 只有一个候选可信 = 仍弃权，避免把池子轮转音色当人物切
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(3, true, false));
        // 没有前句依据时，确认与否都弃权
        assertTrue(DialogueContextTracker.shouldAbstainAlternation(2, false, true));
    }

    @Test
    public void testCloudBackupMergeActivateFlagPreservesEnabled() {
        assertEquals("1", CloudBackupManager.mergeActivateFlag("1", "0"));
        assertEquals("1", CloudBackupManager.mergeActivateFlag("0", "1"));
        assertEquals("1", CloudBackupManager.mergeActivateFlag("1", "1"));
        assertEquals("0", CloudBackupManager.mergeActivateFlag("0", "0"));
        assertEquals("0", CloudBackupManager.mergeActivateFlag(null, "0"));
    }

    @Test
    public void testSlidingWindowMemCachedSpeakerLookup() {
        String h = SlidingWindowSpeakerCache.contextParagraphHash("", "“这事交给我吧。”");
        SlidingWindowSpeakerCache.putCachedSpeaker(null, "测试书", h, "我");
        assertEquals("我", SlidingWindowSpeakerCache.getMemCachedSpeaker("测试书", "“这事交给我吧。”"));
        assertEquals("", SlidingWindowSpeakerCache.getMemCachedSpeaker("另一本书", "“这事交给我吧。”"));
        SlidingWindowSpeakerCache.clearAll(null);
        assertEquals("", SlidingWindowSpeakerCache.getMemCachedSpeaker("测试书", "“这事交给我吧。”"));
    }

    @Test
    public void testContextParagraphHashAvoidsShortLineCollision() {
        String hZhang = SlidingWindowSpeakerCache.contextParagraphHash("张三点了点头：", "“嗯。”");
        String hLi = SlidingWindowSpeakerCache.contextParagraphHash("李四叹了口气：", "“嗯。”");
        String hZhangSame = SlidingWindowSpeakerCache.contextParagraphHash("  张三点了点头： ", " “嗯。” ");
        assertEquals(hZhang, hZhangSame);
        assertFalse(hZhang.equals(hLi));
    }

    @Test
    public void testSlidingWindowUniversalSystemPrompt() {
        String p3 = SlidingWindowSpeakerCache.buildSystemPrompt(false);
        assertTrue(p3.contains("受话人"));
        assertTrue(p3.contains("旁白"));
        assertTrue(p3.contains("不确定"));
        assertFalse(p3.contains("第一人称视角"));
        String p1 = SlidingWindowSpeakerCache.buildSystemPrompt(true);
        assertTrue(p1.contains("第一人称视角"));
    }

    @Test
    public void testRoleTemplateColdStartDoesNotWipeDb() {
        assertTrue(RoleTemplateHelper.shouldReplaceAllVoicePool(true, 0, 0));
        assertFalse(RoleTemplateHelper.shouldReplaceAllVoicePool(true, 0, 5));
        assertTrue(RoleTemplateHelper.shouldReplaceAllVoicePool(true, 0, 5, true));
        assertFalse(RoleTemplateHelper.shouldReplaceAllVoicePool(true, 3, 5, true));
        assertFalse(RoleTemplateHelper.shouldReplaceAllVoicePool(false, 0, 0, true));
    }

    @Test
    public void testFirstPersonSpeechCueDetection() {
        assertTrue(DialogueContextTracker.matchesFirstPersonSpeechCue("我没有办法，只好再说："));
        assertTrue(DialogueContextTracker.matchesFirstPersonSpeechCue("说着，我笑着问："));
        assertFalse(DialogueContextTracker.matchesFirstPersonSpeechCue("张三看着我，冷冷道："));
        assertFalse(DialogueContextTracker.matchesFirstPersonSpeechCue("他对我说："));
        assertFalse(DialogueContextTracker.matchesFirstPersonSpeechCue("她笑着拍了拍我的肩："));
        assertFalse(DialogueContextTracker.matchesFirstPersonSpeechCue("我答硬着，跟胡哥道别，他又叮嘱道，"));
        assertTrue(DialogueContextTracker.matchesFirstPersonSpeechCue("我看着他说："));
        assertTrue(SlidingWindowSpeakerCache.getStatsSummary().contains("AI滑窗:"));
    }

    @Test
    public void testUniqueSurnameDroppedSuffixAlias() {
        java.util.List<String> roles = java.util.Arrays.asList("陈大可", "祁晨", "张小明", "李小明");
        assertEquals("陈大可", DialogueContextTracker.resolveTitleAliasRole("大可", roles));
        assertNull(DialogueContextTracker.resolveTitleAliasRole("小明", roles));
    }

    @Test
    public void testSlidingWindowShortErrorFormat() {
        IllegalStateException ex = new IllegalStateException("Key#1 HTTP 429:\nrate limit exceeded");
        String s = SlidingWindowSpeakerCache.formatShortError(ex);
        assertTrue(s.contains("HTTP 429"));
        assertFalse(s.contains("\n"));
    }

    @Test
    public void testChildVoiceAgeInferenceAndLeadProtection() {
        assertEquals("男童", BackgroundRoleAnalyzer.inferAgeGroupLabel(
                "Alibaba Cloud Model Studio boy68", "通用", "male"));
        assertEquals("女童", BackgroundRoleAnalyzer.inferAgeGroupLabel(
                "girl-6-8", "通用", "female"));
        RoleTemplateHelper.SpeakerInfo boy = new RoleTemplateHelper.SpeakerInfo();
        boy.id = "cloud_qwen_boy68_1";
        boy.name = "boy-6-8";
        boy.group = "通用";
        boy.gender = "male";
        boy.ageGroup = "男童";
        RoleTemplateHelper.SpeakerInfo youngMan = new RoleTemplateHelper.SpeakerInfo();
        youngMan.id = "xiaomi_xinghe";
        youngMan.name = "青年男小爱星河";
        youngMan.group = "男性青年";
        youngMan.gender = "male";
        youngMan.ageGroup = "男性青年";
        java.util.List<RoleTemplateHelper.SpeakerInfo> list = java.util.Arrays.asList(boy, youngMan);
        RoleTemplateHelper.SpeakerInfo leadM = RoleTemplateHelper.pickSpeakerForCategory(list, "male", "young", null);
        assertNotNull(leadM);
        assertEquals("xiaomi_xinghe", leadM.id);
        assertNull(RoleTemplateHelper.pickSpeakerForCategory(
                java.util.Collections.singletonList(boy), "male", "young", null));
    }
}
