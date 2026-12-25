package org.nobody.multitts.cloud;

import org.junit.Test;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.assertEquals;

public class HostPoolRecoveryFix163Test {
    @Test
    public void planRestoresOnlyRowsMissingFromMemory() {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"男性老年", "A", "v1", "1"});
        rows.add(new String[]{"男性中年", "B", "v2", "1"});
        rows.add(new String[]{"男性中年", "C", "v3", "0"});
        Map<String, Boolean> mem = new HashMap<>();
        mem.put("男性老年\u0000v1", Boolean.TRUE);
        List<String[]> missing = HostPoolRecovery.planMissing(rows, mem);
        assertEquals(2, missing.size());
        assertEquals("v2", missing.get(0)[2]);
        assertEquals("v3", missing.get(1)[2]);
    }
}
