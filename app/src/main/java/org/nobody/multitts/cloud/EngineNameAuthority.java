package org.nobody.multitts.cloud;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * fix39：引擎名权威表 + 引擎表脏行自检。
 *
 * <p><b>为什么需要这个类</b>：声音池顶栏的引擎 chip 文本来自 {@code K6.d.c()}，而它读的是
 * <b>Room 数据库的 engine 表</b>（`engineDao().d()`，每次调用还顺手 close 一次库），
 * 不是直接读 {@code config.yaml}。yaml 只在「重载数据」时被解析、逐条 upsert 进表，
 * <b>从不删除表里多出来的行</b>。于是历史遗留/别名 code 的行会一直留在表里：
 * 你在 VSCode 里搜不到「微软语音」「Edge接口」（yaml 里确实没有），但顶栏能显示出来，
 * 因为它们只存在于数据库的 name 列。这就是"一会儿 MS、一会儿 微软语音，重载一下又好"的机制。</p>
 *
 * <p><b>本类做什么</b>：</p>
 * <ol>
 *   <li>从 {@code config.yaml} / {@code config.yml} / {@code engines.yaml} 的 engines 段读出
 *       {@code code -> name} 权威表；</li>
 *   <li>从数据库 engine 表读出 {@code code -> name} 实际表；</li>
 *   <li>对比出：幽灵行（库里在、yaml 没有）、未导入行（yaml 有、库里没有）、改名冲突；</li>
 *   <li>把改名冲突按 yaml 权威名回写数据库（幽灵行只报告、不删，交给顶栏"空引擎过滤"处理）。</li>
 * </ol>
 *
 * <p>全部动作都在后台线程，单次节流 30s，失败静默 —— 绝不阻塞主线程，也绝不动 voice 目录。</p>
 */
public final class EngineNameAuthority {

    private static final String TAG = "EngineNameAuthority";
    private static final String[] ENGINE_YAML = {"config.yaml", "config.yml", "engines.yaml"};
    private static final long THROTTLE_MS = 30_000L;

    private static volatile Map<String, String> sAuthority = null;
    private static volatile long sAuthorityAt = 0L;
    private static volatile long sLastRunAt = 0L;
    private static volatile String sLastReport = "未校验";

    private EngineNameAuthority() {
    }

    // ------------------------------------------------------------ yaml 侧

    /** 读 filesDir 下所有 yaml 的 engines 段，返回 code -> name（config.yaml 优先）。 */
    public static Map<String, String> yamlEngineNames(File filesDir) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (filesDir == null) {
            return out;
        }
        for (int i = ENGINE_YAML.length - 1; i >= 0; i--) {
            // 倒序：先读 engines.yaml，再由 config.yaml / config.yml 覆盖同名 code
            // fix50：宿主真实位置是 files/voice/（用户截图确认），files 根只是旧路径，两个都认
            File f = new File(new File(filesDir, VoiceYaml.DIR_NAME), ENGINE_YAML[i]);
            if (!f.isFile()) f = new File(filesDir, ENGINE_YAML[i]);
            if (!f.isFile()) {
                continue;
            }
            String text = read(f);
            if (text == null) {
                continue;
            }
            Map<String, String> part = parseEngineSection(text);
            out.putAll(part);
        }
        sAuthority = out;
        sAuthorityAt = System.currentTimeMillis();
        return out;
    }

    /**
     * 纯函数：从 yaml 文本里解析 engines 段（只在第一个 {@code engines:} 到下一个顶层键之间）。
     * <p>不引入任何 yaml 库：宿主写出来的这一段的形状是固定的
     * （{@code engines:} 下面一串 {@code - code: xxx} / {@code name: yyy}），
     * 手写扫描比反射 snakeyaml 更稳，也能在 JVM 单测里直接跑。</p>
     */
    public static LinkedHashMap<String, String> parseEngineSection(String text) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        boolean inSection = false;
        String curCode = null;
        String curName = null;
        String[] lines = text.split("\n", -1);
        for (String raw : lines) {
            String line = stripCr(raw);
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (!inSection) {
                if (trimmed.equals("engines:") || trimmed.startsWith("engines: ")) {
                    inSection = true;
                }
                continue;
            }
            // 段结束：出现了新的顶层键（无缩进、非列表项），或进入 Speaker 列表
            boolean topLevel = line.length() > 0 && !Character.isWhitespace(line.charAt(0)) && !line.startsWith("-");
            if (topLevel && !trimmed.startsWith("-")) {
                flush(out, curCode, curName);
                curCode = null;
                curName = null;
                break;
            }
            if (trimmed.startsWith("- !") || trimmed.contains("tts.speaker.Speaker")) {
                flush(out, curCode, curName);
                curCode = null;
                curName = null;
                break;
            }
            String body = trimmed;
            if (body.startsWith("- ")) {
                // 新的列表项：先把上一条收口
                flush(out, curCode, curName);
                curCode = null;
                curName = null;
                body = body.substring(2).trim();
            }
            int colon = body.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = body.substring(0, colon).trim();
            String val = cleanScalar(body.substring(colon + 1));
            if ("code".equals(key)) {
                curCode = val;
            } else if ("name".equals(key)) {
                curName = val;
            }
        }
        flush(out, curCode, curName);
        return out;
    }

    private static void flush(Map<String, String> out, String code, String name) {
        if (code == null || code.isEmpty()) {
            return;
        }
        if (name == null || name.isEmpty()) {
            return;
        }
        out.put(code, name);
    }

    private static String cleanScalar(String v) {
        if (v == null) {
            return "";
        }
        String s = v.trim();
        if (s.isEmpty() || "null".equals(s) || "~".equals(s)) {
            return "";
        }
        if (s.length() >= 2) {
            char c0 = s.charAt(0);
            char c1 = s.charAt(s.length() - 1);
            if ((c0 == '\'' && c1 == '\'') || (c0 == '"' && c1 == '"')) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        if ("null".equals(s) || "~".equals(s)) {
            return "";
        }
        return s;
    }

    private static String stripCr(String s) {
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }

    private static String read(File f) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            StringBuilder sb = new StringBuilder((int) Math.min(1 << 20, Math.max(1024, f.length() + 16)));
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) {
                sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * fix40：把 files/ 下**所有** *.yaml / *.yml 的 engines 段都扫出来（含 .bak / .mtbak），
     * 只用于诊断——回答"这 8 个引擎和它们的老名字到底是从哪个文件读出来的"。
     * 权威表仍然只认 config.yaml / config.yml / engines.yaml。
     */
    public static LinkedHashMap<String, LinkedHashMap<String, String>> scanAllYaml(File dir) {
        LinkedHashMap<String, LinkedHashMap<String, String>> out = new LinkedHashMap<>();
        if (dir == null || !dir.isDirectory()) {
            return out;
        }
        scanYamlIn(dir, "", out);
        // 顺带扫一遍 files/voice/ —— 确认 yaml 到底在不在 voice 目录里
        scanYamlIn(new File(dir, "voice"), "voice/", out);
        return out;
    }

    private static void scanYamlIn(File dir, String prefix,
                                   LinkedHashMap<String, LinkedHashMap<String, String>> out) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            return;
        }
        java.util.Arrays.sort(kids, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File f : kids) {
            if (f == null || !f.isFile()) {
                continue;
            }
            String n = f.getName().toLowerCase(Locale.US);
            if (!(n.endsWith(".yaml") || n.endsWith(".yml"))) {
                continue;
            }
            if (f.length() > 8L * 1024L * 1024L) {
                continue;
            }
            String text = read(f);
            if (text == null || text.indexOf("engines:") < 0) {
                continue;
            }
            LinkedHashMap<String, String> part = parseEngineSection(text);
            if (!part.isEmpty()) {
                out.put(prefix + f.getName(), part);
            }
        }
    }

    /** 纯函数：把 scanAllYaml 的结果压成一行行「文件: N 个 [code=name, …]」。 */
    public static String scanSummary(Map<String, ? extends Map<String, String>> scan) {
        if (scan == null || scan.isEmpty()) {
            return "files/ 下没扫到任何带 engines 段的 yaml";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, ? extends Map<String, String>> e : scan.entrySet()) {
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            Map<String, String> m = e.getValue();
            List<String> pairs = new ArrayList<>();
            for (Map.Entry<String, String> en : m.entrySet()) {
                pairs.add(en.getKey() + "=" + en.getValue());
            }
            sb.append(e.getKey()).append(": ").append(m.size()).append(" 个").append(limit(pairs, 14));
        }
        return sb.toString();
    }

    /** 纯函数：数据库 engine 表全量（诊断用，最多列 40 行）。 */
    public static String dbSummary(Map<String, String> db) {
        if (db == null || db.isEmpty()) {
            return "数据库里没读到 engine 表";
        }
        List<String> pairs = new ArrayList<>();
        for (Map.Entry<String, String> e : db.entrySet()) {
            pairs.add(e.getKey() + "=" + (e.getValue() == null ? "" : e.getValue()));
        }
        return db.size() + " 行" + limit(pairs, 40);
    }

    /** 已加载的权威表（可能为 null：还没跑过核对）。给 UI 线程用，绝不触发读盘。 */
    public static Map<String, String> cachedNames() {
        return sAuthority;
    }

    /** 顶栏显示用：code 的权威名；yaml 未命中时原样返回 fallback。 */
    public static String authorityName(String code, String fallback) {
        Map<String, String> m = sAuthority;
        if (m == null && System.currentTimeMillis() - sAuthorityAt > THROTTLE_MS) {
            Context ctx = ReloadSafety.appContext();
            if (ctx != null) {
                try {
                    m = yamlEngineNames(ctx.getFilesDir());
                } catch (Throwable ignored) {
                }
            }
        }
        if (m == null || code == null) {
            return fallback;
        }
        String n = m.get(code);
        return (n == null || n.isEmpty()) ? fallback : n;
    }

    // ------------------------------------------------------------- 库侧

    /** 读数据库 engine 表，返回 code -> name（表找不到返回空表）。 */
    public static LinkedHashMap<String, String> dbEngines(Context ctx) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (ctx == null) {
            return out;
        }
        String[] dbs = null;
        try {
            dbs = ctx.databaseList();
        } catch (Throwable ignored) {
        }
        if (dbs == null) {
            return out;
        }
        for (String dbName : dbs) {
            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) {
                continue;
            }
            File f = ctx.getDatabasePath(dbName);
            if (f == null || !f.isFile() || f.length() == 0) {
                continue;
            }
            SQLiteDatabase db = null;
            try {
                db = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
                String table = findEngineTable(db);
                if (table == null) {
                    continue;
                }
                readEngineTable(db, table, out);
                if (!out.isEmpty()) {
                    return out;
                }
            } catch (Throwable ignored) {
            } finally {
                if (db != null) {
                    try {
                        db.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return out;
    }

    private static void readEngineTable(SQLiteDatabase db, String table, Map<String, String> out) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT `code`, `name` FROM `" + table + "`", null);
            while (c.moveToNext()) {
                String code = c.isNull(0) ? null : c.getString(0);
                String name = c.isNull(1) ? null : c.getString(1);
                if (code == null || code.isEmpty()) {
                    continue;
                }
                out.put(code, name == null ? "" : name);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 找引擎表：优先名字里带 engine 的、含 code+name 列的表。 */
    static String findEngineTable(SQLiteDatabase db) {
        List<String> tables = new ArrayList<>();
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'"
                    + " AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'", null);
            while (c.moveToNext()) {
                String t = c.getString(0);
                if (t != null && !t.isEmpty()) {
                    tables.add(t);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
        String fallback = null;
        for (String t : tables) {
            if (!hasColumns(db, t, "code", "name")) {
                continue;
            }
            String low = t.toLowerCase(Locale.US);
            if (low.contains("engine")) {
                return t;
            }
            if (fallback == null && (hasColumns(db, t, "url") || hasColumns(db, t, "type"))) {
                fallback = t;
            }
        }
        return fallback;
    }

    private static boolean hasColumns(SQLiteDatabase db, String table, String... cols) {
        List<String> have = new ArrayList<>();
        Cursor c = null;
        try {
            c = db.rawQuery("PRAGMA table_info(`" + table + "`)", null);
            while (c.moveToNext()) {
                String name = c.getString(1);
                if (name != null) {
                    have.add(name.toLowerCase(Locale.US));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
        for (String want : cols) {
            if (!have.contains(want.toLowerCase(Locale.US))) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------ 对比/修

    /** 纯函数：返回"需要按 yaml 权威名改写的行"，每项 {code, 库里名字, yaml 名字}。 */
    public static List<String[]> planRepairs(Map<String, String> db, Map<String, String> yaml) {
        List<String[]> out = new ArrayList<>();
        if (db == null || yaml == null) {
            return out;
        }
        for (Map.Entry<String, String> e : db.entrySet()) {
            String code = e.getKey();
            String dbName = e.getValue() == null ? "" : e.getValue();
            String yamlName = yaml.get(code);
            if (yamlName == null || yamlName.isEmpty()) {
                continue;
            }
            if (!yamlName.equals(dbName)) {
                out.add(new String[]{code, dbName, yamlName});
            }
        }
        return out;
    }

    /** 纯函数：差异报告（写诊断日志 / 给自检卡片看）。 */
    public static String diffReport(Map<String, String> db, Map<String, String> yaml) {
        if (db == null || yaml == null) {
            return "引擎表·yaml 对比：数据不全";
        }
        List<String> ghosts = new ArrayList<>();
        for (Map.Entry<String, String> e : db.entrySet()) {
            if (!yaml.containsKey(e.getKey())) {
                ghosts.add(e.getKey() + "=" + (e.getValue() == null ? "" : e.getValue()));
            }
        }
        List<String> missing = new ArrayList<>();
        for (String code : yaml.keySet()) {
            if (!db.containsKey(code)) {
                missing.add(code);
            }
        }
        List<String[]> repairs = planRepairs(db, yaml);
        StringBuilder sb = new StringBuilder(160);
        sb.append("引擎表 ").append(db.size()).append(" 行 · yaml ").append(yaml.size()).append(" 个");
        sb.append(" · 幽灵行 ").append(ghosts.size());
        if (!ghosts.isEmpty()) {
            sb.append(limit(ghosts, 6));
        }
        sb.append(" · 未导入 ").append(missing.size());
        if (!missing.isEmpty()) {
            sb.append(limit(missing, 6));
        }
        sb.append(" · 改名冲突 ").append(repairs.size());
        if (!repairs.isEmpty()) {
            List<String> pairs = new ArrayList<>();
            for (String[] r : repairs) {
                pairs.add(r[0] + ":" + r[1] + "->" + r[2]);
            }
            sb.append(limit(pairs, 6));
        }
        return sb.toString();
    }

    private static String limit(List<String> list, int max) {
        StringBuilder sb = new StringBuilder(" [");
        int n = Math.min(max, list.size());
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(list.get(i));
        }
        if (list.size() > max) {
            sb.append(", …");
        }
        sb.append("]");
        return sb.toString();
    }

    /** 按 yaml 权威名回写数据库，返回改动行数。 */
    public static int repairNames(Context ctx, Map<String, String> yaml) {
        if (ctx == null || yaml == null || yaml.isEmpty()) {
            return 0;
        }
        int changed = 0;
        String[] dbs = null;
        try {
            dbs = ctx.databaseList();
        } catch (Throwable ignored) {
        }
        if (dbs == null) {
            return 0;
        }
        for (String dbName : dbs) {
            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) {
                continue;
            }
            File f = ctx.getDatabasePath(dbName);
            if (f == null || !f.isFile() || f.length() == 0) {
                continue;
            }
            SQLiteDatabase db = null;
            try {
                db = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
                String table = findEngineTable(db);
                if (table == null) {
                    continue;
                }
                LinkedHashMap<String, String> current = new LinkedHashMap<>();
                readEngineTable(db, table, current);
                for (String[] plan : planRepairs(current, yaml)) {
                    ContentValues cv = new ContentValues();
                    cv.put("name", plan[2]);
                    int n = db.update(table, cv, "code=?", new String[]{plan[0]});
                    if (n > 0) {
                        changed += n;
                        safeLog("rename " + plan[0] + ": " + plan[1] + " -> " + plan[2]);
                    }
                }
                if (changed > 0) {
                    // 改完立刻让宿主放弃内存缓存，否则顶栏还拿着旧名字
                    HostBridge.reloadHostCaches();
                    HostBridge.reloadSpeakerMap();
                }
                return changed;
            } catch (Throwable t) {
                safeLog("repairNames: " + t);
            } finally {
                if (db != null) {
                    try {
                        db.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return changed;
    }

    // ------------------------------------------------------------- 入口

    public static String getLastReport() {
        return sLastReport;
    }

    /**
     * 后台核对一次：yaml 权威名 vs 数据库 engine 表；有改名冲突就直接回写。
     * 节流 30s，重载数据后 / 冷启动各调一次足够。
     */
    public static void checkAndRepairAsync() {
        long now = System.currentTimeMillis();
        if (now - sLastRunAt < THROTTLE_MS) {
            return;
        }
        sLastRunAt = now;
        final Context ctx = ReloadSafety.appContext();
        if (ctx == null) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Map<String, String> yaml = yamlEngineNames(ctx.getFilesDir());
                    Map<String, String> db = dbEngines(ctx);
                    String report = diffReport(db, yaml);
                    sLastReport = report;
                    int fixed = repairNames(ctx, yaml);
                    try {
                        int migratedSecrets = EngineSecretStore.migrateLegacyFromDatabases(ctx);
                        if (migratedSecrets > 0) safeLog("EngineSecretStore migrated " + migratedSecrets + " legacy engine secrets");
                    } catch (Throwable ignored) {
                    }
                    String finalReport = fixed > 0 ? report + " · 已按 yaml 改回 " + fixed + " 行" : report;
                    sLastReport = finalReport;
                    safeLog(finalReport);
                    try {
                        TtsDiagnostics.record("顶栏引擎", "", "名字权威", "EngineNameAuthority",
                                0L, true, finalReport);
                    } catch (Throwable ignored) {
                    }
                    // fix40：把"库里有啥 / 每个 yaml 各写了啥"也留一份，下次引擎列表 13↔8 一跳，
                    // 直接在诊断里就能对上是哪个文件带回来的（比如 engines.bak.yaml 里那 8 个老名字）。
                    try {
                        TtsDiagnostics.record("顶栏引擎", "", "库内引擎", "EngineNameAuthority",
                                0L, true, dbSummary(db));
                    } catch (Throwable ignored) {
                    }
                    try {
                        TtsDiagnostics.record("顶栏引擎", "", "yaml 扫描", "EngineNameAuthority",
                                0L, true, scanSummary(scanAllYaml(ctx.getFilesDir())));
                    } catch (Throwable ignored) {
                    }
                } catch (Throwable t) {
                    safeLog("checkAndRepairAsync: " + t);
                }
            }
        }, "mt-engine-names");
        t.setDaemon(true);
        t.start();
    }

    private static void safeLog(String msg) {
        try {
            android.util.Log.i(TAG, msg == null ? "" : msg);
        } catch (Throwable ignored) {
        }
    }
}
