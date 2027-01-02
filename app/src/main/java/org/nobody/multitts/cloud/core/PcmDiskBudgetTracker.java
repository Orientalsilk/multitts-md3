package org.nobody.multitts.cloud.core;

import java.io.File;

/**
 * fix159：PCM 磁盘缓存容量账本核心状态机（纯 Java，不依赖 Android）。
 *
 * <p>首次使用扫描一次，其后发布/覆盖/删除只做 O(1) 增量记账；只有真正回退到负值时才重扫目录。
 */
public final class PcmDiskBudgetTracker {

    private File dir;
    private long bytes = -1L;

    public long ensure(File d) {
        if (!sameDir(d)) rescan(d);
        return bytes;
    }

    public void reset(File d) {
        dir = normalize(d);
        bytes = 0L;
    }

    public long recordPublished(File d, long replacedBytes, long newBytes) {
        ensure(d);
        if (replacedBytes > 0L) bytes -= replacedBytes;
        bytes += Math.max(0L, newBytes);
        if (bytes < 0L) rescan(d);
        return bytes;
    }

    public long rescan(File d) {
        dir = normalize(d);
        bytes = sumPcm(d);
        return bytes;
    }

    public long set(File d, long newBytes) {
        dir = normalize(d);
        bytes = Math.max(0L, newBytes);
        return bytes;
    }

    private boolean sameDir(File d) {
        if (d == null) return false;
        File n = normalize(d);
        return dir != null && dir.equals(n);
    }

    private static File normalize(File d) {
        if (d == null) return null;
        try {
            return d.getAbsoluteFile();
        } catch (Throwable ignored) {
            return d;
        }
    }

    public static long sumPcm(File dir) {
        if (dir == null) return 0L;
        File[] listed = dir.listFiles();
        if (listed == null || listed.length == 0) return 0L;
        long sum = 0L;
        for (File f : listed) {
            if (f != null && f.isFile() && f.getName().endsWith(".pcm")) {
                sum += f.length();
            }
        }
        return sum;
    }
}
