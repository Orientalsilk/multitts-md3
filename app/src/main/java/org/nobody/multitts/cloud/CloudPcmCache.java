package org.nobody.multitts.cloud;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 本地 PCM 音频 LRU 缓存（内存 16MB + 磁盘 80MB）：
 * - 命中时 0 网络等待直接吐出 PCM，彻底消除重复朗读/回翻/预取后的切换延迟。
 */
public final class CloudPcmCache {

    private static final int MAX_MEM_BYTES = 16 * 1024 * 1024;
    private static final long MAX_DISK_BYTES = 80L * 1024L * 1024L;
    static final int MAX_ENTRY_BYTES = 8 * 1024 * 1024;
    private static final String CACHE_DIR_NAME = "tts_pcm_cache";
    /** perf177：复用一个线程私有的 SHA-256 实例，避免每次 buildKey 重复 getInstance 与构造开销。 */
    private static final ThreadLocal<MessageDigest> SHA256 = ThreadLocal.withInitial(() -> {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            return null;
        }
    });
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private static final LinkedHashMap<String, byte[]> MEM_LRU = new LinkedHashMap<>(64, 0.75f, true);
    // Keep slow filesystem work off the memory-cache monitor. Lock order is
    // DISK_LOCK -> MEM_LRU; clear() never holds both in the opposite order.
    private static final Object DISK_LOCK = new Object();
    private static final PcmDiskBudget DISK_BUDGET = new PcmDiskBudget();
    private static int sMemBytes = 0;
    private static long sCacheGeneration = 0L;
    private static final java.util.concurrent.atomic.AtomicLong sSessionHits = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong sSessionMisses = new java.util.concurrent.atomic.AtomicLong(0L);
    // fix158：内存缓存同步命中，磁盘落盘异步执行，避免合成路径（尤其离线直通）
    // 被 File.createTempFile/write/flush/目录扫描阻塞，也让下一段能更早开始合成。
    private static final int DISK_WRITE_QUEUE = 16;
    private static final ThreadPoolExecutor DISK_WRITER = createDiskWriter();

    private static ThreadPoolExecutor createDiskWriter() {
        ThreadPoolExecutor ex = new ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(DISK_WRITE_QUEUE),
                new ThreadFactory() {
                    @Override public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "multitts-pcm-cache-disk");
                        t.setDaemon(true);
                        return t;
                    }
                },
                new ThreadPoolExecutor.DiscardPolicy());
        ex.allowCoreThreadTimeOut(true);
        return ex;
    }

    public static long getSessionHits() { return sSessionHits.get(); }
    public static long getSessionMisses() { return sSessionMisses.get(); }
    public static int getSessionHitRatePercent() {
        long h = sSessionHits.get();
        long total = h + sSessionMisses.get();
        return total <= 0L ? -1 : (int) Math.round((h * 100.0) / total);
    }

    private CloudPcmCache() {}

    static final class DiskStats {
        final int entries;
        final long bytes;

        DiskStats(int entries, long bytes) {
            this.entries = entries;
            this.bytes = bytes;
        }
    }

    static DiskStats getDiskStats(File dir) {
        if (dir == null) return new DiskStats(0, 0L);
        File[] listed = dir.listFiles();
        if (listed == null || listed.length == 0) return new DiskStats(0, 0L);
        int entries = 0;
        long bytes = 0L;
        for (File file : listed) {
            if (file.isFile() && file.getName().endsWith(".pcm")) {
                entries++;
                bytes += file.length();
            }
        }
        return new DiskStats(entries, bytes);
    }

    public static DiskStats getDiskStats(Context ctx) {
        return ctx == null ? new DiskStats(0, 0L) : getDiskStats(getCacheDir(ctx));
    }

    static int clearDiskFiles(File dir) {
        return clearDiskFiles(dir, new java.util.HashSet<String>());
    }

    private static int clearDiskFiles(File dir, java.util.Set<String> clearedKeys) {
        if (dir == null) return 0;
        File[] listed = dir.listFiles();
        if (listed == null || listed.length == 0) return 0;
        int deleted = 0;
        for (File file : listed) {
            String name = file.getName();
            if (file.isFile() && name.endsWith(".pcm") && file.delete()) {
                deleted++;
                clearedKeys.add(name.substring(0, name.length() - 4));
            }
        }
        return deleted;
    }

    public static int clear(Context ctx) {
        java.util.Set<String> clearedKeys = new java.util.HashSet<>();
        // Hold DISK_LOCK across the generation change and disk deletion.
        // Otherwise a new-generation writer could publish after the generation
        // increments but just before clear() obtains DISK_LOCK, then be deleted
        // by this same clear operation.
        synchronized (DISK_LOCK) {
            synchronized (MEM_LRU) {
                sCacheGeneration++;
                clearedKeys.addAll(MEM_LRU.keySet());
                MEM_LRU.clear();
                sMemBytes = 0;
            }
            if (ctx != null) {
                File dir = getCacheDir(ctx);
                clearDiskFiles(dir, clearedKeys);
                DISK_BUDGET.reset(dir);
            }
        }
        return clearedKeys.size();
    }

    static long cacheGeneration() {
        synchronized (MEM_LRU) {
            return sCacheGeneration;
        }
    }

    static boolean isGenerationCurrent(long generation) {
        synchronized (MEM_LRU) {
            return generation == sCacheGeneration;
        }
    }

    static boolean publishTempFileIfCurrent(File tmp, File target, long generation) {
        synchronized (DISK_LOCK) {
            synchronized (MEM_LRU) {
                if (generation != sCacheGeneration || tmp == null || target == null) return false;
                long oldBytes = 0L;
                long newBytes = 0L;
                try {
                    if (target.exists()) oldBytes = target.length();
                    newBytes = tmp.length();
                } catch (Throwable ignored) {}
                boolean published = tmp.renameTo(target);
                if (published) {
                    File dir = target.getParentFile();
                    if (dir != null) DISK_BUDGET.recordPublished(dir, oldBytes, newBytes);
                }
                return published;
            }
        }
    }

    private static void appendLenField(StringBuilder sb, String s) {
        String v = s != null ? s : "";
        sb.append(v.length()).append(':').append(v).append('|');
    }

    private static String normalizeTextForKey(String text) {
        if (text == null) return "";
        String t = text.replace('\u3000', ' ').trim();
        if (t.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(t.length());
        boolean prevSpace = false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
                if (!prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else {
                sb.append(ch);
                prevSpace = false;
            }
        }
        return sb.toString();
    }

    public static String buildKey(String speakerId, float speed, float pitch, int sampleRate,
                                  String styleHint, String instructionHint, String text) {
        return buildKey(speakerId, speed, pitch, sampleRate, styleHint, instructionHint, text, 1000);
    }

    /** fix94/fix95：纳入 volumePermille（0.1% 精度），避免旁白 0.90 与对白 1.00 或调音量后互相踩缓存。 */
    public static String buildKey(String speakerId, float speed, float pitch, int sampleRate,
                                  String styleHint, String instructionHint, String text, int volumePermille) {
        String normText = normalizeTextForKey(text);
        if (normText.isEmpty() || normText.length() > 2500) return null;
        try {
            MessageDigest md = SHA256.get();
            if (md == null) md = MessageDigest.getInstance("SHA-256");
            md.reset();
            StringBuilder raw = new StringBuilder(128);
            raw.append("v76|");
            appendLenField(raw, speakerId);
            // Match CloudAiTtsEngine's 0.01 precision. Coarser rounding can
            // reuse PCM generated with a visibly different speed or pitch.
            raw.append(Math.round(speed * 100f)).append('|')
                    .append(Math.round(pitch * 100f)).append('|')
                    .append(volumePermille).append('|')
                    .append(sampleRate).append('|');
            appendLenField(raw, styleHint);
            appendLenField(raw, instructionHint);
            appendLenField(raw, normText);
            byte[] digest = md.digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            char[] out = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                out[i * 2] = HEX_DIGITS[v >>> 4];
                out[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
            }
            return new String(out);
        } catch (Exception t) {
            return null;
        }
    }

    public static final class NativeEntry {
        public final int sampleRate;
        public final byte[] pcm;

        NativeEntry(int sampleRate, byte[] pcm) {
            this.sampleRate = sampleRate;
            this.pcm = pcm;
        }
    }

    private static final byte[] NATIVE_MAGIC = new byte[] { 'M', 'P', 'C', '1' };

    public static NativeEntry getNative(Context ctx, String key, long expectedGeneration) {
        // fix174：内存/磁盘原文只取一份内部只读引用，MPC1 头解析后只拷贝一次 PCM；
        // 原来先 get() 整段复制、再在 getNative() 二次复制，长句命中缓存时会在主线程多搬一遍 MB 级数据。
        byte[] raw = getRawShared(ctx, key, expectedGeneration);
        if (raw == null || raw.length <= 8) return null;
        if (raw[0] != NATIVE_MAGIC[0] || raw[1] != NATIVE_MAGIC[1]
                || raw[2] != NATIVE_MAGIC[2] || raw[3] != NATIVE_MAGIC[3]) {
            return null;
        }
        int sr = ((raw[4] & 0xFF) << 24)
                | ((raw[5] & 0xFF) << 16)
                | ((raw[6] & 0xFF) << 8)
                | (raw[7] & 0xFF);
        if (sr < 8000 || sr > 96000) return null;
        byte[] pcm = new byte[raw.length - 8];
        System.arraycopy(raw, 8, pcm, 0, pcm.length);
        return pcm.length > 0 ? new NativeEntry(sr, pcm) : null;
    }

    /**
     * fix174：仅做“是否存在”判断，不把磁盘 PCM 读进内存。
     * 预取调度只需要知道目标段是否已有可用缓存；原先用 get() 判断会在朗读主线程同步读整段缓存，
     * 再真正播放时还要读第二遍，句子越长越容易制造几十毫秒级抖动。
     */
    public static boolean contains(Context ctx, String key, long expectedGeneration) {
        if (key == null || key.isEmpty()) return false;
        synchronized (MEM_LRU) {
            if (expectedGeneration != sCacheGeneration) return false;
            byte[] hit = MEM_LRU.get(key);
            if (hit != null && hit.length > 0) return true;
        }
        if (ctx == null) return false;
        try {
            File f = new File(getCacheDir(ctx), key + ".pcm");
            long len = f.length();
            return f.isFile() && len > 0L && len <= MAX_ENTRY_BYTES;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean putNative(Context ctx, String key, int sampleRate, byte[] pcm, long expectedGeneration) {
        byte[] wrapped = wrapNative(sampleRate, pcm);
        if (wrapped == null) return false;
        return putOwned(ctx, key, wrapped, expectedGeneration, false);
    }

    /**
     * 与 putNative 相同的数据格式与代际校验，但先同步写入内存缓存，再把磁盘写入
     * 交给后台单线程队列。磁盘写失败或队列已满时静默丢弃，绝不阻塞/打断朗读。
     */
    public static boolean putNativeAsync(Context ctx, String key, int sampleRate, byte[] pcm, long expectedGeneration) {
        byte[] wrapped = wrapNative(sampleRate, pcm);
        if (wrapped == null) return false;
        return putOwned(ctx, key, wrapped, expectedGeneration, true);
    }

    /**
     * fix159：接收已经带 MPC1 头、由调用方独占的 PCM 数组（如 PcmCaptureBuffer.toNativeWrapped），
     * 不再做整段拷贝，直接进内存缓存并排队异步落盘。
     */
    public static boolean putWrappedNativeAsync(Context ctx, String key, byte[] wrappedNative, long expectedGeneration) {
        if (!isWrappedNative(wrappedNative)) return false;
        return putOwned(ctx, key, wrappedNative, expectedGeneration, true);
    }

    static boolean putNativeAsyncToDir(File dir, String key, int sampleRate, byte[] pcm, long expectedGeneration) {
        byte[] wrapped = wrapNative(sampleRate, pcm);
        if (wrapped == null) return false;
        return putOwnedToDir(dir, key, wrapped, expectedGeneration, true);
    }

    static boolean putWrappedNativeAsyncToDir(File dir, String key, byte[] wrappedNative, long expectedGeneration) {
        if (!isWrappedNative(wrappedNative)) return false;
        return putOwnedToDir(dir, key, wrappedNative, expectedGeneration, true);
    }

    private static boolean isWrappedNative(byte[] wrapped) {
        if (wrapped == null || wrapped.length <= 8 || wrapped.length > MAX_ENTRY_BYTES) return false;
        return wrapped[0] == NATIVE_MAGIC[0] && wrapped[1] == NATIVE_MAGIC[1]
                && wrapped[2] == NATIVE_MAGIC[2] && wrapped[3] == NATIVE_MAGIC[3];
    }

    private static byte[] wrapNative(int sampleRate, byte[] pcm) {
        if (((pcm) == null) || pcm.length == 0
                || sampleRate < 8000 || sampleRate > 96000
                || pcm.length + 8 > MAX_ENTRY_BYTES) {
            return null;
        }
        byte[] wrapped = new byte[8 + pcm.length];
        System.arraycopy(NATIVE_MAGIC, 0, wrapped, 0, 4);
        wrapped[4] = (byte) ((sampleRate >>> 24) & 0xFF);
        wrapped[5] = (byte) ((sampleRate >>> 16) & 0xFF);
        wrapped[6] = (byte) ((sampleRate >>> 8) & 0xFF);
        wrapped[7] = (byte) (sampleRate & 0xFF);
        System.arraycopy(pcm, 0, wrapped, 8, pcm.length);
        return wrapped;
    }

    public static byte[] get(Context ctx, String key) {
        return get(ctx, key, cacheGeneration());
    }

    static byte[] get(Context ctx, String key, long expectedGeneration) {
        byte[] raw = getRawShared(ctx, key, expectedGeneration);
        return raw == null ? null : java.util.Arrays.copyOf(raw, raw.length);
    }

    /**
     * 内部只读视图：命中内存时直接返回缓存数组，磁盘命中时读一次并转入内存后返回。
     * 调用方只能解析/读取，不能修改返回数组；对外 get() 仍返回副本。
     */
    private static byte[] getRawShared(Context ctx, String key, long expectedGeneration) {
        if (key == null || key.isEmpty()) return null;
        final long generation = expectedGeneration;
        synchronized (MEM_LRU) {
            if (generation != sCacheGeneration) return null;
            byte[] hit = MEM_LRU.get(key);
            if (hit != null && hit.length > 0) {
                sSessionHits.incrementAndGet();
                return hit;
            }
        }
        if (ctx == null) return null;
        File f = new File(getCacheDir(ctx), key + ".pcm");
        if (!f.exists() || f.length() <= 0 || f.length() > MAX_ENTRY_BYTES) {
            sSessionMisses.incrementAndGet();
            return null;
        }
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream((int) f.length())) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            byte[] data = bos.toByteArray();
            if (data.length > 0) {
                f.setLastModified(System.currentTimeMillis());
                synchronized (MEM_LRU) {
                    if (generation != sCacheGeneration) return null;
                    putMemoryLocked(key, data);
                    sSessionHits.incrementAndGet();
                    return data;
                }
            }
        } catch (Exception ignored) {}
        sSessionMisses.incrementAndGet();
        return null;
    }

    public static void put(Context ctx, String key, byte[] pcm) {
        put(ctx, key, pcm, cacheGeneration());
    }

    static boolean put(Context ctx, String key, byte[] pcm, long expectedGeneration) {
        if (((key) == null || (key).isEmpty()) || pcm == null || pcm.length == 0 || pcm.length > MAX_ENTRY_BYTES) return false;
        final byte[] snapshot = java.util.Arrays.copyOf(pcm, pcm.length);
        return putOwned(ctx, key, snapshot, expectedGeneration, false);
    }

    private static boolean putOwned(Context ctx, String key, byte[] owned, long expectedGeneration, boolean asyncDisk) {
        if (((key) == null || (key).isEmpty()) || owned == null || owned.length == 0 || owned.length > MAX_ENTRY_BYTES) return false;
        File dir = null;
        if (ctx != null) {
            try {
                dir = getCacheDir(ctx);
            } catch (Throwable ignored) {
                dir = null;
            }
        }
        return putOwnedToDir(dir, key, owned, expectedGeneration, asyncDisk);
    }

    private static boolean putOwnedToDir(File dir, String key, byte[] owned,
                                         long expectedGeneration, boolean asyncDisk) {
        if (((key) == null || key.isEmpty()) || owned == null || owned.length == 0 || owned.length > MAX_ENTRY_BYTES) return false;
        final long generation = expectedGeneration;
        synchronized (MEM_LRU) {
            if (generation != sCacheGeneration) return false;
            putMemoryLocked(key, owned);
        }
        return putOwned(dir, key, owned, generation, asyncDisk);
    }

    private static boolean putOwned(final File dir, final String key, final byte[] owned,
                                    final long generation, final boolean asyncDisk) {
        if (dir == null) return true;
        if (asyncDisk) {
            try {
                DISK_WRITER.execute(new Runnable() {
                    @Override public void run() {
                        writeDiskFile(dir, key, owned, generation);
                    }
                });
            } catch (Throwable ignored) {
                // Async disk cache is best-effort; memory cache already holds the entry.
            }
            return true;
        }
        writeDiskFile(dir, key, owned, generation);
        return true;
    }

    private static void writeDiskFile(File dir, String key, byte[] snapshot, long generation) {
        if (dir == null || key == null || key.isEmpty() || snapshot == null || snapshot.length == 0) return;
        if (!dir.exists() && !dir.mkdirs()) return;
        File f = new File(dir, key + ".pcm");
        // A fixed key.tmp collides when the same segment is cached concurrently
        // (for example, foreground synthesis and a prefetch finishing together).
        // Keep each writer isolated, then atomically publish the completed file.
        File tmp = null;
        boolean published = false;
        try {
            tmp = File.createTempFile(key + ".", ".tmp", dir);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(snapshot);
                fos.flush();
            }
            if (publishTempFileIfCurrent(tmp, f, generation)) {
                tmp = null;
                published = true;
            }
        } catch (Exception ignored) {
            // Cache failures must never interrupt audio synthesis.
        } finally {
            if (tmp != null) {
                try { tmp.delete(); } catch (Exception ignored) {}
            }
        }
        // A stale writer must not run global eviction after clear(): it could
        // otherwise delete valid files published by the new cache generation.
        if (published) trimDiskIfNeededIfCurrent(dir, generation);
    }

    /**
     * Serialize disk eviction with clear(). A writer can publish successfully,
     * then lose its generation when clear() runs before the old writer reaches
     * trim; without this second check it could evict files from the new cache.
     */
    static boolean trimDiskIfNeededIfCurrent(File dir, long generation) {
        synchronized (DISK_LOCK) {
            synchronized (MEM_LRU) {
                if (generation != sCacheGeneration) return false;
            }
            // fix159：平时 O(1) 查账本，只有真的超过 80MB 才扫描目录并淘汰，
            // 不再每写一个分段就遍历整个缓存目录。
            if (DISK_BUDGET.ensure(dir) <= MAX_DISK_BYTES) return true;
            // Sorting and deleting files can be slow. Do not hold MEM_LRU here:
            // cache hits and memory inserts must remain responsive during eviction.
            trimDiskIfNeededLocked(dir);
            return true;
        }
    }

    // Callers (put() snapshot and get() fresh disk read) must pass an exclusively owned array.
    private static void putMemoryLocked(String key, byte[] ownedPcm) {
        byte[] old = MEM_LRU.remove(key);
        if (old != null) sMemBytes -= old.length;
        MEM_LRU.put(key, ownedPcm);
        sMemBytes += ownedPcm.length;
        while (sMemBytes > MAX_MEM_BYTES && !MEM_LRU.isEmpty()) {
            Map.Entry<String, byte[]> eldest = MEM_LRU.entrySet().iterator().next();
            MEM_LRU.remove(eldest.getKey());
            sMemBytes -= eldest.getValue().length;
        }
    }

    private static File getCacheDir(Context ctx) {
        return new File(ctx.getCacheDir(), CACHE_DIR_NAME);
    }

    private static void trimDiskIfNeededLocked(File dir) {
        File[] listed = dir.listFiles();
        if (listed == null || listed.length == 0) {
            DISK_BUDGET.set(dir, 0L);
            return;
        }
        // Temporary files belong to active writers; never count or evict them.
        java.util.ArrayList<File> files = new java.util.ArrayList<>(listed.length);
        long total = 0L;
        for (File f : listed) {
            if (f.isFile() && f.getName().endsWith(".pcm")) {
                files.add(f);
                total += f.length();
            }
        }
        if (total <= MAX_DISK_BYTES) {
            DISK_BUDGET.set(dir, total);
            return;
        }

        Collections.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        for (File f : files) {
            if (total <= MAX_DISK_BYTES * 8 / 10) break;
            long len = f.length();
            if (f.delete()) total -= len;
        }
        DISK_BUDGET.set(dir, total);
    }
}