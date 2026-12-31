package org.nobody.multitts.cloud.core;

import org.json.JSONArray;
import org.json.JSONObject;
import org.nobody.multitts.cloud.VoicePlatformNaming;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * fix117：自有声音池存储。
 *
 * <p>原宿主把声音池放在 O6.j.f/g 内存 Map + Room VoiceItem 表里，任何修改都必须
 * 反射 O6.j 并同步 SQLite。这里改成我们自己的 mt_core/voice_pool.json：
 * 启停、分组、改名、删除、可用性判断都走这里；宿主表只作为过渡镜像写入。</p>
 */
public final class VoicePoolStore {

    public static final String FILE = "voice_pool.json";
    private static final int SCHEMA = 1;

    public static final class Entry {
        public String id = "";
        public String name = "";
        public String group = "";
        public String engineCode = "";
        public boolean enabled = true;
        public int order = 0;

        public Entry() {}

        public Entry(String id, String name, String group, boolean enabled) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.group = group == null ? "" : group;
            this.enabled = enabled;
        }

        Entry copy() {
            Entry e = new Entry(id, name, group, enabled);
            e.engineCode = engineCode;
            e.order = order;
            return e;
        }
    }

    private final CoreStore store;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private volatile boolean loaded = false;

    public VoicePoolStore(CoreStore store) {
        this.store = store;
        reload();
    }

    public synchronized void reload() {
        reloadStrict();
    }

    public synchronized boolean reloadStrict() {
        try {
            JSONObject root = store == null ? new JSONObject() : store.loadStrict(FILE);
            LinkedHashMap<String, Entry> tmp = new LinkedHashMap<>();
            JSONArray arr = root.optJSONArray("voices");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    Entry e = new Entry(
                            o.optString("id", ""),
                            o.optString("name", ""),
                            o.optString("group", ""),
                            o.optBoolean("enabled", true));
                    e.engineCode = o.optString("engineCode", "");
                    e.order = o.optInt("order", i);
                    if (!e.id.isEmpty()) tmp.put(e.id, e);
                }
            }
            entries.clear();
            entries.putAll(tmp);
            loaded = true;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    synchronized Object snapshotState() {
        return new Object[]{ new LinkedHashMap<>(entries), loaded };
    }

    @SuppressWarnings("unchecked")
    synchronized void restoreState(Object snap) {
        if (!(snap instanceof Object[]) || ((Object[]) snap).length < 2) return;
        Object[] arr = (Object[]) snap;
        entries.clear();
        if (arr[0] instanceof Map) entries.putAll((Map<String, Entry>) arr[0]);
        loaded = (Boolean) arr[1];
    }

    public synchronized boolean isLoaded() {
        return loaded;
    }

    public synchronized void flush() {
        if (store == null) return;
        JSONObject root = new JSONObject();
        JSONArray arr = new JSONArray();
        int idx = 0;
        for (Entry e : entries.values()) {
            JSONObject o = new JSONObject();
            try {
                o.put("id", e.id);
                o.put("name", e.name);
                o.put("group", e.group);
                o.put("engineCode", e.engineCode);
                o.put("enabled", e.enabled);
                o.put("order", e.order != 0 ? e.order : idx);
                arr.put(o);
            } catch (Throwable ignored) {}
            idx++;
        }
        try {
            root.put("schema", SCHEMA);
            root.put("voices", arr);
        } catch (Throwable ignored) {}
        store.save(FILE, root);
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized List<Entry> all() {
        List<Entry> out = new ArrayList<>(entries.size());
        for (Entry e : entries.values()) out.add(e.copy());
        return out;
    }

    public synchronized List<Entry> enabledEntries() {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries.values()) if (e.enabled) out.add(e.copy());
        return out;
    }

    public synchronized Map<String, List<Entry>> groupedEnabled() {
        LinkedHashMap<String, List<Entry>> out = new LinkedHashMap<>();
        for (Entry e : entries.values()) {
            if (!e.enabled) continue;
            String g = e.group == null ? "" : e.group;
            List<Entry> list = out.get(g);
            if (list == null) {
                list = new ArrayList<>();
                out.put(g, list);
            }
            list.add(e.copy());
        }
        return out;
    }

    public synchronized Map<String, String> idToName() {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        for (Entry e : entries.values()) {
            if (e.enabled) out.put(e.id, e.name);
        }
        return out;
    }

    public synchronized Entry find(String idOrName) {
        if (idOrName == null) return null;
        String key = idOrName.trim();
        if (key.isEmpty()) return null;
        Entry e = entries.get(key);
        if (e != null) return e.copy();
        for (Entry v : entries.values()) {
            if (key.equals(v.name == null ? "" : v.name.trim())) return v.copy();
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (Entry v : entries.values()) {
            if ((v.name == null ? "" : v.name.trim().toLowerCase(Locale.ROOT)).equals(lower)) return v.copy();
        }
        return null;
    }

    /** 与宿主 HostBridge.isVoiceAvailable 保持同样口径：id 或显示名命中都算可用。 */
    public synchronized boolean isAvailable(String idOrName) {
        return find(idOrName) != null;
    }

    public synchronized boolean upsert(Entry e) {
        if (e == null || e.id == null || e.id.trim().isEmpty()) return false;
        Entry copy = e.copy();
        copy.id = copy.id.trim();
        entries.put(copy.id, copy);
        flush();
        return true;
    }

    public synchronized void upsertAll(List<Entry> list) {
        if (list == null || list.isEmpty()) return;
        int idx = 0;
        for (Entry e : list) {
            if (e == null || e.id == null || e.id.trim().isEmpty()) continue;
            Entry copy = e.copy();
            copy.id = copy.id.trim();
            if (copy.order == 0) copy.order = idx;
            entries.put(copy.id, copy);
            idx++;
        }
        flush();
    }

    public synchronized boolean remove(String id) {
        if (id == null) return false;
        boolean removed = entries.remove(id.trim()) != null;
        if (removed) flush();
        return removed;
    }

    public synchronized int removeGroup(String group) {
        String g = group == null ? "" : group;
        List<String> ids = new ArrayList<>();
        for (Entry e : entries.values()) {
            if (g.equals(e.group == null ? "" : e.group)) ids.add(e.id);
        }
        for (String id : ids) entries.remove(id);
        if (!ids.isEmpty()) flush();
        return ids.size();
    }

    public synchronized boolean setEnabled(String id, boolean enabled) {
        Entry e = entries.get(id);
        if (e == null) return false;
        e.enabled = enabled;
        flush();
        return true;
    }

    public synchronized boolean moveGroup(String id, String group) {
        Entry e = entries.get(id);
        if (e == null) return false;
        e.group = group == null ? "" : group;
        flush();
        return true;
    }

    public synchronized int moveGroups(Map<String, String> moves) {
        if (moves == null || moves.isEmpty()) return 0;
        int n = 0;
        for (Map.Entry<String, String> me : moves.entrySet()) {
            Entry e = entries.get(me.getKey());
            if (e == null) continue;
            e.group = me.getValue() == null ? "" : me.getValue();
            n++;
        }
        if (n > 0) flush();
        return n;
    }

    public synchronized boolean rename(String id, String name) {
        Entry e = entries.get(id);
        if (e == null) return false;
        e.name = name == null ? "" : name;
        flush();
        return true;
    }

    /** 用最新 Speaker 显示名同步音色名（有手动别名时由调用方传入的 overrideMap 覆盖）。 */
    public synchronized int syncDisplayNames(Map<String, String> liveMap) {
        if (liveMap == null || liveMap.isEmpty()) return 0;
        int changed = 0;
        for (Entry e : entries.values()) {
            String target = liveMap.get(e.id);
            if (target != null && !target.isEmpty()) {
                target = VoicePlatformNaming.normalizeVoicePoolName(e.id, target);
            }
            if (target != null && !target.isEmpty() && !target.equals(e.name)) {
                e.name = target;
                changed++;
            }
        }
        if (changed > 0) flush();
        return changed;
    }

    /** 若池内有显式启用的条目，则以池为准；否则可认为尚未迁移（避免空池覆盖宿主导入）。 */
    /** 用宿主快照整表替换；无条目时写空表，对应宿主“清空声音池”后不能残留旧缓存。 */
    public synchronized void replaceAll(List<Entry> list) {
        entries.clear();
        // fix159：存储层再做一次按 id 归一化，任何上游（宿主快照、导入、恢复）传来重复项
        // 都不会把主角分组覆盖成普通分组。
        List<Entry> merged = VoicePoolMerge.merge(list);
        int idx = 0;
        for (Entry e : merged) {
            Entry copy = e.copy();
            if (copy.order == 0) copy.order = idx;
            entries.put(copy.id, copy);
            idx++;
        }
        flush();
    }

    public synchronized void clear() {
        entries.clear();
        flush();
    }

    public synchronized boolean hasAny() {
        return !entries.isEmpty();
    }

    /** 供诊断/导出：返回去重后的启用 id 集合。 */
    public synchronized LinkedHashSet<String> enabledIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (Entry e : entries.values()) if (e.enabled) ids.add(e.id);
        return ids;
    }
}