package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import org.json.JSONObject;

/**
 * 音色元数据持久化缓存表（voice_meta）：
 * - Key: voice value / id
 * - 优先级：人工覆盖(manual) > 宿主原生字段(native) > 已缓存推断(guess) > 首次关键词推断
 * - 避免每次读声音池都重跑正则猜测，并支持 UI 标记「待确认(guess)」及人工修正
 */
public final class VoiceMetaStore {

    private static final String PREF_NAME = "cloud_tts_prefs";
    private static final String KEY_META_JSON = "voice_meta_store_v1";

    public static final String SRC_MANUAL = "manual";
    public static final String SRC_NATIVE = "native";
    public static final String SRC_GUESS = "guess";

    public static final class Meta {
        public final String gender;   // "male" / "female" / ""
        public final String ageGroup; // "child" / "teen" / "young" / "middle" / "elder" / ""
        public final String source;   // SRC_MANUAL / SRC_NATIVE / SRC_GUESS
        public final long updatedAt;

        Meta(String gender, String ageGroup, String source, long updatedAt) {
            this.gender = gender == null ? "" : gender;
            this.ageGroup = ageGroup == null ? "" : ageGroup;
            this.source = source == null ? SRC_GUESS : source;
            this.updatedAt = updatedAt;
        }
    }

    private static final Map<String, Meta> MEM = new HashMap<>();
    private static volatile boolean sLoaded = false;
    private static volatile boolean sDirty = false;

    private VoiceMetaStore() {}

    private static synchronized void ensureLoaded(Context ctx) {
        if (sLoaded || ctx == null) return;
        sLoaded = true;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_META_JSON, "");
            if (TextUtils.isEmpty(raw)) return;
            JSONObject root = new JSONObject(raw);
            Iterator<String> it = root.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject o = root.optJSONObject(k);
                if (o == null || TextUtils.isEmpty(k)) continue;
                MEM.put(k, new Meta(
                        o.optString("g", ""),
                        o.optString("a", ""),
                        o.optString("s", SRC_GUESS),
                        o.optLong("t", 0L)
                ));
            }
        } catch (Throwable ignored) {}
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
                root.put(e.getKey(), o);
            }
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_META_JSON, root.toString())
                    .apply();
        } catch (Throwable ignored) {}
    }

    /**
     * 获取或写入音色元数据。
     * 规则：manual 永不被自动覆盖；native 优先于 guess；已有 guess 不重复推断。
     */
    public static synchronized Meta getOrRecord(Context ctx, String voiceId,
                                                String nativeGender, String inferredGender,
                                                String inferredAge) {
        if (TextUtils.isEmpty(voiceId)) {
            return new Meta(
                    !TextUtils.isEmpty(nativeGender) ? nativeGender : inferredGender,
                    inferredAge,
                    !TextUtils.isEmpty(nativeGender) ? SRC_NATIVE : SRC_GUESS,
                    0L
            );
        }
        ensureLoaded(ctx);
        Meta existing = MEM.get(voiceId);
        if (existing != null && SRC_MANUAL.equals(existing.source)) {
            return existing;
        }
        if (existing != null && SRC_NATIVE.equals(existing.source) && TextUtils.isEmpty(nativeGender)) {
            return existing;
        }
        if (!TextUtils.isEmpty(nativeGender)) {
            String age = !TextUtils.isEmpty(inferredAge)
                    ? inferredAge
                    : (existing != null ? existing.ageGroup : "");
            if (existing == null || !SRC_NATIVE.equals(existing.source)
                    || !nativeGender.equals(existing.gender)
                    || (!TextUtils.isEmpty(age) && !age.equals(existing.ageGroup))) {
                Meta m = new Meta(nativeGender, age, SRC_NATIVE, System.currentTimeMillis());
                MEM.put(voiceId, m);
                sDirty = true;
                return m;
            }
            return existing;
        }
        if (existing != null) {
            return existing;
        }
        Meta m = new Meta(inferredGender, inferredAge, SRC_GUESS, System.currentTimeMillis());
        MEM.put(voiceId, m);
        sDirty = true;
        return m;
    }

    public static synchronized void setManualOverride(Context ctx, String voiceId,
                                                      String gender, String ageGroup) {
        if (TextUtils.isEmpty(voiceId)) return;
        ensureLoaded(ctx);
        MEM.put(voiceId, new Meta(gender, ageGroup, SRC_MANUAL, System.currentTimeMillis()));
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
}
