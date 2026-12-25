package org.nobody.multitts.cloud;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.text.TextUtils;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * fix163：宿主内存声音池与 VoiceItem 数据库不一致时，从数据库自动补回缺失条目。
 *
 * <p>真机多次出现：重启/覆盖安装后 O6.j.f 只加载到默认 6 条，而 VoiceItem 表里
 * 仍有 200+ 条已勾选音色，导致用户必须每次手动点“一键归入声音池”。这里只在
 * 「内存非空但明显少于数据库」时按 group+value 补齐缺失项，绝不覆盖或删除现有项，
 * 也绝不在内存为 0 时自动回填（那种情况可能是用户主动清空）。</p>
 */
final class HostPoolRecovery {

    private static final AtomicBoolean sDone = new AtomicBoolean(false);

    private HostPoolRecovery() {}

    /**
     * 进程内串行尝试；宿主内存尚未加载（mem=0）时返回 -1 且不锁定，等下一次调用重试。
     * fix164：以前在 mem=0 时也锁死 sTried，导致启动早期调用一次后永不恢复。
     */
    static int recoverOnce(Context ctx) {
        if (ctx == null || sDone.get()) return 0;
        synchronized (HostPoolRecovery.class) {
            if (sDone.get()) return 0;
            int r = 0;
            try { r = recover(ctx); } catch (Throwable ignored) { r = 0; }
            if (r >= 0) sDone.set(true);
            return r;
        }
    }

    static int recover(Context ctx) {
        if (ctx == null) return 0;
        try {
            List<String[]> rows = readHostDbRows(ctx);
            if (rows == null || rows.isEmpty()) return 0;
            Class<?> o6j = Class.forName("O6.j");
            Class<?> viCls = Class.forName("org.nobody.multitts.tts.role.VoiceItem");
            synchronized (o6j) {
                Object mapObj = o6j.getField("f").get(null);
                if (!(mapObj instanceof Map)) return 0;
                @SuppressWarnings("unchecked")
                Map<String, List<Object>> map = (Map<String, List<Object>>) mapObj;
                Map<String, Boolean> existing = new HashMap<>();
                int memCount = 0;
                Field valField = viCls.getField("value");
                Field grpField = viCls.getField("group");
                for (Map.Entry<String, List<Object>> en : map.entrySet()) {
                    if (en.getValue() == null) continue;
                    for (Object item : en.getValue()) {
                        if (item == null) continue;
                        Object v = valField.get(item);
                        if (!(v instanceof String)) continue;
                        memCount++;
                        Object g = grpField.get(item);
                        String gs = g instanceof String && !((String) g).trim().isEmpty()
                                ? ((String) g).trim() : (en.getKey() == null ? "" : en.getKey().trim());
                        existing.put(gs + "\u0000" + ((String) v).trim(), Boolean.TRUE);
                    }
                }
                // 宿主内存尚未加载/被用户清空：不锁定恢复状态，留给后续启动钩子重试；内存正常则无需处理。
                if (memCount == 0) return -1;
                if (rows.size() <= memCount + 5) return 0;
                List<String[]> missing = planMissing(rows, existing);
                if (missing.isEmpty()) return 0;

                Constructor<?> ctor = viCls.getConstructor(String.class, String.class, String.class);
                Field actField = viCls.getField("activate");
                Method fillId = viCls.getMethod("fillId");
                int added = 0;
                for (String[] r : missing) {
                    String grp = r[0] == null ? "" : r[0].trim();
                    String name = r[1] == null ? "" : r[1];
                    String val = r[2] == null ? "" : r[2].trim();
                    boolean act = "1".equals(r[3]);
                    if (val.isEmpty()) continue;
                    List<Object> list = map.get(grp);
                    if (list == null) {
                        list = new ArrayList<>();
                        map.put(grp, list);
                    }
                    Object item = ctor.newInstance(grp, name, val);
                    actField.setBoolean(item, act);
                    try { fillId.invoke(item); } catch (Throwable ignored) {}
                    list.add(item);
                    existing.put(grp + "\u0000" + val, Boolean.TRUE);
                    added++;
                }
                if (added > 0) {
                    try { o6j.getMethod("c").invoke(null); } catch (Throwable ignored) {}
                    try { o6j.getMethod("m").invoke(null); } catch (Throwable ignored) {}
                    TtsDiagnostics.recordRuntimeWarning("HostPoolRecovery",
                            "restored=" + added + " memBefore=" + memCount + " db=" + rows.size());
                }
                return added;
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 纯规划：DB 行 [group,name,value,activate] 中哪些 group+value 在内存里不存在。 */
    static List<String[]> planMissing(List<String[]> rows, Map<String, Boolean> existing) {
        List<String[]> out = new ArrayList<>();
        if (rows == null || existing == null) return out;
        for (String[] r : rows) {
            if (r == null || r.length < 3 || r[2] == null || r[2].trim().isEmpty()) continue;
            String grp = r[0] == null ? "" : r[0].trim();
            String val = r[2].trim();
            if (!existing.containsKey(grp + "\u0000" + val)) {
                out.add(new String[]{grp, r[1] == null ? "" : r[1], val, r.length > 3 && r[3] != null ? r[3] : "1"});
            }
        }
        return out;
    }

    private static List<String[]> readHostDbRows(Context ctx) {
        List<String[]> rows = new ArrayList<>();
        String[] dbNames = ctx.databaseList();
        if (dbNames == null) return rows;
        for (String dbName : dbNames) {
            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm")
                    || dbName.endsWith("-journal") || dbName.contains("sliding_speaker")) continue;
            File dbFile = ctx.getDatabasePath(dbName);
            if (dbFile == null || !dbFile.exists()) continue;
            SQLiteDatabase db = null;
            Cursor c = null;
            try {
                db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
                c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'", null);
                while (c.moveToNext()) {
                    String tbl = c.getString(0);
                    if (TextUtils.isEmpty(tbl)) continue;
                    if (!hasVoiceItemCols(db, tbl)) continue;
                    String qt = "`" + tbl.replace("`", "``") + "`";
                    try (Cursor rc = db.rawQuery("SELECT `group`,`name`,`value`,`activate` FROM " + qt, null)) {
                        while (rc.moveToNext()) {
                            String g = rc.getString(0);
                            String n = rc.getString(1);
                            String v = rc.getString(2);
                            String a = rc.getString(3);
                            if (TextUtils.isEmpty(v)) continue;
                            rows.add(new String[]{g == null ? "" : g, n == null ? "" : n, v, a == null ? "1" : a});
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) try { c.close(); } catch (Throwable ignored) {}
                if (db != null) try { db.close(); } catch (Throwable ignored) {}
            }
        }
        return rows;
    }

    private static boolean hasVoiceItemCols(SQLiteDatabase db, String tbl) {
        boolean id = false, group = false, name = false, value = false, activate = false;
        try (Cursor pc = db.rawQuery("PRAGMA table_info(`" + tbl.replace("`", "``") + "`)", null)) {
            while (pc.moveToNext()) {
                String col = pc.getString(1);
                if ("id".equalsIgnoreCase(col)) id = true;
                else if ("group".equalsIgnoreCase(col)) group = true;
                else if ("name".equalsIgnoreCase(col)) name = true;
                else if ("value".equalsIgnoreCase(col)) value = true;
                else if ("activate".equalsIgnoreCase(col)) activate = true;
            }
        } catch (Throwable ignored) {
            return false;
        }
        return id && group && name && value && activate;
    }
}
