package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** fix137：自称「姓+某」线索、AI 归因宽松白名单与重复窗口鲁棒性。 */
public class Fix137SelfSurnameAndAiFallbackTest {

    @Before
    public void setUp() {
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList(
                "秦寿", "李世民", "春荷", "李丽质", "魏征", "贺明", "黑牛"));
    }

    @After
    public void tearDown() {
        DialogueContextTracker.setRoleLibraryForTest(null);
    }

    @Test
    public void selfSurnameResolvesOnlyWhenUnique() {
        // 秦/魏在本书唯一 → 古风自称直接锁定说话人
        assertEquals("秦寿", DialogueContextTracker.inferSelfSurnameRole("“魏兄太高举秦某了，秦某乃山野之人。”"));
        assertEquals("魏征", DialogueContextTracker.inferSelfSurnameRole("“秦兄，这2000石粟米，魏某如何拿得出来？”"));
        // 同姓多角色不能硬猜
        assertEquals("", DialogueContextTracker.inferSelfSurnameRole("“李某今日便去。”"));
        assertEquals("", DialogueContextTracker.inferSelfSurnameRole("“茄子？”"));
    }

    @Test
    public void modelSpeakerSuffixIsNormalizedButOutsidersStillRejected() {
        Set<String> known = new HashSet<>(Arrays.asList("秦寿", "李世民"));
        String raw = "{\"0\":{\"speaker\":\"秦寿说\",\"addressee\":\"李世民\",\"confidence\":\"high\"},"
                + "\"1\":{\"speaker\":\"心惊胆颤\",\"addressee\":\"不确定\",\"confidence\":\"high\"}}";
        Map<Integer, SlidingWindowSpeakerCache.Attribution> parsed =
                SlidingWindowSpeakerCache.parseAttributionObjects(raw, known, false);
        assertEquals(1, parsed.size());
        assertEquals("秦寿", parsed.get(0).speaker);
        assertEquals("李世民", parsed.get(0).addressee);
        assertFalse(parsed.containsKey(1));
    }

    @Test
    public void malformedArrayAndIndexedStillCoexist() {
        Set<String> known = new HashSet<>(Arrays.asList("秦寿", "李世民"));
        String raw = "{\"0\":{\"speaker\":\"秦寿\",\"addressee\":\"不确定\",\"confidence\":\"high\"},"
                + "{\"1\":{\"speaker\":\"李世民\",\"addressee\":\"秦寿\",\"confidence\":\"medium\"}}";
        Map<Integer, SlidingWindowSpeakerCache.Attribution> parsed =
                SlidingWindowSpeakerCache.parseAttributionObjects(raw, known, false);
        assertEquals(2, parsed.size());
        assertTrue(parsed.containsKey(0));
        assertTrue(parsed.containsKey(1));
    }
}