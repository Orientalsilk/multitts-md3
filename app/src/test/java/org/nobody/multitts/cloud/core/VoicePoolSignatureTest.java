package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class VoicePoolSignatureTest {

    private static VoicePoolStore.Entry entry(String group, String id, String name, boolean enabled) {
        VoicePoolStore.Entry e = new VoicePoolStore.Entry();
        e.group = group;
        e.id = id;
        e.name = name;
        e.enabled = enabled;
        return e;
    }

    @Test
    public void ignoresOrderAndNullEntries() {
        VoicePoolStore.Entry a = entry("男性主角", "voice_a", "甲", true);
        VoicePoolStore.Entry b = entry("女性主角", "voice_b", "乙", false);
        String first = VoicePoolSignature.of(Arrays.asList(a, b));
        String reversed = VoicePoolSignature.of(Arrays.asList(b, null, a));
        assertEquals(first, reversed);
    }

    @Test
    public void changesWhenFieldsChange() {
        String base = VoicePoolSignature.of(Collections.singletonList(
                entry("男性主角", "voice_a", "甲", true)));
        assertNotEquals(base, VoicePoolSignature.of(Collections.singletonList(
                entry("男性主角", "voice_a", "甲", false))));
        assertNotEquals(base, VoicePoolSignature.of(Collections.singletonList(
                entry("女性主角", "voice_a", "甲", true))));
        assertNotEquals(base, VoicePoolSignature.of(Collections.singletonList(
                entry("男性主角", "voice_a", "乙", true))));
    }

    @Test
    public void handlesNullAndEmptyInputs() {
        assertEquals("", VoicePoolSignature.of(null));
        assertEquals("", VoicePoolSignature.of(Collections.<VoicePoolStore.Entry>emptyList()));
        ArrayList<VoicePoolStore.Entry> onlyNull = new ArrayList<>();
        onlyNull.add(null);
        assertEquals("", VoicePoolSignature.of(onlyNull));
        assertEquals(
                VoicePoolSignature.of(Collections.singletonList(entry(null, "id", null, true))),
                VoicePoolSignature.of(Collections.singletonList(entry("", "id", "", true))));
    }
}
