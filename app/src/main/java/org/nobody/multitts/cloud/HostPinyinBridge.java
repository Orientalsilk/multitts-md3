package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.PinyinTable;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * fix150：通用拼音字典加载桥。
 *
 * <p>只读取宿主 APK 已内置的通用拼音字典（不绑定书、不绑定角色），
 * 优先类路径资源，其次当前 APK 压缩包内的 {@code data/dictionary/pinyin/pinyin.txt}。
 * 任何一步失败都降级为空表，不影响原有精确/别名匹配。
 */
public final class HostPinyinBridge {

    static final String PINYIN_ENTRY = "data/dictionary/pinyin/pinyin.txt";

    private static volatile boolean sLoaded;
    private static volatile PinyinTable sTable = PinyinTable.EMPTY;

    private HostPinyinBridge() {
    }

    public static PinyinTable load(Object ctx) {
        if (sLoaded) return sTable;
        synchronized (HostPinyinBridge.class) {
            if (sLoaded) return sTable;
            PinyinTable table = loadFromClasspath();
            if (table == null || table.isEmpty()) {
                table = loadFromApk(ctx);
            }
            if ((table == null || table.isEmpty()) && ctx == null) {
                // 没有上下文时先不锁死缓存，等真正拿到 Context 再尝试从 APK 读取。
                return PinyinTable.EMPTY;
            }
            sTable = table == null ? PinyinTable.EMPTY : table;
            sLoaded = true;
            return sTable;
        }
    }

    /** 仅测试用：重置缓存并注入固定字典。 */
    static void setTableForTest(PinyinTable table) {
        sTable = table == null ? PinyinTable.EMPTY : table;
        sLoaded = true;
    }

    static void resetForTest() {
        sTable = PinyinTable.EMPTY;
        sLoaded = false;
    }

    private static PinyinTable loadFromClasspath() {
        try (InputStream in = HostPinyinBridge.class.getClassLoader()
                .getResourceAsStream(PINYIN_ENTRY)) {
            if (in != null) return PinyinTable.parse(in);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static PinyinTable loadFromApk(Object ctx) {
        if (ctx == null) return null;
        try {
            String path = apkPathOf(ctx);
            if (path == null || path.isEmpty()) return null;
            try (ZipFile zip = new ZipFile(path)) {
                ZipEntry entry = zip.getEntry(PINYIN_ENTRY);
                if (entry == null) return null;
                try (InputStream in = zip.getInputStream(entry)) {
                    return PinyinTable.parse(in);
                }
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String apkPathOf(Object ctx) {
        try {
            Method m = ctx.getClass().getMethod("getPackageCodePath");
            Object path = m.invoke(ctx);
            if (path instanceof String && !((String) path).isEmpty()) return (String) path;
        } catch (Throwable ignored) {
        }
        try {
            Method appInfoMethod = ctx.getClass().getMethod("getApplicationInfo");
            Object appInfo = appInfoMethod.invoke(ctx);
            if (appInfo != null) {
                java.lang.reflect.Field f = appInfo.getClass().getField("sourceDir");
                Object path = f.get(appInfo);
                if (path instanceof String && !((String) path).isEmpty()) return (String) path;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}