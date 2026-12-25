package org.nobody.multitts.cloud;

import java.io.File;

/**
 * fix159：PCM 磁盘缓存容量账本。
 *
 * <p>旧实现每发布一个缓存文件都要 listFiles() 遍历整个缓存目录并统计所有 .pcm 大小，
 * 即使总容量远低于上限也照扫；后台写线程因此持续做目录枚举/stat，会和前台磁盘命中、
 * 离线合成抢 I/O。这里改为 O(1) 增量记账：首次使用扫描一次，其后发布/覆盖/删除只更新
 * 字节数，只有真正超过上限时才扫描目录并按 LRU 淘汰。</p>
 *
 * <p>调用方必须在 CloudPcmCache.DISK_LOCK 内访问。</p>
 */
final class PcmDiskBudget {

    private File dir;
    private long bytes = -1L;

    long ensure(File d) {
        if (!sameDir(d)) rescan(d);
        return bytes;
    }

    void reset(File d) {
        dir = normalize(d);
        bytes = 0L;
    }

    long recordPublished(File d, long replacedBytes, long newBytes) {
        ensure(d);
        if (replacedBytes > 0L) bytes -= replacedBytes;
        bytes += Math.max(0L, newBytes);
        if (bytes < 0L) rescan(d);
        return bytes;
    }

    long rescan(File d) {
        dir = normalize(d);
        bytes = sumPcm(d);
        return bytes;
    }

    long set(File d, long newBytes) {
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

    static long sumPcm(File dir) {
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