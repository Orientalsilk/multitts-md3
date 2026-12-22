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
    private static final long MIN_REQ_INTERVAL_MS = 8_000L;

    private static final LinkedHashMap<String, String> MEM_CACHE =
            new LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_MEM_ENTRIES;
                }
            };
    private static final Set<String> IN_FLIGHT = Collections.synchronizedSet(new HashSet<String>());
    private static final int MAX_OVERLAP_LINES = 4;
    private static final Map<String, List<String>> LAST_WINDOW_OVERLAP =
            Collections.synchronizedMap(new HashMap<String, List<String>>());
    private static volatile CacheDb sDb;
    private static final java.util.concurrent.atomic.AtomicLong sReqCount = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong sHitCount = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong sErrCount = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicInteger sConsecErrs = new java.util.concurrent.atomic.AtomicInteger(0);
    private static volatile long sCooldownUntilMs = 0L;
    private static volatile long sLastReqMs = 0L;
    private static volatile String sLastStatus = "待触发";

    private static boolean hasDialogueQuote(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '“' || c == '”' || c == '「' || c == '」' || c == '『' || c == '』' || c == '"') {
                return true;
            }
        }
        return false;
    }

    public static String getStatsSummary() {
        long remSec = Math.max(0L, (sCooldownUntilMs - System.currentTimeMillis() + 999L) / 1000L);
        String tail = remSec > 0 ? (" (冷却" + remSec + "s)") : "";
        return "AI滑窗: 请求=" + sReqCount.get()
                + " · 命中=" + sHitCount.get()
                + " · 错误=" + sErrCount.get()
                + " · 状态=" + sLastStatus + tail;
    }

    static String formatShortError(Throwable t) {
        if (t == null) return "未知";
        String msg = t.getMessage();
        String cls = t.getClass().getSimpleName();
        if (msg == null || msg.trim().isEmpty()) return cls;
        String clean = msg.replace('\r', ' ').replace('\n', ' ').trim();
        if (clean.length() > 48) clean = clean.substring(0, 48) + "…";
        return cls + "(" + clean + ")";
    }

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

    /**
     * 结合上一句末尾片段计算上下文哈希，避免全书重复短句（如「嗯。」「好。」「什么？」）互相撞缓存。
     */
    public static String contextParagraphHash(String prevText, String curText) {
        String curNorm = curText == null ? "" : curText.replaceAll("\\s+", "").trim();
        if (curNorm.isEmpty()) return "";
        String prevNorm = prevText == null ? "" : prevText.replaceAll("\\s+", "").trim();
        if (prevNorm.length() > 32) {
            prevNorm = prevNorm.substring(prevNorm.length() - 32);
        }
        return paragraphHash(prevNorm + "\n" + curNorm);
    }

    public static String buildSystemPrompt(boolean isFirstPerson) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是小说对白说话人归因助手，适配古风、现代、仙侠、校园、官场、网聊、重生等全部题材。")
          .append("只输出严格 JSON 对象（键为行号，值只能取已知角色名、我、旁白、不确定），如 {\"1\":\"张三\",\"3\":\"我\",\"5\":\"不确定\"}。\n")
          .append("通用判断原则：\n")
          .append("1. 严格区分施事说话人与受话人（被问、被看、被吩咐、被拉住的对象不是说话人）。\n")
          .append("2. 引号内被称呼的姓名/称谓/网名通常是受话人，不是说话人。\n")
          .append("3. 仅表强调、术语、书名号替代或叙述引用的短引号必须标为\"旁白\"。\n")
          .append("4. 结合上下文仍无法确定时必须标为\"不确定\"，禁止猜测。");
        if (isFirstPerson) {
            sb.append("\n5. 本书为第一人称视角，\"我\"固定指叙述者本人。");
        }
        return sb.toString();
    }

    private static String cacheKey(String bookName, String paraHash) {
        String b = bookName == null ? "" : bookName.trim();
        return b + "\u0000" + paraHash;
    }

    /**
     * 仅查内存 LRU，不做任何磁盘 SQLite I/O，可安全在触发/主链路高频调用。
     */
    public static String getMemCachedSpeaker(String bookName, String paraText) {
        return getMemCachedSpeakerWithContext(bookName, "", paraText);
    }

    public static String getMemCachedSpeakerWithContext(String bookName, String prevText, String paraText) {
        String hash = contextParagraphHash(prevText, paraText);
        if (hash.isEmpty()) return "";
        String key = cacheKey(bookName, hash);
        synchronized (MEM_CACHE) {
            String mem = MEM_CACHE.get(key);
            return mem == null ? "" : mem;
        }
    }

    public static String getCachedSpeaker(Context ctx, String bookName, String paraText) {
        return getCachedSpeaker(ctx, bookName, "", paraText);
    }

    public static String getCachedSpeaker(Context ctx, String bookName, String prevText, String paraText) {
        String hash = contextParagraphHash(prevText, paraText);
        if (hash.isEmpty()) return "";
        String key = cacheKey(bookName, hash);
        synchronized (MEM_CACHE) {
            String mem = MEM_CACHE.get(key);
            if (mem != null) {
                if (!mem.isEmpty()) sHitCount.incrementAndGet();
                return mem;
            }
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
                        sHitCount.incrementAndGet();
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
        Map<Integer, String> out = new java.util.TreeMap<>();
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
        scheduleWindowAnalysis(ctx, bookName, paragraphs, knownRoles, false);
    }

    public static void scheduleWindowAnalysis(final Context ctx, final String bookName,
                                              final List<String> paragraphs, final Set<String> knownRoles,
                                              final boolean isFirstPerson) {
        if (ctx == null || paragraphs == null || paragraphs.isEmpty()) return;
        if (!isEnabled(ctx) || !AiConfigHelper.isConfigured(ctx)) return;
        long nowMs = System.currentTimeMillis();
        if (nowMs < sCooldownUntilMs) return;
        if (nowMs - sLastReqMs < MIN_REQ_INTERVAL_MS) return;

        final List<String> window = new ArrayList<>();
        final List<String> prevTexts = new ArrayList<>();
        final List<String> hashes = new ArrayList<>();
        int totalChars = 0;
        boolean hasUncachedDialogue = false;
        String runningPrev = "";
        for (int i = 0; i < paragraphs.size() && window.size() < MAX_WINDOW_PARAS && totalChars < MAX_WINDOW_CHARS; i++) {
            String p = paragraphs.get(i);
            if (p == null) continue;
            String t = p.trim();
            if (t.isEmpty()) continue;
            String h = contextParagraphHash(runningPrev, t);
            if (h.isEmpty()) continue;
            if (hasDialogueQuote(t) && getMemCachedSpeakerWithContext(bookName, runningPrev, t).isEmpty()) {
                hasUncachedDialogue = true;
            }
            window.add(t);
            prevTexts.add(runningPrev);
            hashes.add(h);
            runningPrev = t;
            totalChars += t.length();
        }
        if (!hasUncachedDialogue || window.isEmpty()) return;

        final String bookKey = bookName == null ? "" : bookName.trim();
        final String flightKey = bookKey + ":" + hashes.get(0) + ":" + window.size();
        if (!IN_FLIGHT.add(flightKey)) return;

        final Context appCtx = ctx.getApplicationContext();
        final Set<String> rolesCopy = knownRoles == null ? new HashSet<String>() : new HashSet<>(knownRoles);
        SynthesisLimiter.runBackground(() -> {
            try {
                long bgNow = System.currentTimeMillis();
                if (bgNow < sCooldownUntilMs || bgNow - sLastReqMs < MIN_REQ_INTERVAL_MS) return;
                boolean dbHasUncachedDialogue = false;
                StringBuilder winTextSb = new StringBuilder();
                for (int i = 0; i < window.size(); i++) {
                    String wt = window.get(i);
                    winTextSb.append(wt).append('\n');
                    if (!dbHasUncachedDialogue && hasDialogueQuote(wt)
                            && getCachedSpeaker(appCtx, bookKey, prevTexts.get(i), wt).isEmpty()) {
                        dbHasUncachedDialogue = true;
                    }
                }
                if (!dbHasUncachedDialogue) return;
                String winText = winTextSb.toString();
                StringBuilder prompt = new StringBuilder();
                if (!rolesCopy.isEmpty()) {
                    List<String> matchedRoles = new ArrayList<>();
                    List<String> otherRoles = new ArrayList<>();
                    for (String rn : rolesCopy) {
                        if (rn == null || rn.isEmpty()) continue;
                        if (winText.contains(rn)) {
                            matchedRoles.add(rn);
                        } else {
                            otherRoles.add(rn);
                        }
                    }
                    prompt.append("已知角色：");
                    int rc = 0;
                    for (String rn : matchedRoles) {
                        if (rc++ >= 60) break;
                        prompt.append(rn).append("、");
                    }
                    for (String rn : otherRoles) {
                        if (rc++ >= 60) break;
                        prompt.append(rn).append("、");
                    }
                    prompt.append("\n");
                }
                List<String> overlap = LAST_WINDOW_OVERLAP.get(bookKey);
                if (overlap != null && !overlap.isEmpty()) {
                    prompt.append("[前情参考，不要输出行号]\n");
                    synchronized (LAST_WINDOW_OVERLAP) {
                        for (String ol : overlap) {
                            prompt.append(ol).append("\n");
                        }
                    }
                }
                prompt.append("请仅对下列编号行中有引号的对白句判断说话人，返回极短 JSON（键为行号，值只能取已知角色名、我、旁白、不确定）。不要解释，不要复述原文：\n");
                for (int i = 0; i < window.size(); i++) {
                    prompt.append(i).append(": ").append(window.get(i)).append("\n");
                }
                String sys = buildSystemPrompt(isFirstPerson);
                sLastReqMs = System.currentTimeMillis();
                sReqCount.incrementAndGet();
                sLastStatus = "请求中";
                String resp = AiConfigHelper.chatCompletion(appCtx, sys, prompt.toString(), 384);
                Map<Integer, String> parsed = parseAttributionJson(resp, rolesCopy);
                List<String> nextOverlap = new ArrayList<>();
                for (int idx = 0; idx < hashes.size(); idx++) {
                    String spk = parsed.get(idx);
                    if (spk == null || spk.isEmpty()) continue;
                    putCachedSpeaker(appCtx, bookKey, hashes.get(idx), spk);
                    String snip = window.get(idx);
                    if (snip.length() > 36) snip = snip.substring(0, 36) + "…";
                    nextOverlap.add(spk + ": " + snip);
                }
                sConsecErrs.set(0);
                sCooldownUntilMs = 0L;
                if (parsed.isEmpty()) {
                    String rawSnip = resp == null ? "null" : resp.replace('\r', ' ').replace('\n', ' ').trim();
                    if (rawSnip.length() > 140) rawSnip = rawSnip.substring(0, 140) + "…";
                    sLastStatus = "返回0条有效归因(候选" + rolesCopy.size() + "个)";
                    try {
                        TtsDiagnostics.record("AI滑窗", "0条有效归因", bookKey, "SlidingWindow", 0L, false,
                                "候选角色=" + rolesCopy.size() + " · 原文=" + rawSnip);
                    } catch (Throwable ignored) {
                    }
                } else {
                    sLastStatus = "成功(+" + parsed.size() + "条)";
                }
                if (!nextOverlap.isEmpty()) {
                    int from = Math.max(0, nextOverlap.size() - MAX_OVERLAP_LINES);
                    synchronized (LAST_WINDOW_OVERLAP) {
                        LAST_WINDOW_OVERLAP.put(bookKey, new ArrayList<>(nextOverlap.subList(from, nextOverlap.size())));
                    }
                }
            } catch (Throwable t) {
                sErrCount.incrementAndGet();
                String shortErr = formatShortError(t);
                sLastStatus = "异常:" + shortErr;
                String lower = shortErr.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("http 429") || lower.contains("rate") || lower.contains("quota")) {
                    sCooldownUntilMs = System.currentTimeMillis() + 60_000L;
                } else if (sConsecErrs.incrementAndGet() >= 3) {
                    sCooldownUntilMs = System.currentTimeMillis() + 30_000L;
                }
                TtsDiagnostics.recordRuntimeWarning("SlidingWindowSpeakerCache", "llm:" + shortErr);
            } finally {
                IN_FLIGHT.remove(flightKey);
            }
        });
    }

    public static void clearAll(Context ctx) {
        synchronized (MEM_CACHE) {
            MEM_CACHE.clear();
        }
        synchronized (LAST_WINDOW_OVERLAP) {
            LAST_WINDOW_OVERLAP.clear();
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
