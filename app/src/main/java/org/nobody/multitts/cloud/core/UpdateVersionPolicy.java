package org.nobody.multitts.cloud.core;

import java.io.File;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 客户端更新器的纯版本/文件名策略。
 */
public final class UpdateVersionPolicy {

    private static final Pattern TAG_PATTERN =
            Pattern.compile("(?:^|[-_])[vV](\\d+)(?:\\.(\\d+))?$");

    private UpdateVersionPolicy() {
    }

    /** 侧栏和设置页共用同一版本文本，避免两边各自拼接导致显示不一致。 */
    public static String formatVersionDisplay(String patchLabel, String versionName, long versionCode) {
        // 内核版本里带 -md3 之类的发行后缀，显示时去掉，避免和设置页其它地方的写法对不上
        String core = versionName == null ? "" : versionName.replace("-md3", "");
        return patchLabel + " (内核 " + core + "/" + versionCode + ")";
    }

    public static boolean isRemotePatchNewer(String remoteTag, int localPatch) {
        return isRemotePatchNewer(remoteTag, localPatch, 0);
    }

    public static boolean isRemotePatchNewer(String remoteTag, int localMajor, int localMinor) {
        if (remoteTag == null || remoteTag.trim().isEmpty()) return false;
        String clean = remoteTag.trim();
        // 支持 "v75" / "multitts-V75.1" 等整数或小数补丁号；遇到 "MultiTTS-v1.8.4-V1.9" 仅匹配末尾 V1.9
        Matcher m = TAG_PATTERN.matcher(clean);
        if (m.find()) {
            try {
                int remoteMajor = Integer.parseInt(m.group(1));
                int remoteMinor = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
                if (remoteMajor != localMajor) {
                    return remoteMajor > localMajor;
                }
                return remoteMinor > localMinor;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    public static String sanitizeApkFileName(String rawName) {
        if (rawName == null) return "MultiTTS_update.apk";
        String base = new File(rawName.trim()).getName();
        if (base.isEmpty() || !base.toLowerCase(Locale.US).endsWith(".apk")) {
            return "MultiTTS_update.apk";
        }
        String stem = base.substring(0, base.length() - 4).replaceAll("[^A-Za-z0-9._-]", "_");
        if (stem.isEmpty() || stem.startsWith(".")) stem = "MultiTTS_update";
        if (stem.length() > 64) stem = stem.substring(0, 64);
        return stem + ".apk";
    }
}
