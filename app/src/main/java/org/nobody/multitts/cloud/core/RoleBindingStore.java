package org.nobody.multitts.cloud.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * fix117：自有角色→音色绑定表（原宿主 VoicePair + O6.j.d 内存缓存 + O6.h RemovalListener 的替代）。
 *
 * <p>宿主用一张 Room 表 + Guava LoadingCache 存《书名》+角色 → 音色；
 * invalidateAll 还会误触发删除整张表。这里改成 mt_core/role_bindings.json，
 * 读写都在我们自己手里；HostBridge 的旧方法全部转到这里，并保留向宿主表镜像的过渡兼容。</p>
 */
public final class RoleBindingStore {

    public static final String FILE = "role_bindings.json";
    private static final int SCHEMA = 1;

    private final CoreStore store;
    private final LinkedHashMap<String, String> bindings = new LinkedHashMap<>();

    public RoleBindingStore(CoreStore store) {
        this.store = store;
        reload();
    }

    public synchronized void reload() {
        reloadStrict();
    }

    public synchronized boolean reloadStrict() {
        try {
            JSONObject root = store == null ? new JSONObject() : store.loadStrict(FILE);
            LinkedHashMap<String, String> tmp = new LinkedHashMap<>();
            JSONArray arr = root.optJSONArray("bindings");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String p = o.optString("person", "");
                    String v = o.optString("voice", "");
                    if (!p.trim().isEmpty() && !v.trim().isEmpty()) {
                        tmp.put(p.trim(), v.trim());
                    }
                }
            }
            bindings.clear();
            bindings.putAll(tmp);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    synchronized Object snapshotState() { return new LinkedHashMap<>(bindings); }

    @SuppressWarnings("unchecked")
    synchronized void restoreState(Object snap) {
        bindings.clear();
        if (snap instanceof Map) bindings.putAll((Map<String, String>) snap);
    }

    public synchronized void flush() {
        if (store == null) return;
        JSONObject root = new JSONObject();
        try {
            JSONArray arr = new JSONArray();
            for (Map.Entry<String, String> e : bindings.entrySet()) {
                JSONObject o = new JSONObject();
                o.put("person", e.getKey());
                o.put("voice", e.getValue());
                arr.put(o);
            }
            root.put("schema", SCHEMA);
            root.put("bindings", arr);
        } catch (Throwable ignored) {}
        store.save(FILE, root);
    }

    public synchronized int size() {
        return bindings.size();
    }

    public synchronized boolean hasAny() {
        return !bindings.isEmpty();
    }

    public synchronized String get(String person) {
        if (person == null) return null;
        return bindings.get(person.trim());
    }

    public synchronized boolean containsKey(String person) {
        return person != null && bindings.containsKey(person.trim());
    }

    public synchronized String put(String person, String voice) {
        if (person == null || voice == null) return null;
        String p = person.trim();
        String v = voice.trim();
        if (p.isEmpty() || v.isEmpty()) return null;
        String old = bindings.put(p, v);
        flush();
        return old;
    }

    public synchronized void putAll(Map<String, String> map) {
        if (map == null || map.isEmpty()) return;
        int n = 0;
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            String p = e.getKey().trim();
            String v = e.getValue().trim();
            if (p.isEmpty() || v.isEmpty()) continue;
            bindings.put(p, v);
            n++;
        }
        if (n > 0) flush();
    }

    public synchronized String remove(String person) {
        if (person == null) return null;
        String removed = bindings.remove(person.trim());
        if (removed != null) flush();
        return removed;
    }

    /** 旧语义：按 personKey 删除；若传 voiceId 则只在值匹配时删。返回是否删到了。 */
    public synchronized boolean removeMatching(String person, String voiceId) {
        if (person == null) return false;
        String p = person.trim();
        String cur = bindings.get(p);
        if (cur == null) return false;
        if (voiceId != null && !voiceId.trim().isEmpty() && !cur.equals(voiceId.trim())) {
            // 宿主旧实现按 person 整体删，但这里保留按值校验更安全；调用方传的是已查出的值。
            return false;
        }
        bindings.remove(p);
        flush();
        return true;
    }

    public synchronized int removeBook(String bookName) {
        String clean = cleanBookName(bookName);
        if (clean.isEmpty()) return 0;
        List<String> keys = new ArrayList<>();
        for (String p : bindings.keySet()) {
            if (clean.equals(extractBookName(p))) keys.add(p);
        }
        for (String k : keys) bindings.remove(k);
        if (!keys.isEmpty()) flush();
        return keys.size();
    }

    /** 取某本书下 人名 -> 音色（人名去掉《书名》+ 前缀）。 */
    public synchronized Map<String, String> bookRoles(String bookName) {
        String clean = cleanBookName(bookName);
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (clean.isEmpty()) return out;
        for (Map.Entry<String, String> e : bindings.entrySet()) {
            String b = extractBookName(e.getKey());
            if (!clean.equals(b)) continue;
            String name = stripBookPrefix(e.getKey());
            if (!name.isEmpty()) out.put(name, e.getValue());
        }
        return out;
    }

    public synchronized List<String> listBooks() {
        LinkedHashSet<String> books = new LinkedHashSet<>();
        for (String p : bindings.keySet()) {
            String b = extractBookName(p);
            if (!b.isEmpty()) books.add(b);
        }
        return new ArrayList<>(books);
    }

    public synchronized List<String> listRoleNamesForBook(String bookName) {
        List<String> out = new ArrayList<>();
        String clean = cleanBookName(bookName);
        if (clean.isEmpty()) return out;
        for (String p : bindings.keySet()) {
            if (!clean.equals(extractBookName(p))) continue;
            String name = stripBookPrefix(p);
            if (!name.isEmpty() && !out.contains(name)) out.add(name);
        }
        return out;
    }

    /** 供 History/备份使用：完整拷贝。 */
    public synchronized LinkedHashMap<String, String> snapshot() {
        return new LinkedHashMap<>(bindings);
    }

    /** 整表替换（导入/恢复备份）。 */
    public synchronized void replaceAll(Map<String, String> map) {
        bindings.clear();
        if (map != null) {
            for (Map.Entry<String, String> e : map.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                String p = e.getKey().trim();
                String v = e.getValue().trim();
                if (!p.isEmpty() && !v.isEmpty()) bindings.put(p, v);
            }
        }
        flush();
    }

    /** 查找纯角色名（任意书）绑定的音色；多本书同名不同音色时返回 null（避免张冠李戴）。 */
    public synchronized String findUniqueVoiceByRoleName(String roleName) {
        if (roleName == null) return null;
        String target = roleName.trim();
        if (target.isEmpty()) return null;
        String found = null;
        for (Map.Entry<String, String> e : bindings.entrySet()) {
            String p = e.getKey();
            String pure = stripBookPrefix(p);
            if (!target.equals(pure) && !target.equals(p)) continue;
            if (found == null) found = e.getValue();
            else if (!found.equals(e.getValue())) return null;
        }
        return found;
    }

    // ---- 与 AudioPostProcessCallback 同契约的纯函数（放到 core 内避免反向依赖 UI 代码） ----

    public static String cleanBookName(String raw) {
        if (raw == null) return "";
        String s = raw.replace("《", "").replace("》", "").replace("+", "").trim();
        if (s.matches("^(?:正在朗读|正在播放|语音朗读|语音播放|朗读暂停|暂停朗读|暂停播放|朗读已暂停|已暂停|暂停中|继续朗读|准备朗读|正在听书|听书中|朗读中|播放中|AI朗读|自动朗读)[：:\\s\\-·|]+.*$")) {
            s = s.replaceFirst("^(?:正在朗读|正在播放|语音朗读|语音播放|朗读暂停|暂停朗读|暂停播放|朗读已暂停|已暂停|暂停中|继续朗读|准备朗读|正在听书|听书中|朗读中|播放中|AI朗读|自动朗读)[：:\\s\\-·|]+", "").trim();
        }
        if ("通用".equals(s) || "不限".equals(s) || "未分组".equals(s)) return "";
        return s;
    }

    public static String extractBookName(String personKey) {
        if (personKey == null) return "";
        int plus = personKey.indexOf('+');
        if (plus <= 0) return "";
        String prefix = personKey.substring(0, plus).trim();
        if (prefix.startsWith("《") && prefix.endsWith("》") && prefix.length() >= 3) {
            return cleanBookName(prefix);
        }
        return "";
    }

    public static String stripBookPrefix(String personKey) {
        if (personKey == null) return "";
        int plus = personKey.indexOf('+');
        if (plus > 0 && extractBookName(personKey).length() > 0) {
            return personKey.substring(plus + 1).trim();
        }
        return personKey.trim();
    }
}