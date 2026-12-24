package org.nobody.multitts.cloud;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * fix152：宿主角色记忆缓存（O6.j.d · Guava Cache）只读/回填车道。
 *
 * <p>从 HostBridge 拆出的独立下游车道，只负责“宿主内存缓存”这一层的读写与校验：
 * <ul>
 *   <li>读：getIfPresent / 反查角色缓存；</li>
 *   <li>回填：ensureCapacity（可重试状态机，整表写入后才标记完成）；</li>
 *   <li>写：put / invalidate（仅由 HostBridge 的同步入口调用，不直接改持久化表）。</li>
 * </ul>
 *
 * <p>边界：不认识 CoreKernel、角色规则、VoicePair 落盘、引擎/声音池；这些仍由 HostBridge 编排。
 * 宿主类缺失、Guava 不存在、反射异常一律降级为 no-op，不影响 TTS。
 */
final class HostRoleCacheBridge {

    private static volatile Field cachedCacheField;
    private static volatile Method cachedGuavaPut;
    private static volatile Method cachedGuavaGetIfPresent;
    private static volatile boolean roleCacheBackfilled = false;
    private static volatile boolean roleCacheBackfillInProgress = false;

    private HostRoleCacheBridge() {
    }

    static Object getRoleMemoryCache() {
        try {
            Field f = cachedCacheField;
            if (f == null) {
                f = Class.forName("O6.j").getField("d");
                cachedCacheField = f;
            }
            return f.get(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    static String getIfPresent(Object key) {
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

    static boolean isBackfilled() {
        return roleCacheBackfilled;
    }

    /**
     * 可重试回填状态机：仅当全部有效条目成功写入并回读校验一致后才标记完成。
     * 传入 null/空 map 时由 HostVoicePairStore 持久化源兜底，避免宿主缓存被空表误标完成。
     */
    static void ensureCapacity(Map<String, String> coreRoles, int minCapacity) {
        if (roleCacheBackfilled || roleCacheBackfillInProgress) return;
        Object memCache = getRoleMemoryCache();
        if (memCache == null) return;
        synchronized (HostRoleCacheBridge.class) {
            if (roleCacheBackfilled || roleCacheBackfillInProgress) return;
            roleCacheBackfillInProgress = true;
            try {
                Map<String, String> expected = new LinkedHashMap<>();
                if (coreRoles != null && !coreRoles.isEmpty()) {
                    for (Map.Entry<String, String> e : coreRoles.entrySet()) {
                        if (e.getKey() != null && !e.getKey().isEmpty()
                                && e.getValue() != null && !e.getValue().isEmpty()) {
                            expected.put(e.getKey(), e.getValue());
                        }
                    }
                }
                if (expected.isEmpty()) {
                    expected.putAll(HostVoicePairStore.loadAll());
                }
                if (expected.isEmpty()) return;
                Method put = cachedGuavaPut;
                if (put == null) {
                    put = Class.forName("com.google.common.cache.Cache").getMethod("put", Object.class, Object.class);
                    cachedGuavaPut = put;
                }
                Method getIfPresent = cachedGuavaGetIfPresent;
                if (getIfPresent == null) {
                    getIfPresent = Class.forName("com.google.common.cache.Cache").getMethod("getIfPresent", Object.class);
                    cachedGuavaGetIfPresent = getIfPresent;
                }
                for (Map.Entry<String, String> e : expected.entrySet()) {
                    String p = e.getKey();
                    String v = e.getValue();
                    Object cur = getIfPresent.invoke(memCache, p);
                    if (cur == null || !v.equals(String.valueOf(cur))) {
                        put.invoke(memCache, p, v);
                    }
                }
                Map<String, String> actual = new HashMap<>();
                for (String key : expected.keySet()) {
                    Object cur = getIfPresent.invoke(memCache, key);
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

    /** 严格校验回填结果——不仅检查键存在，还必须校验缓存值与持久化源完全一致。 */
    static boolean verifyBackfillValues(Map<String, String> expected, Map<String, String> actual) {
        if (expected == null || expected.isEmpty() || actual == null) return false;
        for (Map.Entry<String, String> e : expected.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || k.isEmpty() || v == null || v.isEmpty()) continue;
            if (!v.equals(actual.get(k))) return false;
        }
        return true;
    }

    /** 将持久化源 dbSnapshot 同步到 memCache（缺失或值不一致均覆盖），并回读校验。 */
    static boolean backfillMap(Map<String, String> dbSnapshot, Map<String, String> memCache) {
        if (dbSnapshot == null || dbSnapshot.isEmpty() || memCache == null) return false;
        Map<String, String> expected = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : dbSnapshot.entrySet()) {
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

    /** LoadingCache.getUnchecked：给主机原始键补查一次并返回音色；异常/未命中返回 null。 */
    static String getUnchecked(Object key) {
        if (key == null) return null;
        Object memCache = getRoleMemoryCache();
        if (memCache == null) return null;
        try {
            Method getUnchecked = Class.forName("com.google.common.cache.LoadingCache")
                    .getMethod("getUnchecked", Object.class);
            Object pickedObj = getUnchecked.invoke(memCache, key);
            return pickedObj instanceof String ? (String) pickedObj : null;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    /** 写入宿主角色内存缓存；失败静默降级，持久化由 HostBridge 负责。 */
    static void put(Object key, Object value) {
        if (key == null || value == null) return;
        Object memCache = getRoleMemoryCache();
        if (memCache == null) return;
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

    /** 从宿主角色内存缓存移除单个键；绝不调用 invalidateAll，避免触发宿主整表删除监听。 */
    static void invalidate(Object key) {
        if (key == null) return;
        Object memCache = getRoleMemoryCache();
        if (memCache == null) return;
        try {
            Method inv = Class.forName("com.google.common.cache.Cache").getMethod("invalidate", Object.class);
            inv.invoke(memCache, key);
        } catch (Throwable ignored) {
        }
    }
}