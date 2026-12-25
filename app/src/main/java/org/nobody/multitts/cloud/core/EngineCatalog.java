package org.nobody.multitts.cloud.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * fix117：自有 Engine / Speaker 目录。
 *
 * <p>宿主把引擎表放在 K6.d/Room，把 Speaker 表放在 Q6.c/Room + 内存缓存；
 * 自有目录改为 mt_core/catalog.json，接口不依赖宿主混淆类。
 * 我们自己的音色管理、引擎下拉过滤、试听查找、重命名都从这里读写；
 * 过渡期由 HostBridge 把结果镜像回宿主表，保证宿主朗读链路仍可识别。</p>
 */
public final class EngineCatalog {

    public static final String FILE = "catalog.json";
    private static final int SCHEMA = 1;

    public static final class EngineRec {
        public String code = "";
        public String name = "";
        public String type = "";
        public int param = 0;

        public EngineRec() {}
        public EngineRec(String code, String name) {
            this.code = code == null ? "" : code;
            this.name = name == null ? "" : name;
        }
    }

    public static final class SpeakerRec {
        public String id = "";
        public String name = "";
        public String engineCode = "";
        public String group = "";
        public String gender = "";
        public String ageGroup = "";
        public boolean online = false;
        public boolean enabled = true;
        public int sampleRate = 24000;
        public int type = 1;

        public SpeakerRec() {}
        public SpeakerRec(String id, String name, String engineCode, String group) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.engineCode = engineCode == null ? "" : engineCode;
            this.group = group == null ? "" : group;
        }
    }

    private final CoreStore store;
    private final LinkedHashMap<String, EngineRec> engines = new LinkedHashMap<>();
    private final LinkedHashMap<String, SpeakerRec> speakers = new LinkedHashMap<>();
    private boolean dirty = false;

    public EngineCatalog(CoreStore store) {
        this.store = store;
        reload();
    }

    public synchronized void reload() {
        reloadStrict();
    }

    /** fix173：严格刷新，先解析到临时表，成功才整体替换；文件损坏保留旧目录。 */
    public synchronized boolean reloadStrict() {
        try {
            JSONObject root = store == null ? new JSONObject() : store.loadStrict(FILE);
            // fix120：文件暂时不可读/被写坏时保留内存里的目录，不能把 engines/speakers 直接清成 0。
            if (root.length() == 0 && (!engines.isEmpty() || !speakers.isEmpty())) return true;
            LinkedHashMap<String, EngineRec> newEngines = new LinkedHashMap<>();
            LinkedHashMap<String, SpeakerRec> newSpeakers = new LinkedHashMap<>();
            JSONArray ea = root.optJSONArray("engines");
            if (ea != null) {
                for (int i = 0; i < ea.length(); i++) {
                    JSONObject o = ea.optJSONObject(i);
                    if (o == null) continue;
                    EngineRec e = new EngineRec(o.optString("code", ""), o.optString("name", ""));
                    e.type = o.optString("type", "");
                    e.param = o.optInt("param", 0);
                    if (!e.code.isEmpty()) newEngines.put(e.code, e);
                }
            }
            JSONArray sa = root.optJSONArray("speakers");
            if (sa != null) {
                for (int i = 0; i < sa.length(); i++) {
                    JSONObject o = sa.optJSONObject(i);
                    if (o == null) continue;
                    SpeakerRec s = new SpeakerRec(
                            o.optString("id", ""), o.optString("name", ""),
                            o.optString("engineCode", ""), o.optString("group", ""));
                    s.gender = o.optString("gender", "");
                    s.ageGroup = o.optString("ageGroup", "");
                    s.online = o.optBoolean("online", false);
                    s.enabled = o.optBoolean("enabled", true);
                    s.sampleRate = o.optInt("sampleRate", 24000);
                    s.type = o.optInt("type", 1);
                    if (!s.id.isEmpty()) newSpeakers.put(s.id, s);
                }
            }
            engines.clear();
            engines.putAll(newEngines);
            speakers.clear();
            speakers.putAll(newSpeakers);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    synchronized Object snapshotState() {
        return new Object[]{ new LinkedHashMap<>(engines), new LinkedHashMap<>(speakers) };
    }

    @SuppressWarnings("unchecked")
    synchronized void restoreState(Object snap) {
        if (!(snap instanceof Object[]) || ((Object[]) snap).length < 2) return;
        Object[] arr = (Object[]) snap;
        engines.clear();
        speakers.clear();
        if (arr[0] instanceof Map) engines.putAll((Map<String, EngineRec>) arr[0]);
        if (arr[1] instanceof Map) speakers.putAll((Map<String, SpeakerRec>) arr[1]);
    }

    public synchronized void flush() {
        if (store == null || !dirty) return;
        JSONObject root = new JSONObject();
        try {
            JSONArray ea = new JSONArray();
            for (EngineRec e : engines.values()) {
                JSONObject o = new JSONObject();
                o.put("code", e.code);
                o.put("name", e.name);
                o.put("type", e.type);
                o.put("param", e.param);
                ea.put(o);
            }
            JSONArray sa = new JSONArray();
            for (SpeakerRec s : speakers.values()) {
                JSONObject o = new JSONObject();
                o.put("id", s.id);
                o.put("name", s.name);
                o.put("engineCode", s.engineCode);
                o.put("group", s.group);
                o.put("gender", s.gender);
                o.put("ageGroup", s.ageGroup);
                o.put("online", s.online);
                o.put("enabled", s.enabled);
                o.put("sampleRate", s.sampleRate);
                o.put("type", s.type);
                sa.put(o);
            }
            root.put("schema", SCHEMA);
            root.put("engines", ea);
            root.put("speakers", sa);
        } catch (Throwable ignored) {}
        store.save(FILE, root);
        dirty = false;
    }

    /** 用宿主 VoiceItem 快照整表替换 Speaker 目录（保留已有引擎名）。 */
    public synchronized void replaceAllSpeakers(List<SpeakerRec> list) {
        dirty = true;
        speakers.clear();
        if (list != null) {
            for (SpeakerRec s : list) {
                if (s == null || s.id == null || s.id.trim().isEmpty()) continue;
                SpeakerRec copy = new SpeakerRec(s.id.trim(), s.name, s.engineCode, s.group);
                copy.gender = s.gender;
                copy.ageGroup = s.ageGroup;
                copy.online = s.online;
                copy.enabled = s.enabled;
                copy.sampleRate = s.sampleRate;
                copy.type = s.type;
                speakers.put(copy.id, copy);
            }
        }
        flush();
    }

    /**
     * fix118：用声音池快照替换 Speaker 目录时，按 id 保留旧目录里的引擎归属与声学元数据。
     * 宿主 VoiceItem 只有 value/name/group/activate，直接替换会把 cloud_xxx 等音色的 engineCode 清空，
     * 导致顶栏引擎过滤/可用性判断把整个云端引擎误判成不可用。
     */
    public synchronized void replaceAllSpeakersPreserving(List<SpeakerRec> list) {
        dirty = true;
        LinkedHashMap<String, SpeakerRec> old = new LinkedHashMap<>(speakers);
        speakers.clear();
        if (list != null) {
            for (SpeakerRec s : list) {
                if (s == null || s.id == null || s.id.trim().isEmpty()) continue;
                String id = s.id.trim();
                SpeakerRec prev = old.get(id);
                SpeakerRec copy = new SpeakerRec(id, s.name, s.engineCode, s.group);
                copy.gender = s.gender;
                copy.ageGroup = s.ageGroup;
                copy.online = s.online;
                copy.enabled = s.enabled;
                copy.sampleRate = s.sampleRate;
                copy.type = s.type;
                if (prev != null) {
                    if (copy.engineCode == null || copy.engineCode.isEmpty()) copy.engineCode = prev.engineCode;
                    if (copy.gender == null || copy.gender.isEmpty()) copy.gender = prev.gender;
                    if (copy.ageGroup == null || copy.ageGroup.isEmpty()) copy.ageGroup = prev.ageGroup;
                    if (copy.group == null || copy.group.isEmpty()) copy.group = prev.group;
                    if (copy.sampleRate == 24000 && prev.sampleRate != 0) copy.sampleRate = prev.sampleRate;
                    if (copy.type == 1 && prev.type != 0) copy.type = prev.type;
                    if (!copy.online && prev.online) copy.online = true;
                }
                speakers.put(copy.id, copy);
            }
        }
        flush();
    }

    public synchronized void clearSpeakers() {
        dirty = true;
        speakers.clear();
        flush();
    }

    public synchronized int size() {
        return speakers.size();
    }

    public synchronized boolean hasAny() {
        return !engines.isEmpty() || !speakers.isEmpty();
    }

    public synchronized void putEngine(EngineRec e) {
        if (e == null || e.code == null || e.code.trim().isEmpty()) return;
        EngineRec copy = new EngineRec(e.code.trim(), e.name);
        copy.type = e.type;
        copy.param = e.param;
        EngineRec prev = engines.put(copy.code, copy);
        if (prev == null || !prev.name.equals(copy.name) || !prev.type.equals(copy.type)
                || prev.param != copy.param) {
            dirty = true;
        }
    }

    public synchronized void putEngines(List<EngineRec> list) {
        if (list == null) return;
        for (EngineRec e : list) putEngine(e);
    }

    public synchronized void putSpeaker(SpeakerRec s) {
        if (s == null || s.id == null || s.id.trim().isEmpty()) return;
        SpeakerRec copy = new SpeakerRec(s.id.trim(), s.name, s.engineCode, s.group);
        copy.gender = s.gender;
        copy.ageGroup = s.ageGroup;
        copy.online = s.online;
        copy.enabled = s.enabled;
        copy.sampleRate = s.sampleRate;
        copy.type = s.type;
        speakers.put(copy.id, copy);
        dirty = true;
    }

    public synchronized void putSpeakers(List<SpeakerRec> list) {
        if (list == null) return;
        for (SpeakerRec s : list) putSpeaker(s);
    }

    public synchronized List<EngineRec> engines() {
        return new ArrayList<>(engines.values());
    }

    public synchronized List<SpeakerRec> speakers() {
        return new ArrayList<>(speakers.values());
    }

    public synchronized EngineRec findEngine(String codeOrName) {
        if (codeOrName == null) return null;
        String key = codeOrName.trim();
        if (key.isEmpty()) return null;
        EngineRec e = engines.get(key);
        if (e != null) return e;
        for (EngineRec v : engines.values()) {
            if (key.equals(v.name)) return v;
        }
        return null;
    }

    public synchronized SpeakerRec findSpeaker(String idOrName) {
        if (idOrName == null) return null;
        String key = idOrName.trim();
        if (key.isEmpty()) return null;
        SpeakerRec s = speakers.get(key);
        if (s != null) return s;
        for (SpeakerRec v : speakers.values()) {
            if (key.equals(v.name)) return v;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (SpeakerRec v : speakers.values()) {
            if (v.name != null && v.name.trim().toLowerCase(Locale.ROOT).equals(lower)) return v;
        }
        return null;
    }

    public synchronized boolean hasVoice(String idOrName) {
        return findSpeaker(idOrName) != null;
    }

    public synchronized List<SpeakerRec> speakersOfEngine(String code, boolean enabledOnly) {
        List<SpeakerRec> out = new ArrayList<>();
        if (code == null) return out;
        for (SpeakerRec s : speakers.values()) {
            if (code.equals(s.engineCode) && (!enabledOnly || s.enabled)) out.add(s);
        }
        return out;
    }

    public synchronized Map<String, String> speakerDisplayMap() {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        for (SpeakerRec s : speakers.values()) {
            if (s.enabled) out.put(s.id, s.name == null || s.name.isEmpty() ? s.id : s.name);
        }
        return out;
    }

    public synchronized LinkedHashSet<String> engineCodesWithSpeakers() {
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        for (SpeakerRec s : speakers.values()) {
            if (s.enabled && s.engineCode != null && !s.engineCode.isEmpty()) codes.add(s.engineCode);
        }
        return codes;
    }

    public synchronized LinkedHashSet<String> engineNamesWithSpeakers() {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (String code : engineCodesWithSpeakers()) {
            EngineRec e = engines.get(code);
            if (e != null && e.name != null && !e.name.isEmpty()) names.add(e.name);
        }
        for (EngineRec e : engines.values()) {
            if (e.name != null && !e.name.isEmpty() && engineCodesWithSpeakers().contains(e.code)) {
                names.add(e.name);
            }
        }
        return names;
    }

    /** 用一批 Speaker 替换某个引擎下的音色（对应宿主 Q6.c.a0）。 */
    public synchronized void replaceEngineSpeakers(String engineCode, List<SpeakerRec> list) {
        if (engineCode == null || engineCode.trim().isEmpty()) return;
        String code = engineCode.trim();
        List<String> oldIds = new ArrayList<>();
        for (SpeakerRec s : speakers.values()) {
            if (code.equals(s.engineCode)) oldIds.add(s.id);
        }
        for (String id : oldIds) speakers.remove(id);
        if (list != null) {
            for (SpeakerRec s : list) {
                if (s == null || s.id == null || s.id.trim().isEmpty()) continue;
                s.engineCode = code;
                putSpeaker(s);
            }
        }
        flush();
    }

    /** 宿主 Speaker 删除/改名后同步本地目录。 */
    public synchronized void removeSpeaker(String id) {
        if (id == null) return;
        if (speakers.remove(id.trim()) != null) flush();
    }

    public synchronized void removeEngineAndSpeakers(String code) {
        if (code == null) return;
        dirty = true;
        engines.remove(code.trim());
        List<String> ids = new ArrayList<>();
        for (SpeakerRec s : speakers.values()) {
            if (code.trim().equals(s.engineCode)) ids.add(s.id);
        }
        for (String id : ids) speakers.remove(id);
        flush();
    }

    public synchronized boolean renameSpeaker(String id, String newName) {
        SpeakerRec s = speakers.get(id);
        if (s == null) return false;
        s.name = newName == null ? "" : newName;
        dirty = true;
        flush();
        return true;
    }

    /** 过渡迁移：一批 YAML engines 段解析结果（code -> name）灌入目录。 */
    public synchronized void seedEngineNames(Map<String, String> codeToName) {
        if (codeToName == null || codeToName.isEmpty()) return;
        boolean changed = false;
        for (Map.Entry<String, String> e : codeToName.entrySet()) {
            if (e.getKey() == null || e.getKey().trim().isEmpty()) continue;
            String code = e.getKey().trim();
            EngineRec cur = engines.get(code);
            if (cur == null) {
                cur = new EngineRec(code, e.getValue() == null ? "" : e.getValue());
                engines.put(code, cur);
                changed = true;
            } else if (cur.name == null || cur.name.isEmpty()) {
                cur.name = e.getValue() == null ? "" : e.getValue();
                changed = true;
            }
        }
        if (changed) {
            dirty = true;
            flush();
        }
    }
}