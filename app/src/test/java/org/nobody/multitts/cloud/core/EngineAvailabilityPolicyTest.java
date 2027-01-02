package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

public class EngineAvailabilityPolicyTest {

    @Test
    public void matchesOwnCatalogByCodeOrLabel() {
        Set<String> codes = new HashSet<>(Collections.singletonList("cloud_mimo"));
        Set<String> names = new HashSet<>(Collections.singletonList("小米 MiMo"));
        assertTrue(EngineAvailabilityPolicy.matchesOwnCatalog("cloud_mimo", null, codes, names));
        assertTrue(EngineAvailabilityPolicy.matchesOwnCatalog(null, "小米 MiMo", codes, names));
        assertFalse(EngineAvailabilityPolicy.matchesOwnCatalog("xiaomi", "小米语音", codes, names));
        assertFalse(EngineAvailabilityPolicy.matchesOwnCatalog(null, null, codes, names));
    }

    @Test
    public void fallbackKeepsOnlyWhenHostStateIsNotKnownEmpty() {
        assertTrue(EngineAvailabilityPolicy.keepWhenOwnMiss("volc_translate", false));
        assertFalse(EngineAvailabilityPolicy.keepWhenOwnMiss("volc_translate", true));
        assertFalse(EngineAvailabilityPolicy.keepWhenOwnMiss(null, false));
        assertFalse(EngineAvailabilityPolicy.keepWhenOwnMiss("   ", false));
    }

    @Test
    public void authoritativeNameOverridesOnlyWhenDifferent() {
        Map<String, String> auth = new HashMap<>();
        auth.put("mstrans", "微软翻译");
        assertEquals("微软翻译", EngineAvailabilityPolicy.authoritativeOverride(
                "mstrans", "微软语音", auth));
        assertNull(EngineAvailabilityPolicy.authoritativeOverride(
                "mstrans", "微软翻译", auth));
        assertNull(EngineAvailabilityPolicy.authoritativeOverride("unknown", "x", auth));
        assertNull(EngineAvailabilityPolicy.authoritativeOverride("mstrans", "微软语音", null));
    }

    @Test
    public void matchesHostCatalogByCodeOrName() {
        Set<String> codes = new HashSet<>(Collections.singletonList("ms"));
        Set<String> names = new HashSet<>(Collections.singletonList("微软离线"));
        assertTrue(EngineAvailabilityPolicy.matchesHostCatalog("ms", null, codes, names));
        assertTrue(EngineAvailabilityPolicy.matchesHostCatalog(null, "微软离线", codes, names));
        assertFalse(EngineAvailabilityPolicy.matchesHostCatalog("xiaomi", "小米语音", codes, names));
        assertFalse(EngineAvailabilityPolicy.matchesHostCatalog(null, null, codes, names));
    }
}
