package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;
import org.nobody.multitts.cloud.core.CoreKernel;
import org.nobody.multitts.cloud.core.VoicePoolStore;
import org.nobody.multitts.cloud.core.EngineCatalog;

/**
 * 音色元数据持久化缓存表（voice_meta）：
 * - Key: voice value / id
 * - 优先级：人工覆盖(manual) > 宿主原生字段(native) > 已缓存推断(guess) > 首次关键词推断
 * - 避免每次读声音池都重跑正则猜测，并支持 UI 标记「待确认(guess)」及人工修正
 */
public final class VoiceMetaStore {

    private static final String PREF_NAME = "cloud_tts_prefs";
    private static final String KEY_META_JSON = "voice_meta_store_v1";
    private static final String KEY_PROBE_EMPTY_IDS = "voice_meta_probe_empty_ids_v1";
    private static final String KEY_PROBE_CURSOR = "voice_meta_probe_cursor_v1";
    /** fix125：用户在校对页删除过的音色墓碑；引擎 speaker 表仍保留内置音色时也不得再自动种回元数据。 */
    private static final String KEY_DELETED_IDS = "voice_meta_deleted_ids_v1";

    public static final String SRC_MANUAL = "manual";
    public static final String SRC_NATIVE = "native";
    public static final String SRC_GUESS = "guess";
    /** fix45：词典核对确认（引擎 + 唯一 id 对上了）。 */
    public static final String SRC_DICT = "dict";

    public static final class Meta {
        public final String gender;      // "male" / "female" / ""
        public final String ageGroup;    // "child" / "teen" / "young" / "middle" / "elder" / ""
        public final String source;      // SRC_MANUAL / SRC_NATIVE / SRC_GUESS
        public final long updatedAt;
        public final String displayName; // 可选中文显示名
        public final String tags;        // 逗号分隔的标准声色标签，如 "低沉,沉稳"
        public final String tagSource;   // "manual" / "gemini" / "acoustic" / "keyword" / ""
        public final String alias;       // 可逆特色显示别名（绝不覆盖 displayName 与 voiceId）

        Meta(String gender, String ageGroup, String source, long updatedAt, String displayName) {
            this(gender, ageGroup, source, updatedAt, displayName, "", "", "");
        }

        Meta(String gender, String ageGroup, String source, long updatedAt, String displayName,
             String tags, String tagSource) {
            this(gender, ageGroup, source, updatedAt, displayName, tags, tagSource, "");
        }

        Meta(String gender, String ageGroup, String source, long updatedAt, String displayName,
             String tags, String tagSource, String alias) {
            this.gender = gender == null ? "" : gender;
            this.ageGroup = ageGroup == null ? "" : ageGroup;
            this.source = source == null ? SRC_GUESS : source;
            this.updatedAt = updatedAt;
            this.displayName = displayName == null ? "" : displayName;
            this.tags = tags == null ? "" : tags;
            this.tagSource = tagSource == null ? "" : tagSource;
            this.alias = alias == null ? "" : alias;
        }
    }

    private static final Map<String, Meta> MEM = new HashMap<>();
    /** fix125：已删除音色 ID 墓碑集合（与 MEM 一样常驻内存，并持久化到 SharedPreferences）。 */
    private static final Set<String> DELETED = new LinkedHashSet<>();
    private static volatile boolean sLoaded = false;
    private static volatile boolean sDirty = false;

    private VoiceMetaStore() {}

    private static synchronized void ensureLoaded(Context ctx) {
        if (sLoaded || ctx == null) return;
        sLoaded = true;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            // fix125：先读删除墓碑，再载入元数据；已被删除的 ID 不得因旧缓存/引擎表重新出现
            String delRaw = sp.getString(KEY_DELETED_IDS, "");
            if (!TextUtils.isEmpty(delRaw)) {
                for (String id : delRaw.split("\n")) {
                    if (!TextUtils.isEmpty(id)) DELETED.add(id.trim());
                }
            }
            String raw = sp.getString(KEY_META_JSON, "");
            if (!TextUtils.isEmpty(raw)) {
                JSONObject root = new JSONObject(raw);
                Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (TextUtils.isEmpty(k) || DELETED.contains(k)) continue;
                    JSONObject o = root.optJSONObject(k);
                    if (o == null) continue;
                    MEM.put(k, new Meta(
                            o.optString("g", ""),
                            o.optString("a", ""),
                            o.optString("s", SRC_GUESS),
                            o.optLong("t", 0L),
                            o.optString("n", ""),
                            o.optString("tg", ""),
                            o.optString("ts", ""),
                            o.optString("al", "")
                    ));
                }
            }
        } catch (Throwable ignored) {}
        CustomVoiceDictStore.ensureLoaded(ctx);
        if (!MEM.isEmpty() && CustomVoiceDictStore.getEntryCount(ctx) > 0) {
            for (String id : new ArrayList<>(MEM.keySet())) {
                Meta m = MEM.get(id);
                if (m == null) continue;
                Meta merged = mergeCustomDict(id, m.displayName, m);
                if (merged != m) {
                    MEM.put(id, merged);
                    sDirty = true;
                }
            }
        }
    }

    /** 把当前墓碑集合写回 SharedPreferences（仅删除/恢复/清空时调用，不参与常规刷新）。 */
    private static void persistDeletedLocked(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_DELETED_IDS, packDeletedIds(DELETED))
                    .apply();
        } catch (Throwable ignored) {}
    }

    /** 墓碑序列化（纯函数，便于单测）：一行一个 ID，过滤空行。 */
    static String packDeletedIds(Set<String> ids) {
        if (ids == null || ids.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String id : ids) {
            if (TextUtils.isEmpty(id)) continue;
            String clean = id.trim();
            if (clean.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(clean);
        }
        return sb.toString();
    }

    /** 只读查询某音色是否已在校对页被删除（墓碑）。 */
    public static synchronized boolean isVoiceDeleted(Context ctx, String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return false;
        if (ctx != null) ensureLoaded(ctx);
        return DELETED.contains(voiceId.trim());
    }

    /** 只读取已存在的元数据，不创建、不修改任何条目。 */
    public static synchronized Meta peekMeta(Context ctx, String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return null;
        if (ctx != null) ensureLoaded(ctx);
        return MEM.get(voiceId.trim());
    }

    /** fix125：标记删除并立刻持久化；此后引擎目录扫描/后台补种/异步打标都不得再创建该 ID 的元数据。 */
    public static synchronized void markVoiceDeleted(Context ctx, String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return;
        if (ctx != null) ensureLoaded(ctx);
        String vid = voiceId.trim();
        if (DELETED.add(vid)) persistDeletedLocked(ctx);
    }

    /** fix125：当音色重新加入真实声音池时解除墓碑，允许重新建立元数据。 */
    public static synchronized void allowVoiceAgain(Context ctx, String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return;
        if (ctx != null) ensureLoaded(ctx);
        String vid = voiceId.trim();
        if (DELETED.remove(vid)) persistDeletedLocked(ctx);
    }

    /** fix125：全部重置时一并清掉删除墓碑，让用户可从零重新生成。 */
    public static synchronized void clearDeletedVoices(Context ctx) {
        if (ctx != null) ensureLoaded(ctx);
        if (!DELETED.isEmpty()) {
            DELETED.clear();
            persistDeletedLocked(ctx);
        }
    }

    public static synchronized void flushIfDirty(Context ctx) {
        if (!sDirty || ctx == null) return;
        sDirty = false;
        try {
            JSONObject root = new JSONObject();
            for (Map.Entry<String, Meta> e : MEM.entrySet()) {
                Meta m = e.getValue();
                if (m == null) continue;
                JSONObject o = new JSONObject();
                o.put("g", m.gender);
                o.put("a", m.ageGroup);
                o.put("s", m.source);
                o.put("t", m.updatedAt);
                if (!TextUtils.isEmpty(m.displayName)) o.put("n", m.displayName);
                if (!TextUtils.isEmpty(m.tags)) o.put("tg", m.tags);
                if (!TextUtils.isEmpty(m.tagSource)) o.put("ts", m.tagSource);
                if (!TextUtils.isEmpty(m.alias)) o.put("al", m.alias);
                root.put(e.getKey(), o);
            }
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_META_JSON, root.toString())
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static synchronized Meta getOrRecord(Context ctx, String voiceId,
                                                String nativeGender, String inferredGender,
                                                String inferredAge) {
        return getOrRecord(ctx, voiceId, "", nativeGender, inferredGender, inferredAge);
    }

    /**
     * 获取或写入音色元数据。
     * 规则：manual 永不被自动覆盖；native 优先于 guess；已有 guess 不重复推断。
     */
    public static synchronized Meta getOrRecord(Context ctx, String voiceId, String displayName,
                                                String nativeGender, String inferredGender,
                                                String inferredAge) {
        // fix125：墓碑必须在这里（mergeCustomDict 之前）拦一道；否则词典命中会把已删条目重新写回 MEM。
        if (!TextUtils.isEmpty(voiceId) && ctx != null) ensureLoaded(ctx);
        if (!TextUtils.isEmpty(voiceId) && DELETED.contains(voiceId.trim())) {
            String vid = voiceId.trim();
            if (MEM.remove(vid) != null) sDirty = true;
            String cleanName = displayName == null ? "" : displayName.trim();
            int sep = cleanName.indexOf(" · ");
            if (sep > 0) cleanName = cleanName.substring(0, sep).trim();
            return new Meta(
                    !TextUtils.isEmpty(nativeGender) ? nativeGender : inferredGender,
                    inferredAge,
                    !TextUtils.isEmpty(nativeGender) ? SRC_NATIVE : SRC_GUESS,
                    0L,
                    cleanName
            );
        }
        Meta m = getOrRecord0(ctx, voiceId, displayName, nativeGender, inferredGender, inferredAge);
        if (TextUtils.isEmpty(voiceId)) return m;
        Meta merged = mergeCustomDict(voiceId, displayName, m);
        if (merged != m) {
            String vid = voiceId.trim();
            if (DELETED.contains(vid)) return merged;
            MEM.put(vid, merged);
            sDirty = true;
        }
        return merged;
    }

    /**
     * 把用户自定义词典的性别/年龄/标签并进一条 Meta。
     * 规则：人工(source=manual)不动；词典标签 reviewed=true 视同人工，否则按 dict 等级，
     * Gemini/声学/关键词都不得覆盖它。
     */
    private static Meta mergeCustomDict(String voiceId, String displayName, Meta m) {
        if (m == null || TextUtils.isEmpty(voiceId)) return m;
        CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.lookupCached(
                voiceId, TextUtils.isEmpty(displayName) ? m.displayName : displayName);
        if (ce == null) return m;
        String g = m.gender, age = m.ageGroup, src = m.source;
        if (!SRC_MANUAL.equals(src)) {
            if (!TextUtils.isEmpty(ce.gender)) { g = ce.gender; src = SRC_NATIVE; }
            if (!TextUtils.isEmpty(ce.ageGroup)) { age = ce.ageGroup; src = SRC_NATIVE; }
        }
        String tags = m.tags, ts = m.tagSource;
        if (!TextUtils.isEmpty(ce.tags)) {
            String want = ce.reviewed ? VoiceTimbreAnalyzer.SRC_MANUAL : VoiceTimbreAnalyzer.SRC_DICT;
            if (canOverwriteTag(ts, want)) {
                String clean = VoiceTimbreAnalyzer.normalizeTagList(ce.tags);
                if (!TextUtils.isEmpty(clean)) { tags = clean; ts = want; }
            }
        }
        if (g.equals(m.gender) && age.equals(m.ageGroup) && src.equals(m.source)
                && tags.equals(m.tags) && ts.equals(m.tagSource)) {
            return m;
        }
        return new Meta(g, age, src, System.currentTimeMillis(), m.displayName, tags, ts, m.alias);
    }

    /** 导入/清空词典后把变化同步进已有 Meta（性别年龄标签 + 别名）。 */
    public static synchronized int syncCustomDict(Context ctx) {
        if (ctx == null) return 0;
        ensureLoaded(ctx);
        CustomVoiceDictStore.ensureLoaded(ctx);
        int n = 0;
        for (String id : new ArrayList<>(MEM.keySet())) {
            Meta m = MEM.get(id);
            if (m == null) continue;
            Meta merged = mergeCustomDict(id, m.displayName, m);
            if (merged != m) {
                MEM.put(id, merged);
                sDirty = true;
                n++;
            }
        }
        if (n > 0) {
            flushIfDirty(ctx);
            BackgroundRoleAnalyzer.invalidatePoolSnapshot();
        }
        return n;
    }

    /** 清空自定义词典时，把 dict 来源的标签撤掉（人工/自动结果保留）。 */
    public static synchronized int purgeDictTags(Context ctx) {
        if (ctx == null) return 0;
        ensureLoaded(ctx);
        int n = 0;
        for (String id : new ArrayList<>(MEM.keySet())) {
            Meta m = MEM.get(id);
            if (m != null && VoiceTimbreAnalyzer.SRC_DICT.equals(m.tagSource)) {
                MEM.put(id, new Meta(m.gender, m.ageGroup, m.source, m.updatedAt,
                        m.displayName, "", "", m.alias));
                sDirty = true;
                n++;
            }
        }
        if (n > 0) {
            flushIfDirty(ctx);
            BackgroundRoleAnalyzer.invalidatePoolSnapshot();
        }
        return n;
    }

    private static synchronized Meta getOrRecord0(Context ctx, String voiceId, String displayName,
                                                String nativeGender, String inferredGender,
                                                String inferredAge) {
        String cleanName = displayName == null ? "" : displayName.trim();
        int _sep = cleanName.indexOf(" · ");
        if (_sep > 0) cleanName = cleanName.substring(0, _sep).trim();
        if (TextUtils.isEmpty(voiceId)) {
            return new Meta(
                    !TextUtils.isEmpty(nativeGender) ? nativeGender : inferredGender,
                    inferredAge,
                    !TextUtils.isEmpty(nativeGender) ? SRC_NATIVE : SRC_GUESS,
                    0L,
                    cleanName
            );
        }
        ensureLoaded(ctx);
        // fix125：已删除音色绝不再写回 MEM（后台异步打标/词典核对/引擎目录扫描共用此处兜底）
        if (DELETED.contains(voiceId.trim())) {
            if (MEM.remove(voiceId.trim()) != null) sDirty = true;
            return new Meta(
                    !TextUtils.isEmpty(nativeGender) ? nativeGender : inferredGender,
                    inferredAge,
                    !TextUtils.isEmpty(nativeGender) ? SRC_NATIVE : SRC_GUESS,
                    0L,
                    cleanName
            );
        }
        Meta existing = MEM.get(voiceId);
        if (existing != null) {
            // 若仅补齐中文显示名，保留原有来源与人工/原生字段不变
            if (!TextUtils.isEmpty(cleanName) && !cleanName.equals(existing.displayName)) {
                existing = new Meta(existing.gender, existing.ageGroup, existing.source, existing.updatedAt, cleanName, existing.tags, existing.tagSource, existing.alias);
                MEM.put(voiceId, existing);
                sDirty = true;
            }
            if (SRC_MANUAL.equals(existing.source)) {
                return existing;
            }
            if (SRC_NATIVE.equals(existing.source) && TextUtils.isEmpty(nativeGender)) {
                return existing;
            }
        }
        if (!TextUtils.isEmpty(nativeGender)) {
            String age = !TextUtils.isEmpty(inferredAge)
                    ? inferredAge
                    : (existing != null ? existing.ageGroup : "");
            String name = !TextUtils.isEmpty(cleanName)
                    ? cleanName
                    : (existing != null ? existing.displayName : "");
            if (existing == null || !SRC_NATIVE.equals(existing.source)
                    || !nativeGender.equals(existing.gender)
                    || (!TextUtils.isEmpty(age) && !age.equals(existing.ageGroup))) {
                Meta m = new Meta(nativeGender, age, SRC_NATIVE, System.currentTimeMillis(), name);
                MEM.put(voiceId, m);
                sDirty = true;
                return m;
            }
            return existing;
        }
        if (existing != null) {
            return existing;
        }
        Meta m = new Meta(inferredGender, inferredAge, SRC_GUESS, System.currentTimeMillis(), cleanName);
        MEM.put(voiceId, m);
        sDirty = true;
        return m;
    }

    public static synchronized void setManualOverride(Context ctx, String voiceId,
                                                      String gender, String ageGroup) {
        if (TextUtils.isEmpty(voiceId)) return;
        ensureLoaded(ctx);
        if (DELETED.contains(voiceId.trim())) return;
        Meta prev = MEM.get(voiceId);
        String name = prev != null ? prev.displayName : "";
        MEM.put(voiceId, new Meta(gender, ageGroup, SRC_MANUAL, System.currentTimeMillis(), name, prev != null ? prev.tags : "", prev != null ? prev.tagSource : "", prev != null ? prev.alias : ""));
        sDirty = true;
        flushIfDirty(ctx);
    }

    public static synchronized void clearManualOverride(Context ctx, String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return;
        ensureLoaded(ctx);
        Meta m = MEM.get(voiceId);
        if (m != null && SRC_MANUAL.equals(m.source)) {
            MEM.remove(voiceId);
            sDirty = true;
            flushIfDirty(ctx);
        }
    }

    public static synchronized int countBySource(Context ctx, String source) {
        ensureLoaded(ctx);
        int cnt = 0;
        for (Meta m : MEM.values()) {
            if (m != null && source.equals(m.source)) cnt++;
        }
        return cnt;
    }

    public static synchronized String getCachedTags(Context ctx, String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return "";
        ensureLoaded(ctx);
        CustomVoiceDictStore.ensureLoaded(ctx);
        Meta m = MEM.get(voiceId);
        if (m != null && VoiceTimbreAnalyzer.SRC_MANUAL.equals(m.tagSource) && !TextUtils.isEmpty(m.tags)) {
            return m.tags;
        }
        CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.lookupCached(voiceId, m != null ? m.displayName : null);
        if (ce != null && !TextUtils.isEmpty(ce.tags)) {
            return ce.tags;
        }
        return m != null ? m.tags : "";
    }

    /**
     * 标签来源优先级：manual(4) > dict(3) > gemini(2) > acoustic(1) > keyword(0)。
     * 低优先级结果不得覆盖高优先级结果：人工 > 用户词典 > Gemini > 声学 > 关键词。
     */
    private static int tagSourceRank(String src) {
        if (VoiceTimbreAnalyzer.SRC_MANUAL.equals(src)) return 4;
        if (VoiceTimbreAnalyzer.SRC_DICT.equals(src)) return 3;
        if (VoiceTimbreAnalyzer.SRC_GEMINI.equals(src)) return 2;
        if (VoiceTimbreAnalyzer.SRC_ACOUSTIC.equals(src)) return 1;
        return 0;
    }

    private static boolean canOverwriteTag(String existingSrc, String incomingSrc) {
        if (TextUtils.isEmpty(existingSrc)) return true;
        return tagSourceRank(incomingSrc) >= tagSourceRank(existingSrc);
    }

    public static synchronized Set<String> getProbedEmptyIds(Context ctx) {
        Set<String> out = new LinkedHashSet<>();
        if (ctx == null) return out;
        try {
            SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_PROBE_EMPTY_IDS, "");
            if (!TextUtils.isEmpty(raw)) {
                for (String s : raw.split("\n")) {
                    String id = s == null ? "" : s.trim();
                    if (!id.isEmpty()) out.add(id);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static synchronized void markProbedEmpty(Context ctx, String voiceId) {
        if (ctx == null || TextUtils.isEmpty(voiceId)) return;
        Set<String> set = getProbedEmptyIds(ctx);
        if (set.add(voiceId.trim())) {
            saveProbedEmptyIds(ctx, set);
        }
    }

    public static synchronized void clearProbedEmpty(Context ctx, String voiceId) {
        if (ctx == null || TextUtils.isEmpty(voiceId)) return;
        Set<String> set = getProbedEmptyIds(ctx);
        if (set.remove(voiceId.trim())) {
            saveProbedEmptyIds(ctx, set);
        }
    }

    public static synchronized void clearAllProbedEmpty(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.getApplicationContext()
                    .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit().remove(KEY_PROBE_EMPTY_IDS).apply();
        } catch (Throwable ignored) {}
    }

    private static void saveProbedEmptyIds(Context ctx, Set<String> set) {
        try {
            StringBuilder sb = new StringBuilder();
            for (String id : set) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(id);
            }
            ctx.getApplicationContext()
                    .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_PROBE_EMPTY_IDS, sb.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static synchronized String getLastProbeCursor(Context ctx) {
        if (ctx == null) return "";
        try {
            return ctx.getApplicationContext()
                    .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_PROBE_CURSOR, "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static synchronized void setLastProbeCursor(Context ctx, String voiceId) {
        if (ctx == null) return;
        try {
            ctx.getApplicationContext()
                    .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_PROBE_CURSOR, voiceId == null ? "" : voiceId).apply();
        } catch (Throwable ignored) {}
    }

    /**
     * 清理当前宿主数据库里已经不存在的旧版残留音色缓存（保留人工校对过的条目）。
     * 调用方需在后台线程执行，避免主线程查询 Room 表掉帧。
     *
     * fix175：只从 MEM 里删掉不够——这些 ID 仍留在声音池/DB/voice_pool.yaml 时，
     * 点「刷新」会走 loadPoolVoices -> ensureActivePoolVoiceMeta 把它们重新种回 MEM。
     * 因此同步从宿主池、SQLite、Core 池与 YAML 批量移除并立墓碑，刷新后不再复活。
     */
    public static int pruneOrphans(Context ctx, Set<String> liveIds) {
        if (ctx == null || liveIds == null) return 0;
        List<String> toRemove = new ArrayList<>();
        synchronized (VoiceMetaStore.class) {
            ensureLoaded(ctx);
            for (Map.Entry<String, Meta> e : MEM.entrySet()) {
                if (isOrphanVoiceCandidate(e.getKey(), e.getValue(), liveIds)) {
                    toRemove.add(e.getKey());
                }
            }
        }
        if (toRemove.isEmpty()) return 0;
        deleteVoicesFromPoolAndMeta(ctx, toRemove);
        synchronized (VoiceMetaStore.class) {
            int removed = 0;
            for (String vid : toRemove) {
                if (!MEM.containsKey(vid) && DELETED.contains(vid)) removed++;
            }
            return removed > 0 ? removed : toRemove.size();
        }
    }

    /** fix175：清幽灵候选判定（纯函数，便于单测）：不在存活集合里，且没有人工校对痕迹。 */
    static boolean isOrphanVoiceCandidate(String vid, Meta m, Set<String> liveIds) {
        if (TextUtils.isEmpty(vid) || liveIds == null || liveIds.contains(vid)) return false;
        if (m != null && (SRC_MANUAL.equals(m.source)
                || VoiceTimbreAnalyzer.SRC_MANUAL.equals(m.tagSource))) return false;
        return true;
    }

    /**
     * fix60：内置词典 seed 版本升级时自动执行一次幂等清理：
     * 清除所有非人工（source != manual 且 tagSource != manual）的旧推断/旧词典缓存与已探测空记录，
     * 保留 100% 人工校对与手动覆写条目，避免旧缓存（如错误性别/幽灵音色）继续污染新词典。
     */
    public static synchronized int purgeNonManualForSeedUpgrade(Context ctx, String seedVersion) {
        if (ctx == null || TextUtils.isEmpty(seedVersion)) return 0;
        String key = "last_cleaned_seed_version";
        android.content.SharedPreferences sp = null;
        try {
            sp = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String done = sp.getString(key, "");
            if (seedVersion.equals(done)) return 0;
        } catch (Throwable ignored) {
            return 0;
        }
        ensureLoaded(ctx);
        int removed = 0;
        List<String> toRemove = new ArrayList<>();
        for (Map.Entry<String, Meta> e : MEM.entrySet()) {
            Meta m = e.getValue();
            boolean manualMeta = m != null && SRC_MANUAL.equals(m.source);
            boolean manualTag = m != null && VoiceTimbreAnalyzer.SRC_MANUAL.equals(m.tagSource);
            if (!manualMeta && !manualTag) {
                toRemove.add(e.getKey());
            }
        }
        for (String vid : toRemove) {
            MEM.remove(vid);
            removed++;
        }
        if (removed > 0) {
            sDirty = true;
            flushIfDirty(ctx);
        }
        try {
            saveProbedEmptyIds(ctx, new java.util.HashSet<>());
        } catch (Throwable ignored) {
        }
        try {
            sp.edit().putString(key, seedVersion).apply();
        } catch (Throwable ignored) {
        }
        return removed;
    }

    /**
     * fix61：一键清空全部音色元数据（含人工校对/手动覆写）并复位探测缓存与游标，
     * 便于按最新 seed 词典从零重新自动打标。
     */
    /**
     * fix64：从当前声音池/宿主库把缺失的音色补录进 MEM，并立即合并内置 1310 条新词典。
     * 解决升级自动清缓存或「全部重置」后，MEM 为空导致「自动打标」误报“无需重复打标”的问题。
     */
    /**
     * 从顶栏所有宿主引擎（K6.d.c / Q6.c.z）补录未入池音色进 MEM，供「自动打标 → 一键入声音池」批量处理。
     * 跳过已删除墓碑与 *_default 空壳占位。
     */
    public static int seedMissingFromHostEngines(Context ctx) {
        if (ctx == null) return 0;
        CustomVoiceDictStore.ensureLoaded(ctx);
        int added = 0;
        try {
            Class<?> k6d = Class.forName("K6.d");
            Class<?> q6c = Class.forName("Q6.c");
            Object enginesObj = k6d.getMethod("c").invoke(null);
            if (!(enginesObj instanceof List<?>)) return 0;
            java.lang.reflect.Method listByGroup = q6c.getMethod("z", String.class);
            synchronized (VoiceMetaStore.class) {
                ensureLoaded(ctx);
                for (Object eng : (List<?>) enginesObj) {
                    if (eng == null) continue;
                    String engCode = "";
                    try {
                        Object c = eng.getClass().getField("code").get(eng);
                        if (c instanceof String) engCode = ((String) c).trim();
                    } catch (Throwable ignored) {}
                    if (engCode.isEmpty()) continue;
                    Object spListObj;
                    try {
                        spListObj = listByGroup.invoke(null, engCode);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    if (!(spListObj instanceof List<?>)) continue;
                    for (Object sp : (List<?>) spListObj) {
                        if (sp == null) continue;
                        try {
                            Object idObj = sp.getClass().getField("id").get(sp);
                            String vid = idObj instanceof String ? ((String) idObj).trim() : "";
                            if (vid.isEmpty() || MEM.containsKey(vid) || DELETED.contains(vid)) continue;
                            Object codeObj = sp.getClass().getField("code").get(sp);
                            String spCode = codeObj instanceof String ? ((String) codeObj).trim() : "";
                            if (spCode.endsWith("_default")) continue;
                            Object nameObj = sp.getClass().getField("name").get(sp);
                            String nm = nameObj instanceof String ? ((String) nameObj).trim() : vid;
                            String nativeGender = "";
                            try {
                                int g = sp.getClass().getField("gender").getInt(sp);
                                if (g == 1) nativeGender = "male";
                                else if (g == 2) nativeGender = "female";
                            } catch (Throwable ignored) {}
                            getOrRecord(ctx, vid, nm, nativeGender, "", "");
                            if (MEM.containsKey(vid)) added++;
                        } catch (Throwable ignored) {}
                    }
                }
                if (sDirty) {
                    flushIfDirty(ctx);
                }
            }
        } catch (Throwable ignored) {}
        return added;
    }

    public static int seedMissingFromPool(Context ctx) {
        if (ctx == null) return 0;
        CustomVoiceDictStore.ensureLoaded(ctx);
        List<BackgroundRoleAnalyzer.PoolVoice> pool;
        try {
            pool = BackgroundRoleAnalyzer.loadPoolVoices(ctx);
        } catch (Throwable ignored) {
            return 0;
        }
        if (pool == null || pool.isEmpty()) return 0;
        Set<String> activeIds = new LinkedHashSet<>();
        for (BackgroundRoleAnalyzer.PoolVoice pv : pool) {
            if (pv != null && !TextUtils.isEmpty(pv.id)) activeIds.add(pv.id.trim());
        }
        int added = 0;
        synchronized (VoiceMetaStore.class) {
            ensureLoaded(ctx);
            // fix125：升级后自动清掉旧版“扫描引擎 speaker 表”遗留的待确认幽灵（只清自动猜的、且不在当前声音池里的；
            // 人工校对/词典/原生字段与带手工标签的条目一律保留）。
            pruneStaleAutoEntriesLocked(ctx, activeIds);
            for (BackgroundRoleAnalyzer.PoolVoice pv : pool) {
                if (pv == null || TextUtils.isEmpty(pv.id)) continue;
                String pid = pv.id.trim();
                if (!MEM.containsKey(pid) && !DELETED.contains(pid)) {
                    getOrRecord(ctx, pid, pv.name, null, pv.gender, pv.ageGroup);
                    if (MEM.containsKey(pid)) added++;
                }
            }
            if (sDirty) {
                flushIfDirty(ctx);
            }
        }
        return added;
    }

    /**
     * fix125：只清理“没有任何人工痕迹的自动猜测条目”，并且必须不在当前活跃声音池中。
     * 通过 loadPoolVoices 得到的 activeIds 是真实声音池（内存池/DB/voice_pool.yaml 回退），
     * 不是引擎内置 speaker 全表；所以旧版扫描 speaker 表种出来的 123 / fish / tongtong 待确认会在这里自愈。
     */
    static synchronized int pruneStaleAutoEntriesLocked(Context ctx, Set<String> activeIds) {
        if (activeIds == null) return 0;
        List<String> toRemove = new ArrayList<>();
        for (Map.Entry<String, Meta> e : MEM.entrySet()) {
            String vid = e.getKey();
            Meta m = e.getValue();
            if (TextUtils.isEmpty(vid) || activeIds.contains(vid)) continue;
            // 只动自动猜测出来的「待确认」条目；人工/原生/词典确认的元数据哪怕暂时不在池里也不动
            if (m == null || !SRC_GUESS.equals(m.source)) continue;
            if (VoiceTimbreAnalyzer.SRC_MANUAL.equals(m.tagSource)) continue;
            toRemove.add(vid);
        }
        if (toRemove.isEmpty()) return 0;
        for (String vid : toRemove) MEM.remove(vid);
        sDirty = true;
        try {
            Set<String> pe = getProbedEmptyIds(ctx);
            if (!pe.isEmpty() && pe.removeAll(toRemove)) saveProbedEmptyIds(ctx, pe);
        } catch (Throwable ignored) {}
        return toRemove.size();
    }

    /** 公开给测试与维护任务：传入当前真实声音池 ID 集合，清理旧版自动猜测幽灵。 */
    public static synchronized int pruneStaleAutoEntries(Context ctx, Set<String> activeIds) {
        ensureLoaded(ctx);
        int n = pruneStaleAutoEntriesLocked(ctx, activeIds);
        if (n > 0) flushIfDirty(ctx);
        return n;
    }

    public static synchronized int clearAllMetaIncludingManual(Context ctx) {
        if (ctx == null) return 0;
        ensureLoaded(ctx);
        int removed = MEM.size();
        MEM.clear();
        sDirty = true;
        flushIfDirty(ctx);
        clearAllProbedEmpty(ctx);
        setLastProbeCursor(ctx, "");
        clearDeletedVoices(ctx);
        try {
            BackgroundRoleAnalyzer.invalidatePoolSnapshot();
        } catch (Throwable ignored) {
        }
        return removed;
    }

    /** fix61：二次确认后执行「全部重置（含人工）」。 */
    private static void confirmClearAllMetaDialog(final Context ctx, final Runnable onChanged) {
        final android.app.Activity act = unwrapActivity(ctx);
        if (act == null || act.isFinishing()) return;
        String[] opts = new String[]{
                "确认全部重置（含人工校对，无法撤销）",
                "取消"
        };
        CloudThemeHelper.showActionList(act, "全部重置音色打标？",
                "会清空所有音色的标签、性别、年龄缓存（含人工校对）、失败记录与探测游标；清空后点「自动打标」即可按新词典从头重打。",
                null, CloudThemeHelper.itemsOf(opts), which -> {
                    if (which == 0) {
                        int n = clearAllMetaIncludingManual(ctx);
                        android.widget.Toast.makeText(ctx,
                                "已全部重置 " + n + " 条音色缓存（含人工校对），再点「自动打标」即可重打",
                                android.widget.Toast.LENGTH_LONG).show();
                        if (onChanged != null) onChanged.run();
                    }
                });
    }

    public static synchronized void setAutoTags(Context ctx, String voiceId, String tags, String tagSource) {
        setAutoTagsIfChanged(ctx, voiceId, tags, tagSource);
    }

    public static synchronized boolean setAutoTagsIfChanged(Context ctx, String voiceId, String tags, String tagSource) {
        if (TextUtils.isEmpty(voiceId) || TextUtils.isEmpty(tags)) return false;
        ensureLoaded(ctx);
        if (DELETED.contains(voiceId.trim())) return false;
        Meta prev = MEM.get(voiceId);
        if (prev != null && !canOverwriteTag(prev.tagSource, tagSource)) return false;
        String clean = VoiceTimbreAnalyzer.normalizeTagList(tags);
        if (TextUtils.isEmpty(clean)) return false;
        if (prev != null && clean.equals(prev.tags) && TextUtils.equals(tagSource, prev.tagSource)) {
            return false;
        }
        if (prev == null) {
            MEM.put(voiceId, new Meta("", "", SRC_GUESS, System.currentTimeMillis(), "", clean, tagSource));
        } else {
            MEM.put(voiceId, new Meta(prev.gender, prev.ageGroup, prev.source, System.currentTimeMillis(),
                    prev.displayName, clean, tagSource, prev.alias));
        }
        sDirty = true;
        return true;
    }

    /**
     * fix45：按词典核对结果写回性别/年龄（来源记 dict）。
     * 规则：人工已校的不动；已经是 dict 且值没变不算更新；其余（含 guess / 空）都允许覆盖。
     */
    public static synchronized boolean setDictMetaIfChanged(Context ctx, String voiceId,
                                                           String gender, String ageGroup) {
        if (TextUtils.isEmpty(voiceId)) return false;
        if (TextUtils.isEmpty(gender) && TextUtils.isEmpty(ageGroup)) return false;
        ensureLoaded(ctx);
        if (DELETED.contains(voiceId.trim())) return false;
        Meta prev = MEM.get(voiceId);
        if (prev != null && SRC_MANUAL.equals(prev.source)) return false;
        String g = !TextUtils.isEmpty(gender) ? gender : (prev != null ? prev.gender : "");
        String a = !TextUtils.isEmpty(ageGroup) ? ageGroup : (prev != null ? prev.ageGroup : "");
        if (TextUtils.isEmpty(g) && TextUtils.isEmpty(a)) return false;
        if (prev != null && SRC_DICT.equals(prev.source)
                && TextUtils.equals(g, prev.gender) && TextUtils.equals(a, prev.ageGroup)) {
            return false;
        }
        if (prev != null && TextUtils.equals(g, prev.gender) && TextUtils.equals(a, prev.ageGroup)
                && !SRC_GUESS.equals(prev.source)) {
            return false;
        }
        MEM.put(voiceId, new Meta(g, a, SRC_DICT, System.currentTimeMillis(),
                prev != null ? prev.displayName : "",
                prev != null ? prev.tags : "", prev != null ? prev.tagSource : "",
                prev != null ? prev.alias : ""));
        sDirty = true;
        return true;
    }

    public static synchronized void setManualTags(Context ctx, String voiceId, String tags) {
        if (TextUtils.isEmpty(voiceId)) return;
        ensureLoaded(ctx);
        if (DELETED.contains(voiceId.trim())) return;
        Meta prev = MEM.get(voiceId);
        String clean = VoiceTimbreAnalyzer.normalizeTagList(tags);
        if (prev == null) {
            MEM.put(voiceId, new Meta("", "", SRC_GUESS, System.currentTimeMillis(), "", clean, VoiceTimbreAnalyzer.SRC_MANUAL));
        } else {
            MEM.put(voiceId, new Meta(prev.gender, prev.ageGroup, prev.source, System.currentTimeMillis(),
                    prev.displayName, clean, VoiceTimbreAnalyzer.SRC_MANUAL, prev.alias));
        }
        sDirty = true;
        flushIfDirty(ctx);
    }

    /** 供 HostBridge 同步显示名时调用：仅从已加载内存读取，绝不触发 IO 或修改主键。 */
    public static String getAliasIfPresent(String voiceId) {
        if (!sLoaded || TextUtils.isEmpty(voiceId)) return "";
        synchronized (VoiceMetaStore.class) {
            Meta m = MEM.get(voiceId);
            return m != null ? m.alias : "";
        }
    }

    /** 构造「原名 · 标签1·标签2」特色别名；自动剥离旧后缀，避免重复叠加。 */
    public static String buildTaggedAlias(String origName, String tags) {
        if (TextUtils.isEmpty(origName) || TextUtils.isEmpty(tags)) return origName == null ? "" : origName;
        String base = origName.trim();
        int sep = base.indexOf(" · ");
        if (sep > 0) base = base.substring(0, sep).trim();
        // 名称里已经写着的标签不再重复追加（「女老年-沉稳 · 沉稳」→「女老年-沉稳」）
        String flat = base.replace(" ", "");
        List<String> top = new ArrayList<>();
        for (String p : tags.split(",")) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            if (flat.contains(t)) continue;
            if (top.size() < 2) top.add(t);
        }
        if (top.isEmpty()) return base;
        return base + " · " + TextUtils.join("·", top);
    }

    /** 批量按特色标签生成可逆显示别名（只改 alias + 同步宿主显示名，不改 voiceId/Speaker 表）。 */
    public static synchronized int applyTaggedAliasesAll(Context ctx) {
        if (ctx == null) return 0;
        ensureLoaded(ctx);
        int count = 0;
        List<String> keys = new ArrayList<>(MEM.keySet());
        for (String vid : keys) {
            Meta m = MEM.get(vid);
            if (m == null || TextUtils.isEmpty(m.tags)) continue;
            String orig = !TextUtils.isEmpty(m.displayName) ? m.displayName : vid;
            // 代号能认出中文名时用中文名做基底（zh-CN-XiaoxiaoNeural -> 晓晓），且只影响 alias，可还原
            orig = VoiceNameDict.preferChineseName(vid, orig);
            String nextAlias = buildTaggedAlias(orig, m.tags);
            if (TextUtils.isEmpty(nextAlias) || nextAlias.equals(orig) || nextAlias.equals(m.alias)) continue;
            MEM.put(vid, new Meta(m.gender, m.ageGroup, m.source, System.currentTimeMillis(),
                    m.displayName, m.tags, m.tagSource, nextAlias));
            count++;
        }
        if (count > 0) {
            sDirty = true;
            flushIfDirty(ctx);
            Map<String, String> updates = new HashMap<>();
            for (String vid : keys) {
                Meta m = MEM.get(vid);
                if (m != null && !TextUtils.isEmpty(m.alias)) {
                    updates.put(vid, m.alias);
                }
            }
            syncNamesToHostSpeakerTable(ctx, updates);
        }
        HostBridge.syncVoiceItemDisplayNames();
        // 立刻重建宿主引擎/音色池缓存，顶栏下拉即时生效（原实现要重进 App）
        HostBridge.reloadHostCaches();
        return count;
    }

    /** 一键清除所有特色别名并同步恢复宿主原始音色名。 */
    public static synchronized int clearAllAliases(Context ctx) {
        if (ctx == null) return 0;
        ensureLoaded(ctx);
        int count = 0;
        List<String> keys = new ArrayList<>(MEM.keySet());
        for (String vid : keys) {
            Meta m = MEM.get(vid);
            if (m == null || TextUtils.isEmpty(m.alias)) continue;
            MEM.put(vid, new Meta(m.gender, m.ageGroup, m.source, System.currentTimeMillis(),
                    m.displayName, m.tags, m.tagSource, ""));
            count++;
        }
        Map<String, String> restores = new HashMap<>();
        for (String vid : keys) {
            Meta m = MEM.get(vid);
            if (m != null && TextUtils.isEmpty(m.alias) && !TextUtils.isEmpty(m.displayName)) {
                restores.put(vid, m.displayName);
            }
        }
        if (count > 0) {
            sDirty = true;
            flushIfDirty(ctx);
            syncNamesToHostSpeakerTable(ctx, restores);
        }
        HostBridge.syncVoiceItemDisplayNames();
        HostBridge.reloadHostCaches();
        return count;
    }

    /**
     * 安全同步音色显示名到宿主 Speaker 表（只 UPDATE `name` 列，绝不碰 `id`/`group`/`gender`/`type`），
     * 让主界面顶栏引擎下拉列表也同步显示特色别名，并可一键完整还原原名。
     */
    private static final java.util.concurrent.atomic.AtomicBoolean POOL_ADD_IN_FLIGHT =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * fix107：合并后唯一的一键入池执行入口（防连点、统一提示与刷新）。
     * 页面上的「一键归入声音池」按钮和角色/音色相关入口都走这里，不再有第二份重复逻辑。
     */
    private static void submitOneClickPoolAdd(final Context context, final Button button, final Runnable onChanged) {
        if (context == null) return;
        if (!POOL_ADD_IN_FLIGHT.compareAndSet(false, true)) return;
        if (button != null) button.setEnabled(false);
        final Context appCtx = context.getApplicationContext();
        final android.app.Activity act = unwrapActivity(context);
        SynthesisLimiter.runBackground(() -> {
            final int added;
            try {
                added = addTaggedUnpooledToPool(appCtx);
            } catch (Throwable t) {
                POOL_ADD_IN_FLIGHT.set(false);
                CloudThemeHelper.safeRunOnUi(act, () -> {
                    if (button != null) button.setEnabled(true);
                    android.widget.Toast.makeText(context, "一键入池失败：" + t.getMessage(),
                            android.widget.Toast.LENGTH_LONG).show();
                });
                return;
            }
            POOL_ADD_IN_FLIGHT.set(false);
            CloudThemeHelper.safeRunOnUi(act, () -> {
                if (button != null) button.setEnabled(true);
                android.widget.Toast.makeText(context,
                        added > 0 ? ("已将 " + added + " 条已打标音色归入所属声音池分组")
                                : "当前没有未入池且属性明确（性别+年龄）的已打标音色",
                        android.widget.Toast.LENGTH_LONG).show();
                if (onChanged != null) onChanged.run();
            });
        });
    }

    private static void showCustomDictDialog(final Context ctx, final Runnable onChanged) {
        final android.app.Activity act = unwrapActivity(ctx);
        if (act == null || act.isFinishing()) return;
        int curCnt = CustomVoiceDictStore.getEntryCount(ctx);
        String[] items = new String[]{
                "从文件导入 (.yaml / .zip)（当前 " + curCnt + " 条）",
                "粘贴 YAML 导入",
                "复制 YAML 示例模板",
                "清空自定义词典",
                "导入图书分析人物（.txt / .epub，扫完全书再选书）",
                "导入书本人物表（.yaml / .json / .zip，写本书分配表）",
                "导出词典（.yaml 存到应用目录，并复制到剪贴板）",
                "全部重置音色打标（含人工校对，从头重打）"
        };
        CloudThemeHelper.showActionList(act, "自定义音色词典 (YAML)",
                "当前 " + curCnt + " 条 · 支持导入、导出与清空", null, CloudThemeHelper.itemsOf(items), which -> {
                    if (which == 0) {
                        try {
                            android.content.Intent i = new android.content.Intent(
                                    act, org.nobody.multitts.cloud.ui.CloudEngineActivity.class);
                            i.putExtra(org.nobody.multitts.cloud.ui.CloudEngineActivity.EXTRA_PICK_VOICE_DICT, true);
                            act.startActivity(i);
                        } catch (Throwable t) {
                            android.widget.Toast.makeText(ctx, "无法打开文件选择器：" + t.getMessage(),
                                    android.widget.Toast.LENGTH_SHORT).show();
                        }
                    } else if (which == 1) {
                        CloudThemeHelper.showInput(act, "粘贴 YAML 内容",
                                "- id: bdetts_xinlu1\n  name: 晓萱欢快\n  gender: female\n  age: young\n  tags: [轻快, 清亮]",
                                "YAML", "", 8, "导入并生效", yamlText -> {
                                    // fix50：先算数，再弹「跳过重复项 / 覆盖安装」两个按钮
                                    CustomVoiceDictStore.ImportPlan plan =
                                            CustomVoiceDictStore.planImport(ctx, yamlText == null ? "" : yamlText, "粘贴 YAML");
                                    VoiceDictImportPrompt.show(ctx, plan, res -> {
                                        applyTaggedAliasesAll(ctx);
                                        if (onChanged != null) onChanged.run();
                                    });
                                }, null);
                    } else if (which == 2) {
                        try {
                            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                    ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                        "custom_voice_dict.yaml", CustomVoiceDictStore.buildSampleYaml()));
                            }
                            android.widget.Toast.makeText(ctx, "已复制 YAML 示例模板到剪贴板", android.widget.Toast.LENGTH_SHORT).show();
                        } catch (Throwable ignored) {}
                    } else if (which == 3) {
                        CustomVoiceDictStore.clear(ctx);
                        int purged = purgeDictTags(ctx);
                        android.widget.Toast.makeText(ctx,
                                purged > 0 ? ("已清空自定义词典，撤销 " + purged + " 条词典标签") : "已清空自定义词典",
                                android.widget.Toast.LENGTH_SHORT).show();
                        if (onChanged != null) onChanged.run();
                    } else if (which == 4) {
                        try {
                            android.content.Intent i = new android.content.Intent(
                                    act, org.nobody.multitts.cloud.ui.CloudEngineActivity.class);
                            i.putExtra(org.nobody.multitts.cloud.ui.CloudEngineActivity.EXTRA_PICK_BOOK_FILE, true);
                            act.startActivity(i);
                        } catch (Throwable t) {
                            android.widget.Toast.makeText(ctx, "无法打开图书选择器：" + t.getMessage(), android.widget.Toast.LENGTH_SHORT).show();
                        }
                    } else if (which == 5) {
                        try {
                            android.content.Intent i = new android.content.Intent(
                                    act, org.nobody.multitts.cloud.ui.CloudEngineActivity.class);
                            i.putExtra(org.nobody.multitts.cloud.ui.CloudEngineActivity.EXTRA_PICK_BOOK_ROLES, true);
                            act.startActivity(i);
                        } catch (Throwable t) {
                            android.widget.Toast.makeText(ctx, "无法打开人物表选择器：" + t.getMessage(), android.widget.Toast.LENGTH_SHORT).show();
                        }
                    } else if (which == 6) {
                        String yaml = CustomVoiceDictStore.exportMergedYaml(ctx);
                        String path = CustomVoiceDictStore.exportMergedYamlToFile(ctx);
                        try {
                            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                    ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("multitts_dict_merged.yaml", yaml));
                            }
                        } catch (Throwable ignored) {
                        }
                        android.widget.Toast.makeText(ctx,
                                path != null ? ("已导出 " + CustomVoiceDictStore.getEntryCount(ctx) + " 条，文件：" + path + "\n内容也已复制到剪贴板")
                                        : "已复制到剪贴板（文件写入失败）",
                                android.widget.Toast.LENGTH_LONG).show();
                    } else if (which == 7) {
                        confirmClearAllMetaDialog(ctx, onChanged);
                    }
                });
    }

    public static int syncCustomDictAndAliasesPublic(Context ctx) {
        int synced = syncCustomDict(ctx);
        applyTaggedAliasesAll(ctx);
        return synced;
    }

    private static void syncNamesToHostSpeakerTable(Context ctx, Map<String, String> idToName) {
        if (ctx == null || idToName == null || idToName.isEmpty()) return;
        try {
            String[] dbNames = ctx.databaseList();
            if (dbNames == null) return;
            for (String dbName : dbNames) {
                if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm")
                        || dbName.endsWith("-journal") || dbName.contains("sliding_speaker")) continue;
                java.io.File dbFile = ctx.getDatabasePath(dbName);
                if (dbFile == null || !dbFile.exists()) continue;
                try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                        dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                    String spkTbl = findSpeakerTableByCols(db);
                    if (spkTbl == null) continue;
                    db.beginTransaction();
                    int updatedRows = 0;
                    try {
                        for (Map.Entry<String, String> e : idToName.entrySet()) {
                            String id = e.getKey();
                            String newName = e.getValue();
                            if (TextUtils.isEmpty(id) || TextUtils.isEmpty(newName)) continue;
                            ContentValues cv = new ContentValues();
                            cv.put("name", newName);
                            updatedRows += db.update("`" + spkTbl.replace("`", "``") + "`", cv, "`id` = ?", new String[]{id});
                        }
                        db.setTransactionSuccessful();
                    } finally {
                        db.endTransaction();
                    }
                    if (updatedRows > 0) {
                        CloudTtsConfig.NEEDS_MAIN_RELOAD = true;
                    }
                    break;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private static String findSpeakerTableByCols(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'", null)) {
            while (c.moveToNext()) {
                String tbl = c.getString(0);
                if (tbl == null) continue;
                boolean hasId = false, hasName = false, hasType = false;
                try (Cursor pc = db.rawQuery("PRAGMA table_info(`" + tbl.replace("`", "``") + "`)", null)) {
                    while (pc.moveToNext()) {
                        String col = pc.getString(1);
                        if ("id".equalsIgnoreCase(col)) hasId = true;
                        else if ("name".equalsIgnoreCase(col)) hasName = true;
                        else if ("type".equalsIgnoreCase(col)) hasType = true;
                    }
                } catch (Throwable ignored) {}
                if (hasId && hasName && hasType) return tbl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String tagSourceLabel(String ts) {
        if (VoiceTimbreAnalyzer.SRC_MANUAL.equals(ts)) return "人工";
        if (VoiceTimbreAnalyzer.SRC_DICT.equals(ts)) return "词典";
        if (VoiceTimbreAnalyzer.SRC_GEMINI.equals(ts)) return "Gemini";
        if (VoiceTimbreAnalyzer.SRC_ACOUSTIC.equals(ts)) return "声学";
        if (VoiceTimbreAnalyzer.SRC_KEYWORD.equals(ts)) return "关键词";
        return "待打标";
    }

    public static synchronized Meta getManualOverride(Context ctx, String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return null;
        ensureLoaded(ctx);
        Meta m = MEM.get(voiceId);
        return (m != null && SRC_MANUAL.equals(m.source)) ? m : null;
    }

    public static String ageGroupKeyToLabel(String ageGroup, String gender) {
        if (TextUtils.isEmpty(ageGroup)) return "";
        boolean fem = "female".equals(gender);
        boolean male = "male".equals(gender);
        if ("child".equals(ageGroup)) return fem ? "女童" : (male ? "男童" : "儿童");
        if ("teen".equals(ageGroup)) return fem ? "女性少年" : (male ? "男性少年" : "少年");
        if ("young".equals(ageGroup)) return fem ? "女性青年" : (male ? "男性青年" : "青年");
        if ("middle".equals(ageGroup)) return fem ? "女性中年" : (male ? "男性中年" : "中年");
        if ("elder".equals(ageGroup)) return fem ? "女性老年" : (male ? "男性老年" : "老年");
        return "";
    }

    public static String ageLabelToKey(String label) {
        if (TextUtils.isEmpty(label)) return "";
        if (label.contains("童")) return "child";
        if (label.contains("少年")) return "teen";
        if (label.contains("老年")) return "elder";
        if (label.contains("中年")) return "middle";
        if (label.contains("青年")) return "young";
        return "";
    }

    /** fix123：词典未填年龄时，只接受唯一且不自相矛盾的标准桶；冲突分组或多个桶一律不猜。 */
    static String uniqueStandardAgeBucket(CustomVoiceDictStore.Entry ce, String gender) {
        if (ce == null || TextUtils.isEmpty(ce.groups)) return "";
        String eff = !TextUtils.isEmpty(gender) ? gender : ce.gender;
        java.util.LinkedHashSet<String> buckets = new java.util.LinkedHashSet<>();
        for (String raw : ce.groups.split("[,，]+")) {
            String r = raw == null ? "" : raw.trim();
            if (r.isEmpty()) continue;
            if (!CustomVoiceDictStore.groupAllowedByMeta(r, eff, ce.ageGroup)) continue;
            String norm = CloudBackupManager.normalizePoolGroupKey(
                    CustomVoiceDictStore.normalizeSingleGroup(r));
            if ("儿童".equals(norm)) {
                if ("male".equalsIgnoreCase(eff)) norm = "男童";
                else if ("female".equalsIgnoreCase(eff)) norm = "女童";
            }
            if (!isStandardAgeBucket(norm)) continue;
            buckets.add(norm);
        }
        return buckets.size() == 1 ? buckets.iterator().next() : "";
    }

    /**
     * 目标分组：元数据里年龄为空时，再从音色名/名称库补一次，
     * 免得名字里明明写着「老年/青年」却因为没打标而归不了组。
     */
    static String targetGroupFor(String voiceId, Meta m) {
        if (m == null) return "";
        String g = m.gender;
        String ageKey = m.ageGroup;
        if (TextUtils.isEmpty(ageKey)) {
            VoiceAgeGender.Info vg = VoiceAgeGender.resolve(m.displayName, voiceId, "", g);
            if (vg.hasAge()) {
                if (vg.hasGender()) g = vg.gender;
                ageKey = VoiceAgeGender.bucketKey(vg.age);
            }
        }
        // fix123：性别缺失也要能从词典补；词典明确的 ageGroup 优先于 groups，避免冲突分组把中年拉进老年桶。
        CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.lookupCached(voiceId, m.displayName);
        if (ce != null) {
            if (TextUtils.isEmpty(g) && !TextUtils.isEmpty(ce.gender)) g = ce.gender;
            if (TextUtils.isEmpty(ageKey) && !TextUtils.isEmpty(ce.ageGroup)) ageKey = ce.ageGroup;
            if (TextUtils.isEmpty(ageKey)) {
                String bucket = uniqueStandardAgeBucket(ce, g);
                if (!TextUtils.isEmpty(bucket)) {
                    ageKey = ageLabelToKey(bucket);
                    if (TextUtils.isEmpty(g)) {
                        if (bucket.contains("女")) g = "female";
                        else if (bucket.contains("男")) g = "male";
                    }
                }
            }
        }
        return mapToStandardPoolGroup(g, ageKey);
    }

    public static String mapToStandardPoolGroup(String gender, String ageGroup) {
        if (TextUtils.isEmpty(ageGroup)) return "";
        if (!"male".equals(gender) && !"female".equals(gender)) return "";
        String lbl = ageGroupKeyToLabel(ageGroup, gender);
        return isStandardAgeBucket(lbl) ? lbl : "";
    }

    public static boolean isStandardAgeBucket(String group) {
        if (group == null) return false;
        String g = CloudBackupManager.normalizePoolGroupKey(group);
        return "女童".equals(g) || "男童".equals(g)
                || "女性少年".equals(g) || "男性少年".equals(g)
                || "女性青年".equals(g) || "男性青年".equals(g)
                || "女性中年".equals(g) || "男性中年".equals(g)
                || "女性老年".equals(g) || "男性老年".equals(g);
    }

    private static Map<String, Set<String>> snapshotVoiceGroups() {
        Map<String, Set<String>> res = new HashMap<>();
        // fix117：自有声音池已有数据时以自有表为准，不再反射宿主 O6.j。
        try {
            CoreKernel own = CoreKernel.get();
            if (own != null && own.voicePool().hasAny()) {
                for (Map.Entry<String, List<VoicePoolStore.Entry>> en : own.voicePool().groupedEnabled().entrySet()) {
                    String normG = CloudBackupManager.normalizePoolGroupKey(en.getKey());
                    for (VoicePoolStore.Entry e : en.getValue()) {
                        Set<String> gs = res.get(e.id);
                        if (gs == null) { gs = new LinkedHashSet<>(); res.put(e.id, gs); }
                        gs.add(normG);
                    }
                }
                return res;
            }
        } catch (Throwable ignored) {}
        try {
            Class<?> o6j = Class.forName("O6.j");
            Class<?> viCls = Class.forName("org.nobody.multitts.tts.role.VoiceItem");
            java.lang.reflect.Field valField = viCls.getField("value");
            synchronized (o6j) {
                Object fObj = o6j.getField("f").get(null);
                if (!(fObj instanceof Map)) return res;
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) fObj).entrySet()) {
                    if (!(entry.getValue() instanceof List)) continue;
                    String rawG = entry.getKey() == null ? "" : String.valueOf(entry.getKey());
                    String normG = CloudBackupManager.normalizePoolGroupKey(rawG);
                    for (Object item : (List<?>) entry.getValue()) {
                        if (item == null) continue;
                        Object vObj = valField.get(item);
                        if (!(vObj instanceof String) || ((String) vObj).isEmpty()) continue;
                        String id = (String) vObj;
                        Set<String> gs = res.get(id);
                        if (gs == null) { gs = new LinkedHashSet<>(); res.put(id, gs); }
                        gs.add(normG);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return res;
    }

    private static String pickMismatchCurrentGroup(Set<String> curGroups, String targetGroup) {
        if (curGroups == null || curGroups.isEmpty() || TextUtils.isEmpty(targetGroup)) return "";
        if (curGroups.contains(targetGroup)) return "";
        for (String g : curGroups) {
            if (isStandardAgeBucket(g) && !g.equals(targetGroup)) return g;
        }
        return "";
    }

    public static int moveVoiceInPool(Context ctx, String voiceId, String targetGroup) {
        if (ctx == null || TextUtils.isEmpty(voiceId) || !isStandardAgeBucket(targetGroup)) return 0;
        Map<String, String> single = new LinkedHashMap<>();
        single.put(voiceId, targetGroup);
        return moveVoicesInPool(ctx, single);
    }

    /**
     * 将一批音色从旧的标准年龄/性别桶移动到目标标准桶（同步更新 O6.j.f 与 SQLite VoiceItem 表）。
     * 保留原 activate 状态与显示名，不动「女性主角/男性主角/通用」及自定义分组（如「旁白」）。
     */
    @SuppressWarnings("unchecked")
    public static int moveVoicesInPool(Context ctx, Map<String, String> moves) {
        if (ctx == null || moves == null || moves.isEmpty()) return 0;
        int movedCount = 0;
        boolean anyDbWriteSuccess = false;
        boolean anyDbWriteFailure = false;
        try {
            Class<?> o6j = Class.forName("O6.j");
            Class<?> viCls = Class.forName("org.nobody.multitts.tts.role.VoiceItem");
            java.lang.reflect.Field valField = viCls.getField("value");
            java.lang.reflect.Field grpField = viCls.getField("group");
            java.lang.reflect.Field nameField = viCls.getField("name");
            java.lang.reflect.Field actField = viCls.getField("activate");
            java.lang.reflect.Field idField = viCls.getField("id");
            java.lang.reflect.Method fillId = viCls.getMethod("fillId");

            Map<String, String[]> dbTargetRows = new LinkedHashMap<>();
            synchronized (o6j) {
                Object mapObj = o6j.getField("f").get(null);
                if (mapObj instanceof Map) {
                    Map<String, List<Object>> map = (Map<String, List<Object>>) mapObj;
                    for (Map.Entry<String, String> mv : moves.entrySet()) {
                        String voiceId = mv.getKey();
                        String targetG = CloudBackupManager.normalizePoolGroupKey(mv.getValue());
                        if (TextUtils.isEmpty(voiceId) || !isStandardAgeBucket(targetG)) continue;
                        List<Object> collected = new ArrayList<>();
                        List<String> keysSnap = new ArrayList<>(map.keySet());
                        for (String rawK : keysSnap) {
                            String normK = CloudBackupManager.normalizePoolGroupKey(rawK);
                            if (!isStandardAgeBucket(normK) || targetG.equals(normK)) continue;
                            List<Object> bucket = map.get(rawK);
                            if (bucket == null) continue;
                            Iterator<Object> it = bucket.iterator();
                            while (it.hasNext()) {
                                Object item = it.next();
                                if (item == null) continue;
                                Object vObj = valField.get(item);
                                if (voiceId.equals(vObj)) {
                                    collected.add(item);
                                    it.remove();
                                }
                            }
                            if (bucket.isEmpty()) map.remove(rawK);
                        }
                        if (collected.isEmpty()) continue;
                        List<Object> targetList = map.get(targetG);
                        if (targetList == null) {
                            targetList = new ArrayList<>();
                            map.put(targetG, targetList);
                        }
                        boolean existsInTarget = false;
                        for (Object cur : targetList) {
                            if (cur != null && voiceId.equals(valField.get(cur))) {
                                existsInTarget = true;
                                break;
                            }
                        }
                        Object primary = collected.get(0);
                        String nm = (String) nameField.get(primary);
                        boolean act = false;
                        for (Object cObj : collected) {
                            if (actField.getBoolean(cObj)) { act = true; break; }
                        }
                        if (!existsInTarget) {
                            grpField.set(primary, targetG);
                            actField.setBoolean(primary, act);
                            fillId.invoke(primary);
                            targetList.add(primary);
                        }
                        String newId = (String) idField.get(primary);
                        if (TextUtils.isEmpty(newId)) newId = targetG + "_" + voiceId;
                        dbTargetRows.put(voiceId, new String[]{targetG, nm == null ? "" : nm, act ? "1" : "0", newId});
                        movedCount++;
                    }
                }
            }

            if (!dbTargetRows.isEmpty()) {
                String[] dbNames = ctx.databaseList();
                if (dbNames != null) {
                    for (String dbName : dbNames) {
                        if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
                        File dbFile = ctx.getDatabasePath(dbName);
                        if (dbFile == null || !dbFile.exists()) continue;
                        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                                dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                            String tbl = findVoiceItemTableByCols(db);
                            if (tbl == null) continue;
                            String qt = "`" + tbl.replace("`", "``") + "`";
                            db.beginTransaction();
                            try {
                                List<String[]> existingRows = new ArrayList<>();
                                try (Cursor c = db.rawQuery("SELECT `id`, `group`, `name`, `value`, `activate` FROM " + qt, null)) {
                                    while (c.moveToNext()) {
                                        existingRows.add(new String[]{
                                                c.getString(0), c.getString(1), c.getString(2),
                                                c.getString(3), c.getInt(4) != 0 ? "1" : "0"
                                        });
                                    }
                                }
                                for (Map.Entry<String, String[]> mv : dbTargetRows.entrySet()) {
                                    String voiceId = mv.getKey();
                                    String[] info = mv.getValue();
                                    String targetG = info[0];
                                    for (String[] row : existingRows) {
                                        if (!voiceId.equals(row[3])) continue;
                                        String normG = CloudBackupManager.normalizePoolGroupKey(row[1]);
                                        if (isStandardAgeBucket(normG) && !targetG.equals(normG)) {
                                            db.execSQL("DELETE FROM " + qt + " WHERE `id` = ?", new Object[]{row[0]});
                                        }
                                    }
                                    db.execSQL("INSERT OR REPLACE INTO " + qt + " (`id`,`group`,`activate`,`name`,`value`) VALUES (?,?,?,?,?)",
                                            new Object[]{info[3], targetG, "1".equals(info[2]) ? 1 : 0, info[1], voiceId});
                                }
                                db.setTransactionSuccessful();
                            } finally {
                                db.endTransaction();
                            }
                            anyDbWriteSuccess = true;
                            try (Cursor wc = db.rawQuery("PRAGMA wal_checkpoint(PASSIVE)", null)) {
                                if (wc != null) wc.close();
                            } catch (Throwable ignored) {}
                        } catch (Throwable t) {
                            anyDbWriteFailure = true;
                            try {
                                TtsDiagnostics.recordRuntimeWarning("VoiceMetaStore.moveVoicesInPool",
                                        "写入 " + dbName + " 失败: " + t.getClass().getSimpleName() + ": " + t.getMessage());
                            } catch (Throwable ignored) {}
                        }
                    }
                }
                if (!anyDbWriteSuccess || anyDbWriteFailure) {
                    try {
                        TtsDiagnostics.recordRuntimeWarning("VoiceMetaStore.moveVoicesInPool",
                                "数据库写入未全部成功(success=" + anyDbWriteSuccess + ", failure=" + anyDbWriteFailure + ")，跳过 voice_pool.yaml 同步");
                    } catch (Throwable ignored) {}
                }
                HostBridge.reloadHostCaches();
                BackgroundRoleAnalyzer.invalidatePoolSnapshot();
            }
        } catch (Throwable ignored) {}
        try {
            CoreKernel own = CoreKernel.ensure(ctx);
            if (own != null) {
                Map<String, String> norm = new LinkedHashMap<>();
                for (Map.Entry<String, String> mv : moves.entrySet()) {
                    String tg = CloudBackupManager.normalizePoolGroupKey(mv.getValue());
                    if (isStandardAgeBucket(tg)) norm.put(mv.getKey(), tg);
                }
                own.voicePool().moveGroups(norm);
            }
        } catch (Throwable ignored) {}
        if (movedCount > 0 && anyDbWriteSuccess && !anyDbWriteFailure) {
            syncVoicePoolYamlFromDb(ctx);
        }
        return movedCount;
    }

    /**
     * fix72：一键将「已明确性别+年龄，但尚未进入任何声音池分组」的音色自动加入所属标准分组。
     * - 跳过未知性别/未知年龄占位项（如 123 / fish / tongtong）。
     * - 不改动已在任意分组（含主角/通用/自定义分组）中的音色。
     * - 同步写入 O6.j.f 内存池与 SQLite VoiceItem 表。
     */
    @SuppressWarnings("unchecked")
    public static int addTaggedUnpooledToPool(Context ctx) {
        if (ctx == null) return 0;
        List<Map.Entry<String, Meta>> entries = getSortedEntries(ctx);
        if (entries.isEmpty()) return 0;
        Map<String, Set<String>> curGroupMap = snapshotVoiceGroups();
        Map<String, String[]> toAdd = new LinkedHashMap<>();
        for (Map.Entry<String, Meta> e : entries) {
            String vid = e.getKey();
            Meta m = e.getValue();
            if (TextUtils.isEmpty(vid) || m == null) continue;
            Set<String> cur = curGroupMap.get(vid);
            if (cur != null && !cur.isEmpty()) continue;
            String g = m.gender != null ? m.gender.trim() : "";
            String a = m.ageGroup != null ? m.ageGroup.trim() : "";
            if (!"male".equalsIgnoreCase(g) && !"female".equalsIgnoreCase(g)) continue;
            if (a.isEmpty() || "unknown".equalsIgnoreCase(a)) continue;
            String targetG = CloudBackupManager.normalizePoolGroupKey(targetGroupFor(vid, m));
            if (!isStandardAgeBucket(targetG)) continue;
            String nm = !TextUtils.isEmpty(m.displayName) ? m.displayName : vid;
            toAdd.put(vid, new String[]{targetG, nm});
        }
        if (toAdd.isEmpty()) return 0;

        int addedCount = 0;
        boolean anyDbWriteSuccess = false;
        boolean anyDbWriteFailure = false;
        Map<String, String[]> dbRows = new LinkedHashMap<>();
        try {
            Class<?> o6j = Class.forName("O6.j");
            Class<?> viCls = Class.forName("org.nobody.multitts.tts.role.VoiceItem");
            java.lang.reflect.Constructor<?> ctor = viCls.getDeclaredConstructor();
            ctor.setAccessible(true);
            java.lang.reflect.Field valField = viCls.getField("value");
            java.lang.reflect.Field grpField = viCls.getField("group");
            java.lang.reflect.Field nameField = viCls.getField("name");
            java.lang.reflect.Field actField = viCls.getField("activate");
            java.lang.reflect.Field idField = viCls.getField("id");
            java.lang.reflect.Method fillId = viCls.getMethod("fillId");

            synchronized (o6j) {
                Object mapObj = o6j.getField("f").get(null);
                if (mapObj instanceof Map) {
                    Map<String, List<Object>> map = (Map<String, List<Object>>) mapObj;
                    for (Map.Entry<String, String[]> en : toAdd.entrySet()) {
                        String voiceId = en.getKey();
                        String targetG = en.getValue()[0];
                        String nm = en.getValue()[1];
                        List<Object> targetList = map.get(targetG);
                        if (targetList == null) {
                            targetList = new ArrayList<>();
                            map.put(targetG, targetList);
                        }
                        boolean exists = false;
                        for (Object curObj : targetList) {
                            if (curObj != null && voiceId.equals(valField.get(curObj))) {
                                exists = true;
                                break;
                            }
                        }
                        if (exists) continue;
                        Object item = ctor.newInstance();
                        valField.set(item, voiceId);
                        grpField.set(item, targetG);
                        nameField.set(item, nm);
                        actField.setBoolean(item, true);
                        fillId.invoke(item);
                        String newId = (String) idField.get(item);
                        if (TextUtils.isEmpty(newId)) newId = targetG + "_" + voiceId;
                        targetList.add(item);
                        dbRows.put(voiceId, new String[]{targetG, nm, "1", newId});
                        addedCount++;
                    }
                }
            }
            if (!dbRows.isEmpty()) {
                String[] dbNames = ctx.databaseList();
                if (dbNames != null) {
                    for (String dbName : dbNames) {
                        if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
                        File dbFile = ctx.getDatabasePath(dbName);
                        if (dbFile == null || !dbFile.exists()) continue;
                        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                                dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                            String tbl = findVoiceItemTableByCols(db);
                            if (tbl == null) continue;
                            String qt = "`" + tbl.replace("`", "``") + "`";
                            db.beginTransaction();
                            try {
                                for (Map.Entry<String, String[]> mv : dbRows.entrySet()) {
                                    String voiceId = mv.getKey();
                                    String[] info = mv.getValue();
                                    db.execSQL("INSERT OR REPLACE INTO " + qt + " (`id`,`group`,`activate`,`name`,`value`) VALUES (?,?,?,?,?)",
                                            new Object[]{info[3], info[0], 1, info[1], voiceId});
                                }
                                db.setTransactionSuccessful();
                            } finally {
                                db.endTransaction();
                            }
                            anyDbWriteSuccess = true;
                        } catch (Throwable t) {
                            anyDbWriteFailure = true;
                            try {
                                TtsDiagnostics.recordRuntimeWarning("VoiceMetaStore.addTaggedUnpooledToPool",
                                        "写入 " + dbName + " 失败: " + t.getClass().getSimpleName() + ": " + t.getMessage());
                            } catch (Throwable ignored) {}
                        }
                    }
                }
                if (!anyDbWriteSuccess || anyDbWriteFailure) {
                    try {
                        TtsDiagnostics.recordRuntimeWarning("VoiceMetaStore.addTaggedUnpooledToPool",
                                "数据库写入未全部成功(success=" + anyDbWriteSuccess + ", failure=" + anyDbWriteFailure + ")，跳过 voice_pool.yaml 同步");
                    } catch (Throwable ignored) {}
                }
                BackgroundRoleAnalyzer.invalidatePoolSnapshot();
            }
        } catch (Throwable ignored) {}
        try {
            CoreKernel own = CoreKernel.ensure(ctx);
            if (own != null) {
                List<VoicePoolStore.Entry> addList = new ArrayList<>();
                for (Map.Entry<String, String[]> en : toAdd.entrySet()) {
                    VoicePoolStore.Entry ent = new VoicePoolStore.Entry(
                            en.getKey(), en.getValue()[1], en.getValue()[0], true);
                    addList.add(ent);
                    own.catalog().putSpeaker(new EngineCatalog.SpeakerRec(
                            en.getKey(), en.getValue()[1], "", en.getValue()[0]));
                }
                own.voicePool().upsertAll(addList);
                own.catalog().flush();
            }
        } catch (Throwable ignored) {}
        if (addedCount > 0 && anyDbWriteSuccess && !anyDbWriteFailure) {
            syncVoicePoolYamlFromDb(ctx);
        }
        return addedCount;
    }

    /** 把宿主 SQLite 最新声音池同步原子写回 files/voice/voice_pool.yaml，保证原生导出 voicePool.zip 不为空。 */
    private static void syncVoicePoolYamlFromDb(Context ctx) {
        if (ctx == null) return;
        File tmp = null;
        try {
            int[] cnt = new int[1];
            String yaml = CloudBackupManager.exportVoicePoolFromHostDb(ctx, cnt, null);
            if (cnt[0] <= 0 || TextUtils.isEmpty(yaml)) return;
            File f = VoiceYaml.path(ctx, "voice_pool.yaml");
            if (f == null) return;
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            tmp = new File(parent, f.getName() + ".tmp");
            byte[] bytes = yaml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp)) {
                fos.write(bytes);
                fos.flush();
                try {
                    fos.getFD().sync();
                } catch (Throwable t) {
                    try {
                        TtsDiagnostics.recordRuntimeWarning("VoiceMetaStore.syncVoicePoolYamlFromDb",
                                "tmp fsync 失败: " + t.getMessage());
                    } catch (Throwable ignored) {}
                }
            }
            boolean moved = false;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                try {
                    java.nio.file.Files.move(tmp.toPath(), f.toPath(),
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    moved = true;
                } catch (Throwable ignored) {
                }
            }
            if (!moved) {
                try {
                    moved = tmp.renameTo(f);
                } catch (Throwable ignored) {
                }
            }
            if (!moved) {
                // 回退路径同样 fsync，确保断电时不丢内容
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f)) {
                    fos.write(bytes);
                    fos.flush();
                    try {
                        fos.getFD().sync();
                    } catch (Throwable t) {
                        try {
                            TtsDiagnostics.recordRuntimeWarning("VoiceMetaStore.syncVoicePoolYamlFromDb",
                                    "回退写 fsync 失败: " + t.getMessage());
                        } catch (Throwable ignored) {}
                    }
                }
            }
            if (tmp != null && tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable t) {
            if (tmp != null) {
                try { tmp.delete(); } catch (Throwable ignored) {}
            }
            try {
                TtsDiagnostics.recordRuntimeWarning("VoiceMetaStore.syncVoicePoolYamlFromDb",
                        t.getClass().getSimpleName() + ": " + t.getMessage());
            } catch (Throwable ignored) {
            }
            try {
                android.util.Log.w("VoiceMetaStore", "syncVoicePoolYamlFromDb failed: " + t.getMessage());
            } catch (Throwable ignored) {}
        }
    }

    private static String findVoiceItemTableByCols(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'", null)) {
            while (c.moveToNext()) {
                String tbl = c.getString(0);
                if (tbl == null) continue;
                boolean hasId = false, hasGroup = false, hasName = false, hasValue = false, hasAct = false;
                try (Cursor pc = db.rawQuery("PRAGMA table_info(`" + tbl.replace("`", "``") + "`)", null)) {
                    while (pc.moveToNext()) {
                        String col = pc.getString(1);
                        if ("id".equalsIgnoreCase(col)) hasId = true;
                        else if ("group".equalsIgnoreCase(col)) hasGroup = true;
                        else if ("name".equalsIgnoreCase(col)) hasName = true;
                        else if ("value".equalsIgnoreCase(col)) hasValue = true;
                        else if ("activate".equalsIgnoreCase(col)) hasAct = true;
                    }
                } catch (Throwable ignored) {}
                if (hasId && hasGroup && hasName && hasValue && hasAct) return tbl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String genderLabel(String g) {
        if ("female".equals(g)) return "女";
        if ("male".equals(g)) return "男";
        return "未知";
    }

    private static String ageLabel(String a) {
        if ("child".equals(a)) return "儿童";
        if ("teen".equals(a)) return "少年";
        if ("young".equals(a)) return "青年";
        if ("middle".equals(a)) return "中年";
        if ("elder".equals(a)) return "老年";
        return "未标";
    }

    private static String sourceLabel(String s) {
        if (SRC_MANUAL.equals(s)) return "人工已校";
        if (SRC_NATIVE.equals(s)) return "原生字段";
        if (SRC_DICT.equals(s)) return "词典确认";
        return "待确认";
    }

    private static Activity unwrapActivity(Context context) {
        Context c = context;
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) return (Activity) c;
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    private static List<Map.Entry<String, Meta>> getSortedEntries(Context context) {
        ensureLoaded(context);
        final List<Map.Entry<String, Meta>> entries;
        synchronized (VoiceMetaStore.class) {
            entries = new ArrayList<>(MEM.entrySet());
        }
        Collections.sort(entries, new Comparator<Map.Entry<String, Meta>>() {
            private int rank(String s) {
                if (SRC_GUESS.equals(s)) return 0;
                if (SRC_MANUAL.equals(s)) return 1;
                return 2;
            }
            @Override
            public int compare(Map.Entry<String, Meta> a, Map.Entry<String, Meta> b) {
                int ra = rank(a.getValue().source);
                int rb = rank(b.getValue().source);
                if (ra != rb) return ra - rb;
                String na = !TextUtils.isEmpty(a.getValue().displayName) ? a.getValue().displayName : a.getKey();
                String nb = !TextUtils.isEmpty(b.getValue().displayName) ? b.getValue().displayName : b.getKey();
                return na.compareTo(nb);
            }
        });
        return entries;
    }

    /**
     * 供宿主「声音池」第 3 Tab（VoiceMetaTabFragment）直接挂载的原生视图。
     * 不依赖任何宿主混淆类，改完性别/年龄后原地刷新列表与计数。
     */
    public static View buildVoiceMetaTabView(final Context context) {
        final LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        int pad = CloudThemeHelper.dp(context, 12);
        root.setPadding(pad, pad, pad, pad);

        final LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = CloudThemeHelper.dp(context, 8);
        root.addView(headerRow, hLp);

        final TextView summary = new TextView(context);
        summary.setTextSize(12.5f);
        summary.setTextColor(CloudThemeHelper.textSecondary(context));
        headerRow.addView(summary, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Button fixAllBtn = CloudThemeHelper.createPillButton(context, "一键归位", true);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fLp.leftMargin = CloudThemeHelper.dp(context, 6);
        headerRow.addView(fixAllBtn, fLp);

        final Button tagBtn = CloudThemeHelper.createPillButton(context, "自动打标", false);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.leftMargin = CloudThemeHelper.dp(context, 6);
        headerRow.addView(tagBtn, tLp);

        final Button refreshBtn = CloudThemeHelper.createPillButton(context, "刷新", false);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.leftMargin = CloudThemeHelper.dp(context, 6);
        headerRow.addView(refreshBtn, rLp);

        final android.widget.HorizontalScrollView actionScroll = new android.widget.HorizontalScrollView(context);
        actionScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.bottomMargin = CloudThemeHelper.dp(context, 8);
        final LinearLayout actionRow = new LinearLayout(context);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionScroll.addView(actionRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(actionScroll, aLp);

        // fix107：把高频主入口放到横向滚动条最左边（一打开就看得见），其余维护按钮后置
        final Button addPoolBtn = CloudThemeHelper.createPillButton(context, "一键归入声音池", true);
        LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        apLp.rightMargin = CloudThemeHelper.dp(context, 6);
        actionRow.addView(addPoolBtn, apLp);

        final Button rolePairBtn = CloudThemeHelper.createPillButton(context, "角色与配音", false);
        LinearLayout.LayoutParams rpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rpLp.rightMargin = CloudThemeHelper.dp(context, 6);
        actionRow.addView(rolePairBtn, rpLp);

        final Button aliasBtn = CloudThemeHelper.createPillButton(context, "特征命名", false);
        LinearLayout.LayoutParams alLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alLp.rightMargin = CloudThemeHelper.dp(context, 6);
        actionRow.addView(aliasBtn, alLp);

        final Button restoreNameBtn = CloudThemeHelper.createPillButton(context, "还原原名", false);
        LinearLayout.LayoutParams rnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rnLp.rightMargin = CloudThemeHelper.dp(context, 6);
        actionRow.addView(restoreNameBtn, rnLp);

        final Button pruneBtn = CloudThemeHelper.createPillButton(context, "清幽灵", false);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.rightMargin = CloudThemeHelper.dp(context, 6);
        actionRow.addView(pruneBtn, prLp);

        CustomVoiceDictStore.ensureLoaded(context);
        final Button dictBtn = CloudThemeHelper.createPillButton(context, "YAML词典", false);
        LinearLayout.LayoutParams dtLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dtLp.rightMargin = CloudThemeHelper.dp(context, 6);
        actionRow.addView(dictBtn, dtLp);

        // fix108：声音池搜索 + 按分组查看（声音池与角色配音选音色都不再只能在一大串平铺卡片里翻）
        final EditText poolSearch = CloudThemeHelper.createInput(context,
                "搜索音色名 / ID / 标签 / 分组", "", 1);
        root.addView(poolSearch);
        final boolean[] groupedNow = {false};
        final Button groupModeBtn = CloudThemeHelper.createPillButton(context, "按分组查看", false);
        LinearLayout.LayoutParams gmLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gmLp.bottomMargin = CloudThemeHelper.dp(context, 8);
        root.addView(groupModeBtn, gmLp);

        final ScrollView sv = new ScrollView(context);
        final LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Runnable[] renderRef = new Runnable[1];
        // fix32：每次重建都换一个代次。旧的增量批次一旦发现代次变了就立刻自杀，
        // 否则"自动打标"这类每完成一条就回调一次的场景，会给同一个 body 叠出好几份重复卡片。
        final int[] renderGen = {0};
        final Map<String, String> pendingMoves = new LinkedHashMap<>();
        renderRef[0] = () -> {
            // fix47：刷新/打标结束时先与磁盘对齐再重算，避免"数据写了但顶部数字不动"。
            try {
                flushIfDirty(context);
                ensureLoaded(context);
                // fix50：词典文件在 files/voice/ 里，用户随时可能改 —— mtime/size 变了就重解析
                CustomVoiceDictStore.refreshIfChanged(context);
            } catch (Throwable ignored) {
            }
            List<Map.Entry<String, Meta>> allEntries = getSortedEntries(context);
            final String poolQuery = poolSearch.getText() == null ? "" : poolSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
            List<Map.Entry<String, Meta>> keptEntries = new ArrayList<>();
            for (Map.Entry<String, Meta> e : allEntries) {
                if (!poolQuery.isEmpty()) {
                    Meta m = e.getValue();
                    String g = targetGroupFor(e.getKey(), m);
                    String hay = (e.getKey() + " " + (m.displayName == null ? "" : m.displayName) + " "
                            + (m.alias == null ? "" : m.alias) + " " + (m.tags == null ? "" : m.tags) + " "
                            + engineLabelOf(e.getKey(), m.displayName) + " "
                            + genderLabel(m.gender) + " " + ageLabel(m.ageGroup) + " " + g).toLowerCase(Locale.ROOT);
                    if (!hay.contains(poolQuery)) continue;
                }
                keptEntries.add(e);
            }
            final List<Map.Entry<String, Meta>> entries = keptEntries;
            final Map<String, Set<String>> curGroupMap = snapshotVoiceGroups();
            pendingMoves.clear();
            int cManual = 0, cNative = 0, cGuess = 0, cDict = 0, cTagged = 0;
            for (Map.Entry<String, Meta> e : entries) {
                Meta m = e.getValue();
                String s = m.source;
                if (!TextUtils.isEmpty(m.tags)) cTagged++;
                if (SRC_MANUAL.equals(s)) cManual++;
                else if (SRC_NATIVE.equals(s)) cNative++;
                else if (SRC_DICT.equals(s)) cDict++;
                else if (TextUtils.isEmpty(m.tags)) cGuess++;
                String targetG = targetGroupFor(e.getKey(), m);
                String curMismatch = pickMismatchCurrentGroup(curGroupMap.get(e.getKey()), targetG);
                if (!curMismatch.isEmpty() && !targetG.isEmpty()) {
                    pendingMoves.put(e.getKey(), targetG);
                }
            }
            Collections.sort(entries, (a, b) -> {
                boolean am = pendingMoves.containsKey(a.getKey());
                boolean bm = pendingMoves.containsKey(b.getKey());
                if (am != bm) return am ? -1 : 1;
                return 0;
            });
            int mismatchCount = pendingMoves.size();
            fixAllBtn.setText(mismatchCount > 0 ? ("一键归位(" + mismatchCount + ")") : "已对齐");
            fixAllBtn.setEnabled(mismatchCount > 0);
            fixAllBtn.setAlpha(mismatchCount > 0 ? 1f : 0.45f);

            // fix176：顶栏「词典确认」只统计 source=dict；卡片这行是词典候选条目（可能只提供分组/置信度，未必已写回 Meta）
            summary.setText("错桶 " + mismatchCount + " · 待确认 " + cGuess + " · 已打标 " + cTagged
                    + " · 词典确认 " + cDict + " · 已校 " + cManual + " · 原生 " + cNative
                    + "\n点条目修正属性，点右侧按钮一键切换分组");
            body.removeAllViews();
            if (entries.isEmpty()) {
                TextView empty = new TextView(context);
                empty.setText(!tagBtn.isEnabled()
                        ? "正在从声音池读取音色并自动打标，请稍候…"
                        : (poolQuery.isEmpty()
                        ? "当前暂无音色元数据。\n点上方「自动打标」或「刷新」即可读取声音池并匹配内置词典。"
                        : "没有匹配「" + poolQuery + "」的音色，试试清空搜索。"));
                if (!poolQuery.isEmpty()) {
                    empty.setTextColor(CloudThemeHelper.textSecondary(context));
                }
                empty.setTextSize(13f);
                empty.setGravity(Gravity.CENTER);
                empty.setTextColor(CloudThemeHelper.textSecondary(context));
                empty.setPadding(CloudThemeHelper.dp(context, 12), CloudThemeHelper.dp(context, 36),
                        CloudThemeHelper.dp(context, 12), CloudThemeHelper.dp(context, 36));
                body.addView(empty);
                return;
            }
            final Activity act = unwrapActivity(context);
            // fix32：555 条音色一次性在主线程建 5000+ 个 View 会直接把主线程按死（ANR 的实锤）。
            // 改成每帧 25 条增量渲染，UI 永远不阻塞。
            final int[] cursor = {0};
            final Runnable[] step = new Runnable[1];
            final android.os.Handler chunkHandler = new android.os.Handler(android.os.Looper.getMainLooper());
            final int myGen = ++renderGen[0];
            final String[] lastGroup = {null};
            step[0] = () -> {
            if (myGen != renderGen[0]) return;   // 已被更新的一轮取代，立刻退出
            final int end = Math.min(cursor[0] + 25, entries.size());
            for (; cursor[0] < end; cursor[0]++) {
                final Map.Entry<String, Meta> e = entries.get(cursor[0]);
                final String voiceId = e.getKey();
                final Meta m = e.getValue();
                final String origName = !TextUtils.isEmpty(m.displayName) ? m.displayName : voiceId;
                final String shownName = !TextUtils.isEmpty(m.alias) ? m.alias : origName;
                final Set<String> curGroups = curGroupMap.get(voiceId);
                final String targetG = targetGroupFor(voiceId, m);
                final String curMismatch = pickMismatchCurrentGroup(curGroups, targetG);
                final boolean hasMismatch = !curMismatch.isEmpty() && !targetG.isEmpty();

                if (groupedNow[0]) {
                    String grpLabel = targetG == null || targetG.isEmpty() ? "未分组 / 其他" : targetG;
                    if (lastGroup[0] == null || !lastGroup[0].equals(grpLabel)) {
                        lastGroup[0] = grpLabel;
                        TextView gh = new TextView(context);
                        gh.setText("▾ " + grpLabel);
                        gh.setTextSize(13f);
                        gh.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                        gh.setTextColor(CloudThemeHelper.primary(context));
                        gh.setPadding(0, CloudThemeHelper.dp(context, 6), 0, CloudThemeHelper.dp(context, 4));
                        body.addView(gh);
                    }
                }

                LinearLayout card = CloudThemeHelper.createCard(context);
                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout left = new LinearLayout(context);
                left.setOrientation(LinearLayout.VERTICAL);

                TextView tvTitle = new TextView(context);
                tvTitle.setText("[" + sourceLabel(m.source) + "] " + shownName);
                tvTitle.setTextSize(14f);
                tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tvTitle.setTextColor((hasMismatch || SRC_GUESS.equals(m.source))
                        ? CloudThemeHelper.primary(context)
                        : CloudThemeHelper.textPrimary(context));
                left.addView(tvTitle);

                String metaText = "引擎: " + engineLabelOf(voiceId, origName)
                        + " · 性别: " + genderLabel(m.gender) + " · 年龄: " + ageLabel(m.ageGroup);
                if (!TextUtils.isEmpty(m.alias) && !origName.equals(m.alias)) {
                    metaText += " · 原名: " + origName;
                } else if (!shownName.equals(voiceId)) {
                    metaText += " · " + voiceId;
                }
                TextView tvSub = new TextView(context);
                tvSub.setText(metaText);
                tvSub.setTextSize(11.5f);
                tvSub.setTextColor(CloudThemeHelper.textSecondary(context));
                tvSub.setPadding(0, CloudThemeHelper.dp(context, 2), 0, 0);
                left.addView(tvSub);

                CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.lookupCached(voiceId, m.displayName);
                if (ce != null) {
                    // fix176：明确这是词典候选条目，不是 Meta.source=dict 的「词典确认」；避免顶栏「词典 0」与卡片「词典 置信 0.5」看起来矛盾
                    StringBuilder ds = new StringBuilder("词典条目");
                    if (ce.reviewed) ds.append(" · 已复核");
                    else if (ce.confidence >= 0f) ds.append(" · 置信 ").append(ce.confidence);
                    if (!TextUtils.isEmpty(ce.groups)) ds.append(" · 分组 ").append(ce.groups);
                    if (!TextUtils.isEmpty(ce.gender)) ds.append(" · ").append("female".equals(ce.gender) ? "女" : "男");
                    if (!TextUtils.isEmpty(ce.ageGroup)) ds.append(" · ").append(ce.ageGroup);
                    if (ce.quality >= 0f) ds.append(" · 声学质量 ").append(Math.round(ce.quality));
                    if (!TextUtils.isEmpty(ce.scenes)) ds.append(" · 场景 ").append(ce.scenes);
                    if (!TextUtils.isEmpty(ce.hint)) {
                        String shownHint = CustomVoiceDictStore.displayHint(ce.gender, ce.ageGroup, ce.hint);
                        if (!TextUtils.isEmpty(shownHint)) ds.append(" · [听辨建议/不参与分配] ").append(shownHint);
                    }
                    TextView tvDict = new TextView(context);
                    tvDict.setText(ds.toString());
                    tvDict.setTextSize(11f);
                    tvDict.setTextColor(CloudThemeHelper.textSecondary(context));
                    tvDict.setPadding(0, CloudThemeHelper.dp(context, 2), 0, 0);
                    left.addView(tvDict);
                }

                if (!TextUtils.isEmpty(m.tags)) {
                    TextView tvTags = new TextView(context);
                    tvTags.setText("特点[" + tagSourceLabel(m.tagSource) + "]: " + m.tags.replace(",", " · "));
                    tvTags.setTextSize(11.5f);
                    tvTags.setTextColor(CloudThemeHelper.primary(context));
                    tvTags.setPadding(0, CloudThemeHelper.dp(context, 2), 0, 0);
                    left.addView(tvTags);
                }

                if (hasMismatch) {
                    TextView tvMove = new TextView(context);
                    tvMove.setText("当前: " + curMismatch + " → 目标: " + targetG);
                    tvMove.setTextSize(11.5f);
                    tvMove.setTextColor(CloudThemeHelper.primary(context));
                    tvMove.setPadding(0, CloudThemeHelper.dp(context, 2), 0, 0);
                    left.addView(tvMove);
                } else if (curGroups != null && !curGroups.isEmpty()) {
                    TextView tvGrp = new TextView(context);
                    tvGrp.setText("当前分组: " + TextUtils.join(" / ", curGroups));
                    tvGrp.setTextSize(11.5f);
                    tvGrp.setTextColor(CloudThemeHelper.textSecondary(context));
                    tvGrp.setPadding(0, CloudThemeHelper.dp(context, 2), 0, 0);
                    left.addView(tvGrp);
                }

                row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (hasMismatch) {
                    final Button moveBtn = CloudThemeHelper.createPillButton(context, "移至" + targetG, true);
                    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    mLp.leftMargin = CloudThemeHelper.dp(context, 8);
                    moveBtn.setOnClickListener(v -> {
                        moveBtn.setEnabled(false);
                        final Context appCtx = context.getApplicationContext();
                        SynthesisLimiter.runBackground(() -> {
                            final int n = moveVoiceInPool(appCtx, voiceId, targetG);
                            root.post(() -> {
                                Toast.makeText(context, n > 0 ? ("已移至「" + targetG + "」") : "未找到可移动的标准分组记录", Toast.LENGTH_SHORT).show();
                                renderRef[0].run();
                            });
                        });
                    });
                    row.addView(moveBtn, mLp);
                }

                card.addView(row);

                LinearLayout actions = new LinearLayout(context);
                actions.setOrientation(LinearLayout.HORIZONTAL);
                actions.setGravity(Gravity.CENTER_VERTICAL);
                actions.setPadding(0, CloudThemeHelper.dp(context, 8), 0, 0);
                Button listenBtn = CloudThemeHelper.createPillButton(context, "试听", false);
                LinearLayout.LayoutParams lBtnLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lBtnLp.rightMargin = CloudThemeHelper.dp(context, 6);
                listenBtn.setOnClickListener(v -> {
                    Toast.makeText(context, "正在试听「" + shownName + "」…", Toast.LENGTH_SHORT).show();
                    String en = engineLabelOf(voiceId, origName);
                    VoicePreviewPlayer.play(context, voiceId, VoiceProbeSampler.PROBE_TEXT,
                            err -> Toast.makeText(context, TextUtils.isEmpty(en) ? err : ("[" + en + "] " + err),
                                    Toast.LENGTH_LONG).show());
                });
                actions.addView(listenBtn, lBtnLp);
                Button delBtn = CloudThemeHelper.createPillButton(context, "删除", false);
                delBtn.setOnClickListener(v -> confirmDeleteMetaVoice(context, act, voiceId, shownName, root, renderRef));
                actions.addView(delBtn);
                card.addView(actions);

                if (act != null) {
                    card.setOnClickListener(v ->
                            showEditSingleMetaDialog(act, voiceId, shownName, m, renderRef[0], false));
                }
                body.addView(card);
            }
            if (cursor[0] < entries.size()) {
                chunkHandler.post(step[0]);
            }
            };
            chunkHandler.post(step[0]);
        };
        poolSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                if (renderRef[0] != null) renderRef[0].run();
            }
        });
        groupModeBtn.setOnClickListener(v -> {
            groupedNow[0] = !groupedNow[0];
            groupModeBtn.setText(groupedNow[0] ? "按分组查看：开" : "按分组查看");
            if (renderRef[0] != null) renderRef[0].run();
        });
        fixAllBtn.setOnClickListener(v -> {
            if (pendingMoves.isEmpty()) return;
            final Map<String, String> snapshot = new LinkedHashMap<>(pendingMoves);
            fixAllBtn.setEnabled(false);
            final Context appCtx = context.getApplicationContext();
            SynthesisLimiter.runBackground(() -> {
                final int n = moveVoicesInPool(appCtx, snapshot);
                root.post(() -> {
                    Toast.makeText(context, "已一键归位 " + n + " 条音色到目标分组", Toast.LENGTH_SHORT).show();
                    renderRef[0].run();
                });
            });
        });
        tagBtn.setOnClickListener(v -> {
            // fix35：这里的清单准备是 O(音色数 × 每个引擎的 speaker 全表)。
            // 555 个音色 × Q6.c.z(engine.code) 全表反查，原来整段跑在 UI 线程，
            // 点一下就卡 5~10 秒 → 秒弹「MultiTTS 没有响应 / 取消·等待」。整段挪到后台线程。
            tagBtn.setEnabled(false);
            summary.setText("正在准备打标清单…");
            // fix50：点打标前先对齐磁盘上的词典（用户刚在资源管理器里改过也立刻生效）
            try {
                CustomVoiceDictStore.refreshIfChanged(context);
            } catch (Throwable ignored) {
            }
            final Activity tagAct = unwrapActivity(context);
            new Thread(() -> {
            try {
            // fix64：先从声音池/宿主库补录缺失音色并合并词典，确保 MEM 为空时也能直接打标
            try {
                int seeded = seedMissingFromPool(context) + seedMissingFromHostEngines(context);
                if (seeded > 0) {
                    CloudThemeHelper.safeRunOnUi(tagAct, () -> {
                        if (renderRef[0] != null) renderRef[0].run();
                    });
                }
            } catch (Throwable ignored) {
            }
            List<Map.Entry<String, Meta>> all = getSortedEntries(context);
            final Map<String, Set<String>> curGroupMap = snapshotVoiceGroups();
            final Set<String> probedEmpty = getProbedEmptyIds(context);
            int skippedEmpty = 0;
            int skippedNonCloud = 0;
            List<String> targetIds = new ArrayList<>();
            Map<String, String> nameMap = new HashMap<>();
            Map<String, String> grpMap = new HashMap<>();
            // fix36：分两轮。第一轮只按元数据筛候选（纯内存），第二轮用一次批量查询判"能不能采到样"。
            // 原来每一条都单独走 Q6.c.z() 整表查库，555 条 = 555 次 SQLite（日志实测 2.7s / 17.7s 两次卡顿都在这）。
            List<String> candidates = new ArrayList<>();
            Map<String, String> candNames = new HashMap<>();
            for (Map.Entry<String, Meta> e : all) {
                Meta m = e.getValue();
                if (!TextUtils.isEmpty(m.tags)
                        && (VoiceTimbreAnalyzer.SRC_MANUAL.equals(m.tagSource)
                        || VoiceTimbreAnalyzer.SRC_GEMINI.equals(m.tagSource)
                        || VoiceTimbreAnalyzer.SRC_ACOUSTIC.equals(m.tagSource)
                        || VoiceTimbreAnalyzer.SRC_DICT.equals(m.tagSource))) {
                    continue;
                }
                String vid = e.getKey();
                if (probedEmpty.contains(vid)) {
                    skippedEmpty++;
                    continue;
                }
                candidates.add(vid);
                candNames.put(vid, m.displayName);
            }
            // 非 cloud 音色采不到样，提前排除：否则它们永远打不上标签、永远留在待办里，
            // 导致“本轮结束/清空失败缓存”那条分支永远进不去（v27 的实锤问题）
            // fix44：词典命中的音色不需要采样就能出标签，但原来被"可采样"这道门整个挡在外面 ——
            // 用户 840 条的词典里 777 条是 bdetts，全采不到样，于是词典等于没接进打标链路。
            try {
                CustomVoiceDictStore.ensureLoaded(context);
            } catch (Throwable ignored) {
            }
            // fix45：先按「引擎 + 唯一 id」拿词典核对一遍（不采样、不联网）。
            // 词典里缺的引擎/音色，用引擎里真实 speaker 的性别+名称年龄补一条进去，
            // 于是"讯飞配音一条词条都没有"这种事不会再让整批音色卡在待确认。
            int dictMetaWritten = 0;
            try {
                Map<String, String> g1 = new HashMap<>();
                for (Map.Entry<String, Set<String>> ge : curGroupMap.entrySet()) {
                    Set<String> vs = ge.getValue();
                    g1.put(ge.getKey(), (vs != null && !vs.isEmpty()) ? vs.iterator().next() : "");
                }
                VoiceDictReconcile.Result rr = VoiceDictReconcile.apply(context, candidates, candNames, g1);
                dictMetaWritten = rr.metaWritten;
            } catch (Throwable ignored) {
            }
            final Set<String> probeable = VoiceProbeSampler.probeableCloudIds(candidates);
            int dictHits = 0;
            for (String vid : candidates) {
                boolean inPool = probeable.contains(vid);
                boolean dictHit = false;
                if (!inPool) {
                    try {
                        dictHit = CustomVoiceDictStore.lookupCached(vid, candNames.get(vid)) != null;
                    } catch (Throwable ignored) {
                    }
                }
                if (!inPool && !dictHit) {
                    skippedNonCloud++;
                    continue;
                }
                if (dictHit) dictHits++;
                targetIds.add(vid);
                nameMap.put(vid, candNames.get(vid));
                Set<String> gs = curGroupMap.get(vid);
                grpMap.put(vid, (gs != null && !gs.isEmpty()) ? gs.iterator().next() : "");
            }
            boolean untaggedLeft = false;
            for (String vid : targetIds) {
                Meta tm = MEM.get(vid);
                if (tm == null || TextUtils.isEmpty(tm.tags)) { untaggedLeft = true; break; }
            }
            if (targetIds.isEmpty() || (skippedEmpty > 0 && !untaggedLeft)) {
                final int se = skippedEmpty, snc = skippedNonCloud;
                if (se > 0) {
                    clearAllProbedEmpty(context);
                    setLastProbeCursor(context, "");
                }
                CloudThemeHelper.safeRunOnUi(tagAct, () -> {
                    tagBtn.setEnabled(true);
                    renderRef[0].run();
                    if (se > 0) {
                        android.widget.Toast.makeText(context,
                                "本轮探测结束：已清空 " + se + " 条失败缓存，再点一次只重试这些音色"
                                        + (snc > 0 ? ("；跳过 " + snc + " 个非云端音色") : ""),
                                android.widget.Toast.LENGTH_LONG).show();
                    } else if (all.isEmpty()) {
                        android.widget.Toast.makeText(context,
                                "当前声音池未读取到任何可用音色，请先在「声音池」确认已启用音色",
                                android.widget.Toast.LENGTH_LONG).show();
                    } else {
                        String tail = snc > 0 ? ("（另有 " + snc + " 个非云端音色不参与采样）") : "";
                        android.widget.Toast.makeText(context,
                                "所有云端音色都已有人工、词典、Gemini 或声学标签，无需重复打标" + tail,
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                });
                return;
            }
            String cursor = getLastProbeCursor(context);
            if (!TextUtils.isEmpty(cursor)) {
                int pos = targetIds.indexOf(cursor);
                if (pos >= 0 && pos + 1 < targetIds.size()) {
                    List<String> rotated = new ArrayList<>(targetIds.size());
                    rotated.addAll(targetIds.subList(pos + 1, targetIds.size()));
                    rotated.addAll(targetIds.subList(0, pos + 1));
                    targetIds = rotated;
                }
            }
            final int dictHitsFinal = dictHits;
            final int dictMetaFinal = dictMetaWritten;
            final int skippedNonCloudFinal = skippedNonCloud;
            final List<String> ids = targetIds;
            final Map<String, String> nms = nameMap, gps = grpMap;
            CloudThemeHelper.safeRunOnUi(tagAct, () -> {
            summary.setText("正在分析音色特点 0/" + ids.size() + "…");
            VoiceTimbreAnalyzer.analyzeMissingVoicesAsync(context, ids, nms, gps,
                    vid -> VoiceProbeSampler.probe(context, vid), 24, 180_000L,
                    new VoiceTimbreAnalyzer.ProgressCallback() {
                        @Override
                        public void onProgress(int done, int total, String currentName, String sourceUsed) {
                            CloudThemeHelper.safeRunOnUi(unwrapActivity(context), () ->
                                    summary.setText("正在打标 " + done + "/" + total + " · " + currentName));
                        }
                        @Override
                        public void onFinished(int updated, int geminiHits, int acousticHits, int keywordHits) {
                            CloudThemeHelper.safeRunOnUi(unwrapActivity(context), () -> {
                                tagBtn.setEnabled(true);
                                try {
                                    flushIfDirty(context);
                                } catch (Throwable ignored) {
                                }
                                renderRef[0].run();
                                String extraNote = VoiceTimbreAnalyzer.lastSummaryNote;
                                String doneMsg = "打标完成：更新 " + (updated + dictMetaFinal) + " 条"
                                        + "（标签 " + updated + "：关键词 " + keywordHits
                                        + " / Gemini " + geminiHits + " / 声学 " + acousticHits
                                        + "；词典核对 " + dictMetaFinal + "）"
                                        + " · 词典种子" + CustomVoiceDictStore.baseEntryCount()
                                        + "+用户" + CustomVoiceDictStore.userEntryCount()
                                        + "（files/voice/）"
                                        + "/本批命中" + dictHitsFinal
                                        + (skippedNonCloudFinal > 0 ? " · 跳过未入池/未入词典" + skippedNonCloudFinal : "")
                                        + (!TextUtils.isEmpty(extraNote) ? " · " + extraNote : "");
                                android.widget.Toast.makeText(context, doneMsg,
                                        android.widget.Toast.LENGTH_LONG).show();
                            });
                        }
                    });
            });
            } catch (Throwable th) {
                final String why = "打标准备失败：" + th;
                CloudThemeHelper.safeRunOnUi(tagAct, () -> {
                    tagBtn.setEnabled(true);
                    summary.setText("准备失败，可再点一次重试");
                    android.widget.Toast.makeText(context, why, android.widget.Toast.LENGTH_LONG).show();
                });
            }
            }, "mt-tag-prep").start();
        });
        tagBtn.setOnLongClickListener(v -> {
            clearAllProbedEmpty(context);
            setLastProbeCursor(context, "");
            android.widget.Toast.makeText(context, "已清空失败缓存与游标，再点「自动打标」会从头重试",
                    android.widget.Toast.LENGTH_LONG).show();
            return true;
        });
        dictBtn.setOnClickListener(v -> showCustomDictDialog(context, () -> {
            if (renderRef[0] != null) renderRef[0].run();
        }));
        addPoolBtn.setOnClickListener(v -> submitOneClickPoolAdd(context, addPoolBtn, () -> {
            if (renderRef[0] != null) renderRef[0].run();
        }));
        rolePairBtn.setOnClickListener(v -> {
            final Activity act = unwrapActivity(context);
            if (act == null) {
                android.widget.Toast.makeText(context, "请回到 App 主界面后再打开角色与配音",
                        android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                // fix108：统一进「角色与配音中心」，其里包含配音、纠错、AI 批量与声音池
                if (act instanceof org.nobody.multitts.cloud.ui.RoleStudioActivity) {
                    ((org.nobody.multitts.cloud.ui.RoleStudioActivity) act).showTab(
                            org.nobody.multitts.cloud.ui.RoleStudioActivity.TAB_ROLE);
                } else {
                    act.startActivity(new android.content.Intent(act,
                            org.nobody.multitts.cloud.ui.RoleStudioActivity.class));
                }
            } catch (Throwable t) {
                android.widget.Toast.makeText(context, "无法打开角色与配音：" + t.getMessage(),
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        });

        aliasBtn.setOnClickListener(v -> {
            int n = applyTaggedAliasesAll(context);
            renderRef[0].run();
            android.widget.Toast.makeText(context,
                    n > 0 ? ("已为 " + n + " 个音色同步特色别名，顶栏引擎已刷新")
                            : "暂无可命名的带标签音色，请先点「自动打标」",
                    android.widget.Toast.LENGTH_SHORT).show();
        });
        restoreNameBtn.setOnClickListener(v -> {
            int n = clearAllAliases(context);
            renderRef[0].run();
            android.widget.Toast.makeText(context,
                    n > 0 ? ("已还原 " + n + " 个音色的原始名称，顶栏引擎已刷新") : "当前没有已改名的特色别名",
                    android.widget.Toast.LENGTH_SHORT).show();
        });
        pruneBtn.setOnLongClickListener(v -> {
            confirmClearAllMetaDialog(context, () -> {
                if (renderRef[0] != null) renderRef[0].run();
            });
            return true;
        });
        refreshBtn.setOnClickListener(v -> {
            final Activity rAct = unwrapActivity(context);
            new Thread(() -> {
                try {
                    seedMissingFromPool(context);
                } catch (Throwable ignored) {
                }
                CloudThemeHelper.safeRunOnUi(rAct, () -> {
                    if (renderRef[0] != null) renderRef[0].run();
                });
            }, "mt-meta-refresh").start();
        });
        pruneBtn.setOnClickListener(v -> {
            pruneBtn.setEnabled(false);
            summary.setText("正在后台清理失效音色缓存…");
            final Activity pAct = unwrapActivity(context);
            new Thread(() -> {
                try {
                    List<Map.Entry<String, Meta>> snap = getSortedEntries(context);
                    List<String> allIds = new ArrayList<>(snap.size());
                    for (Map.Entry<String, Meta> e : snap) allIds.add(e.getKey());
                    Set<String> live = VoiceProbeSampler.findExistingIds(allIds);
                    if (live == null) {
                        CloudThemeHelper.safeRunOnUi(pAct, () -> {
                            pruneBtn.setEnabled(true);
                            renderRef[0].run();
                            android.widget.Toast.makeText(context,
                                    "宿主引擎表暂时为空，已取消清理防止误删",
                                    android.widget.Toast.LENGTH_SHORT).show();
                        });
                        return;
                    }
                    final int removed = pruneOrphans(context, live);
                    CloudThemeHelper.safeRunOnUi(pAct, () -> {
                        pruneBtn.setEnabled(true);
                        renderRef[0].run();
                        android.widget.Toast.makeText(context,
                                removed > 0 ? ("已清理 " + removed + " 条失效幽灵缓存")
                                        : "没有需要清理的失效幽灵缓存",
                                android.widget.Toast.LENGTH_SHORT).show();
                    });
                } catch (Throwable t) {
                    CloudThemeHelper.safeRunOnUi(pAct, () -> {
                        pruneBtn.setEnabled(true);
                        renderRef[0].run();
                        android.widget.Toast.makeText(context,
                                "清理失败：" + t.getClass().getSimpleName(),
                                android.widget.Toast.LENGTH_SHORT).show();
                    });
                }
            }, "mt-prune-ghosts").start();
        });
        renderRef[0].run();
        return root;
    }

    public static void showVoiceMetaManagerDialog(final Activity activity) {
        showVoiceMetaManagerDialog(activity, null);
    }

    /**
     * MD3 统一壳子版 UI 入口：展示音色中文名 + 状态标签（「待确认」置顶），改完即时回调刷新外部按钮计数。
     */
    public static void showVoiceMetaManagerDialog(final Activity activity, final Runnable onChanged) {
        if (activity == null) return;
        ensureLoaded(activity);
        final List<Map.Entry<String, Meta>> entries;
        synchronized (VoiceMetaStore.class) {
            entries = new ArrayList<>(MEM.entrySet());
        }
        Collections.sort(entries, new Comparator<Map.Entry<String, Meta>>() {
            private int rank(String s) {
                if (SRC_GUESS.equals(s)) return 0;
                if (SRC_MANUAL.equals(s)) return 1;
                return 2;
            }
            @Override
            public int compare(Map.Entry<String, Meta> a, Map.Entry<String, Meta> b) {
                int ra = rank(a.getValue().source);
                int rb = rank(b.getValue().source);
                if (ra != rb) return ra - rb;
                String na = !TextUtils.isEmpty(a.getValue().displayName) ? a.getValue().displayName : a.getKey();
                String nb = !TextUtils.isEmpty(b.getValue().displayName) ? b.getValue().displayName : b.getKey();
                return na.compareTo(nb);
            }
        });
        int cManual = 0, cNative = 0, cGuess = 0;
        for (Map.Entry<String, Meta> e : entries) {
            String s = e.getValue().source;
            if (SRC_MANUAL.equals(s)) cManual++;
            else if (SRC_NATIVE.equals(s)) cNative++;
            else cGuess++;
        }

        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "音色元数据校对", null);
        TextView summary = new TextView(activity);
        summary.setText("待确认 " + cGuess + " · 人工已校 " + cManual + " · 原生字段 " + cNative + "（点击条目即可修正）");
        summary.setTextSize(12.5f);
        summary.setTextColor(CloudThemeHelper.textSecondary(activity));
        summary.setPadding(0, 0, 0, CloudThemeHelper.dp(activity, 8));
        outer.addView(summary);

        ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        if (entries.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText("当前暂无音色元数据，请点「自动打标」或「刷新」读取声音池并匹配词典。");
            empty.setTextSize(13f);
            empty.setGravity(Gravity.CENTER);
            empty.setTextColor(CloudThemeHelper.textSecondary(activity));
            empty.setPadding(CloudThemeHelper.dp(activity, 12), CloudThemeHelper.dp(activity, 24),
                    CloudThemeHelper.dp(activity, 12), CloudThemeHelper.dp(activity, 24));
            body.addView(empty);
        } else {
            for (final Map.Entry<String, Meta> e : entries) {
                final String voiceId = e.getKey();
                final Meta m = e.getValue();
                final String shownName = !TextUtils.isEmpty(m.displayName) ? m.displayName : voiceId;

                LinearLayout card = CloudThemeHelper.createCard(activity);
                TextView tvTitle = new TextView(activity);
                tvTitle.setText("[" + sourceLabel(m.source) + "] " + shownName);
                tvTitle.setTextSize(14f);
                tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tvTitle.setTextColor(SRC_GUESS.equals(m.source)
                        ? CloudThemeHelper.primary(activity)
                        : CloudThemeHelper.textPrimary(activity));
                card.addView(tvTitle);

                String metaText = "引擎: " + engineLabelOf(voiceId, shownName)
                        + " · 性别: " + genderLabel(m.gender) + " · 年龄: " + ageLabel(m.ageGroup);
                if (!shownName.equals(voiceId)) {
                    metaText += " · " + voiceId;
                }
                TextView tvSub = new TextView(activity);
                tvSub.setText(metaText);
                tvSub.setTextSize(11.5f);
                tvSub.setTextColor(CloudThemeHelper.textSecondary(activity));
                tvSub.setPadding(0, CloudThemeHelper.dp(activity, 2), 0, 0);
                card.addView(tvSub);

                card.setOnClickListener(v -> {
                    CloudThemeHelper.safeDismissDialog(dialog);
                    showEditSingleMetaDialog(activity, voiceId, shownName, m, onChanged, true);
                });
                body.addView(card);
            }
        }

        Button closeBtn = CloudThemeHelper.createPillButton(activity, "关闭", false);
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clLp.topMargin = CloudThemeHelper.dp(activity, 8);
        closeBtn.setOnClickListener(v -> {
            CloudThemeHelper.safeDismissDialog(dialog);
            if (onChanged != null) onChanged.run();
        });
        outer.addView(closeBtn, clLp);
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    /** fix114：音色元数据列表补上引擎/platform 标识（统一复用 RoleCastingStore 的引擎判断）。 */
    static String engineLabelOf(String voiceId, String displayName) {
        String e = "";
        try {
            e = RoleCastingStore.engineLabelFor(voiceId, displayName);
        } catch (Throwable ignored) {
        }
        return TextUtils.isEmpty(e) ? "未知引擎" : e;
    }

    private static void confirmDeleteMetaVoice(final Context context, final Activity act,
                                               final String voiceId, final String shownName,
                                               final View root, final Runnable[] renderRef) {
        Runnable doDelete = () -> {
            final Context appCtx = context.getApplicationContext();
            SynthesisLimiter.runBackground(() -> {
                int n = deleteVoiceFromPoolAndMeta(appCtx, voiceId);
                root.post(() -> {
                    Toast.makeText(context,
                            n > 0 ? ("已删除音色「" + shownName + "」") : "没有找到可删除的声音池记录",
                            Toast.LENGTH_SHORT).show();
                    if (renderRef != null && renderRef[0] != null) renderRef[0].run();
                });
            });
        };
        if (act == null || act.isFinishing()) {
            doDelete.run();
            return;
        }
        CloudThemeHelper.confirm(act, "删除音色「" + shownName + "」",
                "会从声音池和音色元数据中移除（不删除引擎里的内置音色）；已绑定这个音色的角色需要重新选音色。",
                "删除", doDelete, "取消", null);
    }

    /**
     * fix125：从 voice_pool.yaml 文本中移除指定 value 的 VoiceItem 块（保留其他音色与原始 YAML 结构）。
     * 纯文本处理，不依赖 SnakeYAML，删一条只影响它自己；块之间用顶层 `- !!...` 或 `- ` 切分。
     */
    static String removeVoiceFromPoolYamlText(String yaml, String voiceId) {
        if (TextUtils.isEmpty(yaml) || TextUtils.isEmpty(voiceId)) return yaml;
        String vid = voiceId.trim();
        String[] lines = yaml.split("\n", -1);
        StringBuilder out = new StringBuilder(yaml.length());
        StringBuilder block = new StringBuilder();
        boolean inBlock = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            boolean itemStart = line.startsWith("- ");
            // 顶层分组名（如「男性中年:」）不能被算进上一条 VoiceItem 的块里，否则删 fish 会连带删掉下一组标题
            boolean topLevel = !line.isEmpty()
                    && line.charAt(0) != ' ' && line.charAt(0) != '\t'
                    && !itemStart;
            if ((itemStart || topLevel) && inBlock) {
                String b = block.toString();
                if (!isMatchingVoiceBlock(b, vid)) out.append(b);
                block.setLength(0);
                inBlock = false;
            }
            if (itemStart) inBlock = true;
            if (inBlock) {
                block.append(line);
                if (i < lines.length - 1) block.append('\n');
            } else {
                out.append(line);
                if (i < lines.length - 1) out.append('\n');
            }
        }
        if (inBlock) {
            String b = block.toString();
            if (!isMatchingVoiceBlock(b, vid)) out.append(b);
        }
        return out.toString();
    }

    private static boolean isMatchingVoiceBlock(String block, String vid) {
        if (TextUtils.isEmpty(block)) return false;
        for (String l : block.split("\n")) {
            String t = l.trim();
            if (!t.startsWith("value:")) continue;
            String val = t.substring("value:".length()).trim();
            if (val.startsWith("\"")) val = val.substring(1);
            if (val.endsWith("\"")) val = val.substring(0, val.length() - 1);
            if (val.startsWith("'")) val = val.substring(1);
            if (val.endsWith("'")) val = val.substring(0, val.length() - 1);
            return vid.equals(val.trim());
        }
        return false;
    }

    /** 删除音色时同步从 voice_pool.yaml 抹掉对应条目，保证内存池/DB 都空时回退 YAML 也不会复活。 */
    private static boolean removeVoiceFromPoolYaml(Context ctx, String vid) {
        try {
            File f = VoiceYaml.path(ctx, "voice_pool.yaml");
            if (f == null || !f.isFile() || f.length() <= 0 || f.length() > 20_000_000L) return false;
            String text = readTextFile(f);
            if (text == null || text.isEmpty()) return false;
            String cleaned = removeVoiceFromPoolYamlText(text, vid);
            if (cleaned == null || cleaned.equals(text)) return false;
            File tmp = new File(f.getParentFile(), f.getName() + ".fix125.tmp");
            writeTextFile(tmp, cleaned);
            if (!tmp.renameTo(f)) {
                writeTextFile(f, cleaned);
                tmp.delete();
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String readTextFile(File f) throws java.io.IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void writeTextFile(File f, String text) throws java.io.IOException {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f, false)) {
            out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    /**
     * fix114：从音色元数据列表删除一个音色——同步移除宿主声音池 O6.j.f/g 与 SQLite VoiceItem 行，
     * 并清掉 VoiceMetaStore 缓存与探测失败记录，刷新后不会又被 seedMissingFromPool 种回来。
     */
    public static int deleteVoiceFromPoolAndMeta(Context ctx, String voiceId) {
        if (ctx == null || TextUtils.isEmpty(voiceId)) return 0;
        return deleteVoicesFromPoolAndMeta(ctx, Collections.singletonList(voiceId.trim()));
    }

    /**
     * fix175：批量删除音色（声音池/DB/YAML + 元数据墓碑），宿主缓存与 CoreKernel 只刷新一次。
     * 供「清幽灵」一次清理几十条失效缓存，避免逐条调用 reloadHostCaches 造成卡顿。
     */
    @SuppressWarnings("unchecked")
    private static int deleteVoicesFromPoolAndMeta(Context ctx, List<String> voiceIds) {
        if (ctx == null || voiceIds == null || voiceIds.isEmpty()) return 0;
        final Set<String> ids = new LinkedHashSet<>();
        for (String v : voiceIds) {
            if (!TextUtils.isEmpty(v)) ids.add(v.trim());
        }
        if (ids.isEmpty()) return 0;
        int removed = 0;
        try {
            Class<?> o6j = Class.forName("O6.j");
            Class<?> viCls = Class.forName("org.nobody.multitts.tts.role.VoiceItem");
            java.lang.reflect.Field valField = viCls.getField("value");
            synchronized (o6j) {
                for (String fieldName : new String[]{"f", "g"}) {
                    try {
                        Object mapObj = o6j.getField(fieldName).get(null);
                        if (!(mapObj instanceof Map)) continue;
                        Map<Object, Object> map = (Map<Object, Object>) mapObj;
                        List<Object> emptyKeys = new ArrayList<>();
                        for (Map.Entry<Object, Object> en : map.entrySet()) {
                            Object bucketObj = en.getValue();
                            if (!(bucketObj instanceof List)) continue;
                            List<Object> bucket = (List<Object>) bucketObj;
                            Iterator<Object> it = bucket.iterator();
                            while (it.hasNext()) {
                                Object item = it.next();
                                if (item == null) continue;
                                Object v = valField.get(item);
                                if (v instanceof String && ids.contains(((String) v).trim())) {
                                    it.remove();
                                    if ("f".equals(fieldName)) removed++;
                                }
                            }
                            if (bucket.isEmpty()) emptyKeys.add(en.getKey());
                        }
                        for (Object k : emptyKeys) map.remove(k);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // 删 SQLite VoiceItem 对应行，防止重进 App 后从数据库复活
        try {
            String[] dbNames = ctx.databaseList();
            if (dbNames != null) {
                for (String dbName : dbNames) {
                    if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm")
                            || dbName.endsWith("-journal")) continue;
                    File dbFile = ctx.getDatabasePath(dbName);
                    if (dbFile == null || !dbFile.exists()) continue;
                    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                            dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                        String tbl = findVoiceItemTableByCols(db);
                        if (tbl == null) continue;
                        String qt = "`" + tbl.replace("`", "``") + "`";
                        db.beginTransaction();
                        try {
                            for (String vid : ids) {
                                int n = db.delete(qt, "`value` = ?", new String[]{vid});
                                if (n > 0 && removed == 0) removed = n;
                            }
                            db.setTransactionSuccessful();
                        } finally {
                            db.endTransaction();
                        }
                        try (Cursor wc = db.rawQuery("PRAGMA wal_checkpoint(PASSIVE)", null)) {
                            if (wc != null) wc.close();
                        } catch (Throwable ignored) {}
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        // fix125：同步清掉 voice_pool.yaml 里的废弃条目；若内存/DB 池清空后需要回退 YAML，也不会把已删音色带回来
        try {
            File f = VoiceYaml.path(ctx, "voice_pool.yaml");
            if (f != null && f.isFile() && f.length() > 0 && f.length() <= 20_000_000L) {
                String text = readTextFile(f);
                if (text != null && !text.isEmpty()) {
                    String cleaned = text;
                    for (String vid : ids) {
                        cleaned = removeVoiceFromPoolYamlText(cleaned, vid);
                    }
                    if (cleaned != null && !cleaned.equals(text)) {
                        File tmp = new File(f.getParentFile(), f.getName() + ".fix125.tmp");
                        writeTextFile(tmp, cleaned);
                        if (!tmp.renameTo(f)) {
                            writeTextFile(f, cleaned);
                            tmp.delete();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 清元数据与探测失败缓存
        synchronized (VoiceMetaStore.class) {
            ensureLoaded(ctx);
            // fix125：先立墓碑再清内存，防止随后刷新被引擎 speaker 目录/后台分析重新种回
            boolean deletedChanged = false;
            for (String vid : ids) {
                if (DELETED.add(vid)) deletedChanged = true;
            }
            if (deletedChanged) persistDeletedLocked(ctx);
            for (String vid : ids) {
                if (MEM.remove(vid) != null) {
                    removed++;
                    sDirty = true;
                }
            }
            if (sDirty) flushIfDirty(ctx);
            try {
                Set<String> pe = getProbedEmptyIds(ctx);
                if (!pe.isEmpty() && pe.removeAll(ids)) saveProbedEmptyIds(ctx, pe);
            } catch (Throwable ignored) {}
        }
        try {
            CoreKernel own = CoreKernel.ensure(ctx);
            if (own != null) {
                for (String vid : ids) {
                    own.voicePool().remove(vid);
                    own.catalog().removeSpeaker(vid);
                }
            }
        } catch (Throwable ignored) {}
        try { HostBridge.reloadHostCaches(); } catch (Throwable ignored) {}
        try { BackgroundRoleAnalyzer.invalidatePoolSnapshot(); } catch (Throwable ignored) {}
        // fix125：防并发刷新用删除前的旧池快照把墓碑解除并写回 MEM；删除收尾再清一次（不额外写 SharedPreferences）
        synchronized (VoiceMetaStore.class) {
            for (String vid : ids) {
                if (MEM.remove(vid) != null) {
                    sDirty = true;
                }
            }
            if (sDirty) flushIfDirty(ctx);
        }
        return removed;
    }

    private static void showEditSingleMetaDialog(final Activity activity, final String voiceId,
                                                 final String shownName, final Meta cur,
                                                 final Runnable onChanged, final boolean reopenDialog) {
        final int[] gSel = {0};
        if ("female".equals(cur.gender)) gSel[0] = 1;
        else if (TextUtils.isEmpty(cur.gender)) gSel[0] = 2;
        // 第 1 步：性别（统一走 CloudThemeHelper.showSingleChoice，"恢复自动"作为主色描边行）
        java.util.List<CloudThemeHelper.Item> gItems = new java.util.ArrayList<>();
        gItems.add(new CloudThemeHelper.Item("男"));
        gItems.add(new CloudThemeHelper.Item("女"));
        gItems.add(new CloudThemeHelper.Item("未知"));
        gItems.add(new CloudThemeHelper.Item("恢复自动", "清除这个音色的手工修正，交回自动判定", "重置", true));
        CloudThemeHelper.showActionList(activity, "修正性别：" + shownName,
                "第 1 步 / 共 3 步，点一行即选定。当前：" + genderLabel(cur.gender),
                null, gItems, idx -> {
                    if (idx == 3) {
                        clearManualOverride(activity, voiceId);
                        BackgroundRoleAnalyzer.invalidatePoolSnapshot();
                        if (onChanged != null) onChanged.run();
                        if (reopenDialog) showVoiceMetaManagerDialog(activity, onChanged);
                        return;
                    }
                    String chosenG = idx == 0 ? "male" : (idx == 1 ? "female" : "");
                    showAgeStep(activity, voiceId, chosenG, shownName, cur, onChanged, reopenDialog);
                }, () -> {
                    if (reopenDialog) showVoiceMetaManagerDialog(activity, onChanged);
                });
    }

    private static void showAgeStep(final Activity activity, final String voiceId, final String chosenG,
                                    final String shownName, final Meta cur,
                                    final Runnable onChanged, final boolean reopenDialog) {
        final String[] aLabels = {"儿童", "少年", "青年", "中年", "老年", "未标"};
        final String[] aValues = {"child", "teen", "young", "middle", "elder", ""};
        final int[] aSel = {5};
        for (int i = 0; i < aValues.length; i++) {
            if (aValues[i].equals(cur.ageGroup)) { aSel[0] = i; break; }
        }
        // 第 2 步：年龄
        CloudThemeHelper.showSingleChoice(activity, "修正年龄：" + shownName,
                "第 2 步 / 共 3 步 · 性别已选「" + genderLabel(chosenG) + "」，当前年龄：" + ageLabel(cur.ageGroup),
                aLabels, aSel[0], idx -> {
                    final String chosenA = aValues[idx];
                    setManualOverride(activity, voiceId, chosenG, chosenA);
                    showTagsStep(activity, voiceId, shownName, onChanged, reopenDialog);
                }, () -> {
                    if (reopenDialog) showVoiceMetaManagerDialog(activity, onChanged);
                });
    }

    private static void showTagsStep(final Activity activity, final String voiceId, final String shownName,
                                     final Runnable onChanged, final boolean reopenDialog) {
        final String[] tArr = VoiceTimbreAnalyzer.STANDARD_TAGS;
        final boolean[] checked = new boolean[tArr.length];
        String curTags = getCachedTags(activity, voiceId);
        if (!TextUtils.isEmpty(curTags)) {
            for (int ti = 0; ti < tArr.length; ti++) {
                if (curTags.contains(tArr[ti])) checked[ti] = true;
            }
        }
        // 第 3 步：声色特点（多选，最多 3 项）
        CloudThemeHelper.showMultiChoice(activity, "声色特点：" + shownName,
                "第 3 步 / 共 3 步 · 最多选 3 项，多选按顺序截取", tArr, checked, "保存",
                () -> {
                    List<String> chosen = new ArrayList<>();
                    for (int ti = 0; ti < tArr.length && chosen.size() < 3; ti++) {
                        if (checked[ti]) chosen.add(tArr[ti]);
                    }
                    setManualTags(activity, voiceId, TextUtils.join(",", chosen));
                    BackgroundRoleAnalyzer.invalidatePoolSnapshot();
                    if (onChanged != null) onChanged.run();
                    if (reopenDialog) showVoiceMetaManagerDialog(activity, onChanged);
                },
                () -> {
                    BackgroundRoleAnalyzer.invalidatePoolSnapshot();
                    if (onChanged != null) onChanged.run();
                    if (reopenDialog) showVoiceMetaManagerDialog(activity, onChanged);
                });
    }
}
