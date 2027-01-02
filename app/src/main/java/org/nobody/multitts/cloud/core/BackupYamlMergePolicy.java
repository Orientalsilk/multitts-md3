package org.nobody.multitts.cloud.core;

/**
 * 备份导出/恢复中的 YAML 标量与启用标记合并策略（纯 Java）。
 * 从 CloudBackupManager 迁出，避免备份格式规则散落在 Android 管理器中。
 */
public final class BackupYamlMergePolicy {

    private BackupYamlMergePolicy() {
    }

    /** 合并重复音色记录时保留启用状态（任一条为 "1" 即保持启用）。 */
    public static String mergeActivateFlag(String existingAct, String incomingAct) {
        return ("1".equals(existingAct) || "1".equals(incomingAct)) ? "1" : "0";
    }

    /** 需要时用单引号包裹 YAML 键/值；内部单引号双写。 */
    public static String quoteYamlKeyOrVal(String s) {
        if (s == null) return "''";
        if (s.isEmpty() || s.contains(":") || s.contains("#") || s.contains("'") || s.contains("\"")
                || s.startsWith(" ") || s.endsWith(" ")) {
            return "'" + s.replace("'", "''") + "'";
        }
        return s;
    }

    /** 去掉成对单/双引号并 trim；不成对或过短原样返回（null 返回空串）。 */
    public static String stripYamlQuotes(String s) {
        if (s == null || s.length() < 2) return s == null ? "" : s;
        if ((s.startsWith("'") && s.endsWith("'")) || (s.startsWith("\"") && s.endsWith("\""))) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }
}
