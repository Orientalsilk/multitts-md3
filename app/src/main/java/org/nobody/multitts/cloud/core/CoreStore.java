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
        cleanupOrphanTemps();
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

    /**
     * fix173：严格读取。文件不存在视为空状态；文件存在但读失败/JSON 损坏则抛异常，
     * 供 CoreKernel 整体刷新时判断“部分失败、保留上一份完整状态”。
     */
    public JSONObject loadStrict(String name) throws Exception {
        synchronized (lock) {
            File f = fileOf(name);
            if (f == null || !f.exists()) return new JSONObject();
            if (!f.isFile() || f.length() == 0) throw new java.io.IOException("empty or invalid store file");
            FileInputStream in = null;
            try {
                in = new FileInputStream(f);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
                if (text.trim().isEmpty()) throw new java.io.IOException("empty store file");
                return new JSONObject(text);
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
            File parent = f.getParentFile();
            File tmp = new File(parent, f.getName() + ".tmp");
            File bak = new File(parent, f.getName() + ".bak");
            FileOutputStream out = null;
            try {
                if (parent != null && !parent.isDirectory()) {
                    //noinspection ResultOfMethodCallIgnored
                    parent.mkdirs();
                }
                out = new FileOutputStream(tmp, false);
                out.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
                try { out.getFD().sync(); } catch (Throwable ignored) {}
                closeQuietly(out);
                out = null;
                // fix173：不先删旧文件。POSIX 同目录 renameTo 原子覆盖；
                // 不支持覆盖的文件系统走“旧文件备份 -> 替换 -> 失败恢复”。
                if (tmp.renameTo(f)) {
                    if (bak.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        bak.delete();
                    }
                    return true;
                }
                if (f.exists()) {
                    if (bak.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        bak.delete();
                    }
                    if (!f.renameTo(bak)) return false;
                }
                if (tmp.renameTo(f)) {
                    if (bak.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        bak.delete();
                    }
                    return true;
                }
                if (bak.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    bak.renameTo(f);
                }
                return false;
            } catch (Throwable t) {
                return false;
            } finally {
                closeQuietly(out);
                try { if (tmp.exists()) tmp.delete(); } catch (Throwable ignored) {}
            }
        }
    }

    /** 启动/写入后清理残留临时文件，避免断电后留下 .tmp/.bak 干扰。 */
    public void cleanupOrphanTemps() {
        synchronized (lock) {
            if (dir == null || !dir.isDirectory()) return;
            File[] files = dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f == null || !f.isFile()) continue;
                String name = f.getName();
                if (name.endsWith(".tmp")) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                } else if (name.endsWith(".bak")) {
                    String base = name.substring(0, name.length() - 4);
                    File target = new File(dir, base);
                    if (!target.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        f.renameTo(target);
                    } else {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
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