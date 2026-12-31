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
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 后台滑动窗口 LLM 逐句归因缓存（fix134：说话人 + 受话人 + 置信度）：
 * - 非阻塞：主播放链路仅查内存/SQLite，未命中立即返回空串交回兜底逻辑，绝不卡顿等网络。
 * - 结构化输出：{"3":{"speaker":"张三","addressee":"李四","confidence":"high"}}，严格白名单校验。
 * - 兼容旧版 {"3":"张三"} 缓存与旧版 SQLite 行（受话人为空，按需重新分析）。
 * - 持久化复用：按 (bookName, contextParagraphHash) 缓存到本地 SQLite（上限 5000 条自动淘汰）。
 */
public final class SlidingWindowSpeakerCache {

    public static final String PREF_ENABLED = "sliding_window_llm_attr_enabled";
    public static final String LABEL_SELF = "我";
    public static final String LABEL_NARRATOR = "旁白";
    public static final String LABEL_UNCERTAIN = "不确定";

    private static final int MAX_MEM_ENTRIES = 1500;
    private static final int MAX_DB_ENTRIES = 5000;
    private static final int MAX_WINDOW_PARAS = 32;
    /** fix134：扩大窗口，让模型能看到完整问答回合，而不是只能靠一句猜测。 */
    private static final int MAX_WINDOW_CHARS = 2600;
    private static final long MIN_REQ_INTERVAL_MS = 8_000L;
    private static final int PREV_HASH_CHARS = 96;
    private static final String CACHE_KEY_VERSION = "v144";
    private static final int MAX_OVERLAP_LINES = 8;
    /** fix135：较长且独特的台词额外存一份纯文本兜底键，避免前文轻微变化就整条缓存失效。 */
    private static final int PLAIN_FALLBACK_MIN_CHARS = 10;
    private static final Pattern LOOSE_INDEXED_OBJECT =
            Pattern.compile("\"(\\d+)\"\\s*:\\s*\\{([^{}]*)\\}");
    private static final Pattern LOOSE_INDEXED_STRING =
            Pattern.compile("\"(\\d+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern LOOSE_FIELD =
            Pattern.compile("\"(speaker|addressee|confidence)\"\\s*:\\s*\"([^\"]*)\"");
    /** perf177：归因文本规范化是逐句热路径，预编译空白与标点剥离正则。 */
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern PUNCTUATION =
            Pattern.compile("[\\p{Punct}“”‘’「」『』，。！？、；：…—\\-·\\s]");
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();
    private static final ThreadLocal<MessageDigest> SHA1 = ThreadLocal.withInitial(() -> {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (Exception e) {
            return null;
        }
    });

    /** 单句归因结果：说话人 + 受话人 + 置信度。 */
    public static final class Attribution {
        public final String speaker;
        public final String addressee;
        public final String confidence;

        public Attribution(String speaker, String addressee, String confidence) {
            this.speaker = speaker == null ? "" : speaker.trim();
            this.addressee = addressee == null ? "" : addressee.trim();
            String c = confidence == null ? "" : confidence.trim().toLowerCase(Locale.ROOT);
            if (!"high".equals(c) && !"medium".equals(c) && !"low".equals(c)) c = "medium";
            this.confidence = c;
        }

        public boolean isEmpty() {
            return speaker.isEmpty();
        }
    }

    public static final Attribution EMPTY = new Attribution("", "", "low");

    private static final LinkedHashMap<String, Attribution> MEM_CACHE =
            new LinkedHashMap<String, Attribution>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Attribution> eldest) {
                    return size() > MAX_MEM_ENTRIES;
                }
            };
    private static final Set<String> IN_FLIGHT = Collections.synchronizedSet(new HashSet<String>());
    private static final Map<String, List<String>> LAST_WINDOW_OVERLAP =
            Collections.synchronizedMap(new HashMap<String, List<String>>());
    private static volatile CacheDb sDb;
    private static final java.util.concurrent.atomic.AtomicLong sReqCount = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong sHitCount = new java.util.concurrent.atomic.AtomicLong(0L);
    // fix169：累计“AI 回写确实落到当前批”的条数，避免诊断只看最后一条（常为请求中）误判为 0。
    private static final java.util.concurrent.atomic.AtomicLong sWrittenCurrentCount = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong sAppliedCount = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong sPlayedRoleCount = new java.util.concurrent.atomic.AtomicLong(0L);
    // fix172：细化“写入多、命中/采纳少”的读路径损耗，便于真机直接定位是空键/无缓存/低置信/脱上下文。
    private static final java.util.concurrent.atomic.AtomicLong sMissEmptyKeyCount = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong sMissNotFoundCount = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong sMissLowConfCount = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong sMissOutOfContextCount = new java.util.concurrent.atomic.AtomicLong(0L);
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
        long missEmpty = sMissEmptyKeyCount.get();
        long missNotFound = sMissNotFoundCount.get();
        long missLow = sMissLowConfCount.get();
        long missOoc = sMissOutOfContextCount.get();
        long missTotal = missEmpty + missNotFound + missLow + missOoc;
        String missPart = " · 未命中=" + missTotal
                + "(空键:" + missEmpty + "/无缓存:" + missNotFound
                + "/低置信:" + missLow + "/脱上下文:" + missOoc + ")";
        return "AI滑窗: 请求=" + sReqCount.get()
                + " · 命中=" + sHitCount.get()
                + " · 写入当前=" + sWrittenCurrentCount.get()
                + " · 采纳=" + sAppliedCount.get()
                + " · 播放归属=" + sPlayedRoleCount.get()
                + missPart
                + " · 错误=" + sErrCount.get()
                + " · 状态=" + sLastStatus + tail;
    }

    /** 真正采纳为最终说话人时记一次，区分“查到缓存”和“缓存起了作用”。 */
    public static void noteApplied() {
        sAppliedCount.incrementAndGet();
    }

    /** fix173：区分“AI 写回/被采纳”和“最终确实按具体角色送进播放计划”的条目数。 */
    public static void notePlayedRole() {
        sPlayedRoleCount.incrementAndGet();
    }

    public static void noteLowConfidence() {
        sMissLowConfCount.incrementAndGet();
    }

    public static void noteOutOfContext() {
        sMissOutOfContextCount.incrementAndGet();
    }

    static void resetCountersForTest() {
        sReqCount.set(0L);
        sHitCount.set(0L);
        sWrittenCurrentCount.set(0L);
        sAppliedCount.set(0L);
        sErrCount.set(0L);
        sMissEmptyKeyCount.set(0L);
        sMissNotFoundCount.set(0L);
        sMissLowConfCount.set(0L);
        sMissOutOfContextCount.set(0L);
        sPlayedRoleCount.set(0L);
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
        String norm = WHITESPACE.matcher(text).replaceAll("").trim();
        if (norm.isEmpty()) return "";
        try {
            MessageDigest md = SHA1.get();
            if (md == null) md = MessageDigest.getInstance("SHA-1");
            md.reset();
            byte[] dig = md.digest(norm.getBytes(StandardCharsets.UTF_8));
            char[] out = new char[Math.min(10, dig.length) * 2];
            for (int i = 0; i < out.length / 2; i++) {
                int v = dig[i] & 0xFF;
                out[i * 2] = HEX_DIGITS[v >>> 4];
                out[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
            }
            return new String(out);
        } catch (Throwable ignored) {
            return Integer.toHexString(norm.hashCode());
        }
    }

    /**
     * 结合上一句末尾片段计算上下文哈希，避免全书重复短句（如「嗯。」「好。」「什么？」）互相撞缓存。
     * fix134：从上一句末 32 字扩到 96 字，长句里的主谓宾也能区分上下文。
     */
    public static String contextParagraphHash(String prevText, String curText) {
        String curNorm = curText == null ? "" : WHITESPACE.matcher(curText).replaceAll("").trim();
        if (curNorm.isEmpty()) return "";
        String prevNorm = prevText == null ? "" : WHITESPACE.matcher(prevText).replaceAll("").trim();
        // fix170：没有前文的极短句（“将军！”“打开！”“嗯。”）不能跨场景复用缓存。
        // 真机日志里天牢的“将军！”命中了旧场景残留的“潘安”，说明空前文+短句键会撞车。
        String bare = PUNCTUATION.matcher(curNorm).replaceAll("");
        if (prevNorm.isEmpty() && bare.length() <= 4) return "";
        if (prevNorm.length() > PREV_HASH_CHARS) {
            prevNorm = prevNorm.substring(prevNorm.length() - PREV_HASH_CHARS);
        }
        return paragraphHash(prevNorm + "\n" + curNorm);
    }

    public static String buildSystemPrompt(boolean isFirstPerson) {
        String speakerDomain = isFirstPerson
                ? "本段/前情候选角色名、\"我\"、\"旁白\"、\"不确定\""
                : "本段/前情候选角色名、\"旁白\"、\"不确定\"";
        String addresseeDomain = isFirstPerson
                ? "本段/前情候选角色名、\"我\"、\"不确定\""
                : "本段/前情候选角色名、\"不确定\"";
        String example = isFirstPerson
                ? "{\"2\":{\"speaker\":\"张三\",\"addressee\":\"我\",\"confidence\":\"high\"},\"4\":{\"speaker\":\"我\",\"addressee\":\"张三\",\"confidence\":\"medium\"},\"6\":{\"speaker\":\"旁白\",\"addressee\":\"不确定\",\"confidence\":\"high\"},\"7\":{\"speaker\":\"不确定\",\"addressee\":\"不确定\",\"confidence\":\"low\"}}"
                : "{\"2\":{\"speaker\":\"张三\",\"addressee\":\"李四\",\"confidence\":\"high\"},\"4\":{\"speaker\":\"李四\",\"addressee\":\"张三\",\"confidence\":\"medium\"},\"6\":{\"speaker\":\"旁白\",\"addressee\":\"不确定\",\"confidence\":\"high\"},\"7\":{\"speaker\":\"不确定\",\"addressee\":\"不确定\",\"confidence\":\"low\"}}";
        StringBuilder sb = new StringBuilder();
        sb.append("你是小说对白说话人与受话人归因器。仅输出紧凑单行 JSON 对象，严禁 Markdown、代码块或任何解释。\n")
          .append("键为待判行的编号字符串；值为对象 {\"speaker\":\"说话人\",\"addressee\":\"受话人\",\"confidence\":\"high|medium|low\"}。\n")
          .append("speaker 仅限：").append(speakerDomain).append("。\n")
          .append("addressee 仅限：").append(addresseeDomain).append("，且必须与 speaker 不同（自言自语填 speaker 或 \"不确定\"）；无法判断填 \"不确定\"。\n")
          .append("示例：").append(example).append("\n")
          .append("按以下顺序判定每一行（命中即定，勿发散）：\n")
          .append("1. 非对白引号：引号内仅作强调、术语、外号、书名或概念引用（非人物开口/内心独白）→ speaker=\"旁白\"，addressee=\"不确定\"。\n")
          .append("2. 叙述行动作归属：同时看引号前与引号后的叙述行，锁定发出「说/问/笑/喝/动作」的施事者；被问、被看、被拉住的受话人不是说话人，而是受话人的强候选。\n")
          .append("3. 称呼排除与受话人提取：台词句首/句中呼唤的姓名、昵称、头衔通常是听者而非说话人（如「X小姐，此人…」绝非 X小姐 所说，且 addressee 优先是 X小姐）；引号内「某/某人」等谦称自指通常是说话人自称。\n")
          .append("4. 受话人判定：结合「对/向/朝/看着/告诉/问/叫/喊+对象」、前一句提问者、近期对话记忆（谁→谁）判断；一句对白可以同时有说话人与受话人，答句的说话人通常就是上一句的受话人，答句的受话人通常就是上一句的说话人。\n")
          .append("5. 无标签连续对白：连续多段引号且中间无叙述行时，默认不是同一人，优先按问答呼应、语气承接与「你/您」指向交替归属；短应答、单字惊叫同样按此判定，勿因短而漏标。\n")
          .append("6. 安全出口：群体齐声/泛指起哄、或未在候选/前情中出现的角色，一律标 \"不确定\"，严禁硬猜。\n");
        if (isFirstPerson) {
            sb.append("7. 第一人称视角下，\"我\"固定指叙述者本人；他人台词里自称的\"我\"按叙述归属写对方角色名。");
        } else {
            sb.append("7. 第三人称视角下严禁输出\"我\"\"你\"\"她\"等代词，无法确定具体角色名时输出\"不确定\"。");
        }
        return sb.toString();
    }

    private static String cacheKey(String bookName, String paraHash) {
        String b = bookName == null ? "" : bookName.trim();
        // fix142：旧版滑窗是在“孤立一句 + 全书候选”下算出来的，错误归属（韦贵妃/房遗玉/魏玉）已落盘。
        // 缓存键加版本前缀，等价于一次性作废旧污染，同时兼容原来的 SQLite 表结构。
        return CACHE_KEY_VERSION + "\u0000" + b + "\u0000" + paraHash;
    }

    /** 仅查内存 LRU，返回说话人（兼容旧调用）。 */
    public static String getMemCachedSpeaker(String bookName, String paraText) {
        return getMemCachedSpeakerWithContext(bookName, "", paraText);
    }

    public static String getMemCachedSpeakerWithContext(String bookName, String prevText, String paraText) {
        Attribution a = getMemCachedAttribution(bookName, prevText, paraText);
        return a == null ? "" : a.speaker;
    }

    public static Attribution getMemCachedAttribution(String bookName, String prevText, String paraText) {
        String hash = contextParagraphHash(prevText, paraText);
        if (hash.isEmpty()) return EMPTY;
        synchronized (MEM_CACHE) {
            Attribution a = MEM_CACHE.get(cacheKey(bookName, hash));
            if (a != null) return a;
            String plainHash = plainFallbackHash(paraText);
            if (!plainHash.isEmpty()) {
                a = MEM_CACHE.get(cacheKey(bookName, plainHash));
                if (a != null) return a;
            }
            return EMPTY;
        }
    }

    public static String getCachedSpeaker(Context ctx, String bookName, String paraText) {
        return getCachedSpeaker(ctx, bookName, "", paraText);
    }

    public static String getCachedSpeaker(Context ctx, String bookName, String prevText, String paraText) {
        Attribution a = getCachedAttribution(ctx, bookName, prevText, paraText);
        return a == null ? "" : a.speaker;
    }

    public static Attribution getCachedAttribution(Context ctx, String bookName, String prevText, String paraText) {
        String hash = contextParagraphHash(prevText, paraText);
        if (hash.isEmpty()) {
            sMissEmptyKeyCount.incrementAndGet();
            return EMPTY;
        }
        Attribution a = getCachedByHash(ctx, bookName, hash);
        if (!a.isEmpty()) return a;
        // fix135：上下文键没命中时，较长且独特的台词退到纯文本键兜底（避免换行/前文轻微变化整条失效）
        String plainHash = plainFallbackHash(paraText);
        if (!plainHash.isEmpty()) {
            a = getCachedByHash(ctx, bookName, plainHash);
            if (!a.isEmpty()) return a;
        }
        sMissNotFoundCount.incrementAndGet();
        return EMPTY;
    }

    private static Attribution getCachedByHash(Context ctx, String bookName, String hash) {
        String key = cacheKey(bookName, hash);
        synchronized (MEM_CACHE) {
            Attribution mem = MEM_CACHE.get(key);
            if (mem != null) {
                if (!mem.isEmpty()) sHitCount.incrementAndGet();
                return mem;
            }
        }
        if (ctx == null) return EMPTY;
        try {
            SQLiteDatabase db = getDb(ctx).getReadableDatabase();
            try (Cursor c = db.rawQuery(
                    "SELECT speaker, addressee, confidence FROM speaker_attr_cache WHERE book=? AND para_hash=? LIMIT 1",
                    new String[]{bookName == null ? "" : bookName.trim(), hash})) {
                if (c.moveToFirst()) {
                    String spk = c.getString(0);
                    String addr = c.getColumnCount() > 1 ? c.getString(1) : "";
                    String conf = c.getColumnCount() > 2 ? c.getString(2) : "";
                    if (spk != null && !spk.isEmpty()) {
                        Attribution a = new Attribution(spk, addr, conf);
                        synchronized (MEM_CACHE) {
                            MEM_CACHE.put(key, a);
                        }
                        sHitCount.incrementAndGet();
                        return a;
                    }
                }
            }
        } catch (Throwable t) {
            TtsDiagnostics.recordRuntimeWarning("SlidingWindowSpeakerCache", "dbRead:" + t.getClass().getSimpleName());
        }
        return EMPTY;
    }

    /** 仅对足够长、辨识度较高的台词启用纯文本兜底键，避免「嗯。」等短句跨场景误命中。 */
    static String plainFallbackHash(String paraText) {
        if (paraText == null) return "";
        String norm = WHITESPACE.matcher(paraText).replaceAll("").trim();
        if (norm.length() < PLAIN_FALLBACK_MIN_CHARS) return "";
        return "plain:" + paragraphHash(norm);
    }

    static void putCachedSpeaker(Context ctx, String bookName, String paraHash, String speaker) {
        putCachedAttribution(ctx, bookName, paraHash, new Attribution(speaker, "", "medium"));
    }

    static void putCachedAttribution(Context ctx, String bookName, String paraHash, Attribution attr) {
        if (paraHash == null || paraHash.isEmpty() || attr == null || attr.speaker.isEmpty()) return;
        String b = bookName == null ? "" : bookName.trim();
        String key = cacheKey(b, paraHash);
        synchronized (MEM_CACHE) {
            MEM_CACHE.put(key, attr);
        }
        if (ctx == null) return;
        try {
            SQLiteDatabase db = getDb(ctx).getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("book", b);
            cv.put("para_hash", paraHash);
            cv.put("speaker", attr.speaker);
            cv.put("addressee", attr.addressee);
            cv.put("confidence", attr.confidence);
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

    static void putPlainFallback(Context ctx, String bookName, String paraText, Attribution attr) {
        String ph = plainFallbackHash(paraText);
        if (ph.isEmpty() || attr == null || attr.speaker.isEmpty()) return;
        putCachedAttribution(ctx, bookName, ph, attr);
    }

    public static Set<String> scopePresentRoles(Set<String> knownRoles, String windowText, List<String> overlapLines) {
        return scopePresentRoles(knownRoles, windowText, overlapLines, null);
    }

    /**
     * fix88：当前滑窗与前情都未点名（如纯亲属/代词短对话）时，
     * 优先用近期活跃场景角色（recentSceneRoles）缩圈，不再随机抓全书 40 个无关角色。
     */
    public static Set<String> scopePresentRoles(Set<String> knownRoles, String windowText,
                                                List<String> overlapLines, java.util.Collection<String> recentSceneRoles) {
        Set<String> present = new java.util.LinkedHashSet<>();
        if (knownRoles == null || knownRoles.isEmpty()) return present;
        String text = windowText == null ? "" : windowText;
        Set<String> ovRoleSet = new HashSet<>();
        if (overlapLines != null) {
            for (String ol : overlapLines) {
                if (ol == null || ol.isEmpty()) continue;
                int colon = ol.indexOf(':');
                String head = colon > 0 ? ol.substring(0, colon).trim() : "";
                if (head.isEmpty()) continue;
                // fix134：前情行可能是「说话人→受话人: 文本」，双方都算在场
                for (String part : head.split("[→\\-]>|→|->")) {
                    String p = part.trim();
                    if (!p.isEmpty() && !LABEL_UNCERTAIN.equals(p) && !LABEL_NARRATOR.equals(p)) {
                        ovRoleSet.add(p);
                    }
                }
            }
        }
        for (String rn : knownRoles) {
            if (rn == null || rn.isEmpty()) continue;
            String pure = DialogueContextTracker.stripBookPrefix(rn);
            if (pure.isEmpty()) continue;
            if (text.contains(pure) || ovRoleSet.contains(pure)) {
                present.add(pure);
            }
        }
        if (present.isEmpty() && recentSceneRoles != null && !recentSceneRoles.isEmpty()) {
            Set<String> allowedPure = new HashSet<>();
            for (String rn : knownRoles) {
                String pure = DialogueContextTracker.stripBookPrefix(rn);
                if (!pure.isEmpty()) allowedPure.add(pure);
            }
            for (String sr : recentSceneRoles) {
                String pure = DialogueContextTracker.stripBookPrefix(sr);
                if (!pure.isEmpty() && allowedPure.contains(pure)) {
                    present.add(pure);
                }
            }
        }
        return present;
    }

    /** 兼容旧版：返回编号→说话人。 */
    public static Map<Integer, String> parseAttributionJson(String rawResponse, Set<String> knownRoles) {
        return parseAttributionJson(rawResponse, knownRoles, true);
    }

    public static Map<Integer, String> parseAttributionJson(String rawResponse, Set<String> knownRoles, boolean isFirstPerson) {
        Map<Integer, String> out = new TreeMap<>();
        Map<Integer, Attribution> full = parseAttributionObjects(rawResponse, knownRoles, isFirstPerson);
        for (Map.Entry<Integer, Attribution> e : full.entrySet()) {
            if (e.getValue() != null && !e.getValue().speaker.isEmpty()) {
                out.put(e.getKey(), e.getValue().speaker);
            }
        }
        return out;
    }

    /**
     * fix134：解析新结构化输出（speaker/addressee/confidence），并兼容旧版纯字符串输出。
     * 只接受已知角色名、"我"（仅第一人称）、"旁白"（仅说话人）、"不确定"，丢弃一切幻觉角色名。
     */
    public static Map<Integer, Attribution> parseAttributionObjects(String rawResponse, Set<String> knownRoles,
                                                                     boolean isFirstPerson) {
        Map<Integer, Attribution> out = new TreeMap<>();
        if (rawResponse == null || rawResponse.trim().isEmpty()) return out;
        String text = rawResponse.trim();
        int l = text.indexOf('{');
        int r = text.lastIndexOf('}');
        if (l >= 0 && r > l) {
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
                    Object rawVal = obj.opt(k);
                    String speaker = "";
                    String addressee = "";
                    String confidence = "medium";
                    if (rawVal instanceof JSONObject) {
                        JSONObject o = (JSONObject) rawVal;
                        speaker = safeOpt(o, "speaker");
                        addressee = safeOpt(o, "addressee");
                        confidence = safeOpt(o, "confidence").toLowerCase(Locale.ROOT);
                    } else if (rawVal instanceof String) {
                        // 旧版纯字符串：{"1":"张三"}
                        speaker = ((String) rawVal).trim();
                    } else {
                        continue;
                    }
                    putIfAllowed(out, idx, speaker, addressee, confidence, knownRoles, isFirstPerson);
                }
            } catch (Throwable ignored) {}
        }
        if (!out.isEmpty()) return out;

        // fix135：模型偶发把多个条目拼成 {"0":{...},{"1":{...}}}（缺一行键/大括号错位），
        // 或直接返回 [{...},{...}]；逐对象宽松提取，不能整包判 0 条。
        Matcher im = LOOSE_INDEXED_OBJECT.matcher(text);
        while (im.find()) {
            int idx;
            try {
                idx = Integer.parseInt(im.group(1));
            } catch (NumberFormatException ignored) {
                continue;
            }
            Map<String, String> fields = parseLooseFields(im.group(2));
            putIfAllowed(out, idx, fields.get("speaker"), fields.get("addressee"),
                    fields.get("confidence"), knownRoles, isFirstPerson);
        }
        if (out.isEmpty()) {
            Matcher sm = LOOSE_INDEXED_STRING.matcher(text);
            while (sm.find()) {
                int idx;
                try {
                    idx = Integer.parseInt(sm.group(1));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                putIfAllowed(out, idx, sm.group(2), "", "medium", knownRoles, isFirstPerson);
            }
        }
        if (out.isEmpty()) {
            int arrayStart = text.indexOf('[');
            int arrayEnd = text.lastIndexOf(']');
            if (arrayStart >= 0 && arrayEnd > arrayStart) {
                int idx = 0;
                int pos = arrayStart + 1;
                while (pos < arrayEnd) {
                    int ob = text.indexOf('{', pos);
                    if (ob < 0 || ob >= arrayEnd) break;
                    int oe = text.indexOf('}', ob + 1);
                    if (oe < 0 || oe > arrayEnd) break;
                    String body = text.substring(ob + 1, oe);
                    Map<String, String> fields = parseLooseFields(body);
                    putIfAllowed(out, idx, fields.get("speaker"), fields.get("addressee"),
                            fields.get("confidence"), knownRoles, isFirstPerson);
                    idx++;
                    pos = oe + 1;
                }
            }
        }
        return out;
    }

    private static Map<String, String> parseLooseFields(String body) {
        Map<String, String> fields = new HashMap<>();
        if (body == null) return fields;
        Matcher fm = LOOSE_FIELD.matcher(body);
        while (fm.find()) {
            String key = fm.group(1);
            String val = fm.group(2) == null ? "" : fm.group(2).trim();
            if (!val.isEmpty()) fields.put(key, val);
        }
        return fields;
    }

    private static void putIfAllowed(Map<Integer, Attribution> out, int idx, String speaker,
                                     String addressee, String confidence, Set<String> knownRoles,
                                     boolean isFirstPerson) {
        String spk = speaker == null ? "" : speaker.trim();
        if (spk.isEmpty()) return;
        spk = resolveAllowedSpeaker(spk, knownRoles, isFirstPerson);
        if (spk.isEmpty()) return;
        String addr = addressee == null ? "" : addressee.trim();
        if (!isAllowedAddressee(addr, spk, knownRoles, isFirstPerson)) {
            String normalizedAddr = resolveAllowedSpeaker(addr, knownRoles, isFirstPerson);
            addr = isAllowedAddressee(normalizedAddr, spk, knownRoles, isFirstPerson) ? normalizedAddr : "";
        }
        if (!"不确定".equals(addr) && !addr.isEmpty() && !isAllowedAddressee(addr, spk, knownRoles, isFirstPerson)) addr = "";
        String conf = confidence == null ? "" : confidence.trim().toLowerCase(Locale.ROOT);
        if (!"high".equals(conf) && !"medium".equals(conf) && !"low".equals(conf)) conf = "medium";
        out.put(idx, new Attribution(spk, addr, conf));
    }

    /** fix137：模型偶尔输出「秦寿说」「秦寿（秦某）」或带引号的名字，先精确匹配，再做受控前缀归一。 */
    private static String resolveAllowedSpeaker(String raw, Set<String> knownRoles, boolean isFirstPerson) {
        String spk = raw == null ? "" : raw.trim();
        while (spk.length() >= 2) {
            char f = spk.charAt(0), l = spk.charAt(spk.length() - 1);
            if ("\"“”'「」『』".indexOf(f) >= 0) spk = spk.substring(1);
            else if ("\"“”'」』".indexOf(l) >= 0) spk = spk.substring(0, spk.length() - 1);
            else break;
        }
        spk = spk.trim();
        if (isAllowedSpeaker(spk, knownRoles, isFirstPerson)) return spk;
        if (knownRoles != null && spk.length() >= 2) {
            String best = "";
            for (String r : knownRoles) {
                if (r == null || r.length() < 2) continue;
                if (spk.startsWith(r) && spk.length() - r.length() <= 3 && r.length() > best.length()) {
                    best = r;
                }
            }
            if (!best.isEmpty()) return best;
        }
        return "";
    }

    private static String safeOpt(JSONObject o, String key) {
        try {
            String v = o.optString(key, "");
            return v == null ? "" : v.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean isAllowedSpeaker(String val, Set<String> knownRoles, boolean isFirstPerson) {
        if (val == null || val.isEmpty()) return false;
        return (isFirstPerson && LABEL_SELF.equals(val))
                || LABEL_NARRATOR.equals(val)
                || LABEL_UNCERTAIN.equals(val)
                || (knownRoles != null && knownRoles.contains(val));
    }

    private static boolean isAllowedAddressee(String val, String speaker, Set<String> knownRoles, boolean isFirstPerson) {
        if (val == null || val.isEmpty()) return false;
        if (LABEL_UNCERTAIN.equals(val)) return true;
        if (LABEL_NARRATOR.equals(val)) return false;
        if (!isAllowedSpeaker(val, knownRoles, isFirstPerson)) return false;
        // 受话人不能等于说话人；自言自语/独白直接留空，避免 UI 显示“张三→张三”
        return !val.equals(speaker);
    }

    public static void scheduleWindowAnalysis(final Context ctx, final String bookName,
                                              final List<String> paragraphs, final Set<String> knownRoles) {
        scheduleWindowAnalysis(ctx, bookName, paragraphs, knownRoles, false);
    }

    public static void scheduleWindowAnalysis(final Context ctx, final String bookName,
                                              final List<String> paragraphs, final Set<String> knownRoles,
                                              final boolean isFirstPerson) {
        scheduleWindowAnalysis(ctx, bookName, paragraphs, knownRoles, isFirstPerson, null);
    }

    public static void scheduleWindowAnalysis(final Context ctx, final String bookName,
                                              final List<String> paragraphs, final Set<String> knownRoles,
                                              final boolean isFirstPerson,
                                              final java.util.Collection<String> recentSceneRoles) {
        scheduleWindowAnalysis(ctx, bookName, paragraphs, knownRoles, isFirstPerson, recentSceneRoles, "");
    }

    /**
     * fix162：窗口因字数预算没装进任何历史段时，第一条“当前段”的缓存键必须以真实上一段为前文，
     * 否则 AI 回写用空前文做 hash、逐句读取用真实前文做 hash，永远错位（真机表现为 请求27/命中0）。
     */
    public static void scheduleWindowAnalysis(final Context ctx, final String bookName,
                                              final List<String> paragraphs, final Set<String> knownRoles,
                                              final boolean isFirstPerson,
                                              final java.util.Collection<String> recentSceneRoles,
                                              final String initialPrev) {
        scheduleWindowAnalysis(ctx, bookName, paragraphs, knownRoles, isFirstPerson
                , recentSceneRoles, initialPrev, -1);
    }

    /**
     * fix164：只回写“当前批”的对白，不把模型顺手答出的历史行当成新结果；
     * 历史行 key 已带各自旧前文，写进来也不会被再次查到，只会造成“成功 +N 条、命中 0”。
     */
    public static void scheduleWindowAnalysis(final Context ctx, final String bookName,
                                              final List<String> paragraphs, final Set<String> knownRoles,
                                              final boolean isFirstPerson,
                                              final java.util.Collection<String> recentSceneRoles,
                                              final String initialPrev, final int currentTailCount) {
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
        String runningPrev = initialPrev == null ? "" : initialPrev.trim();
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
                            && getMemCachedSpeakerWithContext(bookKey, prevTexts.get(i), wt).isEmpty()) {
                        dbHasUncachedDialogue = true;
                    }
                }
                if (!dbHasUncachedDialogue) return;
                String winText = winTextSb.toString();
                List<String> overlapSnap = new ArrayList<>();
                synchronized (LAST_WINDOW_OVERLAP) {
                    List<String> overlap = LAST_WINDOW_OVERLAP.get(bookKey);
                    if (overlap != null && !overlap.isEmpty()) {
                        overlapSnap.addAll(overlap);
                    }
                }
                Set<String> presentRoles = scopePresentRoles(rolesCopy, winText, overlapSnap, recentSceneRoles);
                Set<String> allowedForParse = presentRoles.isEmpty() ? rolesCopy : presentRoles;
                StringBuilder prompt = new StringBuilder();
                if (!presentRoles.isEmpty()) {
                    prompt.append("本段出现角色（仅限从中选择）：");
                    int rc = 0;
                    for (String rn : presentRoles) {
                        if (rc++ >= 40) break;
                        prompt.append(rn).append("、");
                    }
                    prompt.append("\n");
                } else if (!rolesCopy.isEmpty()) {
                    prompt.append("已知角色：");
                    int rc = 0;
                    for (String rn : rolesCopy) {
                        if (rn == null || rn.isEmpty()) continue;
                        if (rc++ >= 40) break;
                        prompt.append(rn).append("、");
                    }
                    prompt.append("\n");
                }
                // fix134：近期结构化场景记忆（谁→谁），比纯片段更能帮助判断短应答/称谓
                String sceneMem = DialogueSceneMemory.formatForPrompt(bookKey, 12, 1000);
                if (sceneMem != null && !sceneMem.isEmpty()) {
                    prompt.append("[近期对话记忆，按发生先后排列，仅供判断，不要输出]\n")
                            .append(sceneMem).append("\n");
                }
                if (!overlapSnap.isEmpty()) {
                    prompt.append("[上次窗口尾部前情，不要输出行号]\n");
                    for (String ol : overlapSnap) {
                        prompt.append(ol).append("\n");
                    }
                }
                // fix168：历史行只作前情参考、不再编号；只给“当前批”编号（从 0 开始）。
                // 真机曾出现 成功(+10条/当前0)：模型把上下文里的历史对白也逐条输出，1024 token 还没写到末尾当前句就被截断。
                final int curStart = currentTailCount >= 0 && currentTailCount < window.size()
                        ? window.size() - currentTailCount : 0;
                if (curStart > 0) {
                    prompt.append("[前情参考，仅帮助判断，不要输出]\n");
                    for (int i = 0; i < curStart; i++) {
                        prompt.append("- ").append(window.get(i)).append("\n");
                    }
                }
                prompt.append("请仅对下列编号行中有引号的对白句判断说话人和受话人，返回 JSON 对象（键为行号，值形如 {\"speaker\":\"说话人\",\"addressee\":\"受话人\",\"confidence\":\"high|medium|low\"}）。speaker/addressee 只能取上方候选角色名、我、旁白、不确定，addressee 不能用旁白且不能与 speaker 相同；不要解释，不要复述原文：\n");
                for (int i = curStart; i < window.size(); i++) {
                    prompt.append(i - curStart).append(": ").append(window.get(i)).append("\n");
                }
                String sys = buildSystemPrompt(isFirstPerson);
                sLastReqMs = System.currentTimeMillis();
                sReqCount.incrementAndGet();
                sLastStatus = "请求中";
                String resp = AiConfigHelper.chatCompletion(appCtx, sys, prompt.toString(), 1024);
                Map<Integer, Attribution> parsedRaw = parseAttributionObjects(resp, allowedForParse, isFirstPerson);
                // fix137：scopePresentRoles 只收“窗口里字面出现过”的角色，间接叙述/代词场景容易漏掉真说话人；
                // 缩圈内一条都收不到时，退回全书角色库再解析一次（仍是可信角色库白名单，不放幻觉名）。
                if (parsedRaw.isEmpty() && !allowedForParse.equals(rolesCopy) && !rolesCopy.isEmpty()) {
                    parsedRaw = parseAttributionObjects(resp, rolesCopy, isFirstPerson);
                }
                // fix168：把模型返回的“当前批局部行号”映射回窗口全局下标；兼容模型仍按全局/1-based 返回。
                Map<Integer, Attribution> parsed = mapCurrentWindowAttributions(parsedRaw, curStart, window.size());
                List<String> nextOverlap = new ArrayList<>();
                int writtenCurrent = 0;
                for (int idx = curStart; idx < hashes.size(); idx++) {
                    Attribution a = parsed.get(idx);
                    if (a == null || a.speaker.isEmpty()) continue;
                    putCachedAttribution(appCtx, bookKey, hashes.get(idx), a);
                    putPlainFallback(appCtx, bookKey, window.get(idx), a);
                    writtenCurrent++;
                    sWrittenCurrentCount.incrementAndGet();
                    if (!LABEL_UNCERTAIN.equals(a.speaker) && !LABEL_NARRATOR.equals(a.speaker)) {
                        String snip = window.get(idx);
                        if (snip.length() > 56) snip = snip.substring(0, 56) + "…";
                        String head = a.speaker;
                        if (!a.addressee.isEmpty() && !LABEL_UNCERTAIN.equals(a.addressee)) {
                            head += "→" + a.addressee;
                        }
                        nextOverlap.add(head + ": " + snip);
                    }
                }
                sConsecErrs.set(0);
                sCooldownUntilMs = 0L;
                if (parsed.isEmpty()) {
                    String rawSnip = resp == null ? "null" : resp.replace('\r', ' ').replace('\n', ' ').trim();
                    if (rawSnip.length() > 140) rawSnip = rawSnip.substring(0, 140) + "…";
                    sLastStatus = "返回0条有效归因(候选" + rolesCopy.size() + "个)"
                            + (rawSnip.isEmpty() ? "" : " 原文=" + rawSnip);
                    // fix135：AI 滑窗是内部归因任务，不是 TTS 引擎；不再写入引擎健康/合成记录，避免污染「SlidingWindow 0/1 失败」
                    // fix137：把原文片段带进状态栏，便于直接定位是格式漂移还是白名单拒绝
                } else {
                    sLastStatus = "成功(+" + parsed.size() + "条/当前" + writtenCurrent + ")";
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

    /**
     * fix168：滑窗提示词只给当前批编号（0..currentCount-1），历史行不编号。
     * 这里把返回键映射回窗口全局下标，兼容三种实际返回：局部 0-based、全局下标、局部 1-based；
     * 落在历史区间或越界的键一律丢弃，避免“解析到 10 条但当前写入 0 条”。
     */
    static Map<Integer, Attribution> mapCurrentWindowAttributions(Map<Integer, Attribution> parsed,
                                                                   int currentStart, int windowSize) {
        Map<Integer, Attribution> out = new TreeMap<>();
        if (parsed == null || parsed.isEmpty() || windowSize <= 0) return out;
        int start = Math.max(0, Math.min(currentStart, windowSize));
        int count = windowSize - start;
        // fix170：先看整张 map 的键集合判断编号模式，再统一映射。
        // 以前逐键判断会让 count=2、{1,2} 的 1-based 返回撞到同一个 start+1；
        // 模型只要返回过 1-based，就必须整体按 1-based 处理，不能一半 0-based 一半 1-based。
        boolean hasLocalZeroKey = parsed.containsKey(0);
        boolean hasLocalOneBasedMax = false;
        if (!hasLocalZeroKey) {
            for (Integer key : parsed.keySet()) {
                if (key == null) continue;
                int k = key;
                boolean outsideGlobal = !(start > 0 && k >= start && k < windowSize);
                if (k == count && outsideGlobal) {
                    hasLocalOneBasedMax = true;
                    break;
                }
            }
        }
        for (Map.Entry<Integer, Attribution> e : parsed.entrySet()) {
            if (e == null || e.getValue() == null || e.getKey() == null) continue;
            int k = e.getKey();
            int target = -1;
            boolean isGlobal = start > 0 && k >= start && k < windowSize;
            if (isGlobal) {
                target = k;                                             // 全局窗口下标
            } else if (k == 0) {
                target = start;                                         // 局部 0-based 第一行
            } else if (hasLocalOneBasedMax && k >= 1 && k <= count) {
                target = start + k - 1;                                 // 局部 1-based
            } else if (k >= 0 && k < count) {
                target = start + k;                                     // 局部 0-based
            }
            if (target >= start && target < windowSize) {
                Attribution prev = out.get(target);
                if (prev == null) out.put(target, e.getValue());
            }
        }
        return out;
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
            super(ctx, "sliding_speaker_cache.db", null, 2);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS speaker_attr_cache ("
                    + "book TEXT NOT NULL,"
                    + "para_hash TEXT NOT NULL,"
                    + "speaker TEXT NOT NULL,"
                    + "addressee TEXT NOT NULL DEFAULT '',"
                    + "confidence TEXT NOT NULL DEFAULT 'medium',"
                    + "updated_at INTEGER NOT NULL,"
                    + "PRIMARY KEY(book, para_hash))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_sac_time ON speaker_attr_cache(updated_at)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            // fix134：v1→v2 原地加列，保留旧说话人缓存（受话人为空，后续命中会补分析）
            if (oldVersion < 2) {
                try {
                    db.execSQL("ALTER TABLE speaker_attr_cache ADD COLUMN addressee TEXT NOT NULL DEFAULT ''");
                } catch (Throwable ignored) {}
                try {
                    db.execSQL("ALTER TABLE speaker_attr_cache ADD COLUMN confidence TEXT NOT NULL DEFAULT 'medium'");
                } catch (Throwable ignored) {}
            }
        }
    }
}