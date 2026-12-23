package org.nobody.multitts.cloud;

import android.content.Context;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * 宿主混淆类反射防腐层（HostBridge）：
 * 统一收口对宿主混淆符号（Z6.o、R6.i、O6.j、Q6.b、Q6.c、K6.d 等）的反射访问与方法缓存，
 * 避免业务与 UI 类中散落大量重复的 Class.forName 调用，并提供运行期契约自检。
 */
public final class HostBridge {

    private static volatile Method cachedZ6oReload;
    private static volatile Method cachedR6iReload;
    private static volatile java.lang.reflect.Field cachedO6jCacheField;
    private static volatile Method cachedGuavaPut;
    private static volatile Method cachedGuavaGetIfPresent;
    private static volatile boolean roleCacheBackfilled = false;
    private static volatile Method cachedQ6bDelete;
    private static volatile Method cachedQ6cReload;
    private static volatile Method cachedQ6cSaveSpeakers;

    private HostBridge() {
    }

    /**
     * 刷新宿主全局配置与引擎内存缓存（Z6.o.d() + R6.i.e()）。
     */
    public static void reloadHostCaches() {
        try {
            Method m = cachedZ6oReload;
            if (m == null) {
                m = Class.forName("Z6.o").getMethod("d");
                cachedZ6oReload = m;
            }
            m.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            Method m = cachedR6iReload;
            if (m == null) {
                m = Class.forName("R6.i").getMethod("e");
                cachedR6iReload = m;
            }
            m.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        reloadVoicePoolCaches();
        // 顺手做一次角色库体检（10 分钟节流）：把历史坏正则修成安全值，
        // 否则一条名字带 * 的规则会让整批角色规则编译失败、朗读不切音色。
        try {
            Context appCtx = resolveHostAppContext();
            if (appCtx != null) HostRoleDoctor.ensureHealthy(appCtx);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 重建宿主声音池启用列表（O6.j.c() 从 O6.j.f 重建 O6.j.g），并重置脏标记数组与角色缓存。
     * 注意：绝不能调用 O6.j.j()，因为 O6.j.j() 是“清空数据库表并把内存 O6.j.f 写回数据库”。
     */
    public static void reloadVoicePoolCaches() {
        try {
            Class<?> o6j = Class.forName("O6.j");
            try { o6j.getMethod("c").invoke(null); } catch (Throwable ignored) {}
            try { o6j.getMethod("m").invoke(null); } catch (Throwable ignored) {}
            try {
                Object dirty = o6j.getField("c").get(null);
                if (dirty instanceof boolean[]) {
                    java.util.Arrays.fill((boolean[]) dirty, true);
                }
            } catch (Throwable ignored) {}
            // 绝不调用 O6.j.d.invalidateAll()：会清空内存分配表（并在未修补宿主上触发 O6.h 删库），
            // 仅安全刷新本地 DialogueContextTracker 缓存。
            invalidateRoleMemoryCache();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private static Object getRoleMemoryCache() {
        try {
            java.lang.reflect.Field f = cachedO6jCacheField;
            if (f == null) {
                f = Class.forName("O6.j").getField("d");
                cachedO6jCacheField = f;
            }
            return f.get(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    /**
     * 同步读取宿主角色记忆缓存（O6.j.d）当前命中值。
     */
    public static String getRoleMemoryCacheIfPresent(Object key) {
        if (key == null) return null;
        Object memCache = getRoleMemoryCache();
        if (memCache == null) return null;
        try {
            Method get = cachedGuavaGetIfPresent;
            if (get == null) {
                get = Class.forName("com.google.common.cache.Cache").getMethod("getIfPresent", Object.class);
                cachedGuavaGetIfPresent = get;
            }
            Object val = get.invoke(memCache, key);
            return val instanceof String ? (String) val : null;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static volatile boolean roleCacheBackfillInProgress = false;

    public static boolean isRoleCacheBackfilled() {
        return roleCacheBackfilled;
    }

    /**
     * 从 VoicePair 表把尚未进入 O6.j.d 的角色映射补回宿主内存缓存（O6.j.d 最大容量由 O6/j.smali 初始化保证 >= 1000）。
     * 采用可重试状态机：仅当全部有效条目成功写入并核对存在后才标记完成；任何异常均保持未完成以便后续重试。
     */
    public static void ensureRoleCacheCapacity(Context ctx, int minCapacity) {
        if (roleCacheBackfilled) return;
        Object memCache = getRoleMemoryCache();
        if (memCache == null) return;
        synchronized (HostBridge.class) {
            if (roleCacheBackfilled || roleCacheBackfillInProgress) return;
            roleCacheBackfillInProgress = true;
            try {
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                Object res = vpCls.getMethod("load").invoke(null);
                if (!(res instanceof List)) {
                    return;
                }
                List<?> vpList = (List<?>) res;
                Method put = cachedGuavaPut;
                if (put == null) {
                    put = Class.forName("com.google.common.cache.Cache").getMethod("put", Object.class, Object.class);
                    cachedGuavaPut = put;
                }
                java.util.Map<String, String> expected = new java.util.LinkedHashMap<>();
                for (Object item : vpList) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    String v = (String) vpCls.getField("voice").get(item);
                    if (p != null && !p.isEmpty() && v != null && !v.isEmpty()) {
                        expected.put(p, v);
                        Object cur = getRoleMemoryCacheIfPresent(p);
                        if (cur == null || !v.equals(String.valueOf(cur))) {
                            put.invoke(memCache, p, v);
                        }
                    }
                }
                java.util.Map<String, String> actual = new java.util.HashMap<>();
                for (String key : expected.keySet()) {
                    Object cur = getRoleMemoryCacheIfPresent(key);
                    if (cur != null) {
                        actual.put(key, String.valueOf(cur));
                    }
                }
                if (verifyBackfillValues(expected, actual)) {
                    roleCacheBackfilled = true;
                }
            } catch (Throwable ignored) {
                roleCacheBackfilled = false;
            } finally {
                roleCacheBackfillInProgress = false;
            }
        }
    }

    /** fix81：严格校验回填结果——不仅检查键存在，还必须校验缓存值与 VoicePair 持久化源完全一致。 */
    public static boolean verifyBackfillValues(java.util.Map<String, String> expected,
                                               java.util.Map<String, String> actual) {
        if (expected == null || expected.isEmpty() || actual == null) return false;
        for (java.util.Map.Entry<String, String> e : expected.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || k.isEmpty() || v == null || v.isEmpty()) continue;
            if (!v.equals(actual.get(k))) return false;
        }
        return true;
    }

    /** fix82：将持久化源 dbSnapshot 同步到 memCache（缺失或值不一致均覆盖），并回读校验非空且键值全等。 */
    public static boolean backfillMap(java.util.Map<String, String> dbSnapshot,
                                      java.util.Map<String, String> memCache) {
        if (dbSnapshot == null || dbSnapshot.isEmpty() || memCache == null) return false;
        java.util.Map<String, String> expected = new java.util.LinkedHashMap<>();
        for (java.util.Map.Entry<String, String> e : dbSnapshot.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || k.isEmpty() || v == null || v.isEmpty()) continue;
            expected.put(k, v);
            String cur = memCache.get(k);
            if (cur == null || !v.equals(cur)) {
                memCache.put(k, v);
            }
        }
        return verifyBackfillValues(expected, memCache);
    }

    public static void putRoleMemoryCache(Object key, Object value) {
        if (key == null || value == null) return;
        ensureRoleCacheCapacity(null, 500);
        Object memCache = getRoleMemoryCache();
        if (memCache != null) {
            try {
                Method put = cachedGuavaPut;
                if (put == null) {
                    put = Class.forName("com.google.common.cache.Cache").getMethod("put", Object.class, Object.class);
                    cachedGuavaPut = put;
                }
                put.invoke(memCache, key, value);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        DialogueContextTracker.invalidateVoicePairCache();
    }

    /**
     * 安全清空角色缓存：
     * 绝不调用 O6.j.d.invalidateAll()，因为 Guava invalidateAll 会对所有缓存键触发
     * RemovalListener(O6.h) -> VoicePair.delete(key) 清空整张分配表；
     * 仅刷新本地 DialogueContextTracker 缓存。
     */
    public static void invalidateRoleMemoryCache() {
        DialogueContextTracker.invalidateVoicePairCache();
    }

    public static void invalidateRoleMemoryCacheKey(Object key) {
        if (key == null) return;
        Object memCache = getRoleMemoryCache();
        if (memCache != null) {
            try {
                Method inv = Class.forName("com.google.common.cache.Cache").getMethod("invalidate", Object.class);
                inv.invoke(memCache, key);
            } catch (Throwable ignored) {}
        }
        DialogueContextTracker.invalidateVoicePairCache();
    }

    /**
     * 尝试从宿主 VoicePair 表删除指定角色映射，并通过重载确认是否已实际移除。
     */
    public static boolean deleteVoicePairNoVerify(String personKey, String voiceId) {
        if (personKey == null || personKey.isEmpty()) return false;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object targetObj = null;
            if (voiceId != null) {
                try {
                    targetObj = vpCls.getConstructor(String.class, String.class).newInstance(personKey, voiceId);
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
            boolean invoked = false;
            String[] objMethods = {"delete", "remove", "del"};
            if (targetObj != null) {
                for (String mn : objMethods) {
                    try {
                        Method m = vpCls.getMethod(mn, vpCls);
                        m.invoke(null, targetObj);
                        invoked = true;
                        break;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
            if (!invoked) {
                for (String mn : objMethods) {
                    try {
                        Method m = vpCls.getMethod(mn, String.class);
                        m.invoke(null, personKey);
                        invoked = true;
                        break;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
            boolean stillExists = false;
            if (invoked) {
                try {
                    Object res = vpCls.getMethod("load").invoke(null);
                    if (res instanceof List) {
                        for (Object item : (List<?>) res) {
                            if (item == null) continue;
                            Object p = vpCls.getField("person").get(item);
                            if (personKey.equals(p)) {
                                stillExists = true;
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (!invoked || stillExists) {
                try {
                    Object res = vpCls.getMethod("load").invoke(null);
                    if (res instanceof List) {
                        java.util.ArrayList<Object> kept = new java.util.ArrayList<>();
                        boolean removedAny = false;
                        for (Object item : (List<?>) res) {
                            if (item == null) continue;
                            Object p = vpCls.getField("person").get(item);
                            if (personKey.equals(p)) {
                                removedAny = true;
                                continue;
                            }
                            kept.add(item);
                        }
                        if (removedAny) {
                            vpCls.getMethod("save", List.class).invoke(null, kept);
                            try {
                                Object dirty = Class.forName("O6.j").getField("c").get(null);
                                if (dirty instanceof boolean[]) {
                                    java.util.Arrays.fill((boolean[]) dirty, true);
                                }
                            } catch (Throwable ignored) {}
                            invoked = true;
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (invoked) {
                invalidateRoleMemoryCacheKey(personKey);
            }
            return invoked;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 列出某本书已经绑定的角色名（不含 《书名》+ 前缀），给纠正弹窗做候选。 */
    public static java.util.List<String> listBookRoles(String bookName) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String cleanBook = AudioPostProcessCallback.cleanBookName(bookName);
        if (cleanBook.isEmpty()) return out;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof java.util.List) {
                for (Object item : (java.util.List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    if (p == null) continue;
                    if (cleanBook.equals(AudioPostProcessCallback.extractBookNameFromPersonKey(p))) {
                        String name = AudioPostProcessCallback.stripBookPrefix(p);
                        if (name != null && !name.trim().isEmpty() && !out.contains(name.trim())) {
                            out.add(name.trim());
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static int deleteBookVoicePairs(Context ctx, String bookName) {
        String cleanBook = AudioPostProcessCallback.cleanBookName(bookName);
        if (cleanBook.isEmpty()) return 0;
        int removed = 0;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    String v = (String) vpCls.getField("voice").get(item);
                    if (p == null) continue;
                    if (cleanBook.equals(AudioPostProcessCallback.extractBookNameFromPersonKey(p))) {
                        if (deleteVoicePairNoVerify(p, v)) {
                            removed++;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        DialogueContextTracker.invalidateVoicePairCache();
        return removed;
    }

    public static boolean deleteVoicePair(String personKey, String voiceId) {
        if (personKey == null || personKey.isEmpty()) return false;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object targetObj = null;
            if (voiceId != null) {
                try {
                    targetObj = vpCls.getConstructor(String.class, String.class).newInstance(personKey, voiceId);
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
            boolean invoked = false;
            String[] objMethods = {"delete", "remove", "del"};
            if (targetObj != null) {
                for (String mn : objMethods) {
                    try {
                        Method m = vpCls.getMethod(mn, vpCls);
                        m.invoke(null, targetObj);
                        invoked = true;
                        break;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
            if (!invoked) {
                for (String mn : objMethods) {
                    try {
                        Method m = vpCls.getMethod(mn, String.class);
                        m.invoke(null, personKey);
                        invoked = true;
                        break;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
            if (!invoked) return false;
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    Object p = vpCls.getField("person").get(item);
                    if (personKey.equals(p)) {
                        return false;
                    }
                }
                return true;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        return false;
    }

    /**
     * 删除宿主角色绑定记录（Q6.b.a(String)）。
     */
    public static void deleteRoleBinding(String key) {
        if (key == null || key.isEmpty()) return;
        try {
            Method m = cachedQ6bDelete;
            if (m == null) {
                m = Class.forName("Q6.b").getMethod("a", String.class);
                cachedQ6bDelete = m;
            }
            m.invoke(null, key);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    /**
     * 保存引擎音色列表并刷新宿主音色索引（Q6.c.a0 + Q6.c.Z）。
     */
    public static void saveEngineSpeakers(String engineCode, List<?> speakers) {
        if (engineCode == null || speakers == null) return;
        try {
            Method save = cachedQ6cSaveSpeakers;
            if (save == null) {
                save = Class.forName("Q6.c").getMethod("a0", String.class, List.class);
                cachedQ6cSaveSpeakers = save;
            }
            save.invoke(null, engineCode, speakers);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        reloadSpeakerMap();
    }

    /**
     * 刷新宿主音色映射（Q6.c.Z()）。
     */
    public static void reloadSpeakerMap() {
        try {
            Method reload = cachedQ6cReload;
            if (reload == null) {
                reload = Class.forName("Q6.c").getMethod("Z");
                cachedQ6cReload = reload;
            }
            reload.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }


    /**
     * fix38：取"这个引擎有几个音色"。
     * <p>`Q6.c.G(code)` 读的是**内存缓存** y()，在重载/同步别名/重建缓存的间隙里会临时返回空；
     * 原来只看 G()，于是那些引擎被当成"空引擎"从顶栏下拉里删掉 —— 这就是你看到的"火山引擎消失、
     * ms 音色变回微软语音、重载数据又好了"。现在 G() 为空就退回库版 `Q6.c.z(code)`：
     * 库里还有行就说明它非空；两条都取不到（null）返回 null，表示"不确定"，调用方一律保留。</p>
     */
    private static java.util.List<?> engineSpeakers(String code, Method viaCache) {
        if (code == null || code.isEmpty()) {
            return null;
        }
        try {
            if (viaCache != null) {
                Object r = viaCache.invoke(null, code);
                if (r instanceof java.util.List && !((java.util.List<?>) r).isEmpty()) {
                    return (java.util.List<?>) r;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> q6c = Class.forName("Q6.c");
            Object r = q6c.getMethod("z", String.class).invoke(null, code);
            if (r instanceof java.util.List) {
                return (java.util.List<?>) r;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 从 PairItem 或 Speaker 里取"显示名 + 值"，取不到返回 null。 */
    private static String[] labelValueOf(Object item) {
        if (item == null) {
            return null;
        }
        String label = null;
        String value = null;
        Class<?> ic = item.getClass();
        for (String fn : new String[]{"name", "label"}) {
            try {
                Object o = ic.getField(fn).get(item);
                if (o instanceof String && !((String) o).isEmpty()) { label = (String) o; break; }
            } catch (Throwable ignored) {}
        }
        for (String fn : new String[]{"value", "code", "id"}) {
            try {
                Object o = ic.getField(fn).get(item);
                if (o instanceof String && !((String) o).isEmpty()) { value = (String) o; break; }
            } catch (Throwable ignored) {}
        }
        if (label == null || value == null) {
            java.util.List<String> strVals = new java.util.ArrayList<>(2);
            for (Field f : ic.getDeclaredFields()) {
                if (f.getType() != String.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object fv = f.get(item);
                    if (fv instanceof String && !((String) fv).isEmpty()) {
                        strVals.add((String) fv);
                    }
                } catch (Throwable ignored) {}
            }
            if (label == null && !strVals.isEmpty()) {
                label = strVals.get(0);
            }
            if (value == null && strVals.size() >= 2) {
                value = strVals.get(1);
            } else if (value == null && strVals.size() == 1) {
                value = strVals.get(0);
            }
        }
        if (label == null || value == null) {
            return null;
        }
        return new String[]{label, value};
    }

    /**
     * 过滤宿主 K6.d.d() 返回的「引擎分组」列表：仅保留用户实际拥有至少 1 个音色的引擎，自动隐藏空引擎。
     */
    /**
     * 读取宿主实时 Speaker 库（K6.d.c + Q6.c.G），返回 speakerId -> "引擎名 · 音色名" 映射，
     * 供声音池与分配表在用户重命名音色后自动同步最新显示名称。
     */
    public static java.util.Map<String, String> buildLiveSpeakerDisplayMap() {
        java.util.LinkedHashMap<String, String> map = new java.util.LinkedHashMap<>();
        try {
            Class<?> k6dCls = Class.forName("K6.d");
            Class<?> q6cCls = Class.forName("Q6.c");
            Object enginesObj = k6dCls.getMethod("c").invoke(null);
            if (!(enginesObj instanceof List)) return map;
            Method getSpeakers = q6cCls.getMethod("G", String.class);
            for (Object eng : (List<?>) enginesObj) {
                if (eng == null) continue;
                String code = null;
                try {
                    Object cObj = eng.getClass().getField("code").get(eng);
                    if (cObj instanceof String) code = (String) cObj;
                } catch (Throwable ignored) {}
                if (code == null || code.isEmpty()) continue;
                java.util.List<?> spkList = engineSpeakers(code, getSpeakers);
                if (spkList == null) continue;
                for (Object item : spkList) {
                    String[] lv = labelValueOf(item);
                    if (lv != null) {
                        map.put(lv[1], lv[0]);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return map;
    }

    public static void syncVoiceItemDisplayNames() {
        try {
            java.util.Map<String, String> liveMap = buildLiveSpeakerDisplayMap();
            if (liveMap.isEmpty()) return;
            Class<?> ojCls = Class.forName("O6.j");
            for (String fn : new String[]{"g", "f"}) {
                try {
                    Object mObj = ojCls.getField(fn).get(null);
                    if (!(mObj instanceof java.util.Map)) continue;
                    for (Object listObj : ((java.util.Map<?, ?>) mObj).values()) {
                        if (!(listObj instanceof List)) continue;
                        for (Object vi : (List<?>) listObj) {
                            if (vi == null) continue;
                            try {
                                Field valF = vi.getClass().getField("value");
                                Field nameF = vi.getClass().getField("name");
                                Object valObj = valF.get(vi);
                                Object nameObj = nameF.get(vi);
                                if (valObj instanceof String) {
                                    String liveName = liveMap.get(valObj);
                                    String alias = VoiceMetaStore.getAliasIfPresent((String) valObj);
                                    String targetName = (alias != null && !alias.isEmpty()) ? alias : liveName;
                                    if (targetName != null && !targetName.isEmpty() && !targetName.equals(nameObj)) {
                                        nameF.set(vi, targetName);
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    public static java.util.ArrayList<Object> filterAvailableEnginePairItems(java.util.ArrayList<Object> rawItems) {
        if (rawItems == null || rawItems.isEmpty()) return rawItems;
        try {
            Class<?> k6dCls = Class.forName("K6.d");
            Class<?> q6cCls = Class.forName("Q6.c");
            Object enginesObj = k6dCls.getMethod("c").invoke(null);
            if (!(enginesObj instanceof List)) return rawItems;
            Method getSpeakers = q6cCls.getMethod("G", String.class);
            java.util.Set<String> availableCodes = new java.util.HashSet<>();
            java.util.Set<String> availableNames = new java.util.HashSet<>();
            for (Object eng : (List<?>) enginesObj) {
                if (eng == null) continue;
                String code = null;
                String name = null;
                try {
                    Object cObj = eng.getClass().getField("code").get(eng);
                    if (cObj instanceof String) code = (String) cObj;
                    Object nObj = eng.getClass().getField("name").get(eng);
                    if (nObj instanceof String) name = (String) nObj;
                } catch (Throwable ignored) {}
                if (code == null || code.isEmpty()) continue;
                java.util.List<?> spkList = engineSpeakers(code, getSpeakers);
                // null = 现在判断不了（缓存正在重建），必须保留，绝不能当成"空引擎"删掉
                if (spkList == null || !spkList.isEmpty()) {
                    availableCodes.add(code);
                    if (name != null && !name.isEmpty()) {
                        availableNames.add(name);
                    }
                }
            }
            if (availableCodes.isEmpty()) return rawItems;

            // fix39：chip 文本原来只来自数据库 engine 表的 name 列（K6.d.c() → engineDao().d()），
            // 而 yaml 只在「重载数据」时 upsert、从不删多余行 —— 库里遗留的名字（如"微软语音"、
            // "Edge接口"，yaml 里根本没有）就会反复出现在顶栏。这里用 yaml 权威名就地覆盖显示，
            // 不写库、不阻塞；写库的修正在 EngineNameAuthority.checkAndRepairAsync() 里做。
            java.util.Map<String, String> authNames = EngineNameAuthority.cachedNames();
            java.util.ArrayList<Object> filtered = new java.util.ArrayList<>(rawItems.size());
            for (Object item : rawItems) {
                if (item == null) continue;
                String itemCode = null;
                String itemLabel = null;
                try {
                    Class<?> ic = item.getClass();
                    for (String mName : new String[]{"getValue", "getSecond", "b"}) {
                        try {
                            Object v = ic.getMethod(mName).invoke(item);
                            if (v instanceof String) { itemCode = (String) v; break; }
                        } catch (NoSuchMethodException ignored) {}
                    }
                    if (itemCode == null) {
                        java.util.List<String> strVals = new java.util.ArrayList<>(2);
                        for (Field f : ic.getDeclaredFields()) {
                            if (f.getType() == String.class) {
                                f.setAccessible(true);
                                Object fv = f.get(item);
                                if (fv instanceof String) strVals.add((String) fv);
                            }
                        }
                        if (strVals.size() >= 2) {
                            itemLabel = strVals.get(0);
                            itemCode = strVals.get(1);
                        } else if (strVals.size() == 1) {
                            itemLabel = strVals.get(0);
                        }
                    }
                } catch (Throwable ignored) {}

                // fix39：库里名字和 yaml 权威名不一致 → 就地改成权威名（只改显示，不写库）
                if (itemCode != null && authNames != null) {
                    String auth = authNames.get(itemCode);
                    if (auth != null && !auth.isEmpty() && !auth.equals(itemLabel)) {
                        try {
                            item.getClass().getField("name").set(item, auth);
                            itemLabel = auth;
                        } catch (Throwable ignored) {
                        }
                    }
                }

                if ((itemCode != null && availableCodes.contains(itemCode))
                        || (itemLabel != null && availableNames.contains(itemLabel))) {
                    filtered.add(item);
                }
            }
            if (!filtered.isEmpty() && filtered.size() < rawItems.size()) {
                java.util.ArrayList<String> dropped = new java.util.ArrayList<>();
                for (Object item : rawItems) {
                    if (item != null && !filtered.contains(item)) {
                        String[] lv = labelValueOf(item);
                        dropped.add(lv == null ? "?" : lv[0]);
                    }
                }
                try {
                    TtsDiagnostics.record("顶栏引擎", "", "过滤", "HostBridge", 0L, true,
                            "保留 " + filtered.size() + "/" + rawItems.size()
                                    + (dropped.isEmpty() ? "" : " · 去掉 " + dropped));
                } catch (Throwable ignored) {
                }
            }
            return filtered.isEmpty() ? rawItems : filtered;
        } catch (Throwable ignored) {
            return rawItems;
        }
    }

    public static boolean isEligibleForHostBookGrouping(String roleGroup, String personName) {
        if (roleGroup == null || personName == null) return false;
        String rg = roleGroup.trim();
        String pn = personName.trim();
        if (rg.isEmpty() || pn.isEmpty()) return false;
        if (rg.startsWith("《")) return false;
        if ("旁白".equals(pn) || "旁白音".equals(pn) || "对话".equals(pn) || "默认".equals(pn)) {
            return false;
        }
        return BackgroundRoleAnalyzer.isValidRoleName(pn);
    }

    private static Context resolveHostAppContext() {
        try {
            Class<?> appCtxCls = Class.forName("org.nobody.multitts.AppContext");
            Object app = appCtxCls.getMethod("a").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {}
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * 宿主原生 O6.j.h(roleGroup, personName, fallback) 的书目分组路由：
     * 若当前启用了按书分组且选定了当前在听小说：
     * 1. 优先命中 `《书名》+人名`，存在则直接返回，不新建通用分组条目；
     * 2. 若当前书目无此角色，借用宿主 `roleGroup+personName` 走原生性别/年龄音色池选音，
     *    然后以 `《书名》+人名` 写入缓存与 VoicePair，并清理临时占位的通用内存键。
     * 返回 null 表示交回宿主 O6.j.h 原生逻辑处理（例如未选书、旁白、或异常回退）。
     */
    public static String resolveHostRoleVoice(String roleGroup, String personName, String fallback) {
        try {
            if (!isEligibleForHostBookGrouping(roleGroup, personName)) {
                return null;
            }
            Context ctx = resolveHostAppContext();
            if (ctx == null || !AudioPostProcessCallback.isGroupByBookEnabled(ctx)) {
                return null;
            }
            ReaderBookDetector.maybeSyncActiveBookFromReader(ctx);
            String activeBook = AudioPostProcessCallback.getActiveBookName(ctx);
            if (activeBook == null || activeBook.isEmpty()) {
                return null;
            }
            String cleanName = personName.trim();
            String bookPrefix = AudioPostProcessCallback.formatBookGroupPrefix(activeBook);
            if (bookPrefix.isEmpty()) {
                return null;
            }
            String bookKey = bookPrefix + "+" + cleanName;

            ensureRoleCacheCapacity(ctx, 500);

            String cachedBookVoice = getRoleMemoryCacheIfPresent(bookKey);
            if (cachedBookVoice != null && !cachedBookVoice.isEmpty()) {
                return cachedBookVoice;
            }

            Object memCache = getRoleMemoryCache();
            if (memCache == null) {
                return null;
            }

            String rawKey = roleGroup.trim() + "+" + cleanName;
            boolean rawWasPresent = getRoleMemoryCacheIfPresent(rawKey) != null;

            Method getUnchecked = Class.forName("com.google.common.cache.LoadingCache")
                    .getMethod("getUnchecked", Object.class);
            Object pickedObj = getUnchecked.invoke(memCache, rawKey);
            String pickedVoice = pickedObj instanceof String ? (String) pickedObj : null;
            if (pickedVoice == null || pickedVoice.isEmpty()) {
                return null;
            }

            putRoleMemoryCache(bookKey, pickedVoice);
            if (!rawWasPresent) {
                invalidateRoleMemoryCacheKey(rawKey);
            }

            try {
                Class<?> o6jCls = Class.forName("O6.j");
                Object flagsObj = o6jCls.getField("c").get(null);
                if (flagsObj instanceof boolean[]) {
                    java.util.Arrays.fill((boolean[]) flagsObj, true);
                }
            } catch (Throwable ignored) {}

            try {
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                Object vp = vpCls.getConstructor(String.class, String.class)
                        .newInstance(bookKey, pickedVoice);
                vpCls.getMethod("add", vpCls).invoke(null, vp);
            } catch (Throwable ignored) {}

            return pickedVoice;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 运行期宿主契约自检，供诊断页快速确认核心宿主类是否完整匹配。
     */
    public static String verifyHostContract() {
        String[] targets = {
                "z6.a", "S6.c", "R6.p", "K6.d", "Q6.b", "Q6.c", "O6.j", "Z6.o", "R6.i",
                "org.nobody.multitts.tts.role.VoicePair"
        };
        int ok = 0;
        StringBuilder missing = new StringBuilder();
        for (String name : targets) {
            try {
                Class.forName(name);
                ok++;
            } catch (ClassNotFoundException e) {
                if (missing.length() > 0) missing.append(", ");
                missing.append(name);
            }
        }
        if (missing.length() == 0) {
            String extra = "";
            try {
                int vpCount = -1;
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                Object res = vpCls.getMethod("load").invoke(null);
                if (res instanceof List) vpCount = ((List<?>) res).size();
                int cacheCount = -1;
                Object memCache = getRoleMemoryCache();
                if (memCache != null) {
                    Object mapObj = memCache.getClass().getMethod("asMap").invoke(memCache);
                    if (mapObj instanceof java.util.Map) cacheCount = ((java.util.Map<?, ?>) mapObj).size();
                }
                if (vpCount >= 0 || cacheCount >= 0) {
                    extra = " · 角色库=" + vpCount + " / 缓存=" + cacheCount;
                }
            } catch (Throwable ignored) {}
            return "宿主契约正常 (" + ok + "/" + targets.length + ")" + extra;
        }
        return "宿主契约缺失 (" + ok + "/" + targets.length + "): " + missing;
    }
}
