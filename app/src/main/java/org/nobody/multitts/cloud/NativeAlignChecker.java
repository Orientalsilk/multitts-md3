package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.text.TextUtils;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 原生库（.so）页对齐自检。
 *
 * 背景：Android 15 起越来越多设备是 16KB 页内核（Pixel 8/9、部分骁龙 8 Gen3+ 机型、Android 16 默认 16KB）。
 * 4KB 对齐（p_align=0x1000）的 .so 在这种机器上 dlopen 直接失败，表现为 System.loadLibrary 抛
 * UnsatisfiedLinkError，Java 层无法补救，只能换厂商新版 so 或砍引擎。
 *
 * 这个类用纯 Java 读 ELF 程序头（PT_LOAD 的 p_align），不依赖 readelf / root / 电脑，
 * 用来在"线下自己替换 so 之后"当场验证替换是否达标。
 */
public final class NativeAlignChecker {

    /** Android 16KB 页设备要求所有 LOAD 段 p_align >= 16384。 */
    public static final long ALIGN_16K = 16384L;

    private NativeAlignChecker() {}

    public static final class Lib {
        public final String name;
        public final long size;
        public long minAlign;
        public long maxAlign;
        public int loadSegs;
        public boolean page16kOk;
        public String error;

        Lib(String name, long size) {
            this.name = name;
            this.size = size;
        }

        public boolean isOk() {
            return error == null && page16kOk;
        }

        public String alignLabel() {
            if (error != null) return "无法判定";
            return humanAlign(minAlign);
        }

        public String toLine() {
            if (error != null) {
                return name + "  ·  " + error;
            }
            String mark = isOk() ? "OK" : "仅4KB";
            return name + "  ·  p_align " + alignLabel() + "  ·  " + mark;
        }
    }

    public static String humanAlign(long a) {
        if (a <= 0) return "0";
        if (a >= 1048576L) return (a / 1048576L) + "MB";
        if (a >= 1024L && a % 1024L == 0) return (a / 1024L) + "KB";
        return a + "B";
    }

    /** 内核页大小：16KB 设备返回 16384；拿不到返回 0。 */
    public static int devicePageSize() {
        // OsConstants.SC_PAGE_SIZE 在公开 SDK 里被隐藏，这里用 bionic 的 _SC_PAGE_SIZE 常量（全 ABI 一致 = 39），
        // 再尝试反射读官方常量校准；两条路都失败才返回 0。
        int name = 39;
        try {
            java.lang.reflect.Field f = android.system.OsConstants.class.getField("SC_PAGE_SIZE");
            name = f.getInt(null);
        } catch (Throwable ignored) {}
        try {
            long v = android.system.Os.sysconf(name);
            if (v >= 4096 && (v & (v - 1)) == 0) return (int) v;
        } catch (Throwable ignored) {}
        if (name != 39) {
            try {
                long v = android.system.Os.sysconf(39);
                if (v >= 4096 && (v & (v - 1)) == 0) return (int) v;
            } catch (Throwable ignored) {}
        }
        return 0;
    }

    public static boolean is16kDevice() {
        return devicePageSize() >= ALIGN_16K;
    }

    /**
     * 扫描当前已安装 APK 解压出来的原生库目录（就是系统真正 loadLibrary 的那批文件）。
     * 装了多 ABI 时只看当前进程实际使用的那一个目录。
     */
    public static List<Lib> scanInstalled(Context ctx) {
        List<Lib> out = new ArrayList<>();
        File dir = nativeLibDir(ctx);
        if (dir == null || !dir.isDirectory()) return out;
        File[] files = dir.listFiles();
        if (files == null) return out;
        List<File> sos = new ArrayList<>();
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String n = f.getName();
            if (n == null) continue;
            if (n.toLowerCase(Locale.US).endsWith(".so")) sos.add(f);
        }
        Collections.sort(sos, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File f : sos) out.add(parse(f));
        return out;
    }

    public static File nativeLibDir(Context ctx) {
        try {
            ApplicationInfo ai = ctx.getApplicationInfo();
            if (ai != null && !TextUtils.isEmpty(ai.nativeLibraryDir)) {
                return new File(ai.nativeLibraryDir);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static int countBad(List<Lib> libs) {
        int bad = 0;
        if (libs == null) return 0;
        for (Lib l : libs) {
            if (l != null && !l.isOk()) bad++;
        }
        return bad;
    }

    /** 解析单个 .so 的 ELF 程序头，取所有 PT_LOAD 段 p_align 的最小值。 */
    public static Lib parse(File f) {
        Lib lib = new Lib(f == null ? "?" : f.getName(), f == null ? 0 : f.length());
        if (f == null) {
            lib.error = "文件不存在";
            return lib;
        }
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            if (raf.length() < 52) {
                lib.error = "文件过短";
                return lib;
            }
            byte[] head = new byte[64];
            raf.readFully(head);
            if ((head[0] & 0xFF) != 0x7F || head[1] != 'E' || head[2] != 'L' || head[3] != 'F') {
                lib.error = "不是 ELF";
                return lib;
            }
            int eiClass = head[4] & 0xFF;
            int eiData = head[5] & 0xFF;
            if (eiData != 1) {
                lib.error = "非小端 ELF";
                return lib;
            }
            boolean is64 = eiClass == 2;
            if (!is64 && eiClass != 1) {
                lib.error = "ELF 类型未知";
                return lib;
            }
            long phoff;
            int phentsize;
            int phnum;
            if (is64) {
                phoff = readLongLE(head, 0x20);
                phentsize = readUShortLE(head, 0x36);
                phnum = readUShortLE(head, 0x38);
            } else {
                phoff = readIntLE(head, 0x1C) & 0xFFFFFFFFL;
                phentsize = readUShortLE(head, 0x2A);
                phnum = readUShortLE(head, 0x2C);
            }
            if (phnum <= 0 || phentsize < (is64 ? 56 : 32) || phnum > 512 || phoff <= 0) {
                lib.error = "程序头异常";
                return lib;
            }
            long fileLen = raf.length();
            byte[] ph = new byte[phentsize];
            long minAlign = Long.MAX_VALUE;
            long maxAlign = 0;
            int loads = 0;
            boolean smallSeg = false;
            for (int i = 0; i < phnum; i++) {
                long pos = phoff + (long) i * phentsize;
                if (pos < 0 || pos + phentsize > fileLen) break;
                raf.seek(pos);
                raf.readFully(ph);
                int type = readIntLE(ph, 0);
                if (type != 1) continue; // PT_LOAD
                // ELF64_Phdr: p_type,p_flags,p_offset,... p_align @0x30；ELF32_Phdr: p_type,p_offset,... p_flags@24,p_align@28
                long align = is64 ? readLongLE(ph, 0x30) : (readIntLE(ph, 28) & 0xFFFFFFFFL);
                if (align <= 0) align = 1;
                loads++;
                if (align < minAlign) minAlign = align;
                if (align > maxAlign) maxAlign = align;
                if (align < ALIGN_16K) smallSeg = true;
            }
            if (loads == 0) {
                lib.error = "无 LOAD 段";
                return lib;
            }
            lib.loadSegs = loads;
            lib.minAlign = minAlign;
            lib.maxAlign = maxAlign;
            lib.page16kOk = !smallSeg;
            return lib;
        } catch (Throwable t) {
            lib.error = "读取失败";
            return lib;
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (Throwable ignored) {}
            }
        }
    }

    /** 可直接粘贴给别人的纯文本报告。 */
    public static String buildReport(Context ctx, List<Lib> libs) {
        int page = devicePageSize();
        int total = libs == null ? 0 : libs.size();
        int bad = countBad(libs);
        StringBuilder sb = new StringBuilder(1024);
        sb.append("MultiTTS 原生库对齐自检").append('\n');
        try {
            sb.append("设备: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        } catch (Throwable ignored) {}
        sb.append("系统: Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")").append('\n');
        try {
            String[] abis = Build.SUPPORTED_ABIS;
            if (abis != null && abis.length > 0) {
                sb.append("主 ABI: ").append(abis[0]).append('\n');
            }
        } catch (Throwable ignored) {}
        sb.append("内核页大小: ").append(page > 0 ? (page + " B") : "未知");
        if (page >= ALIGN_16K) sb.append("（16KB 页设备）");
        sb.append('\n');
        sb.append("原生库: 共 ").append(total).append(" 个，未达 16KB 对齐 ").append(bad).append(" 个").append('\n');
        File dir = nativeLibDir(ctx);
        if (dir != null) sb.append("目录: ").append(dir.getAbsolutePath()).append('\n');
        sb.append('\n');
        if (libs != null) {
            for (Lib l : libs) {
                if (l == null) continue;
                sb.append(l.isOk() ? "[OK]   " : "[4K]   ").append(l.toLine()).append('\n');
            }
        }
        return sb.toString();
    }

    // ---- 小端读取 ----

    private static int readIntLE(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static int readUShortLE(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long readLongLE(byte[] b, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) {
            v = (v << 8) | (b[off + i] & 0xFFL);
        }
        return v;
    }
}
