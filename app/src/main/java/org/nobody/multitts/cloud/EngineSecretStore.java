package org.nobody.multitts.cloud;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONObject;

import java.io.File;

/**
 * 云引擎密钥加密仓：Engine.param 只保留非敏感配置，apiKey / secretKey 统一放入
 * CloudPrefs 加密的 JSON 仓，避免明文落在宿主 engine 表和系统备份里。
 */
public final class EngineSecretStore {

    private static final String VAULT_KEY = "engine_secret_vault_v1";
    private static final Object LOCK = new Object();

    public static final class Secret {
        public final String apiKey;
        public final String secretKey;

        public Secret(String apiKey, String secretKey) {
            this.apiKey = apiKey == null ? "" : apiKey;
            this.secretKey = secretKey == null ? "" : secretKey;
        }
    }

    private EngineSecretStore() {
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null && ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (app == null) return null;
        return app.getSharedPreferences(CloudPrefs.PREFS_CORE, Context.MODE_PRIVATE);
    }

    private static JSONObject readVault(SharedPreferences sp) {
        try {
            String raw = CloudPrefs.getSecret(sp, VAULT_KEY, "");
            if (raw == null || raw.trim().isEmpty()) return new JSONObject();
            return new JSONObject(raw);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    public static Secret load(Context ctx, String code) {
        if (ctx == null || code == null || code.trim().isEmpty()) return new Secret("", "");
        synchronized (LOCK) {
            try {
                SharedPreferences sp = prefs(ctx);
                if (sp == null) return new Secret("", "");
                JSONObject o = readVault(sp).optJSONObject(code);
                if (o == null) return new Secret("", "");
                return new Secret(o.optString("apiKey", ""), o.optString("secretKey", ""));
            } catch (Throwable ignored) {
                return new Secret("", "");
            }
        }
    }

    /**
     * 写入加密仓并同步落盘。返回 true 表示密钥已确认持久化（或已存在等价值），
     * 调用方只有在返回 true 时才允许删除对应的明文副本，避免永久丢密钥。
     */
    public static boolean save(Context ctx, String code, String apiKey, String secretKey) {
        if (ctx == null || code == null || code.trim().isEmpty()) return false;
        synchronized (LOCK) {
            try {
                SharedPreferences sp = prefs(ctx);
                if (sp == null) return false;
                JSONObject vault = readVault(sp);
                String ak = apiKey == null ? "" : apiKey;
                String sk = secretKey == null ? "" : secretKey;
                JSONObject old = vault.optJSONObject(code);
                if (old != null
                        && ak.equals(old.optString("apiKey", ""))
                        && sk.equals(old.optString("secretKey", ""))) {
                    // 等价值也必须确认仓本身是真加密落盘；若是历史明文/obf:v1 混淆，继续走下面的重写流程。
                    return CloudPrefs.isEncryptedV1(sp.getString(VAULT_KEY, ""));
                }
                JSONObject entry = new JSONObject();
                entry.put("apiKey", ak);
                entry.put("secretKey", sk);
                vault.put(code, entry);
                return CloudPrefs.putSecretSync(sp, VAULT_KEY, vault.toString());
            } catch (Throwable t) {
                try {
                    TtsDiagnostics.recordRuntimeWarning("EngineSecretStore.save",
                            t.getClass().getSimpleName() + ": " + t.getMessage());
                } catch (Throwable ignored) {
                }
                return false;
            }
        }
    }

    /**
     * 扫描宿主 SQLite engine 表，把旧版本留在 Engine.param 的明文 apiKey / secretKey
     * 迁移到加密仓并从 param 中移除。返回迁移的行数。
     */
    public static int migrateLegacyFromDatabases(Context ctx) {
        if (ctx == null) return 0;
        int migrated = 0;
        String[] dbs = null;
        try {
            dbs = ctx.databaseList();
        } catch (Throwable ignored) {
        }
        if (dbs == null) return 0;
        for (String dbName : dbs) {
            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) {
                continue;
            }
            File f = ctx.getDatabasePath(dbName);
            if (f == null || !f.isFile() || f.length() == 0) continue;
            SQLiteDatabase db = null;
            try {
                db = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
                String table = findEngineTable(db);
                if (table == null) continue;
                String qt = "`" + table.replace("`", "``") + "`";
                java.util.ArrayList<String[]> pending = new java.util.ArrayList<>();
                try (Cursor c = db.rawQuery("SELECT `code`, `param` FROM " + qt, null)) {
                    while (c.moveToNext()) {
                        String code = c.getString(0);
                        String param = c.getString(1);
                        if (code == null || code.trim().isEmpty() || param == null || param.trim().isEmpty()) continue;
                        try {
                            JSONObject obj = new JSONObject(param);
                            String ak = obj.optString("apiKey", "");
                            String sk = obj.optString("secretKey", "");
                            if (ak.isEmpty() && sk.isEmpty()) continue;
                            obj.put("apiKey", "");
                            obj.put("secretKey", "");
                            pending.add(new String[]{code, obj.toString(), ak, sk});
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (pending.isEmpty()) continue;
                db.beginTransaction();
                try {
                    for (String[] row : pending) {
                        // 只有加密仓确认落盘成功，才允许清除该行的明文，避免永久丢密钥。
                        if (!EngineSecretStore.save(ctx, row[0], row[2], row[3])) {
                            continue;
                        }
                        ContentValues cv = new ContentValues();
                        cv.put("param", row[1]);
                        int n = db.update(qt, cv, "`code`=?", new String[]{row[0]});
                        if (n > 0) migrated++;
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } catch (Throwable ignored) {
            } finally {
                if (db != null) {
                    try { db.close(); } catch (Throwable ignored) {}
                }
            }
        }
        if (migrated > 0) {
            try {
                TtsDiagnostics.record("安全迁移", "", "引擎密钥", "EngineSecretStore",
                        0L, true, "已从明文 Engine.param 迁移 " + migrated + " 个引擎到加密仓");
            } catch (Throwable ignored) {
            }
        }
        return migrated;
    }

    private static String findEngineTable(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'",
                null)) {
            while (c.moveToNext()) {
                String tbl = c.getString(0);
                if (tbl == null) continue;
                boolean hasCode = false, hasParam = false;
                try (Cursor pc = db.rawQuery("PRAGMA table_info(`" + tbl.replace("`", "``") + "`)", null)) {
                    while (pc.moveToNext()) {
                        String col = pc.getString(1);
                        if ("code".equalsIgnoreCase(col)) hasCode = true;
                        else if ("param".equalsIgnoreCase(col)) hasParam = true;
                    }
                } catch (Throwable ignored) {
                }
                if (hasCode && hasParam) return tbl;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}