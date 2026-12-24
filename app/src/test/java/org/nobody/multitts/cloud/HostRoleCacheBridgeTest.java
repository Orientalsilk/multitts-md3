package org.nobody.multitts.cloud;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * fix152：HostRoleCacheBridge 纯校验/回填逻辑锁，确保从 HostBridge 拆出后语义不变。
 */
public class HostRoleCacheBridgeTest {

    @Test
    public void verifyBackfillValuesRequiresExactMatch() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("秦寿", "v_qin");
        expected.put("许姓村民", "v_tang");

        Map<String, String> ok = new HashMap<>(expected);
        assertTrue(HostRoleCacheBridge.verifyBackfillValues(expected, ok));

        Map<String, String> stale = new HashMap<>(expected);
        stale.put("秦寿", "v_other");
        assertFalse(HostRoleCacheBridge.verifyBackfillValues(expected, stale));

        stale.remove("许姓村民");
        assertFalse(HostRoleCacheBridge.verifyBackfillValues(expected, stale));
        assertFalse(HostRoleCacheBridge.verifyBackfillValues(null, ok));
    }

    @Test
    public void backfillMapOverwritesStaleAndSkipsEmptyEntries() {
        Map<String, String> db = new LinkedHashMap<>();
        db.put("秦寿", "v_qin");
        db.put("许姓村民", "v_tang");
        db.put("", "skip");
        db.put("空音色", "");

        Map<String, String> mem = new HashMap<>();
        mem.put("秦寿", "v_old");

        assertTrue(HostRoleCacheBridge.backfillMap(db, mem));
        assertEquals("v_qin", mem.get("秦寿"));
        assertEquals("v_tang", mem.get("许姓村民"));
        assertFalse(mem.containsKey("空音色"));
    }
}