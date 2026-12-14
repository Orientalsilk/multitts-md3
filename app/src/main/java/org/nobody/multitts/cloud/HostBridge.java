package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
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
    }

    private static boolean resizeGuavaCache(Object memCache, int target) {
        if (memCache == null) return false;
        boolean resized = false;
        try {
            Object localCache = null;
            Field fLocal = findDeclaredField(memCache.getClass(), "localCache");
            if (fLocal != null) {
                localCache = fLocal.get(memCache);
            }
            if (localCache == null) {
                localCache = findObfuscatedLocalCache(memCache);
            }
            if (localCache == null) return false;

            Field fMaxWeight = findDeclaredField(localCache.getClass(), "maxWeight");
            if (fMaxWeight != null) {
                if (fMaxWeight.getLong(localCache) < target) {
                    fMaxWeight.setLong(localCache, (long) target);
                    resized = true;
                }
            } else {
                for (Class<?> c = localCache.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        if (f.getType() == long.class && Modifier.isFinal(f.getModifiers()) && !Modifier.isStatic(f.getModifiers())) {
                            f.setAccessible(true);
                            long cur = f.getLong(localCache);
                            if (cur > 0L && cur < target) {
                                f.setLong(localCache, (long) target);
                                resized = true;
                            }
                        }
                    }
                }
            }

            Object[] segs = null;
            Field fSegs = findDeclaredField(localCache.getClass(), "segments");
            if (fSegs != null) {
                Object segsObj = fSegs.get(localCache);
                if (segsObj instanceof Object[]) segs = (Object[]) segsObj;
            }
            if (segs == null) {
                segs = findObfuscatedSegments(localCache);
            }
            if (segs != null && segs.length > 0) {
                int segTarget = Math.max(64, (target + segs.length - 1) / segs.length * 2);
                for (Object seg : segs) {
                    if (seg == null) continue;
                    Field fSegMax = findDeclaredField(seg.getClass(), "maxSegmentWeight");
                    if (fSegMax != null) {
                        if (fSegMax.getInt(seg) < segTarget) {
                            fSegMax.setInt(seg, segTarget);
                            resized = true;
                        }
                    } else {
                        for (Class<?> c = seg.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                            for (Field f : c.getDeclaredFields()) {
                                if (f.getType() == int.class && Modifier.isFinal(f.getModifiers()) && !Modifier.isStatic(f.getModifiers())) {
                                    f.setAccessible(true);
                                    int cur = f.getInt(seg);
                                    if (cur > 0 && cur < segTarget) {
                                        f.setInt(seg, segTarget);
                                        resized = true;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return resized;
    }

    private static Object findObfuscatedLocalCache(Object memCache) {
        for (Class<?> c = memCache.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(memCache);
                    if (val != null && findObfuscatedSegments(val) != null) {
                        return val;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static Object[] findObfuscatedSegments(Object localCache) {
        for (Class<?> c = localCache.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || !f.getType().isArray() || f.getType().getComponentType().isPrimitive()) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(localCache);
                    if (val instanceof Object[]) {
                        Object[] arr = (Object[]) val;
                        if (arr.length >= 2 && arr.length <= 64 && arr[0] != null) {
                            return arr;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static Field findDeclaredField(Class<?> cls, String name) {
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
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
     * 同步写入宿主角色记忆缓存（O6.j.d）并刷新本地缓存：
     * 官版「声音池 → 分配表」界面直接读取 O6.j.d（并在保存时回写 VoicePair.save），
     * 若不写入 O6.j.d，界面上看不到新写入的条目；配合 O6.h.smali 移除淘汰删库即可安全同步。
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

    /**
     * 扩容宿主角色记忆缓存（O6.j.d）上限，避免超过 30 条后早先条目被 Guava LRU 挤出缓存导致「分配表」不可见，
     * 并在首次扩容时把 VoicePair 表中被挤出的条目补回 O6.j.d（纯 Java 反射，无需修改宿主 smali）。
     */
    public static void ensureRoleCacheCapacity(Context ctx, int minCapacity) {
        int target = Math.max(500, minCapacity);
        if (ctx != null) {
            try {
                SharedPreferences hostSp = ctx.getSharedPreferences(ctx.getPackageName() + "_preferences", Context.MODE_PRIVATE);
                int cur = hostSp.getInt("config_max_auto_checked_person", 30);
                if (cur < target) {
                    hostSp.edit().putInt("config_max_auto_checked_person", target).apply();
                }
            } catch (Throwable ignored) {}
        }
        try {
            Class<?> zaCls = Class.forName("z6.a");
            Object za = zaCls.getField("a0").get(null);
            if (za != null) {
                Field fCap = zaCls.getField("f");
                if (fCap.getInt(za) < target) {
                    fCap.setInt(za, target);
                }
            }
        } catch (Throwable ignored) {}

        Object memCache = getRoleMemoryCache();
        if (memCache != null) {
            List<?> vpList = null;
            Class<?> vpCls = null;
            try {
                vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                Object res = vpCls.getMethod("load").invoke(null);
                if (res instanceof List) {
                    vpList = (List<?>) res;
                    if (vpList.size() + 200 > target) {
                        target = vpList.size() + 200;
                    }
                }
            } catch (Throwable ignored) {}

            boolean resizedNow = resizeGuavaCache(memCache, target);

            if ((!roleCacheBackfilled || resizedNow) && vpList != null && vpCls != null) {
                roleCacheBackfilled = true;
                try {
                    Method put = cachedGuavaPut;
                    if (put == null) {
                        put = Class.forName("com.google.common.cache.Cache").getMethod("put", Object.class, Object.class);
                        cachedGuavaPut = put;
                    }
                    for (Object item : vpList) {
                        if (item == null) continue;
                        String p = (String) vpCls.getField("person").get(item);
                        String v = (String) vpCls.getField("voice").get(item);
                        if (p != null && !p.isEmpty() && v != null && !v.isEmpty()) {
                            if (getRoleMemoryCacheIfPresent(p) == null) {
                                put.invoke(memCache, p, v);
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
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
