package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.Test;
import org.nobody.multitts.cloud.core.HostRoleSyncPolicy;

/** 宿主 VoicePair → 内核角色绑定同步策略的不变量：差量合并、保护本地新值、重复同步幂等。 */
public class HostRoleSyncPropertyTest {

    public static class Row {
        public String person;
        public String voice;

        Row(String person, String voice) {
            this.person = person;
            this.voice = voice;
        }
    }

    private static LinkedHashMap<String, String> apply(
            Map<String, String> core, HostRoleSyncPolicy.Plan plan) {
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        if (core != null) result.putAll(core);
        result.putAll(plan.toPut);
        for (String key : plan.toRemove) result.remove(key);
        return result;
    }

    private static String key(Random r) {
        String[] keys = {"", " a ", "a", " b ", "《书》+甲", "《书》+乙", "c", "  "};
        return keys[r.nextInt(keys.length)];
    }

    private static String value(Random r) {
        String[] vals = {"", " v1 ", "v1", "v2", "v3", "  "};
        return vals[r.nextInt(vals.length)];
    }

    private static LinkedHashMap<String, String> randomMap(Random r, int size) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            String k = key(r);
            String v = value(r);
            map.put(k, v);
        }
        return map;
    }

    @Test
    public void parsePairsAlwaysDropsBlankAndTrims() {
        Random r = new Random(20270102L);
        for (int i = 0; i < 200; i++) {
            List<Object> raw = new ArrayList<>();
            int n = r.nextInt(6);
            LinkedHashMap<String, String> expected = new LinkedHashMap<>();
            for (int j = 0; j < n; j++) {
                String p = key(r);
                String v = value(r);
                raw.add(new Row(p, v));
                String ps = p == null ? "" : p.trim();
                String vs = v == null ? "" : v.trim();
                if (!ps.isEmpty() && !vs.isEmpty()) expected.put(ps, vs);
            }
            LinkedHashMap<String, String> parsed = HostRoleSyncPolicy.parsePairs(raw, Row.class);
            assertEquals(expected, parsed);
        }
    }

    @Test
    public void applyingDiffPlanMatchesCurrentAndProtectsLocalNewValues() {
        Random r = new Random(178L);
        for (int i = 0; i < 300; i++) {
            Map<String, String> prev = randomMap(r, r.nextInt(5));
            Map<String, String> cur = randomMap(r, r.nextInt(5));
            Map<String, String> core = randomMap(r, r.nextInt(5));
            HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(prev, cur, core::get);
            LinkedHashMap<String, String> after = apply(core, plan);

            for (Map.Entry<String, String> e : cur.entrySet()) {
                String k = e.getKey();
                if (!prev.containsKey(k) || !prev.get(k).equals(e.getValue())) {
                    assertEquals("宿主新增/改值必须落到内核", e.getValue(), after.get(k));
                } else {
                    assertEquals("宿主未改的值不能被覆盖", core.get(k), after.get(k));
                }
            }
            for (Map.Entry<String, String> e : prev.entrySet()) {
                String k = e.getKey();
                if (cur.containsKey(k)) continue;
                if (!core.containsKey(k) || e.getValue().equals(core.get(k))) {
                    assertFalse("宿主删除且内核仍是旧值时必须移除", after.containsKey(k));
                } else {
                    assertEquals("内核本地新值不能被宿主删除覆盖", core.get(k), after.get(k));
                }
            }
            for (Map.Entry<String, String> e : core.entrySet()) {
                String k = e.getKey();
                if (!cur.containsKey(k) && !prev.containsKey(k)) {
                    assertEquals("宿主快照之外的本地绑定必须原样保留", e.getValue(), after.get(k));
                }
            }

            HostRoleSyncPolicy.Plan second = HostRoleSyncPolicy.plan(cur, cur, after::get);
            assertFalse("同一宿主快照重复同步必须无操作", second.changed);
            assertTrue(second.toPut.isEmpty());
            assertTrue(second.toRemove.isEmpty());
        }
    }

    @Test
    public void firstSyncAlwaysMirrorsWholeHostTable() {
        Random r = new Random(146L);
        for (int i = 0; i < 100; i++) {
            Map<String, String> cur = randomMap(r, r.nextInt(5));
            HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(null, cur, null);
            assertEquals(cur, plan.toPut);
            assertTrue(plan.toRemove.isEmpty());
            assertEquals(!cur.isEmpty(), plan.changed);
        }
    }
}
