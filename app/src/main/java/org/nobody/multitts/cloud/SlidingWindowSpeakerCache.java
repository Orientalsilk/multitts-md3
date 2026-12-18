package org.nobody.multitts.cloud;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 后台滑动窗口 LLM 逐句归因缓存：
 * - 非阻塞：主播放链路仅查内存/SQLite，未命中立即返回空串交回兜底逻辑，绝不卡顿等网络。
 * - 极短输出：只要求模型返回 {"3":"张三","5":"我","7":"李四"}，严格白名单校验（仅接收已知角色 / 我 / 旁白 / 不确定）。
 * - 持久化复用：按 (bookName, paragraphHash) 缓存到本地 SQLite（上限 5000 条自动淘汰）。
 */
public final class SlidingWindowSpeakerCache {

    public static final String PREF_ENABLED = "sliding_window_llm_attr_enabled";
    public static final String LABEL_SELF = "我";
    public static final String LABEL_NARRATOR = "旁白";
    public static final String LABEL_UNCERTAIN = "不确定";

    private static final int MAX_MEM_ENTRIES = 1500;
    private static final int MAX_DB_ENTRIES = 5000;
    private static final int MAX_WINDOW_PARAS = 32;
    private static final int MAX_WINDOW_CHARS = 1800;

    private static final LinkedHashMap<String, String> MEM_CACHE =
            new LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_MEM_ENTRIES;
                }
            };
    private static final Set<String> IN_FLIGHT = Collections.synchronizedSet(new HashSet<String>());
    private static volatile CacheDb sDb;

    private SlidingWindowSpeakerCache() {}

    public static boolean isEnabled(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = CloudPrefs.core(ctx);
        return sp.getBoolean(PREF_ENABLED, true);
    }

    public static void setEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        CloudPrefs.core(ctx).edit().putBoolean(PREF_ENABLED, enabled).apply();
    }

    private static CacheDb getDb(Context ctx) {
        if (sDb == null) {
            synchronized (SlidingWindowSpeakerCache.class) {
                if (sDb == null) {
                    sDb = new CacheDb(ctx.getApplicationContext());
                }
            }
        }
        return sDb;
    }

    /**
     * 规范化段落空白并计算稳定 SHA-1 短哈希，避免微小空格/换行差异导致缓存未命中。
     */
    public static String paragraphHash(String text) {
        if (text == null) return "";
        String norm = text.replaceAll("\\s+", "").trim();
        if (norm.isEmpty()) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] dig = md.digest(norm.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(20);
            for (int i = 0; i < 10 && i < dig.length; i++) {
                sb.append(String.format(Locale.US, "%02x", dig[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(norm.hashCode());
        }
    }

    private static String cacheKey(String bookName, String paraHash) {
        String b = bookName == null ? "" : bookName.trim();
        return b + "\u0000" + paraHash;
    }

    /**
     * 仅查内存 LRU，不做任何磁盘 SQLite I/O，可安全在触发/主链路高频调用。
     */
    public static String getMemCachedSpeaker(String bookName, String paraText) {
        String hash = paragraphHash(paraText);
        if (hash.isEmpty()) return "";
        String key = cacheKey(bookName, hash);
        synchronized (MEM_CACHE) {
            String mem = MEM_CACHE.get(key);
            return mem == null ? "" : mem;
        }
    }

    public static String getCachedSpeaker(Context ctx, String bookName, String paraText) {
        String hash = paragraphHash(paraText);
        if (hash.isEmpty()) return "";
        String key = cacheKey(bookName, hash);
        synchronized (MEM_CACHE) {
            String mem = MEM_CACHE.get(key);
            if (mem != null) return mem;
        }
        if (ctx == null) return "";
        try {
            SQLiteDatabase db = getDb(ctx).getReadableDatabase();
            try (Cursor c = db.rawQuery(
                    "SELECT speaker FROM speaker_attr_cache WHERE book=? AND para_hash=? LIMIT 1",
                    new String[]{bookName == null ? "" : bookName.trim(), hash})) {
                if (c.moveToFirst()) {
                    String spk = c.getString(0);
                    if (spk != null && !spk.isEmpty()) {
                        synchronized (MEM_CACHE) {
                            MEM_CACHE.put(key, spk);
                        }
                        return spk;
                    }
                }
            }
        } catch (Throwable t) {
            TtsDiagnostics.recordRuntimeWarning("SlidingWindowSpeakerCache", "dbRead:" + t.getClass().getSimpleName());
        }
        return "";
    }

    static void putCachedSpeaker(Context ctx, String bookName, String paraHash, String speaker) {
        if (paraHash == null || paraHash.isEmpty() || speaker == null || speaker.isEmpty()) return;
        String b = bookName == null ? "" : bookName.trim();
        String key = cacheKey(b, paraHash);
        synchronized (MEM_CACHE) {
            MEM_CACHE.put(key, speaker);
        }
        if (ctx == null) return;
        try {
            SQLiteDatabase db = getDb(ctx).getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("book", b);
            cv.put("para_hash", paraHash);
            cv.put("speaker", speaker);
            cv.put("updated_at", System.currentTimeMillis());
            db.insertWithOnConflict("speaker_attr_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
            // 定期裁剪超过上限的旧记录
            try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM speaker_attr_cache", null)) {
                if (c.moveToFirst() && c.getInt(0) > MAX_DB_ENTRIES + 200) {
                    db.execSQL("DELETE FROM speaker_attr_cache WHERE rowid IN ("
                            + "SELECT rowid FROM speaker_attr_cache ORDER BY updated_at ASC LIMIT 400)");
                }
            }
        } catch (Throwable t) {
            TtsDiagnostics.recordRuntimeWarning("SlidingWindowSpeakerCache", "dbWrite:" + t.getClass().getSimpleName());
        }
    }

    /**
     * 严格白名单解析 LLM 返回的极短 JSON（如 {"3":"张三","5":"我","7":"不确定"}）。
     * 只接受已知角色名、"我"、"旁白"、"不确定"，丢弃一切幻觉角色名。
     */
    public static Map<Integer, String> parseAttributionJson(String rawResponse, Set<String> knownRoles) {
        Map<Integer, String> out = new HashMap<>();
        if (rawResponse == null || rawResponse.trim().isEmpty()) return out;
        String text = rawResponse.trim();
        int l = text.indexOf('{');
        int r = text.lastIndexOf('}');
        if (l < 0 || r <= l) return out;
        String jsonStr = text.substring(l, r + 1);
        try {
            JSONObject obj = new JSONObject(jsonStr);
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                int idx;
                try {
                    idx = Integer.parseInt(k.trim());
                } catch (NumberFormatException ignored) {
                    continue;
                }
                String val = obj.optString(k, "").trim();
                if (val.isEmpty()) continue;
                boolean allowed = LABEL_SELF.equals(val)
                        || LABEL_NARRATOR.equals(val)
                        || LABEL_UNCERTAIN.equals(val)
                        || (knownRoles != null && knownRoles.contains(val));
                if (allowed) {
                    out.put(idx, val);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /**
     * 异步触发滑动窗口预分析：仅将尚未缓存的段落打包发送给 AiConfigHelper 配置的模型。
     */
    public static void scheduleWindowAnalysis(final Context ctx, final String bookName,
                                              final List<String> paragraphs, final Set<String> knownRoles) {
        if (ctx == null || paragraphs == null || paragraphs.isEmpty()) return;
        if (!isEnabled(ctx) || !AiConfigHelper.isConfigured(ctx)) return;

        final List<String> window = new ArrayList<>();
        final List<String> hashes = new ArrayList<>();
        int totalChars = 0;
        boolean hasUncached = false;
        for (int i = 0; i < paragraphs.size() && window.size() < MAX_WINDOW_PARAS && totalChars < MAX_WINDOW_CHARS; i++) {
            String p = paragraphs.get(i);
            if (p == null) continue;
            String t = p.trim();
            if (t.isEmpty()) continue;
            String h = paragraphHash(t);
            if (h.isEmpty()) continue;
            if (getMemCachedSpeaker(bookName, t).isEmpty()) hasUncached = true;
            window.add(t);
            hashes.add(h);
            totalChars += t.length();
        }
        if (!hasUncached || window.isEmpty()) return;

        final String flightKey = (bookName == null ? "" : bookName) + ":" + hashes.get(0) + ":" + window.size();
        if (!IN_FLIGHT.add(flightKey)) return;

        final Context appCtx = ctx.getApplicationContext();
        final Set<String> rolesCopy = knownRoles == null ? new HashSet<String>() : new HashSet<>(knownRoles);
        SynthesisLimiter.runBackground(() -> {
            try {
                boolean dbHasUncached = false;
                for (int i = 0; i < window.size(); i++) {
                    if (getCachedSpeaker(appCtx, bookName, window.get(i)).isEmpty()) {
                        dbHasUncached = true;
                        break;
                    }
                }
                if (!dbHasUncached) return;
                StringBuilder prompt = new StringBuilder();
                if (!rolesCopy.isEmpty()) {
                    prompt.append("已知角色：");
                    int rc = 0;
                    for (String rn : rolesCopy) {
                        if (rc++ >= 60) break;
                        prompt.append(rn).append("、");
                    }
                    prompt.append("\n");
                }
                prompt.append("请仅对下列有引号的对白句判断说话人，返回极短 JSON（键为行号，值只能取已知角色名、我、旁白、不确定）。不要解释，不要复述原文：\n");
                for (int i = 0; i < window.size(); i++) {
                    prompt.append(i).append(": ").append(window.get(i)).append("\n");
                }
                String sys = "你是小说对白说话人归因助手，只输出严格 JSON 对象，如 {\"1\":\"张三\",\"3\":\"我\",\"5\":\"不确定\"}。";
                String resp = AiConfigHelper.chatCompletion(appCtx, sys, prompt.toString(), 256);
                Map<Integer, String> parsed = parseAttributionJson(resp, rolesCopy);
                for (Map.Entry<Integer, String> e : parsed.entrySet()) {
                    int idx = e.getKey();
                    if (idx >= 0 && idx < hashes.size()) {
                        putCachedSpeaker(appCtx, bookName, hashes.get(idx), e.getValue());
                    }
                }
            } catch (Throwable t) {
                TtsDiagnostics.recordRuntimeWarning("SlidingWindowSpeakerCache",
                        "llm:" + t.getClass().getSimpleName() + ":" + t.getMessage());
            } finally {
                IN_FLIGHT.remove(flightKey);
            }
        });
    }

    public static void clearAll(Context ctx) {
        synchronized (MEM_CACHE) {
            MEM_CACHE.clear();
        }
        if (ctx == null) return;
        try {
            getDb(ctx).getWritableDatabase().delete("speaker_attr_cache", null, null);
        } catch (Throwable ignored) {}
    }

    private static final class CacheDb extends SQLiteOpenHelper {
        CacheDb(Context ctx) {
            super(ctx, "sliding_speaker_cache.db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS speaker_attr_cache ("
                    + "book TEXT NOT NULL,"
                    + "para_hash TEXT NOT NULL,"
                    + "speaker TEXT NOT NULL,"
                    + "updated_at INTEGER NOT NULL,"
                    + "PRIMARY KEY(book, para_hash))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_sac_time ON speaker_attr_cache(updated_at)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            db.execSQL("DROP TABLE IF EXISTS speaker_attr_cache");
            onCreate(db);
        }
    }
}
