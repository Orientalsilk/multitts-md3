package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class BookHealthPolicyTest {

    private static BookHealthPolicy.RoleFacts fact(String name, String gender, String age,
                                                    String voice, boolean regexOk, boolean core,
                                                    String... aliases) {
        return new BookHealthPolicy.RoleFacts(name, gender, age, voice,
                aliases == null ? null : Arrays.asList(aliases), regexOk, core);
    }

    @Test
    public void emptyReportSummarizesAndHealthy() {
        BookHealthPolicy.Report r = new BookHealthPolicy.Report();
        assertEquals("本书还没有角色表", r.summary());
        assertTrue(r.healthy());
        BookHealthPolicy.evaluate(r, Collections.emptyList());
        assertEquals(0, r.roles);
    }

    @Test
    public void detectsCoreClashSharedVoicesAliasesAndMissingFields() {
        List<BookHealthPolicy.RoleFacts> roles = Arrays.asList(
                fact("李素", "男", "青年", "v1", true, true, "素哥"),
                fact("李世民", "男", "老年", "v1", true, true),
                fact("路人甲", "", "", "v2", true, false, "素哥"),
                fact("反派", "男", "中年", "v2", false, false));
        BookHealthPolicy.Report r = new BookHealthPolicy.Report();
        BookHealthPolicy.evaluate(r, roles);

        assertEquals(4, r.roles);
        assertEquals(1, r.voiceClashes);
        assertEquals(1, r.sharedVoices);
        assertEquals(1, r.aliasConflicts);
        assertEquals(1, r.badNames);
        assertEquals(1, r.missingGender);
        assertEquals(1, r.missingAge);
        assertFalse(r.healthy());
        assertTrue(r.summary().contains("核心撞音 1 处"));
        assertTrue(r.summary().contains("龙套共享 1 组（正常）"));
        assertTrue(r.details.stream().anyMatch(s -> s.contains("李素、李世民")));
    }

    @Test
    public void healthySummaryWhenEverythingPresent() {
        BookHealthPolicy.Report r = new BookHealthPolicy.Report();
        BookHealthPolicy.evaluate(r, Collections.singletonList(
                fact("李素", "男", "青年", "v1", true, true)));
        assertTrue(r.healthy());
        assertEquals("角色 1 位；未发现问题", r.summary());
    }

    @Test
    public void countsCrossBookRoleNames() {
        List<String> keys = Arrays.asList(
                "《别的书》+李素",
                "《别的书》李世民",
                "《本书》+李素",
                "not a book key");
        assertEquals(2, BookHealthPolicy.countCrossBook(
                "《本书》", Arrays.asList("李素", "李世民", "路人甲"), keys));
        assertEquals(0, BookHealthPolicy.countCrossBook(
                "《本书》", Collections.emptyList(), keys));
    }

    @Test
    public void shortVoiceTruncatesLongIds() {
        assertEquals("short", BookHealthPolicy.shortVoice("short"));
        assertEquals("123456789012…", BookHealthPolicy.shortVoice("123456789012345"));
        assertEquals("", BookHealthPolicy.shortVoice(null));
    }
}
