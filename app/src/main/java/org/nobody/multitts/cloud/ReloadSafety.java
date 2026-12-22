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
 *   1. beforeReload()：fix40 起**不再搬走 voice/**（原地保留，只记文件名清单），
 *      只把 files/ 根目录那几个小 yaml（config/engines/roles/voice_pool/replaces）复制成 .mtbak；
 *      fix41 再补一层：voice/ 内部若也有这些 yaml，就地备份到 voice/.mtbak_yamls/（同样不搬目录）。
 *      以前是"voice 整体改名成 voice.mtbak"，重载期间 voice 目录不存在，
 *      宿主读不到引擎资源 → 引擎页从 13 个掉回 8 个内置默认项、名字退回旧值，守卫再还回来，
 *      于是 13 ↔ 8 来回跳。现在这个窗口被彻底消掉。
 *   2. heal()：冷启动时检查——配置被写成 0 字节就用 .mtbak 还原；
 *      重载结束后对一遍 voice 文件名清单，少了哪些逐条写进诊断（只报告，不再乱搬文件）。
 *
 * 所有方法内部吞掉全部异常，绝不因为备份失败而影响宿主主流程。
 */
public final class ReloadSafety {

    private static final String TAG = "ReloadSafety";
    private static final String BAK = ".mtbak";
    private static final String[] CONFIGS = {"config.yaml", "config.yml"};
    /**
     * fix40：重载前只复制这几个**小文件**做备份（都在 files/ 根目录）。
     * voice/ 目录一律原地保留 —— 不 rename、不复制、不删除。
     */
    private static final String[] BACKUP_FILES = {
            "config.yaml", "config.yml", "engines.yaml", "engines.yml",
            "roles.yaml", "voice_pool.yaml", "replaces.yaml"
    };
    /**
     * fix41：合并哥哥那版的思路 —— 如果宿主真把 engines.yaml / config.yaml 放在 files/voice/ 里，
     * 也一并备份到 {@code voice/.mtbak_yamls/}（原地写，不搬目录）。
     */
    private static final String[] VOICE_YAMLS = {
            "config.yaml", "config.yml", "engines.yaml", "engines.yml",
            "roles.yaml", "voice_pool.yaml", "replaces.yaml",
            // fix50：用户词典也在 files/voice/ 里，重载前一起快照、被清掉一起还原，
            // 不能因为宿主「重载数据」把打标词典连带删了
            "custom_voice_dict.yaml", "custom_voice_dict_seed.yaml", "custom_voice_dict_auto.yaml"
    };
    private static final String YAML_BAK = ".mtbak_yamls";
    /** fix41：重载前 voice/ 里实际存在几个核心 yaml（0 = "yaml 在 voice 里"这条假设不成立）。 */
    private static volatile int sVoiceYamlCount = -1;
    /** 重载前记下的 voice 文件名清单（fix40：用它判断重载到底有没有让文件变少）。 */
    private static volatile List<String> sVoiceSnap = null;
    private static volatile long sVoiceSnapAt = 0L;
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
            List<String> snap = sVoiceSnap;
            int vy = sVoiceYamlCount;
            TtsDiagnostics.record("重载数据", "", "备份", "ReloadSafety", 0L, true,
                    "voice 原地保留 · 快照 " + (snap == null ? "未取" : snap.size() + " 个")
                            + " · voice 内 yaml=" + (vy < 0 ? "未查" : vy + " 个")
                            + " · " + CONFIGS[0] + ".mtbak=" + cfgBak
                            + (voiceBak ? " · 存在遗留 voice.mtbak" : "")
                            + " @" + root);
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
                // 只救「历史遗留的 voice.mtbak」：fix40 之后我们不再自己搬 voice，
                // 所以 vbak 只可能是旧版本留下的，voice 真空了才用它回滚。
                if (voice.isDirectory() && count(voice) > 0) {
                    continue;
                }
                restoreVoice(root, 0, count(vbak));
            }
        } catch (Throwable t) {
            safeLog( "afterReloadTask: " + t);
        }
    }

    /** fix40：重载结束后对一遍 voice 文件名清单，少了哪些逐条写进诊断（只报告，不乱动文件）。 */
    public static void verifyVoiceAfterReload() {
        List<String> snap = sVoiceSnap;
        if (snap == null || snap.isEmpty()) {
            return;
        }
        try {
            for (File root : roots()) {
                List<String> now = listNames(new File(root, VOICE), 40000);
                java.util.HashSet<String> have = new java.util.HashSet<>(now);
                List<String> missing = new ArrayList<>();
                for (String n : snap) {
                    if (!have.contains(n)) {
                        missing.add(n);
                    }
                }
                String msg = "voice 快照 " + snap.size() + " 个 · 现在 " + now.size() + " 个"
                        + (missing.isEmpty() ? " · 没少文件" : " · 少了 " + missing.size() + " 个 "
                        + (missing.size() > 8 ? missing.subList(0, 8) + "…" : missing));
                safeLog(msg);
                try {
                    TtsDiagnostics.record("重载数据", "", "voice 核对", "ReloadSafety",
                            0L, missing.isEmpty(), msg);
                } catch (Throwable ignored) {
                }
                return;
            }
        } catch (Throwable t) {
            safeLog("verifyVoiceAfterReload: " + t);
        }
    }

    /** 递归列出目录下所有文件名（相对路径），不读文件内容。 */
    private static List<String> listNames(File dir, int cap) {
        List<String> out = new ArrayList<>();
        if (dir == null || !dir.isDirectory()) {
            return out;
        }
        collectNames(dir, "", out, cap);
        return out;
    }

    private static void collectNames(File dir, String prefix, List<String> out, int cap) {
        if (out.size() >= cap) {
            return;
        }
        File[] kids = dir.listFiles();
        if (kids == null) {
            return;
        }
        for (File k : kids) {
            if (k == null || out.size() >= cap) {
                return;
            }
            String name = prefix.isEmpty() ? k.getName() : prefix + "/" + k.getName();
            if (k.isDirectory()) {
                collectNames(k, name, out, cap);
            } else {
                out.add(name);
            }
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
            // fix40：重载真的结束了 —— 先对一遍 voice 清单（少了文件就写诊断），
            // 再核对「数据库 engine 表 vs yaml 权威名」。
            try {
                verifyVoiceAfterReload();
            } catch (Throwable ignored) {
            }
            // fix39：把库里遗留的旧引擎名（"微软语音"/"Edge接口"这类只在库里才有的名字）改回 yaml。
            try {
                EngineNameAuthority.checkAndRepairAsync();
            } catch (Throwable ignored) {
            }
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
        // fix40：重载前**绝不搬走 files/voice/**。
        // fix28~fix33 那套是"voice 整体改名成 voice.mtbak"，O(1) 很便宜，但代价太大：
        // 重载过程中 files/voice 不存在，宿主读不到里面的引擎/音色资源，
        // 引擎页就从 13 个掉到 8 个内置默认项（顺便把老名字 微软语音/Edge接口 带回来），
        // 而守卫线程几秒后又把 voice.mtbak 改名还回来 —— 于是 13 ↔ 8 来回跳。
        // 现在改成：voice/ 原地不动，只记一份「文件名清单」；只把小 yaml 复制成 .mtbak。
        try {
            sVoiceSnap = listNames(new File(root, VOICE), 40000);
            sVoiceSnapAt = System.currentTimeMillis();
        } catch (Throwable t) {
            safeLog("snapshot voice list: " + t);
        }
        // fix41：voice/ 内部若也有 yaml（哥哥那版的说法），就地备份到 voice/.mtbak_yamls/，
        // 同样不搬目录；顺便数一下到底有几个 —— 0 的话就说明 yaml 根本不在 voice 里。
        try {
            File voice = new File(root, VOICE);
            int found = 0;
            if (voice.isDirectory()) {
                File ybak = new File(voice, YAML_BAK);
                for (String name : VOICE_YAMLS) {
                    File src = new File(voice, name);
                    if (!src.isFile() || src.length() < MIN_CONFIG_BYTES) {
                        continue;
                    }
                    found++;
                    File dst = new File(ybak, name);
                    if (dst.isFile() && dst.length() == src.length()
                            && dst.lastModified() >= src.lastModified()) {
                        continue;
                    }
                    copyFile(src, dst);
                }
            }
            sVoiceYamlCount = found;
        } catch (Throwable t) {
            safeLog("snapshot voice yamls: " + t);
        }
        for (String name : BACKUP_FILES) {
            try {
                File src = new File(root, name);
                if (!src.isFile() || src.length() < MIN_CONFIG_BYTES) {
                    continue;
                }
                File dst = new File(root, name + BAK);
                if (dst.isFile() && dst.length() == src.length()
                        && dst.lastModified() >= src.lastModified()) {
                    continue;
                }
                copyFile(src, dst);
            } catch (Throwable t) {
                safeLog("snapshot config: " + t);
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

        // 1.5) fix41：voice/ 内的核心 YAML 被写成 0 字节 / 被删掉 —— 用 .mtbak_yamls 还原
        try {
            File voice = new File(root, VOICE);
            File ybakDir = new File(voice, YAML_BAK);
            if (voice.isDirectory() && ybakDir.isDirectory()) {
                for (String name : VOICE_YAMLS) {
                    File cfg = new File(voice, name);
                    File bak = new File(ybakDir, name);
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
        File parent = dst.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        File tmp = new File(parent != null ? parent : dst.getAbsoluteFile().getParentFile(),
                dst.getName() + ".mtbak_tmp");
        FileInputStream in = null;
        FileOutputStream out = null;
        boolean ok = false;
        try {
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
            out.close();
            out = null;
            if (!tmp.renameTo(dst)) {
                // 目标已存在且文件系统不允许直接覆盖时，先删再改名
                if (dst.exists() && dst.delete() && tmp.renameTo(dst)) {
                    ok = true;
                } else {
                    safeLog("copy atomic rename failed: " + tmp + " -> " + dst);
                }
            } else {
                ok = true;
            }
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
            if (!ok && tmp.exists()) {
                try {
                    tmp.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
