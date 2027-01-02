package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class NlpMentionWindowPolicyTest {

    @Test
    public void splitsShortSegmentsAndSlidesLongOnesByFifteenWithThirtyCharWindows() {
        assertEquals(Collections.emptyList(), NlpMentionWindowPolicy.splitForNer("  "));
        String longRun = "一".repeat(70);
        List<String> chunks = NlpMentionWindowPolicy.splitForNer("甲，乙乙。" + longRun);
        assertEquals(5, chunks.size());
        assertEquals("乙乙", chunks.get(0)); // 单字段“甲”被跳过
        assertEquals(30, chunks.get(1).length());
        assertEquals(30, chunks.get(2).length());
        assertEquals(30, chunks.get(3).length());
        assertEquals(25, chunks.get(4).length());
        assertEquals(longRun.substring(30, 60), chunks.get(3));
    }

    @Test
    public void splitsExactlyThirtyCharsAndCoversShortTailWithOverlap() {
        String s30 = "a".repeat(30);
        assertEquals(Collections.singletonList(s30), NlpMentionWindowPolicy.splitForNer(s30));
        // 31 chars -> [0,30) + [15,31); no trailing 1-char window
        List<String> c31 = NlpMentionWindowPolicy.splitForNer("b".repeat(31));
        assertEquals(2, c31.size());
        assertEquals(30, c31.get(0).length());
        assertEquals(16, c31.get(1).length());
        assertEquals(2, NlpMentionWindowPolicy.splitForNer("b".repeat(32)).size());
    }

    @Test
    public void sanitizesDeduplicatesFiltersLanguageTagsAndCapsAt32() {
        assertTrue(NlpMentionWindowPolicy.isLanguageTag("lang:zh"));
        assertTrue(NlpMentionWindowPolicy.isLanguageTag(" LANG:en "));
        assertFalse(NlpMentionWindowPolicy.isLanguageTag("language"));
        assertFalse(NlpMentionWindowPolicy.isLanguageTag(null));

        List<String> out = new ArrayList<>();
        NlpMentionWindowPolicy.appendSanitized(out, Arrays.asList(
                null, 3, " ", "李", " 李素 ", "李素", "lang:en", "李世民"));
        assertEquals(Arrays.asList("李素", "李世民"), out);
        NlpMentionWindowPolicy.appendSanitized(out, null);
        assertEquals(2, out.size());

        List<String> existing = new ArrayList<>(Collections.singletonList("已有角色"));
        List<Object> many = new ArrayList<>();
        for (int i = 0; i < 50; i++) many.add("角色" + i);
        NlpMentionWindowPolicy.appendSanitized(existing, many);
        assertEquals(32, existing.size());
        assertEquals("角色30", existing.get(31));
    }
}
