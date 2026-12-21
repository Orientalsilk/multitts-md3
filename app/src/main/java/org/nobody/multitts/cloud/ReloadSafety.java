package org.nobody.multitts.cloud;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 「重载数据」安全阀（fix28）。
 *
 * 背景：宿主「重载数据」= 用 assets 里的包覆盖外部 voice/ 目录并重写 config.yaml，
 * 解压是异步丢进 h7/e.k() 的固定 5 线程池（SynchronousQueue + AbortPolicy），
 * 池满时 execute() 直接抛 RejectedExecutionException，而提交点在 UI 线程且无人捕获
 * → 整个进程崩在 onOptionsItemSelected 里；此时 voice/ 已被替换一半、config.yaml
 * 只开了流没写内容，于是留下 0 字节配置和残缺音色目录。
 *
 * 本类只做两件事，都不改宿主的解压逻辑：
 *   1. beforeReload()：在重载真正开始前，把 voice/ 整体改名成 voice.mtbak（O(1) 改名，
 *      不复制大文件），把 config.yaml 复制成 config.yaml.mtbak（小文件，毫秒级）。
 *   2. heal()：冷启动时检查——配置被写成 0 字节 / voice 目录比备份少文件 / voice 整个没了，
 *      就用 .mtbak 回滚；重载确实成功了才删备份。
 *
 * 所有方法内部吞掉全部异常，绝不因为备份失败而影响宿主主流程。
 */
public final class ReloadSafety {

    private static final String TAG = "ReloadSafety";
    private static final String BAK = ".mtbak";
    private static final String[] CONFIGS = {"config.yaml", "config.yml"};
    private static final String[] VOICE_YAMLS = {
            "config.yaml", "config.yml", "engines.yaml", "roles.yaml", "voice_pool.yaml", "replaces.yaml"
    };
    private static final String VOICE = "voice";
    private static final long MIN_CONFIG_BYTES = 16L;

    private static volatile boolean sHealing;
    /** fix33：重载窗口。beforeReload 打开，收敛后关闭；窗口内守卫线程负责"丢了就立刻还回来"。 */
    private static volatile long sReloadAt;
    private static volatile long sLastTaskAt;
    private static volatile boolean sInReload;
    private static final long WINDOW_MS = 15L * 60L * 1000L;
    private static final long QUIET_MS = 30L * 1000L;
    private static final long FIRST_GRACE_MS = 8000L;

    /** 日志绝不能反过来把流程弄挂（单测 JVM 里 android.util.Log 是 Stub，会抛）。 */
    private static void safeLog(String msg) {
        try {
            Log.w(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    private ReloadSafety() {
    }

    // ---------------------------------------------------------------- 入口

    /** 由宿主 N6.a.e()（重载数据）在入口调用。 */
    public static void beforeReload() {
        sInReload = true;
        sReloadAt = System.currentTimeMillis();
        sLastTaskAt = sReloadAt;
        try {
            PoolGuard.ensure();
        } catch (Throwable ignored) {
        }
        try {
            List<File> roots = roots();
            for (int i = 0; i < roots.size(); i++) {
                snapshot(roots.get(i));
            }
            diag(roots());
        } catch (Throwable t) {
            safeLog( "beforeReload: " + t);
        }
    }

    /** 把"备份到底做了什么"写进诊断，崩了也能回看。 */
    private static void diag(List<File> roots) {
        try {
            if (roots.isEmpty()) {
                TtsDiagnostics.record("重载数据", "", "备份", "ReloadSafety", 0L, false, "找不到数据目录");
                return;
            }
            String root = roots.get(0).getAbsolutePath();
            boolean voiceBak = new File(roots.get(0), VOICE + BAK).isDirectory();
            boolean cfgBak = new File(roots.get(0), CONFIGS[0] + BAK).isFile();
            TtsDiagnostics.record("重载数据", "", "备份", "ReloadSafety", 0L, true,
                    "voice.mtbak=" + voiceBak + " " + CONFIGS[0] + ".mtbak=" + cfgBak + " @" + root);
        } catch (Throwable ignored) {
        }
    }

    /** 由宿主 TTSService.onCreate() 调用，异步跑，不占主线程。 */
    public static void heal() {
        if (sHealing) {
            return;
        }
        sHealing = true;
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        List<File> roots = roots();
                        for (int i = 0; i < roots.size(); i++) {
                            healRoot(roots.get(i));
                        }
                    } catch (Throwable e) {
                        safeLog( "heal: " + e);
                    } finally {
                        sHealing = false;
                    }
                }
            }, "mt-reload-heal");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            sHealing = false;
            safeLog( "heal spawn: " + t);
        }
    }

    /**
     * fix33：每个重载任务跑完都回调一次（由 PoolGuard.submit 包装触发）。
     * 只做一件事——voice 被清成 0 个文件时立刻回滚，不等冷启动。
     * 解压是分批提交的，所以这里不关重载窗口，窗口交给守卫线程按"静默 30s"收口。
     */
    public static void afterReloadTask() {
        sLastTaskAt = System.currentTimeMillis();
        try {
            List<File> roots = roots();
            for (int i = 0; i < roots.size(); i++) {
                File root = roots.get(i);
                File voice = new File(root, VOICE);
                File vbak = new File(root, VOICE + BAK);
                if (!vbak.isDirectory()) {
                    continue;
                }
                if (voice.isDirectory() && count(voice) > 0) {
                    continue;
                }
                restoreVoice(root, 0, count(vbak));
            }
        } catch (Throwable t) {
            safeLog( "afterReloadTask: " + t);
        }
    }

    /**
     * fix33：重载守卫。装上之后就再也不会出现"重载失败 → voice 空着 → 用户以为文件被清空"。
     * <ul>
     *   <li>重载窗口内（15 分钟）：voice 0 文件、或比备份少 → 立刻回滚；</li>
     *   <li>任务静默 30s 视为重载结束：做一次完整核对（配置 0 字节也还原），然后关窗口；</li>
     *   <li>窗口外什么都不做，避免把用户主动删掉的音色又复活。</li>
     * </ul>
     */
    public static void startGuard() {
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(5000L);
                        } catch (InterruptedException ie) {
                            return;
                        }
                        try {
                            tick();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "mt-reload-guard");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            safeLog( "startGuard: " + t);
        }
    }

    private static void tick() {
        long now = System.currentTimeMillis();
        if (!sInReload) {
            return;
        }
        if (now - sReloadAt > WINDOW_MS) {
            sInReload = false;
            return;
        }
        List<File> roots = roots();
        boolean quiet = now - sLastTaskAt > QUIET_MS;
        boolean firstWait = now - sReloadAt < FIRST_GRACE_MS;
        for (int i = 0; i < roots.size(); i++) {
            if (firstWait) {
                continue;
            }
            healRoot(roots.get(i));
        }
        if (quiet) {
            sInReload = false;
        }
    }

    /** voice 目录丢了 / 变少 —— 用备份整体还回来。 */
    private static void restoreVoice(File root, int nowCount, int bakCount) {
        try {
            File voice = new File(root, VOICE);
            File vbak = new File(root, VOICE + BAK);
            deleteRec(voice);
            if (!vbak.renameTo(voice)) {
                copyRec(vbak, voice);
                deleteRec(vbak);
            }
            safeLog( "restore voice: " + voice.getAbsolutePath()
                    + " (" + nowCount + " -> " + bakCount + ")");
            try {
                TtsDiagnostics.record("重载数据", "", "自愈", "ReloadSafety", 0L, true,
                        "已回滚 voice (" + nowCount + " -> " + bakCount + ")");
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            safeLog( "restoreVoice: " + t);
        }
    }

    /** 宿主 context（AppContext.a() 优先，其次 ActivityThread.currentApplication()）。 */
    public static Context appContext() {
        try {
            Class<?> cls = Class.forName("org.nobody.multitts.AppContext");
            Object app = cls.getMethod("a").invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---------------------------------------------------------------- 备份

    private static void snapshot(File root) {
        // 根治重载 13↔8 乒乓（engines.yaml + HTTP TTS 消失）：
        // 绝对不能在宿主 N6.a.e() 重载前执行 voice.renameTo(vbak) 搬空 files/voice/！
        // 原地保留 files/voice/，只做毫秒级 YAML 小文件备份到 voice/.mtbak_yamls/。
        try {
            File voice = new File(root, VOICE);
            if (voice.isDirectory()) {
                File ybakDir = new File(voice, ".mtbak_yamls");
                for (int i = 0; i < VOICE_YAMLS.length; i++) {
                    File src = new File(voice, VOICE_YAMLS[i]);
                    if (!src.isFile() || src.length() < MIN_CONFIG_BYTES) {
                        continue;
                    }
                    File dst = new File(ybakDir, VOICE_YAMLS[i]);
                    copyFile(src, dst);
                }
            }
        } catch (Throwable t) {
            safeLog("snapshot voice yamls: " + t);
        }
        for (int i = 0; i < CONFIGS.length; i++) {
            try {
                File src = new File(root, CONFIGS[i]);
                if (!src.isFile() || src.length() < MIN_CONFIG_BYTES) {
                    continue;
                }
                File dst = new File(root, CONFIGS[i] + BAK);
                copyFile(src, dst);
            } catch (Throwable t) {
                safeLog( "snapshot config: " + t);
            }
        }
    }

    // ---------------------------------------------------------------- 自愈

    private static void healRoot(File root) {
        // 1) 配置被写成 0 字节 / 被删掉 —— 用备份还原
        for (int i = 0; i < CONFIGS.length; i++) {
            try {
                File cfg = new File(root, CONFIGS[i]);
                File bak = new File(root, CONFIGS[i] + BAK);
                if (!bak.isFile() || bak.length() < MIN_CONFIG_BYTES) {
                    continue;
                }
                if (!cfg.isFile() || cfg.length() < MIN_CONFIG_BYTES) {
                    copyFile(bak, cfg);
                    safeLog( "heal config: restored " + cfg.getAbsolutePath());
                }
            } catch (Throwable t) {
                safeLog( "heal config: " + t);
            }
        }

        // 1.5) voice/ 内的核心 YAML 被写成 0 字节 / 被删掉 —— 用 .mtbak_yamls 原子还原
        try {
            File voice = new File(root, VOICE);
            File ybakDir = new File(voice, ".mtbak_yamls");
            if (voice.isDirectory() && ybakDir.isDirectory()) {
                for (int i = 0; i < VOICE_YAMLS.length; i++) {
                    File cfg = new File(voice, VOICE_YAMLS[i]);
                    File bak = new File(ybakDir, VOICE_YAMLS[i]);
                    if (!bak.isFile() || bak.length() < MIN_CONFIG_BYTES) {
                        continue;
                    }
                    if (!cfg.isFile() || cfg.length() < MIN_CONFIG_BYTES) {
                        copyFile(bak, cfg);
                        safeLog("heal voice yaml: restored " + cfg.getAbsolutePath());
                    }
                }
            }
        } catch (Throwable t) {
            safeLog("heal voice yamls: " + t);
        }

        // 2) voice 目录：兼容旧版遗留的 voice.mtbak；没了 / 比备份少文件 —— 回滚；完整替换成功 —— 删备份
        try {
            File voice = new File(root, VOICE);
            File vbak = new File(root, VOICE + BAK);
            if (!vbak.isDirectory()) {
                return;
            }
            int bakCount = count(vbak);
            int nowCount = voice.isDirectory() ? count(voice) : 0;
            if (nowCount <= 0 || nowCount < bakCount) {
                restoreVoice(root, nowCount, bakCount);
            } else {
                deleteRec(vbak);
            }
        } catch (Throwable t) {
            safeLog( "heal voice: " + t);
        }
    }

    // ---------------------------------------------------------------- 工具

    private static List<File> roots() {
        List<File> out = new ArrayList<File>();
        Context ctx = appContext();
        if (ctx != null) {
            try {
                File f = ctx.getExternalFilesDir(null);
                addUnique(out, f);
            } catch (Throwable ignored) {
            }
            try {
                addUnique(out, ctx.getFilesDir());
            } catch (Throwable ignored) {
            }
        }
        try {
            File sd = android.os.Environment.getExternalStorageDirectory();
            if (sd != null) {
                addUnique(out, new File(sd, "Android/data/org.nobody.multitts/files"));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void addUnique(List<File> list, File f) {
        if (f == null || !f.isDirectory()) {
            return;
        }
        String p = f.getAbsolutePath();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getAbsolutePath().equals(p)) {
                return;
            }
        }
        list.add(f);
    }

    private static int count(File dir) {
        int n = 0;
        File[] fs = dir.listFiles();
        if (fs == null) {
            return 0;
        }
        for (int i = 0; i < fs.length; i++) {
            if (fs[i].isDirectory()) {
                n += count(fs[i]);
            } else {
                n++;
            }
        }
        return n;
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        if (f.isDirectory()) {
            File[] fs = f.listFiles();
            if (fs != null) {
                for (int i = 0; i < fs.length; i++) {
                    deleteRec(fs[i]);
                }
            }
        }
        f.delete();
    }

    private static void copyRec(File src, File dst) {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] fs = src.listFiles();
            if (fs != null) {
                for (int i = 0; i < fs.length; i++) {
                    copyRec(fs[i], new File(dst, fs[i].getName()));
                }
            }
            return;
        }
        copyFile(src, dst);
    }

    private static void copyFile(File src, File dst) {
        InputStream in = null;
        FileOutputStream out = null;
        File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
        boolean ok = false;
        try {
            File parent = dst.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            in = new FileInputStream(src);
            out = new FileOutputStream(tmp);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            try {
                out.getFD().sync();
            } catch (Throwable ignored) {
            }
            ok = true;
        } catch (Throwable t) {
            safeLog("copy " + src + " -> " + dst + ": " + t);
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
        }
        if (ok) {
            if (!tmp.renameTo(dst)) {
                if (dst.exists()) {
                    dst.delete();
                }
                if (!tmp.renameTo(dst)) {
                    tmp.delete();
                    safeLog("atomic rename failed: " + tmp + " -> " + dst);
                }
            }
        } else {
            tmp.delete();
        }
    }
}