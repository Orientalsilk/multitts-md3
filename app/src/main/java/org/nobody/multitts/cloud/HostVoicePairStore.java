package org.nobody.multitts.cloud;



import org.nobody.multitts.cloud.core.HostRoleSyncPolicy;
import org.nobody.multitts.cloud.core.HostReflection;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * fix146：宿主旧版 VoicePair 表（org.nobody.multitts.tts.role.VoicePair）的适配器。
 * 把散落在 HostBridge 各处的 load/save/delete 反射样板收口到这里；
 * 自有 mt_core.roles 仍是读写主源，这里只承担首次迁移、落盘镜像和宿主 UI 兼容。
 */
public final class HostVoicePairStore {

    private HostVoicePairStore() {
    }

    public static final String HOST_CLASS = "org.nobody.multitts.tts.role.VoicePair";

    public static Class<?> hostClass() {
        return HostReflection.findClass(HOST_CLASS);
    }

    /** 读宿主 VoicePair 原始列表；宿主类缺失或反射失败返回 null。 */
    public static List<?> loadRaw(Class<?> vpCls) {
        if (vpCls == null) return null;
        Object res = HostReflection.callStatic(vpCls, "load");
        return res instanceof List ? (List<?>) res : null;
    }

    public static List<?> loadRaw() {
        return loadRaw(hostClass());
    }

    /** 读宿主 VoicePair 为有序 person→voice 映射；失败返回空表。 */
    public static LinkedHashMap<String, String> loadAll(Class<?> vpCls) {
        return HostRoleSyncPolicy.parsePairs(loadRaw(vpCls), vpCls);
    }

    public static LinkedHashMap<String, String> loadAll() {
        return loadAll(hostClass());
    }

    /** 新建一个宿主 VoicePair 实例；失败返回 null。 */
    public static Object newPair(Class<?> vpCls, String personKey, String voiceId) {
        if (vpCls == null) return null;
        try {
            Constructor<?> c = HostReflection.findConstructor(vpCls, String.class, String.class);
            if (c == null) return null;
            return c.newInstance(personKey, voiceId);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean saveRaw(Class<?> vpCls, List<?> rows) {
        if (vpCls == null || rows == null) return false;
        Method m = HostReflection.findMethodExact(vpCls, "save", List.class);
        if (m == null) return false;
        try {
            m.invoke(null, rows);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 把 person→voice 写入宿主表：已存在同键同值直接成功；否则移除同人旧条目后追加最新条目。
     */
    public static boolean persist(String personKey, String voiceId) {
        return persist(hostClass(), personKey, voiceId);
    }

    public static boolean persist(Class<?> vpCls, String personKey, String voiceId) {
        if (personKey == null || voiceId == null) return false;
        try {
            if (vpCls == null) return false;
            List<?> raw = loadRaw(vpCls);
            if (raw == null) return false;
            for (Object item : raw) {
                if (item == null) continue;
                Object p = HostReflection.getField(item, "person");
                Object v = HostReflection.getField(item, "voice");
                if (personKey.equals(p) && voiceId.equals(v)) return true;
            }
            ArrayList<Object> kept = new ArrayList<>();
            for (Object item : raw) {
                if (item == null) continue;
                Object p = HostReflection.getField(item, "person");
                if (personKey.equals(p)) continue; // 同人只保留最新
                kept.add(item);
            }
            Object vp = newPair(vpCls, personKey, voiceId);
            if (vp == null) return false;
            kept.add(vp);
            return saveRaw(vpCls, kept);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 删除宿主表里的旧 VoicePair（不重新 load 校验）：personKey 匹配且 voiceId 匹配（voiceId 为空则删该人全部）时重写列表。
     * 返回是否实际移除了至少一条。
     */
    public static boolean mirrorDelete(String personKey, String voiceId) {
        return mirrorDelete(hostClass(), personKey, voiceId);
    }

    public static boolean mirrorDelete(Class<?> vpCls, String personKey, String voiceId) {
        if (personKey == null || vpCls == null) return false;
        try {
            List<?> raw = loadRaw(vpCls);
            if (raw == null) return false;
            ArrayList<Object> kept = new ArrayList<>();
            boolean removed = false;
            for (Object item : raw) {
                if (item == null) continue;
                Object p = HostReflection.getField(item, "person");
                Object v = HostReflection.getField(item, "voice");
                boolean matchVoice = voiceId == null || voiceId.trim().isEmpty() || voiceId.equals(v);
                if (personKey.equals(p) && matchVoice) {
                    removed = true;
                    continue;
                }
                kept.add(item);
            }
            if (removed) saveRaw(vpCls, kept);
            return removed;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 调用宿主 VoicePair.delete/remove/del（先按实例参数，再按 String 参数）；返回是否调用成功。 */
    public static boolean deleteViaHostApi(Class<?> vpCls, String personKey, String voiceId) {
        if (vpCls == null || personKey == null) return false;
        Object targetObj = null;
        if (voiceId != null) {
            targetObj = newPair(vpCls, personKey, voiceId);
        }
        String[] methods = {"delete", "remove", "del"};
        if (targetObj != null) {
            for (String mn : methods) {
                Method m = HostReflection.findMethodExact(vpCls, mn, vpCls);
                if (m == null) continue;
                try {
                    m.invoke(null, targetObj);
                    return true;
                } catch (Throwable ignored) {
                }
            }
        }
        for (String mn : methods) {
            Method m = HostReflection.findMethodExact(vpCls, mn, String.class);
            if (m == null) continue;
            try {
                m.invoke(null, personKey);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** 宿主表里是否还存在某个 personKey。 */
    public static boolean stillHasPerson(Class<?> vpCls, String personKey) {
        List<?> raw = loadRaw(vpCls);
        if (raw == null || personKey == null) return false;
        for (Object item : raw) {
            if (item == null) continue;
            if (personKey.equals(HostReflection.getField(item, "person"))) return true;
        }
        return false;
    }

    /** 兜底重写：从宿主表里过滤掉某人的所有行并 save；返回是否移除了至少一条。 */
    public static boolean removePersonByRewrite(Class<?> vpCls, String personKey) {
        List<?> raw = loadRaw(vpCls);
        if (raw == null || personKey == null) return false;
        ArrayList<Object> kept = new ArrayList<>();
        boolean removedAny = false;
        for (Object item : raw) {
            if (item == null) continue;
            if (personKey.equals(HostReflection.getField(item, "person"))) {
                removedAny = true;
                continue;
            }
            kept.add(item);
        }
        if (removedAny) saveRaw(vpCls, kept);
        return removedAny;
    }
}