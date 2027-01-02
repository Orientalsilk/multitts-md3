package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;

import org.junit.Test;

public class HostRoleSyncPolicyTest {

    private static LinkedHashMap<String, String> map(String... kv) {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    @Test
    public void firstSyncCopiesWholeSnapshot() {
        LinkedHashMap<String, String> cur = map("a", "1", "b", "2");
        HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(null, cur, null);
        assertEquals(cur, plan.toPut);
        assertTrue(plan.toRemove.isEmpty());
        assertTrue(plan.changed);
        assertFalse(HostRoleSyncPolicy.plan(null, null, null).changed);
    }

    @Test
    public void diffAddsUpdatesAndRemovesObsoleteCoreEntries() {
        LinkedHashMap<String, String> prev = map("a", "1", "b", "2", "c", "3");
        LinkedHashMap<String, String> cur = map("a", "1", "b", "9", "d", "4");
        LinkedHashMap<String, String> core = map("a", "1", "b", "2", "c", "3");
        HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(prev, cur, core::get);
        assertEquals(map("b", "9", "d", "4"), plan.toPut);
        assertEquals(Collections.singletonList("c"), plan.toRemove);
        assertTrue(plan.changed);
    }

    @Test
    public void protectsLocallyChangedCoreValueFromHostDeletion() {
        LinkedHashMap<String, String> prev = map("a", "1", "b", "2");
        LinkedHashMap<String, String> cur = map("a", "1");
        LinkedHashMap<String, String> core = map("a", "1", "b", "local-new");
        HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(prev, cur, core::get);
        assertTrue(plan.toPut.isEmpty());
        assertTrue(plan.toRemove.isEmpty());
        assertFalse(plan.changed);
    }

    @Test
    public void handlesCoreMissingAndNoopSnapshots() {
        LinkedHashMap<String, String> prev = map("a", "1", "b", "2");
        HostRoleSyncPolicy.Plan plan = HostRoleSyncPolicy.plan(prev, new LinkedHashMap<>(), null);
        assertEquals(Arrays.asList("a", "b"), plan.toRemove);
        assertTrue(plan.changed);

        HostRoleSyncPolicy.Plan noop = HostRoleSyncPolicy.plan(prev, map("a", "1", "b", "2"), prev::get);
        assertFalse(noop.changed);
        assertTrue(noop.toPut.isEmpty());
        assertTrue(noop.toRemove.isEmpty());
    }
}
