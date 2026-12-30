package org.nobody.multitts.cloud;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 语音包 ZIP 安全解压：替代宿主 h7.d.a 的无校验实现。
 * 防止 Zip Slip（../ 路径穿越）、符号链接逃逸、ZIP 炸弹（条目数/单文件/总解压大小限制）。
 */
public final class ZipSafety {

    private static final long MAX_TOTAL_BYTES = 512L * 1024L * 1024L;
    private static final long MAX_ENTRY_BYTES = 256L * 1024L * 1024L;
    private static final int MAX_ENTRIES = 50000;
    private static final int BUF_SIZE = 8192;

    private ZipSafety() {
    }

    /**
     * 宿主 h7.d.a(String uriString, String destDir, h7.b callback) 的统一入口。
     * 第三参用 Object 接收，进度回调通过反射调用 h7.b.a(D)V。
     */
    public static void extractZip(String uriString, String destDir, Object callback) {
        Context ctx = ReloadSafety.appContext();
        if (ctx == null) throw new IllegalStateException("无法获取应用上下文");
        if (uriString == null || uriString.trim().isEmpty() || destDir == null || destDir.trim().isEmpty()) {
            throw new IllegalArgumentException("压缩包地址或目标目录为空");
        }
        InputStream raw = null;
        ZipInputStream zis = null;
        try {
            raw = ctx.getContentResolver().openInputStream(Uri.parse(uriString));
            if (raw == null) throw new IOException("无法打开压缩包");
            zis = new ZipInputStream(raw);
            File root = new File(destDir).getCanonicalFile();
            if (!root.exists() && !root.mkdirs()) throw new IOException("无法创建目标目录");
            String rootPath = root.getPath();
            String rootPrefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
            byte[] buf = new byte[BUF_SIZE];
            long totalBytes = 0L;
            int entryCount = 0;
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ENTRIES) throw new SecurityException("压缩包条目数量超过上限");
                String name = entry.getName();
                if (name == null || name.isEmpty()) continue;
                name = name.replace('\\', '/');
                if (name.endsWith(".bak.yaml")) {
                    zis.closeEntry();
                    continue;
                }
                if (name.indexOf('\0') >= 0 || name.startsWith("/")) {
                    throw new SecurityException("压缩包包含非法路径: " + name);
                }
                File dest = new File(root, name);
                String canonical = dest.getCanonicalPath();
                if (!canonical.equals(rootPath) && !canonical.startsWith(rootPrefix)) {
                    throw new SecurityException("压缩包包含路径穿越条目: " + name);
                }
                if (entry.isDirectory()) {
                    if (!dest.exists() && !dest.mkdirs()) throw new IOException("无法创建目录: " + name);
                    notifyProgress(callback, totalBytes);
                    continue;
                }
                long declared = entry.getSize();
                if (declared > MAX_ENTRY_BYTES) {
                    throw new SecurityException("压缩包单条目解压大小超过上限: " + name);
                }
                File parent = dest.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    throw new IOException("无法创建目标目录");
                }
                if (parent != null) {
                    String parentCanonical = parent.getCanonicalPath();
                    if (!parentCanonical.equals(rootPath) && !parentCanonical.startsWith(rootPrefix)) {
                        throw new SecurityException("压缩包包含路径穿越条目: " + name);
                    }
                }
                File tmp = File.createTempFile("mt_unzip_", ".tmp", parent != null ? parent : root);
                try {
                    try (FileOutputStream fos = new FileOutputStream(tmp)) {
                        int n;
                        long entryBytes = 0L;
                        while ((n = zis.read(buf)) != -1) {
                            entryBytes += n;
                            totalBytes += n;
                            if (entryBytes > MAX_ENTRY_BYTES || totalBytes > MAX_TOTAL_BYTES) {
                                throw new SecurityException("压缩包解压大小超过上限");
                            }
                            fos.write(buf, 0, n);
                        }
                        fos.flush();
                        try {
                            fos.getFD().sync();
                        } catch (Throwable ignored) {
                        }
                    }
                    if (dest.isDirectory()) {
                        throw new IOException("目标路径是目录: " + name);
                    }
                    // tmp 与 dest 同目录（同文件系统），renameTo 原子替换目标；
                    // 不要先 dest.delete()，否则 rename 失败/复制中断时会丢原文件。
                    if (!tmp.renameTo(dest)) {
                        throw new IOException("无法原子落盘目标文件: " + name);
                    }
                } finally {
                    try { tmp.delete(); } catch (Throwable ignored) {}
                }
                notifyProgress(callback, totalBytes);
                zis.closeEntry();
            }
        } catch (SecurityException se) {
            throw se;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        } finally {
            try {
                if (zis != null) zis.close();
            } catch (Throwable ignored) {
            }
            try {
                if (raw != null) raw.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void notifyProgress(Object callback, long totalBytes) {
        if (callback == null) return;
        try {
            Method m = Class.forName("h7.b").getMethod("a", double.class);
            m.invoke(callback, totalBytes / (1024.0 * 1024.0));
        } catch (Throwable ignored) {
        }
    }
}