package org.nobody.multitts.cloud;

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
    private static volatile Field cachedO6jCacheField;
    private static volatile Method cachedGuavaPut;
    private static volatile Method cachedGuavaInvalidateAll;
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

    private static Object getRoleMemoryCache() {
        try {
            Field f = cachedO6jCacheField;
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
     * 向宿主角色记忆缓存（O6.j.d）写入单条映射。
     */
    public static void putRoleMemoryCache(Object key, Object value) {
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

    /**
     * 清空宿主角色记忆缓存（O6.j.d.invalidateAll()）。
     */
    public static void invalidateRoleMemoryCache() {
        Object memCache = getRoleMemoryCache();
        if (memCache == null) return;
        try {
            Method inv = cachedGuavaInvalidateAll;
            if (inv == null) {
                inv = memCache.getClass().getMethod("invalidateAll");
                cachedGuavaInvalidateAll = inv;
            }
            inv.invoke(memCache);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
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
            return "宿主契约正常 (" + ok + "/" + targets.length + ")";
        }
        return "宿主契约缺失 (" + ok + "/" + targets.length + "): " + missing;
    }
}
