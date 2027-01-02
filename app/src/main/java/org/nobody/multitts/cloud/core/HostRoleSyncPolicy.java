package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * fix146：宿主角色表 → 自有 mt_core 角色表的同步差量策略（纯逻辑）。
 *
 * 规则：
 * 1) 首次同步（prev == null）：以宿主表为持久化源，整表覆盖内核；
 * 2) 后续同步只做“相对上次宿主快照的差量合并”：
 *    - 宿主新增/改值 → 应用到内核；
 *    - 宿主删除某键 → 仅当内核当前值仍是旧快照值时才删除，保护刚写入但宿主持久化滞后的本地绑定。
 */
public class HostRoleSyncPolicy {

    protected HostRoleSyncPolicy() {
    }

    public interface CoreLookup {
        String get(String key);
    }

    /** 解析宿主 VoicePair 列表（person/voice 字段）为有序映射；空/非法条目跳过。 */
    public static LinkedHashMap<String, String> parsePairs(List<?> raw, Class<?> vpCls) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        if (raw == null || vpCls == null) return map;
        for (Object item : raw) {
            if (item == null) continue;
            Object p = HostReflection.getField(item, "person");
            Object v = HostReflection.getField(item, "voice");
            if (p instanceof String && v instanceof String) {
                String ps = ((String) p).trim();
                String vs = ((String) v).trim();
                if (!ps.isEmpty() && !vs.isEmpty()) map.put(ps, vs);
            }
        }
        return map;
    }

    public static final class Plan {
        public final LinkedHashMap<String, String> toPut = new LinkedHashMap<>();
        public final ArrayList<String> toRemove = new ArrayList<>();
        public boolean changed;
    }

    /**
     * @param prev        上一次成功的宿主快照；null 表示进程内首次同步
     * @param current     本轮读到的宿主快照
     * @param coreLookup  读取自有角色表中某键的当前值
     */
    public static Plan plan(Map<String, String> prev,
                            Map<String, String> current,
                            CoreLookup coreLookup) {
        Plan plan = new Plan();
        Map<String, String> cur = current == null ? new LinkedHashMap<String, String>() : current;
        if (prev == null) {
            plan.toPut.putAll(cur);
            plan.changed = !plan.toPut.isEmpty();
            return plan;
        }
        for (Map.Entry<String, String> e : cur.entrySet()) {
            String key = e.getKey();
            String newVal = e.getValue();
            String oldVal = prev.get(key);
            if (oldVal == null || !oldVal.equals(newVal)) {
                plan.toPut.put(key, newVal);
            }
        }
        for (Map.Entry<String, String> e : prev.entrySet()) {
            String key = e.getKey();
            if (cur.containsKey(key)) continue;
            String oldVal = e.getValue();
            String curVal = coreLookup == null ? null : coreLookup.get(key);
            if (curVal == null || curVal.equals(oldVal)) {
                plan.toRemove.add(key);
            }
        }
        plan.changed = !plan.toPut.isEmpty() || !plan.toRemove.isEmpty();
        return plan;
    }
}
