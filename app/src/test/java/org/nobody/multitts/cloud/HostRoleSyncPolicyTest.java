package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.HostRoleSyncPolicy;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.Assert.*;

/** fix146：宿主角色表差量同步策略 HostRoleSyncPolicy 的纯 JVM 回归。 */
public class HostRoleSyncPolicyTest {

    public static class FakeVoicePair {
        public String person;
        public String voice;

        public FakeVoicePair(String person, String voice) {
            this.person = person;
            this.voice = voice;
        }
    }

    private static LinkedHashMap<String, String> map(String... kv) {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    @Test
    public void testParsePairsSkipsNullAndBlankAndTrims() {
        List<Object> raw = new ArrayList<>();
        raw.add(new FakeVoicePair(" 《初唐》+李丽质 ", " v-lizhi "));
        raw.add(new FakeVoicePair("《初唐》+李世民", "v-li"));
        raw.add(new FakeVoicePair(" ", "v-x"));
        raw.add(new FakeVoicePair("《初唐》+无音色", " "));
        raw.add(null);
        LinkedHashMap<String, String> parsed = HostRoleSyncPolicy.parsePairs(raw, FakeVoicePair.class);
        assertEquals(2, parsed.size());
        assertEquals("v-lizhi", parsed.get("《初唐》+李丽质"));
        assertEquals("v-li", parsed.get("《初唐》+李世民"));
        assertTrue(HostRoleSyncPolicy.parsePairs(null, FakeVoicePair.class).isEmpty());
        assertTrue(HostRoleSyncPolicy.parsePairs(raw, null).isEmpty());
    }

    @Test
    public void testFirstSyncPutsWholeHostTable() {
        LinkedHashMap<String, String> cur = map("a", "1", "b", "2");
        HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(null, cur, null);
        assertEquals(cur, plan.toPut);
        assertTrue(plan.toRemove.isEmpty());
        assertTrue(plan.changed);
    }

    @Test
    public void testDiffDetectsHostEditsAndAddsAndDeletes() {
        LinkedHashMap<String, String> prev = map("a", "1", "b", "2", "c", "3");
        LinkedHashMap<String, String> cur = map("a", "1", "b", "9", "d", "4");
        LinkedHashMap<String, String> core = map("a", "1", "b", "2", "c", "3");
        HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(prev, cur, core::get);
        assertEquals(map("b", "9", "d", "4"), plan.toPut);
        assertEquals(Collections.singletonList("c"), plan.toRemove);
        assertTrue(plan.changed);
    }

    @Test
    public void testDeletedHostEntryOnlyRemovedWhenCoreStillHoldsOldValue() {
        // b 在宿主表已被删除，但内核里 b 是刚写入的新值：必须保留，不能擦掉本地绑定
        LinkedHashMap<String, String> prev = map("a", "1", "b", "2");
        LinkedHashMap<String, String> cur = map("a", "1");
        LinkedHashMap<String, String> core = map("a", "1", "b", "local-new");
        HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(prev, cur, core::get);
        assertTrue(plan.toPut.isEmpty());
        assertTrue(plan.toRemove.isEmpty()); // b 在宿主表被删，但内核已是本地新值 → 不删也不覆盖
        assertFalse(plan.changed);
    }

    @Test
    public void testDeletedHostEntryRemovedWhenCoreMissingOrSameAsOld() {
        LinkedHashMap<String, String> prev = map("a", "1", "b", "2", "gone", "3");
        LinkedHashMap<String, String> cur = new LinkedHashMap<>();
        LinkedHashMap<String, String> core = map("a", "1", "b", "2");
        HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(prev, cur, core::get);
        assertEquals(Arrays.asList("a", "b", "gone"), plan.toRemove);
        assertTrue(plan.changed);
    }

    @Test
    public void testUnchangedSnapshotProducesNoOps() {
        LinkedHashMap<String, String> snap = map("a", "1", "b", "2");
        HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(snap, map("a", "1", "b", "2"), snap::get);
        assertFalse(plan.changed);
        assertTrue(plan.toPut.isEmpty());
        assertTrue(plan.toRemove.isEmpty());
    }
}