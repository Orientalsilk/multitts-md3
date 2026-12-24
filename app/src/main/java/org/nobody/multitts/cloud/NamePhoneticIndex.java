package org.nobody.multitts.cloud;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * fix150：当前书角色名的通用“多音字变体”索引。
 *
 * <p>不绑定任何书：角色名与别名都由调用方按当前书传入。
 * 只做两件事：
 * <ul>
 *   <li>精确匹配：候选词等于某个角色名/别名；</li>
 *   <li>多音字变体匹配：等长逐字比较，只有“读音有交集且至少一方是多音字”的字才允许替换。</li>
 * </ul>
 *
 * <p>多个角色同时命中时返回空串（弃权），不猜。调用方必须把它放在精确/别名匹配之后的兜底层，
 * 并且只在自称、呼语等强上下文里使用。
 */
public final class NamePhoneticIndex {

    private static final int MIN_LEN = 2;
    private static final int MAX_LEN = 8;

    private static final class Entry {
        final String surface;
        final String role;

        Entry(String surface, String role) {
            this.surface = surface;
            this.role = role;
        }
    }

    private final List<Entry> entries;
    private final PinyinTable table;

    private NamePhoneticIndex(List<Entry> entries, PinyinTable table) {
        this.entries = entries;
        this.table = table == null ? PinyinTable.EMPTY : table;
    }

    /**
     * 用当前书的角色名与别名构建索引。
     *
     * @param roleNames     当前书角色名（可带书名前缀，内部会清理）
     * @param aliasToMain   当前书别名 → 主角色；调用方负责只传当前书作用域的别名
     * @param table         通用读音表；为空表时只保留精确匹配
     */
    public static NamePhoneticIndex build(Collection<String> roleNames,
                                          Map<String, String> aliasToMain,
                                          PinyinTable table) {
        Map<String, Set<String>> surfaceToRoles = new LinkedHashMap<>();
        if (roleNames != null) {
            for (String raw : roleNames) {
                String role = pureRole(raw);
                if (isUsableName(role)) addSurfaceRole(surfaceToRoles, role, role);
            }
        }
        if (aliasToMain != null) {
            for (Map.Entry<String, String> e : aliasToMain.entrySet()) {
                if (e == null) continue;
                String alias = pureAlias(e.getKey());
                String role = pureRole(e.getValue());
                if (!isUsableName(alias) || role.isEmpty()) continue;
                addSurfaceRole(surfaceToRoles, alias, role);
            }
        }
        List<Entry> entries = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : surfaceToRoles.entrySet()) {
            for (String role : e.getValue()) {
                entries.add(new Entry(e.getKey(), role));
            }
        }
        return new NamePhoneticIndex(entries, table);
    }

    /** 精确命中优先；没有精确命中才走多音字变体；多候选弃权。 */
    public String resolveUnique(String candidate) {
        String c = candidate == null ? "" : candidate.trim();
        if (!isUsableName(c)) return "";

        Set<String> exact = new LinkedHashSet<>();
        for (Entry e : entries) {
            if (e.surface.equals(c)) exact.add(e.role);
        }
        if (exact.size() == 1) return exact.iterator().next();
        if (exact.size() > 1) return "";

        if (table.isEmpty()) return "";
        Set<String> fuzzy = new LinkedHashSet<>();
        for (Entry e : entries) {
            if (e.surface.length() != c.length() || e.surface.equals(c)) continue;
            if (table.variantEquivalent(e.surface, c)) {
                fuzzy.add(e.role);
                if (fuzzy.size() > 1) return "";
            }
        }
        return fuzzy.size() == 1 ? fuzzy.iterator().next() : "";
    }

    public int size() {
        return entries.size();
    }

    private static void addSurfaceRole(Map<String, Set<String>> map, String surface, String role) {
        if (surface == null || role == null) return;
        String s = surface.trim();
        String r = role.trim();
        if (s.isEmpty() || r.isEmpty()) return;
        Set<String> roles = map.get(s);
        if (roles == null) {
            roles = new LinkedHashSet<>();
            map.put(s, roles);
        }
        roles.add(r);
    }

    private static String pureAlias(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int bar = s.lastIndexOf('|');
        if (bar >= 0 && bar + 1 < s.length()) s = s.substring(bar + 1);
        return s.trim();
    }

    private static String pureRole(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int bar = Math.max(s.lastIndexOf('|'), Math.max(s.lastIndexOf('+'), s.lastIndexOf('＋')));
        if (bar >= 0 && bar + 1 < s.length()) s = s.substring(bar + 1);
        return s.trim();
    }

    private static boolean isUsableName(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() < MIN_LEN || t.length() > MAX_LEN) return false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '\u4e00' || c > '\u9fff') return false;
        }
        return true;
    }

    /** 测试/调试：当前索引里是否有这个 surface。 */
    boolean containsSurface(String surface) {
        if (surface == null) return false;
        for (Entry e : entries) {
            if (e.surface.equals(surface.trim())) return true;
        }
        return false;
    }
}