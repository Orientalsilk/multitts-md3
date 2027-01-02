package org.nobody.multitts.cloud.core;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 阅读器包名分类策略（从 ReaderBookDetector 抽离）：
 * 严格排除音乐/视频/社交等非阅读器，识别已知及含 reader/novel/book 语义段的阅读器包名。
 */
public final class ReaderPackageClassifier {

    private ReaderPackageClassifier() {
    }

    private static final Set<String> KNOWN_READER_PACKAGES = new HashSet<>(Arrays.asList(
            "io.legado.app",
            "io.legado.app.release",
            "io.legado.app.beta",
            "com.gedoor.monkeybook",
            "xyz.fycz.myreader",
            "com.tencent.weread",
            "com.dragon.read",
            "com.xs.fm",
            "com.qidian.QDReader",
            "com.qq.reader",
            "com.chaozh.iReaderFree",
            "com.chaozh.iReader",
            "com.flyersoft.moonreader",
            "com.flyersoft.moonreaderp",
            "com.duokan.reader",
            "com.shuqi.controller",
            "com.kmxs.reader",
            "org.geometerplus.zlibrary.ui.android",
            "com.foobnix.pro.pdf.reader"
    ));

    private static final Set<String> EXCLUDED_PACKAGES = new HashSet<>(Arrays.asList(
            "org.nobody.multitts",
            "com.tencent.qqmusic",
            "com.netease.cloudmusic",
            "com.kugou.android",
            "cn.kuwo.player",
            "com.ximalaya.ting.android",
            "com.spotify.music",
            "com.apple.android.music",
            "com.google.android.apps.youtube.music",
            "com.ss.android.ugc.aweme",
            "com.smile.gifmaker",
            "tv.danmaku.bili",
            "com.tencent.qqlive",
            "com.qiyi.video",
            "com.youku.phone",
            "com.google.android.youtube",
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.android.systemui",
            "android"
    ));

    public static boolean isExcludedPackage(String pkg) {
        if (pkg == null || pkg.trim().isEmpty()) return true;
        String p = pkg.trim();
        if (EXCLUDED_PACKAGES.contains(p)) return true;
        return p.startsWith("com.android.") || p.startsWith("com.miui.player")
                || p.startsWith("com.oppo.music") || p.startsWith("com.huawei.music");
    }

    public static boolean isKnownReaderPackage(String pkg) {
        if (pkg == null) return false;
        String p = pkg.trim();
        if (KNOWN_READER_PACKAGES.contains(p)) return true;
        String low = p.toLowerCase(Locale.US);
        if (low.contains("legado") || low.contains("weread") || low.contains("moonreader")
                || low.contains("qidian") || low.contains("ireader")
                || low.contains("shuqi") || low.contains("duokan") || low.contains("fanqie")
                || low.contains("readera") || low.contains("alreader")) {
            return true;
        }
        for (String seg : low.split("\\.")) {
            if ("reader".equals(seg) || "readers".equals(seg) || "novel".equals(seg)
                    || "novels".equals(seg) || "book".equals(seg) || "books".equals(seg)
                    || "ebook".equals(seg) || "ebooks".equals(seg)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isMoonReaderPackage(String pkg) {
        if (pkg == null) return false;
        String low = pkg.trim().toLowerCase();
        return "com.flyersoft.moonreader".equals(low)
                || "com.flyersoft.moonreaderp".equals(low)
                || low.contains("moonreader");
    }
}
