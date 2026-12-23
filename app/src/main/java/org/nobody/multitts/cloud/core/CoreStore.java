package org.nobody.multitts.cloud.core;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * fix117：自有 TTS 内核的落盘入口。
 *
 * <p>只依赖 java.io + org.json，不依赖宿主 Room / O6 / Q6 等混淆类。
 * 所有内核文件放在 files/mt_core/ 下，按命名空间一份 JSON，写入采用
 * 同目录临时文件 + 原子改名，避免重载/杀进程时写坏配置。</p>
 */
public final class CoreStore {

    public static final String DIR_NAME = "mt_core";

    private final File dir;
    private final Object lock = new Object();

    public CoreStore(File dir) {
        this.dir = dir;
        if (dir != null && !dir.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
    }

    public static CoreStore forContext(Context ctx) {
        if (ctx == null) return new CoreStore(null);
        try {
            Context app = ctx.getApplicationContext();
            File base = app != null ? app.getFilesDir() : null;
            if (base == null) base = ctx.getFilesDir();
            return new CoreStore(base == null ? null : new File(base, DIR_NAME));
        } catch (Throwable t) {
            return new CoreStore(null);
        }
    }

    public File dir() {
        return dir;
    }

    public File fileOf(String name) {
        if (dir == null || name == null || name.trim().isEmpty()) return null;
        return new File(dir, name.trim());
    }

    /** 读取 JSON；不存在或损坏一律返回空对象，绝不抛给上层。 */
    public JSONObject load(String name) {
        synchronized (lock) {
            File f = fileOf(name);
            if (f == null || !f.isFile() || f.length() == 0) return new JSONObject();
            FileInputStream in = null;
            try {
                in = new FileInputStream(f);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
                if (text.trim().isEmpty()) return new JSONObject();
                return new JSONObject(text);
            } catch (Throwable t) {
                return new JSONObject();
            } finally {
                closeQuietly(in);
            }
        }
    }

    /** 原子写 JSON；先写 .tmp，再改名。失败返回 false。 */
    public boolean save(String name, JSONObject obj) {
        if (obj == null) return false;
        synchronized (lock) {
            File f = fileOf(name);
            if (f == null) return false;
            File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
            FileOutputStream out = null;
            try {
                if (f.getParentFile() != null && !f.getParentFile().isDirectory()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.getParentFile().mkdirs();
                }
                out = new FileOutputStream(tmp, false);
                out.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
                try { out.getFD().sync(); } catch (Throwable ignored) {}
                closeQuietly(out);
                out = null;
                if (f.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
                if (!tmp.renameTo(f)) {
                    // 某些文件系统 rename 覆盖失败时退化为覆盖写
                    FileOutputStream fallback = new FileOutputStream(f, false);
                    try {
                        fallback.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                    } finally {
                        closeQuietly(fallback);
                    }
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
                return true;
            } catch (Throwable t) {
                //noinspection ResultOfMethodCallIgnored
                try { if (tmp.exists()) tmp.delete(); } catch (Throwable ignored) {}
                return false;
            } finally {
                closeQuietly(out);
            }
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try { c.close(); } catch (Throwable ignored) {}
    }

    /** 供单测/诊断使用：文件是否存在且非空。 */
    public boolean has(String name) {
        File f = fileOf(name);
        return f != null && f.isFile() && f.length() > 0;
    }
}