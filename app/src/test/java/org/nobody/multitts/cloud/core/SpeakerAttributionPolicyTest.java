package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

public class SpeakerAttributionPolicyTest {

    private static final Set<String> KNOWN = new HashSet<>(Arrays.asList("张三", "李四", "秦寿"));

    @Test
    public void hashesNormalizeWhitespaceAndRejectBareShortLines() {
        assertEquals(SpeakerAttributionPolicy.paragraphHash("第一句 测试"),
                SpeakerAttributionPolicy.paragraphHash("第一句测试"));
        assertEquals("", SpeakerAttributionPolicy.paragraphHash(" \n "));
        assertEquals("", SpeakerAttributionPolicy.contextParagraphHash("", "“嗯。”"));
        assertFalse(SpeakerAttributionPolicy.contextParagraphHash("前文", "“嗯。”").isEmpty());
        assertEquals("", SpeakerAttributionPolicy.plainFallbackHash("“嗯。”"));
        assertTrue(SpeakerAttributionPolicy.plainFallbackHash("这是一句足够长的独特台词").startsWith("plain:"));
    }

    @Test
    public void parsesStructuredLegacyLooseAndArrayResponses() {
        Map<Integer, SpeakerAttributionPolicy.Attribution> structured =
                SpeakerAttributionPolicy.parseAttributionObjects(
                        "{\"1\":{\"speaker\":\"张三\",\"addressee\":\"李四\",\"confidence\":\"HIGH\"}}",
                        KNOWN, false);
        assertEquals("张三", structured.get(1).speaker);
        assertEquals("李四", structured.get(1).addressee);
        assertEquals("high", structured.get(1).confidence);

        Map<Integer, String> legacy = SpeakerAttributionPolicy.parseAttributionJson(
                "{\"2\":\"秦寿\"}", KNOWN, false);
        assertEquals("秦寿", legacy.get(2));

        Map<Integer, SpeakerAttributionPolicy.Attribution> loose =
                SpeakerAttributionPolicy.parseAttributionObjects(
                        "{\"0\":{\"speaker\":\"张三\",\"addressee\":\"李四\"},{\"1\":{\"speaker\":\"秦寿说\"}}",
                        KNOWN, false);
        assertEquals("张三", loose.get(0).speaker);
        assertEquals("秦寿", loose.get(1).speaker);

        Map<Integer, SpeakerAttributionPolicy.Attribution> arr =
                SpeakerAttributionPolicy.parseAttributionObjects(
                        "[{\"speaker\":\"张三\",\"addressee\":\"李四\"},{\"speaker\":\"未知\"}]",
                        KNOWN, false);
        assertEquals(1, arr.size());
        assertEquals("张三", arr.get(0).speaker);
    }

    @Test
    public void filtersHallucinatedRolesAndDisallowsSelfAddress() {
        Map<Integer, SpeakerAttributionPolicy.Attribution> parsed =
                SpeakerAttributionPolicy.parseAttributionObjects(
                        "{\"1\":{\"speaker\":\"未知角色\",\"addressee\":\"李四\"},"
                                + "\"2\":{\"speaker\":\"张三\",\"addressee\":\"张三\"},"
                                + "\"3\":{\"speaker\":\"我\",\"addressee\":\"旁白\"}}",
                        KNOWN, false);
        assertFalse(parsed.containsKey(1));
        assertEquals("", parsed.get(2).addressee);
        assertFalse(parsed.containsKey(3));
        Map<Integer, SpeakerAttributionPolicy.Attribution> firstPerson =
                SpeakerAttributionPolicy.parseAttributionObjects(
                        "{\"1\":{\"speaker\":\"我\",\"addressee\":\"李四\"}}", KNOWN, true);
        assertEquals("我", firstPerson.get(1).speaker);
        assertEquals("李四", firstPerson.get(1).addressee);
    }

    @Test
    public void promptMentionsPerspectiveSpecificRules() {
        assertTrue(SpeakerAttributionPolicy.buildSystemPrompt(true).contains("第一人称"));
        assertTrue(SpeakerAttributionPolicy.buildSystemPrompt(false).contains("第三人称"));
        assertEquals("未知", SpeakerAttributionPolicy.formatShortError(null));
        assertTrue(SpeakerAttributionPolicy.formatShortError(new IllegalStateException("boom")).contains("boom"));
    }

    @Test
    public void voicePoolReplacementGuard() {
        assertTrue(RoleTemplatePolicy.shouldReplaceAllVoicePool(true, 0, 0));
        assertTrue(RoleTemplatePolicy.shouldReplaceAllVoicePool(true, 0, 5, true));
        assertFalse(RoleTemplatePolicy.shouldReplaceAllVoicePool(true, 0, 5, false));
        assertFalse(RoleTemplatePolicy.shouldReplaceAllVoicePool(false, 0, 0, true));
        assertFalse(RoleTemplatePolicy.shouldReplaceAllVoicePool(true, 1, 0, true));
    }
}
