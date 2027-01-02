package org.nobody.multitts.cloud.core;

/**
 * 语音包 ZIP 安全解压的纯策略：条目数量/大小上限、非法路径与根目录包含判定。
 */
public final class ZipSafetyPolicy {

    public static final long MAX_TOTAL_BYTES = 512L * 1024L * 1024L;
    public static final long MAX_ENTRY_BYTES = 256L * 1024L * 1024L;
    public static final int MAX_ENTRIES = 50000;
    public static final int BUF_SIZE = 8192;

    private ZipSafetyPolicy() {
    }

    public static String normalizeEntryName(String rawName) {
        return rawName == null ? null : rawName.replace('\\', '/');
    }

    public static boolean isBackupArtifact(String normalizedName) {
        return normalizedName != null && normalizedName.endsWith(".bak.yaml");
    }

    public static boolean isIllegalEntryName(String name) {
        return name != null && (name.indexOf('\0') >= 0 || name.startsWith("/"));
    }

    public static boolean isWithinRoot(String canonicalPath, String rootPath, String rootPrefix) {
        if (canonicalPath == null || rootPath == null || rootPrefix == null) return false;
        return canonicalPath.equals(rootPath) || canonicalPath.startsWith(rootPrefix);
    }

    public static void checkEntryCount(int entryCount) {
        if (entryCount > MAX_ENTRIES) throw new SecurityException("压缩包条目数量超过上限");
    }

    public static void checkDeclaredSize(long declaredBytes, String entryName) {
        if (declaredBytes > MAX_ENTRY_BYTES) {
            throw new SecurityException("压缩包单条目解压大小超过上限: " + entryName);
        }
    }

    public static void checkStreamingBytes(long entryBytes, long totalBytes) {
        if (entryBytes > MAX_ENTRY_BYTES || totalBytes > MAX_TOTAL_BYTES) {
            throw new SecurityException("压缩包解压大小超过上限");
        }
    }
}
