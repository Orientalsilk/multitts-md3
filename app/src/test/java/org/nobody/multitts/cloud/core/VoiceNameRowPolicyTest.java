package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class VoiceNameRowPolicyTest {

    @Test
    public void parsesRowsAndKeys() {
        VoiceNameRowPolicy.Row row = VoiceNameRowPolicy.parse("魔音工坊|molaotie|魔老铁|||");
        assertEquals(new VoiceNameRowPolicy.Row("魔音工坊", "魔老铁", "", "", ""), row);
        assertEquals(new VoiceNameRowPolicy.Row("x", "n", "male", "young", "t"),
                VoiceNameRowPolicy.parse("x|code|n|male|young|t|extra"));
        assertNull(VoiceNameRowPolicy.parse("x|code"));
        assertNull(VoiceNameRowPolicy.parse(null));

        String[] key = VoiceNameRowPolicy.keyOf("平台|code|name|");
        assertEquals("平台", key[0]);
        assertEquals("code", key[1]);
    }

    @Test
    public void mergesFillMissingFieldsAndDetectConflicts() {
        VoiceNameRowPolicy.Row a = new VoiceNameRowPolicy.Row("", "", "", "", "");
        VoiceNameRowPolicy.Row b = new VoiceNameRowPolicy.Row("p", "n", "female", "elder", "tag");
        assertEquals(b, VoiceNameRowPolicy.merge(a, b));
        assertEquals(b, VoiceNameRowPolicy.merge(null, b));
        assertEquals(b, VoiceNameRowPolicy.merge(b, null));

        VoiceNameRowPolicy.Row c = new VoiceNameRowPolicy.Row("p2", "", "female", "", "t2");
        assertEquals(new VoiceNameRowPolicy.Row("p", "n", "female", "elder", "tag"),
                VoiceNameRowPolicy.merge(b, c));
        assertNull(VoiceNameRowPolicy.merge(b,
                new VoiceNameRowPolicy.Row("p", "other", "", "", "")));
        assertNull(VoiceNameRowPolicy.merge(b,
                new VoiceNameRowPolicy.Row("p", "", "male", "", "")));
        assertNull(VoiceNameRowPolicy.merge(b,
                new VoiceNameRowPolicy.Row("p", "", "", "young", "")));
    }
}
