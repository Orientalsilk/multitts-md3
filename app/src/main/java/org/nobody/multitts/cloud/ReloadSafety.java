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
    private static final String VOICE = "voice";
    private static final long MIN_CONFIG_BYTES = 16L;

    private static volatile boolean sHealing;

    private ReloadSafety() {
    }

    // ---------------------------------------------------------------- 入口

    /** 由宿主 N6.a.e()（重载数据）在入口调用。 */
    public static void beforeReload() {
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
            Log.w(TAG, "beforeReload: " + t);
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
                        Log.w(TAG, "heal: " + e);
                    } finally {
                        sHealing = false;
                    }
                }
            }, "mt-reload-heal");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            sHealing = false;
            Log.w(TAG, "heal spawn: " + t);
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
        try {
            File voice = new File(root, VOICE);
            File vbak = new File(root, VOICE + BAK);
            if (voice.isDirectory()) {
                deleteRec(vbak);
                if (!voice.renameTo(vbak)) {
                    // 改名失败（极少数分区）才退回复制，仍然不阻断重载
                    copyRec(voice, vbak);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "snapshot voice: " + t);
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
                Log.w(TAG, "snapshot config: " + t);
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
                    Log.w(TAG, "heal config: restored " + cfg.getAbsolutePath());
                }
            } catch (Throwable t) {
                Log.w(TAG, "heal config: " + t);
            }
        }

        // 2) voice 目录：没了 / 比备份少文件 —— 回滚；完整替换成功 —— 删备份
        try {
            File voice = new File(root, VOICE);
            File vbak = new File(root, VOICE + BAK);
            if (!vbak.isDirectory()) {
                return;
            }
            int bakCount = count(vbak);
            int nowCount = voice.isDirectory() ? count(voice) : 0;
            if (nowCount <= 0 || nowCount < bakCount) {
                deleteRec(voice);
                if (!vbak.renameTo(voice)) {
                    copyRec(vbak, voice);
                    deleteRec(vbak);
                }
                Log.w(TAG, "heal voice: restored " + voice.getAbsolutePath()
                        + " (" + nowCount + " -> " + bakCount + ")");
            } else {
                deleteRec(vbak);
            }
        } catch (Throwable t) {
            Log.w(TAG, "heal voice: " + t);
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
        OutputStream out = null;
        try {
            File parent = dst.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            in = new FileInputStream(src);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
        } catch (Throwable t) {
            Log.w(TAG, "copy " + src + " -> " + dst + ": " + t);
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
    }
}
