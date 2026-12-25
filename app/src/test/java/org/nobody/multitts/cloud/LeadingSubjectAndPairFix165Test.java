package org.nobody.multitts.cloud;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LeadingSubjectAndPairFix165Test {
    @Test
    public void leadingSubjectBeatsTailMention() {
        String prev = "秦寿摸着下巴询问仇万福他们几个，他们身手确实不错，潘安现在正缺人手，要是他们…";
        String r = DialogueContextTracker.leadingSubjectWithSpeechVerb(prev, Arrays.asList("秦寿", "潘安", "仇万福"));
        assertEquals("秦寿", r);
    }

    @Test
    public void leadingSubjectRequiresSpeechVerb() {
        String prev = "秦寿看着远处的城墙，潘安现在正缺人手。";
        assertEquals("", DialogueContextTracker.leadingSubjectWithSpeechVerb(prev, Arrays.asList("秦寿", "潘安")));
    }

    @Test
    public void incompletePairIsNotTrustedForAlternation() {
        assertFalse(DialogueContextTracker.isCompleteAlternationPair("潘安", ""));
        assertFalse(DialogueContextTracker.isCompleteAlternationPair("潘安", "-"));
        assertTrue(DialogueContextTracker.isCompleteAlternationPair("潘安", "秦寿"));
    }
}
