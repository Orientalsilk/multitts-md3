package org.nobody.multitts.cloud.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * fix117：自有角色规则表（原宿主 O6.d / RoleRule 列表的替代）。
 * 规则作为角色归属的“全局手动规则”，与 RoleBindingStore（按书绑定）分层保存。
 */
public final class RoleRuleStore {

    public static final String FILE = "role_rules.json";
    private static final int SCHEMA = 1;

    public static final class Rule {
        public String name = "";
        public String speakerId = "";
        public String regex = "";
        public boolean isAbstract = false;
        public boolean enabled = true;

        public Rule() {}
        public Rule(String name, String speakerId, String regex, boolean isAbstract) {
            this.name = name == null ? "" : name;
            this.speakerId = speakerId == null ? "" : speakerId;
            this.regex = regex == null ? "" : regex;
            this.isAbstract = isAbstract;
        }
    }

    private final CoreStore store;
    private final List<Rule> rules = new ArrayList<>();

    public RoleRuleStore(CoreStore store) {
        this.store = store;
        reload();
    }

    public synchronized void reload() {
        reloadStrict();
    }

    public synchronized boolean reloadStrict() {
        try {
            JSONObject root = store == null ? new JSONObject() : store.loadStrict(FILE);
            List<Rule> tmp = new ArrayList<>();
            JSONArray arr = root.optJSONArray("rules");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    Rule r = new Rule(o.optString("name", ""), o.optString("speakerId", ""),
                            o.optString("regex", ""), o.optBoolean("isAbstract", false));
                    r.enabled = o.optBoolean("enabled", true);
                    if (!r.name.isEmpty() || !r.regex.isEmpty()) tmp.add(r);
                }
            }
            rules.clear();
            rules.addAll(tmp);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    synchronized Object snapshotState() { return new ArrayList<>(rules); }

    @SuppressWarnings("unchecked")
    synchronized void restoreState(Object snap) {
        rules.clear();
        if (snap instanceof List) rules.addAll((List<Rule>) snap);
    }

    public synchronized void flush() {
        if (store == null) return;
        JSONObject root = new JSONObject();
        try {
            JSONArray arr = new JSONArray();
            for (Rule r : rules) {
                JSONObject o = new JSONObject();
                o.put("name", r.name);
                o.put("speakerId", r.speakerId);
                o.put("regex", r.regex);
                o.put("isAbstract", r.isAbstract);
                o.put("enabled", r.enabled);
                arr.put(o);
            }
            root.put("schema", SCHEMA);
            root.put("rules", arr);
        } catch (Throwable ignored) {}
        store.save(FILE, root);
    }

    public synchronized int size() {
        return rules.size();
    }

    public synchronized boolean hasAny() {
        return !rules.isEmpty();
    }

    public synchronized List<Rule> all() {
        List<Rule> out = new ArrayList<>(rules.size());
        for (Rule r : rules) out.add(copy(r));
        return out;
    }

    public synchronized List<Rule> enabled() {
        List<Rule> out = new ArrayList<>();
        for (Rule r : rules) if (r.enabled) out.add(copy(r));
        return out;
    }

    public synchronized void replaceAll(List<Rule> list) {
        rules.clear();
        if (list != null) {
            for (Rule r : list) {
                if (r == null) continue;
                if ((r.name == null || r.name.trim().isEmpty()) && (r.regex == null || r.regex.trim().isEmpty())) continue;
                rules.add(copy(r));
            }
        }
        flush();
    }

    public synchronized void put(Rule r) {
        if (r == null) return;
        String name = r.name == null ? "" : r.name.trim();
        for (int i = 0; i < rules.size(); i++) {
            Rule cur = rules.get(i);
            if (name.equals(cur.name) && safe(cur.speakerId).equals(safe(r.speakerId))) {
                rules.set(i, copy(r));
                flush();
                return;
            }
        }
        rules.add(copy(r));
        flush();
    }

    public synchronized boolean remove(String name) {
        boolean changed = false;
        for (int i = rules.size() - 1; i >= 0; i--) {
            if (safe(rules.get(i).name).equals(safe(name))) {
                rules.remove(i);
                changed = true;
            }
        }
        if (changed) flush();
        return changed;
    }

    private static Rule copy(Rule r) {
        Rule c = new Rule(r.name, r.speakerId, r.regex, r.isAbstract);
        c.enabled = r.enabled;
        return c;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}