package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * fix91：验证声音池自身分组（如「女性主角」「男性主角」）真正参与选声，
 * 且主角槽音色不会因分组名不含「青年」而被年龄关键字筛掉。
 */
public class PoolGroupMatchingTest {

    @Test
    public void matchesPoolGroupExactTrimmed() {
        assertTrue(BookRoleScanner.matchesPoolGroup("女性主角", "女性主角"));
        assertTrue(BookRoleScanner.matchesPoolGroup(" 女性主角 ", "女性主角"));
        assertFalse(BookRoleScanner.matchesPoolGroup("女性青年", "女性主角"));
        assertFalse(BookRoleScanner.matchesPoolGroup("男性主角", "女性主角"));
        assertFalse(BookRoleScanner.matchesPoolGroup("", "女性主角"));
    }

    @Test
    public void pickBalancedVoiceKeepsProtagonistGroupOverGenericYoung() {
        BackgroundRoleAnalyzer.PoolVoice lead = new BackgroundRoleAnalyzer.PoolVoice();
        lead.id = "ms_xiaoxiao";
        lead.name = "女主晓晓";
        lead.group = "女性主角";
        lead.gender = "female";
        lead.isProtagonist = true;

        BackgroundRoleAnalyzer.PoolVoice young = new BackgroundRoleAnalyzer.PoolVoice();
        young.id = "volc_muxi";
        young.name = "女青年-木曦";
        young.group = "女性青年";
        young.gender = "female";
        young.isProtagonist = false;

        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(young, lead);
        BackgroundRoleAnalyzer.PoolVoice picked = BackgroundRoleAnalyzer.pickBalancedVoice(
                pool, "female", "young", new HashMap<>(), 0, true, "");
        assertNotNull(picked);
        assertEquals("ms_xiaoxiao", picked.id);
    }

    @Test
    public void inferAgeFromGroupMapsBucketsWithoutExactAge() {
        assertEquals("teen", BookRoleScanner.inferAgeFromGroup("女性少年"));
        assertEquals("elder", BookRoleScanner.inferAgeFromGroup("男性老年"));
        assertEquals("middle", BookRoleScanner.inferAgeFromGroup("女性中年"));
        assertEquals("child", BookRoleScanner.inferAgeFromGroup("女童"));
        assertEquals("young", BookRoleScanner.inferAgeFromGroup("女性主角"));
        assertEquals("", BookRoleScanner.inferAgeFromGroup("未知"));
    }

    @Test
    public void matchesPoolGroupSupportsNormalizedAliases() {
        assertTrue(BookRoleScanner.matchesPoolGroup("女主", "女性主角"));
        assertTrue(BookRoleScanner.matchesPoolGroup("男主", "男性主角"));
        assertFalse(BookRoleScanner.matchesPoolGroup("女主", "男性主角"));
    }

    @Test
    public void inferAgeFromGroupRejectsAmbiguousSubstringsAndSupportsAliases() {
        assertEquals("", BookRoleScanner.inferAgeFromGroup("少妇"));
        assertEquals("", BookRoleScanner.inferAgeFromGroup("少爷"));
        assertEquals("", BookRoleScanner.inferAgeFromGroup("中老年"));
        assertEquals("young", BookRoleScanner.inferAgeFromGroup("男主"));
        assertEquals("young", BookRoleScanner.inferAgeFromGroup("女主"));
    }
}
