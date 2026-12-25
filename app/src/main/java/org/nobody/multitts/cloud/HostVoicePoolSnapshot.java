package org.nobody.multitts.cloud;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.nobody.multitts.cloud.core.VoicePoolMerge;
import org.nobody.multitts.cloud.core.VoicePoolStore;

/**
 * fix159：宿主声音池快照模块（O6.j.f -> 内核条目）。
 *
 * <p>只读持久化主表 O6.j.f，不把派生缓存 O6.j.g 混进来，避免同一音色在两张表/多个分组里
 * 重复出现后按 HashMap 顺序互相覆盖。读取采用 fail-closed：主表、条目必需字段
 * （value / activate）任一读失败，就返回 complete=false，调用方绝不能拿残缺快照覆盖内核。</p>
 */
final class HostVoicePoolSnapshot {

    static final class Result {
        boolean accessible;
        boolean complete;
        final List<VoicePoolStore.Entry> entries = new ArrayList<>();
    }

    private HostVoicePoolSnapshot() {}

    static Result read() {
        Result result = new Result();
        try {
            result = read(Class.forName("O6.j"));
        } catch (Throwable ignored) {
            // 宿主类不可用时保留内核已有数据
        }
        return result;
    }

    static Result read(Class<?> o6j) {
        Result result = new Result();
        if (o6j == null) return result;
        Object mapObj;
        try {
            Field f = o6j.getField("f");
            mapObj = f.get(null);
        } catch (Throwable ignored) {
            return result;
        }
        if (!(mapObj instanceof Map)) return result;
        result.accessible = true;
        List<Map.Entry<?, ?>> mapEntries;
        try {
            mapEntries = snapshotEntries((Map<?, ?>) mapObj);
        } catch (Throwable ignored) {
            return result;
        }
        List<VoicePoolStore.Entry> raw = new ArrayList<>();
        for (Map.Entry<?, ?> en : mapEntries) {
            if (en == null) continue;
            String rawGroup = en.getKey() == null ? "" : String.valueOf(en.getKey());
            Object valueObj = en.getValue();
            if (!(valueObj instanceof List)) {
                // 分组值不是列表说明宿主表结构异常，放弃整轮而不是丢掉这个分组继续覆盖。
                result.entries.clear();
                result.complete = false;
                return result;
            }
            List<?> items;
            try {
                items = snapshotList((List<?>) valueObj);
            } catch (Throwable ignored) {
                result.entries.clear();
                result.complete = false;
                return result;
            }
            for (Object item : items) {
                if (item == null) continue;
                VoicePoolStore.Entry entry = readItem(item, rawGroup);
                if (entry == null) {
                    result.entries.clear();
                    result.complete = false;
                    return result;
                }
                raw.add(entry);
            }
        }
        result.entries.addAll(VoicePoolMerge.merge(raw));
        result.complete = true;
        return result;
    }

    private static VoicePoolStore.Entry readItem(Object item, String rawGroup) {
        String id;
        boolean active;
        try {
            Object v = item.getClass().getField("value").get(item);
            if (!(v instanceof String) || ((String) v).trim().isEmpty()) return null;
            id = ((String) v).trim();
        } catch (Throwable ignored) {
            return null;
        }
        try {
            Object v = item.getClass().getField("activate").get(item);
            if (!(v instanceof Boolean)) return null;
            active = (Boolean) v;
        } catch (Throwable ignored) {
            return null;
        }
        String name = "";
        try {
            Object v = item.getClass().getField("name").get(item);
            if (v instanceof String) name = (String) v;
        } catch (Throwable ignored) {
            // name 只用于展示，缺失不影响归并/启用状态
        }
        String itemGroup = "";
        try {
            Object v = item.getClass().getField("group").get(item);
            if (v instanceof String) itemGroup = (String) v;
        } catch (Throwable ignored) {
            // 旧数据没有 group 字段时退回外层分组 key
        }
        String group = chooseGroup(rawGroup, itemGroup);
        return new VoicePoolStore.Entry(id, name, group, active);
    }

    private static String chooseGroup(String rawGroup, String itemGroup) {
        String raw = rawGroup == null ? "" : rawGroup;
        String item = itemGroup == null ? "" : itemGroup;
        // 外层分组与条目自带的 group 不一致时，主角标记只要出现在任意一边就不能丢。
        if (VoicePoolMerge.isProtagonistGroup(item)) return item;
        if (VoicePoolMerge.isProtagonistGroup(raw)) return raw;
        return !item.trim().isEmpty() ? item : raw;
    }

    private static List<Map.Entry<?, ?>> snapshotEntries(Map<?, ?> map) throws Exception {
        Throwable last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                List<Map.Entry<?, ?>> out = new ArrayList<>();
                for (Map.Entry<?, ?> en : map.entrySet()) out.add(en);
                return out;
            } catch (Throwable t) {
                last = t;
            }
        }
        if (last instanceof Exception) throw (Exception) last;
        throw new IllegalStateException("host map unstable", last);
    }

    private static List<?> snapshotList(List<?> src) throws Exception {
        Throwable last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                return new ArrayList<Object>(src);
            } catch (Throwable t) {
                last = t;
            }
        }
        if (last instanceof Exception) throw (Exception) last;
        throw new IllegalStateException("host list unstable", last);
    }
}