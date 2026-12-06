package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.text.TextUtils;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 后台边读边静默自动分析器（可选开关，默认关闭）：
 * - 在 TTSService.onSynthesizeText 触发时以零阻塞方式将朗读文本追加进滑动窗口（最多保留 3500 字）。
 * - 累积足够新文本且超过冷却时间后，在单线程后台线程池中静默识别未入表的新出场角色（有 AI Key 时优先 AI，否则纯本地规则）。
 * - 自动按性别与声音池均衡选音，写入原生 VoicePair 表并同步更新内存缓存 O6.j.d，后续章节立即生效。
 */
public final class BackgroundRoleAnalyzer {

    public static final String KEY_AUTO_BOOK_PREFIX = "ai_auto_book_prefix";
    private static final int MAX_BUFFER_CHARS = 3500;
    private static final int MIN_TRIGGER_LEN = 300;
    private static final int STEP_CHARS_NORMAL = 700;
    private static final int STEP_CHARS_DIALOGUE = 260;
    private static final long COOLDOWN_MS = 15_000L;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final StringBuilder BUFFER = new StringBuilder();
    private static int sCharsSinceLast = 0;
    private static long sLastRunMs = 0L;

    private static final Pattern DIALOGUE_CUE_BEFORE = Pattern.compile(
            "([\\u4e00-\\u9fa5]{2,4})(?:笑着|冷笑|轻声|低声|大声|怒|叹|微)?(?:说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|冷声道|沉声道|轻声道|道|说|问|喊|叫|叹)[：:，,]?[“\"「]"
    );
    private static final Pattern DIALOGUE_CUE_AFTER = Pattern.compile(
            "[”\"」][，,]?([\\u4e00-\\u9fa5]{2,4})(?:说道|问道|笑道|答道|回道|喊道|叫道|冷声道|沉声道|道|说|问)"
    );
    private static final Pattern STOP_NAMES = Pattern.compile(
            "^(?:他们|她们|我们|你们|自己|众人|大家|别人|有人|无人|此时|这时|那人|此人|什么|怎么|为什么|因为|所以|但是|可是|不过|然而|如果|虽然|已经|正在|忽然|突然|连忙|立刻|马上|顿时|只见|听见|看见|说道|问道|笑道|冷笑|一声|片刻|随后|接着)$"
    );

    private static final class PoolVoice {
        String id;
        String gender = "unknown";
        boolean isOnline;
    }

    private static final class FoundRole {
        String name;
        String gender = "unknown";
        List<String> aliases = new ArrayList<>();
    }

    private BackgroundRoleAnalyzer() {}

    public static void onUtterance(Context ctx, String text) {
        if (ctx == null || TextUtils.isEmpty(text)) return;
        if (!AudioPostProcessCallback.isAutoRoleAnalyzeEnabled(ctx)) return;
        String clean = text.trim();
        if (clean.length() < 8) return;

        final String snapshot;
        synchronized (BUFFER) {
            if (BUFFER.length() > 0) BUFFER.append('\n');
            BUFFER.append(clean);
            if (BUFFER.length() > MAX_BUFFER_CHARS) {
                BUFFER.delete(0, BUFFER.length() - MAX_BUFFER_CHARS);
            }
            sCharsSinceLast += clean.length();

            boolean hasQuote = clean.contains("“") || clean.contains("\"") || clean.contains("「");
            int threshold = hasQuote ? STEP_CHARS_DIALOGUE : STEP_CHARS_NORMAL;
            long now = System.currentTimeMillis();
            if (BUFFER.length() < MIN_TRIGGER_LEN || sCharsSinceLast < threshold) return;
            if ((now - sLastRunMs) < COOLDOWN_MS) return;
            if (!RUNNING.compareAndSet(false, true)) return;

            sCharsSinceLast = 0;
            sLastRunMs = now;
            snapshot = BUFFER.toString();
        }

        final Context appCtx = ctx.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                analyzeAndAssign(appCtx, snapshot);
            } catch (Throwable ignored) {
            } finally {
                RUNNING.set(false);
            }
        });
    }

    private static void analyzeAndAssign(Context ctx, String sample) {
        List<PoolVoice> pool = loadPoolVoices(ctx);
        if (pool.isEmpty()) return;

        Map<String, String> existing = loadExistingRoles();
        List<FoundRole> candidates = null;

        if (AiConfigHelper.isConfigured(ctx) && !TextUtils.isEmpty(AiConfigHelper.getApiKey(ctx)) && sample.length() >= 800) {
            try {
                candidates = analyzeWithAi(ctx, sample);
            } catch (Throwable ignored) {}
        }
        if (candidates == null || candidates.isEmpty()) {
            candidates = analyzeLocally(sample);
        }
        if (candidates == null || candidates.isEmpty()) return;

        SharedPreferences sp = ctx.getSharedPreferences(AudioPostProcessCallback.PREFS_NAME, Context.MODE_PRIVATE);
        String prefix = sp.getString(KEY_AUTO_BOOK_PREFIX, "自动");
        if (TextUtils.isEmpty(prefix)) prefix = "自动";
        prefix = prefix.replace("+", "").trim();
        if (TextUtils.isEmpty(prefix)) prefix = "自动";

        Set<String> usedVoices = new LinkedHashSet<>(existing.values());
        List<FoundRole> toSave = new ArrayList<>();
        Map<String, String> assignedMap = new LinkedHashMap<>();

        for (FoundRole r : candidates) {
            if (r == null || TextUtils.isEmpty(r.name)) continue;
            if (isAlreadyAssigned(existing, prefix, r.name, r.aliases)) continue;
            PoolVoice picked = pickBalancedVoice(pool, r.gender, usedVoices);
            if (picked == null || TextUtils.isEmpty(picked.id)) continue;
            usedVoices.add(picked.id);
            toSave.add(r);
            assignedMap.put(r.name, picked.id);
        }
        if (toSave.isEmpty()) return;

        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Constructor<?> ctor = vpCls.getConstructor(String.class, String.class);
            Method addMethod = vpCls.getMethod("add", vpCls);

            Object memCache = null;
            Method cachePut = null;
            try {
                memCache = Class.forName("O6.j").getField("d").get(null);
                cachePut = Class.forName("com.google.common.cache.Cache").getMethod("put", Object.class, Object.class);
            } catch (Throwable ignored) {}

            for (FoundRole r : toSave) {
                String voiceId = assignedMap.get(r.name);
                if (TextUtils.isEmpty(voiceId)) continue;
                String key = r.name.contains("+") ? r.name : (prefix + "+" + r.name);
                addMethod.invoke(null, ctor.newInstance(key, voiceId));
                if (memCache != null && cachePut != null) {
                    try { cachePut.invoke(memCache, key, voiceId); } catch (Throwable ignored) {}
                }
                for (String al : r.aliases) {
                    if (!TextUtils.isEmpty(al) && !isAlreadyAssigned(existing, prefix, al, null)) {
                        String alKey = al.contains("+") ? al : (prefix + "+" + al);
                        addMethod.invoke(null, ctor.newInstance(alKey, voiceId));
                        if (memCache != null && cachePut != null) {
                            try { cachePut.invoke(memCache, alKey, voiceId); } catch (Throwable ignored) {}
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isAlreadyAssigned(Map<String, String> existing, String prefix, String name, List<String> aliases) {
        if (existing.containsKey(prefix + "+" + name) || existing.containsKey(name)) return true;
        if (aliases != null) {
            for (String al : aliases) {
                if (existing.containsKey(prefix + "+" + al) || existing.containsKey(al)) return true;
            }
        }
        for (String k : existing.keySet()) {
            if (k == null) continue;
            int plus = k.indexOf('+');
            String kName = (plus >= 0 && plus + 1 < k.length()) ? k.substring(plus + 1) : k;
            if (kName.contains("*") || kName.contains("|") || kName.contains("[") || kName.contains("(")) {
                try {
                    if (Pattern.compile(kName).matcher(name).matches()) return true;
                } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    private static List<FoundRole> analyzeWithAi(Context ctx, String sample) throws Exception {
        String sys = "你是小说配音角色提取助手。只返回纯JSON数组，不要解释。每个元素格式："
                + "{\"name\":\"人物主名\",\"aliases\":[\"别名\"],\"gender\":\"male|female|unknown\"}";
        String user = "从以下小说片段中提取有对话出场的主要人物（最多12个，合并同一人别名）：\n\n" + sample;
        String resp = AiConfigHelper.chatCompletion(ctx, sys, user, 800);
        if (TextUtils.isEmpty(resp)) return null;
        int start = resp.indexOf('[');
        int end = resp.lastIndexOf(']');
        if (start < 0 || end <= start) return null;
        JSONArray arr = new JSONArray(resp.substring(start, end + 1));
        List<FoundRole> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String name = obj.optString("name", "").trim();
            if (name.length() < 2 || name.length() > 6 || STOP_NAMES.matcher(name).matches()) continue;
            FoundRole r = new FoundRole();
            r.name = name;
            r.gender = obj.optString("gender", "unknown");
            JSONArray alArr = obj.optJSONArray("aliases");
            if (alArr != null) {
                for (int j = 0; j < alArr.length(); j++) {
                    String al = alArr.optString(j, "").trim();
                    if (!TextUtils.isEmpty(al) && !al.equals(name)) r.aliases.add(al);
                }
            }
            out.add(r);
        }
        return out;
    }

    private static List<FoundRole> analyzeLocally(String sample) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Matcher m1 = DIALOGUE_CUE_BEFORE.matcher(sample);
        while (m1.find()) {
            String n = m1.group(1);
            if (isValidRoleName(n)) counts.put(n, counts.getOrDefault(n, 0) + 1);
        }
        Matcher m2 = DIALOGUE_CUE_AFTER.matcher(sample);
        while (m2.find()) {
            String n = m2.group(1);
            if (isValidRoleName(n)) counts.put(n, counts.getOrDefault(n, 0) + 1);
        }
        List<FoundRole> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            FoundRole r = new FoundRole();
            r.name = e.getKey();
            r.gender = inferRoleGenderFromContext(sample, r.name);
            out.add(r);
            if (out.size() >= 12) break;
        }
        return out;
    }

    private static boolean isValidRoleName(String n) {
        if (TextUtils.isEmpty(n) || n.length() < 2 || n.length() > 4) return false;
        return !STOP_NAMES.matcher(n).matches();
    }

    private static String inferRoleGenderFromContext(String sample, String name) {
        if (name.matches(".*(娘|婆|姑|姨|姐|妹|妃|后|姬|夫人|小姐|姑娘|丫头).*")) return "female";
        if (name.matches(".*(爷|叔|伯|公|郎|哥|弟|兄|少爷|公子|大夫|大人|皇帝|王爷).*")) return "male";
        int femScore = 0, maleScore = 0;
        int idx = 0;
        while ((idx = sample.indexOf(name, idx)) >= 0) {
            int end = Math.min(sample.length(), idx + name.length() + 28);
            String win = sample.substring(idx, end);
            if (win.contains("她") || win.contains("姑娘") || win.contains("小姐") || win.contains("夫人")) femScore++;
            if (win.contains("他") || win.contains("公子") || win.contains("少爷") || win.contains("大人")) maleScore++;
            idx += name.length();
        }
        if (femScore > maleScore) return "female";
        if (maleScore > femScore) return "male";
        return "unknown";
    }

    private static PoolVoice pickBalancedVoice(List<PoolVoice> pool, String requiredGender, Set<String> used) {
        List<PoolVoice> match = new ArrayList<>();
        if (!"unknown".equalsIgnoreCase(requiredGender)) {
            for (PoolVoice pv : pool) {
                if (requiredGender.equalsIgnoreCase(pv.gender)) match.add(pv);
            }
        }
        if (match.isEmpty()) match = pool;
        for (PoolVoice pv : match) {
            if (!used.contains(pv.id)) return pv;
        }
        return match.get(used.size() % match.size());
    }

    private static Map<String, String> loadExistingRoles() {
        Map<String, String> map = new LinkedHashMap<>();
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    String v = (String) vpCls.getField("voice").get(item);
                    if (!TextUtils.isEmpty(p) && !TextUtils.isEmpty(v)) {
                        map.put(p, v);
                        int plus = p.indexOf('+');
                        if (plus >= 0 && plus + 1 < p.length()) {
                            String pure = p.substring(plus + 1);
                            if (!map.containsKey(pure)) map.put(pure, v);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return map;
    }

    private static List<PoolVoice> loadPoolVoices(Context ctx) {
        List<PoolVoice> list = new ArrayList<>();
        String[] dbNames = ctx.databaseList();
        if (dbNames == null) return list;
        for (String dbName : dbNames) {
            if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
            File dbFile = ctx.getDatabasePath(dbName);
            if (dbFile == null || !dbFile.exists()) continue;
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY)) {
            Map<String, String> spkGender = new HashMap<>();
            Map<String, Boolean> spkOnline = new HashMap<>();
            String spkTbl = findTableWithColumns(db, "id", "name", "type");
            if (spkTbl != null) {
                try (Cursor cs = db.rawQuery("SELECT `id`, `name`, `group`, `gender`, `type` FROM `" + spkTbl + "`", null)) {
                    while (cs.moveToNext()) {
                        String sid = cs.getString(0);
                        String sname = cs.getString(1);
                        String grp = cs.getString(2);
                        int g = cs.getInt(3);
                        if (!TextUtils.isEmpty(sid)) {
                            spkGender.put(sid, inferVoiceGender(!TextUtils.isEmpty(sname) ? sname : sid, grp, g));
                            spkOnline.put(sid, cs.getInt(4) != 0);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            String viTbl = findTableWithColumns(db, "id", "group", "activate");
            String actCol = "activate";
            if (viTbl == null) {
                viTbl = findTableWithColumns(db, "id", "group", "enable");
                actCol = "enable";
            }
            if (viTbl != null) {
                try (Cursor c = db.rawQuery("SELECT `id`, `group` FROM `" + viTbl + "` WHERE `" + actCol + "` = 1", null)) {
                    while (c.moveToNext()) {
                        String id = c.getString(0);
                        String grp = c.getString(1);
                        if (!TextUtils.isEmpty(id)) {
                            PoolVoice pv = new PoolVoice();
                            pv.id = id;
                            pv.gender = spkGender.containsKey(id) ? spkGender.get(id) : inferVoiceGender(id, grp, 0);
                            Boolean on = spkOnline.get(id);
                            pv.isOnline = on != null && on;
                            list.add(pv);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (list.isEmpty() && spkTbl != null) {
                for (Map.Entry<String, String> e : spkGender.entrySet()) {
                    PoolVoice pv = new PoolVoice();
                    pv.id = e.getKey();
                    pv.gender = e.getValue();
                    Boolean on = spkOnline.get(pv.id);
                    pv.isOnline = on != null && on;
                    list.add(pv);
                }
            }
                if (!list.isEmpty()) break;
            } catch (Throwable ignored) {}
        }
        return list;
    }

    private static String inferVoiceGender(String name, String group, int dbGender) {
        if (group != null) {
            if (group.matches(".*(女|姐|妹|娘|婆|姑|姨|萝莉|御姐|少女|女神).*")) return "female";
            if (group.matches(".*(男|叔|爷|哥|少|伯|弟|公|正太|大叔|青年|老者).*") && !group.contains("女")) return "male";
        }
        if (dbGender == 2) return "female";
        if (dbGender == 1) return "male";
        String low = ((name != null ? name : "") + " " + (group != null ? group : "")).toLowerCase();
        if (low.matches(".*(xiaoxiao|xiaoyi|xiaochen|xiaohan|xiaomo|xiaorui|xiaoshuang|xiaoxuan|xiaoyan|xiaoyou|xiaozhen|晓|丽|欣|灵|琴|璃|雯|婷|娜|静|敏|雪|梦|瑶|蕾|婉|娇|甜|女|姐|妹|姑|娘|婆).*")) return "female";
        if (low.matches(".*(yunxi|yunyang|yunyi|yunjian|yunze|yunfeng|yunhao|云希|云扬|云健|阿龙|忠祥|逍遥|男|叔|爷|哥|少|老|道|博|宇|杰|强|磊|刚|伟).*")) return "male";
        return "unknown";
    }

    private static File findAppDbFile(Context ctx) {
        String[] names = ctx.databaseList();
        if (names == null) return null;
        for (String n : names) {
            if (n != null && !n.endsWith("-wal") && !n.endsWith("-shm") && !n.endsWith("-journal")) {
                File f = ctx.getDatabasePath(n);
                if (f != null && f.exists()) {
                    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
                         Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
                        while (c.moveToNext()) {
                            String tbl = c.getString(0);
                            if (tableHasColumns(db, tbl, "person", "voice")) return f;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static String findTableWithColumns(SQLiteDatabase db, String... cols) {
        try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
            while (c.moveToNext()) {
                String tbl = c.getString(0);
                if (tableHasColumns(db, tbl, cols)) return tbl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean tableHasColumns(SQLiteDatabase db, String tbl, String... cols) {
        Set<String> set = new LinkedHashSet<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(`" + tbl + "`)", null)) {
            while (c.moveToNext()) set.add(c.getString(1));
        } catch (Throwable ignored) {
            return false;
        }
        for (String col : cols) {
            if (!set.contains(col)) return false;
        }
        return true;
    }
}