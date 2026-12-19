package org.nobody.multitts.cloud;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

/**
 * 声音池三方一致性安全诊断器（只告警、不自动覆盖）：
 * 对比 (1) 宿主内存 O6.j.f (2) SQLite VoiceItem 表 (3) voice_pool.yaml 文件大小/存在性。
 * 刻意不做「以内存为准自动覆盖持久化文件」，防止冷启动竞态误清空用户声音池。
 */
public final class VoicePoolConsistencyChecker {

    private static volatile String sLastSummary = "未校验";
    private static volatile long sLastCheckMs = 0L;

    private VoicePoolConsistencyChecker() {}

    public static String getLastSummary() {
        return sLastSummary;
    }

    public static void checkAsync(final Context ctx) {
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        if (now - sLastCheckMs < 60_000L) return;
        sLastCheckMs = now;
        final Context appCtx = ctx.getApplicationContext();
        SynthesisLimiter.runBackground(() -> {
            try {
                int memCount = -1;
                try {
                    Class<?> oj = Class.forName("O6.j");
                    Field f = oj.getDeclaredField("f");
                    f.setAccessible(true);
                    Object mapObj = f.get(null);
                    if (mapObj instanceof Map) {
                        int sum = 0;
                        for (Object v : ((Map<?, ?>) mapObj).values()) {
                            if (v instanceof List) sum += ((List<?>) v).size();
                        }
                        memCount = sum;
                    }
                } catch (Throwable ignored) {}

                int dbCount = -1;
                try {
                    String[] dbs = appCtx.databaseList();
                    if (dbs != null) {
                        for (String dbName : dbs) {
                            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal") || dbName.contains("sliding_speaker")) continue;
                            File f = appCtx.getDatabasePath(dbName);
                            if (f == null || !f.exists()) continue;
                            SQLiteDatabase db = null;
                            Cursor c = null;
                            try {
                                db = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
                                c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'", null);
                                while (c.moveToNext()) {
                                    String tbl = c.getString(0);
                                    if (tbl == null) continue;
                                    boolean hasGroup = false, hasName = false, hasValue = false, hasActivate = false;
                                    Cursor pc = null;
                                    try {
                                        pc = db.rawQuery("PRAGMA table_info(`" + tbl.replace("`", "``") + "`)", null);
                                        while (pc.moveToNext()) {
                                            String col = pc.getString(1);
                                            if ("group".equalsIgnoreCase(col)) hasGroup = true;
                                            else if ("name".equalsIgnoreCase(col)) hasName = true;
                                            else if ("value".equalsIgnoreCase(col)) hasValue = true;
                                            else if ("activate".equalsIgnoreCase(col)) hasActivate = true;
                                        }
                                    } catch (Throwable ignored) {} finally {
                                        if (pc != null) pc.close();
                                    }
                                    if (!(hasGroup && hasName && hasValue && hasActivate)) continue;
                                    Cursor cc = null;
                                    try {
                                        cc = db.rawQuery("SELECT COUNT(*) FROM `" + tbl.replace("`", "``") + "`", null);
                                        if (cc.moveToFirst()) {
                                            int n = cc.getInt(0);
                                            if (n > dbCount) dbCount = n;
                                        }
                                    } catch (Throwable ignored) {} finally {
                                        if (cc != null) cc.close();
                                    }
                                }
                            } catch (Throwable ignored) {} finally {
                                if (c != null) c.close();
                                if (db != null) db.close();
                            }
                        }
                    }
                } catch (Throwable ignored) {}

                File filesDir = appCtx.getFilesDir();
                File yaml = filesDir != null ? new File(filesDir, "voice_pool.yaml") : null;
                boolean yamlExists = yaml != null && yaml.exists() && yaml.length() > 0L;

                String summary = "声音池校验: 内存=" + memCount + " / DB=" + dbCount
                        + " / yaml=" + (yamlExists ? (yaml.length() + "B") : "缺失");
                if (memCount == 0 && dbCount > 0) {
                    summary += " (警告: 内存为空而DB有数据，已跳过自动覆盖保护)";
                    TtsDiagnostics.recordRuntimeWarning("VoicePoolCheck", summary);
                } else if (memCount > 0 && dbCount >= 0 && Math.abs(memCount - dbCount) > 5) {
                    summary += " (提示: 内存与DB数量存在差异，请按需在声音池页面核对)";
                    TtsDiagnostics.recordRuntimeWarning("VoicePoolCheck", summary);
                }
                sLastSummary = summary;
            } catch (Throwable ignored) {}
        });
    }
}
