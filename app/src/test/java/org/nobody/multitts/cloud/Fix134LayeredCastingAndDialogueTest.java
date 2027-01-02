package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.DialogueSceneMemory;
import static org.nobody.multitts.cloud.core.VoiceCastingPolicy.isCandidateCore;
import static org.nobody.multitts.cloud.core.VoiceCastingPolicy.isCandidateExtra;
import static org.nobody.multitts.cloud.core.VoiceCastingPolicy.sharingAllowed;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** fix134：场景对话记忆/受话人、AI 结构化归因、音色分级共享与核心保护。 */
public class Fix134LayeredCastingAndDialogueTest {

    @Test
    public void sceneMemoryResolvesDirectAndTargetedAddressee() {
        DialogueSceneMemory.clearAll();
        Set<String> roles = new HashSet<>(Arrays.asList("张三", "李四", "王五"));
        assertEquals("张三", DialogueSceneMemory.resolveAddressee("“张三，你来了。”", "李四", roles));
        assertEquals("李四", DialogueSceneMemory.resolveAddressee("“对李四说，此事不可。”", "张三", roles));
        assertEquals("王五", DialogueSceneMemory.resolveAddressee("“朝着王五喊了一声。”", "张三", roles));
        // 无显式称呼时：短回复回给上一句说话人；否则沿用上一句受话人
        assertEquals("李四", DialogueSceneMemory.resolveAddressee("“嗯。”", "张三", roles, "李四", "王五"));
        assertEquals("王五", DialogueSceneMemory.resolveAddressee("“嗯。”", "张三", roles, "张三", "王五"));
    }

    @Test
    public void sceneMemoryRecordsPinnedAddresseeAndFormatsPrompt() {
        DialogueSceneMemory.clearAll();
        DialogueSceneMemory.record("书A", "“张三，你来了。”", "李四", "张三", "v1");
        DialogueSceneMemory.Turn last = DialogueSceneMemory.lastTurn("书A");
        assertNotNull(last);
        assertEquals("李四", last.speaker);
        assertEquals("张三", last.addressee);
        String prompt = DialogueSceneMemory.formatForPrompt("书A", 12, 1000);
        assertTrue(prompt.contains("李四→张三"));
        assertEquals("", DialogueSceneMemory.formatForPrompt("书B", 12, 1000));
        DialogueSceneMemory.pinAddressee("书A", "“好。”", "王五");
        assertEquals("王五", DialogueSceneMemory.consumePinnedAddressee("书A", "“好。”"));
        assertEquals("", DialogueSceneMemory.consumePinnedAddressee("书A", "“好。”"));
        DialogueSceneMemory.clearAll();
    }

    @Test
    public void recentSegmentLabelShowsAddresseeOnlyWhenKnown() {
        DialogueContextTracker.RecentSegment plain = new DialogueContextTracker.RecentSegment(
                "“你来了。”", "", "张三", "v1", "书");
        assertTrue(plain.label().endsWith("张三"));
        DialogueContextTracker.RecentSegment withAddr = new DialogueContextTracker.RecentSegment(
                "“你来了。”", "", "张三", "v1", "书", "李四");
        assertTrue(withAddr.label().contains("（对 李四） → 张三"));
    }

    @Test
    public void noteSegmentStoresPinnedAddresseeInSceneMemory() {
        DialogueSceneMemory.clearAll();
        DialogueSceneMemory.pinAddressee("书A", "“好。”", "李四");
        DialogueContextTracker.noteSegment("“好。”", "", "张三", "v1", "书A");
        DialogueSceneMemory.Turn last = DialogueSceneMemory.lastTurn("书A");
        assertNotNull(last);
        assertEquals("张三", last.speaker);
        assertEquals("李四", last.addressee);
        List<DialogueContextTracker.RecentSegment> recent = DialogueContextTracker.getRecentSegments();
        assertFalse(recent.isEmpty());
        assertTrue(recent.get(0).label().contains("（对 李四） → 张三"));
        DialogueSceneMemory.clearAll();
    }

    @Test
    public void aiAttributionObjectSchemaParsesAndValidates() {
        Set<String> known = new HashSet<>(Arrays.asList("张三", "李四"));
        String out = "```json\n{\"0\":{\"speaker\":\"张三\",\"addressee\":\"李四\",\"confidence\":\"high\"},"
                + "\"1\":{\"speaker\":\"李四\",\"addressee\":\"旁白\",\"confidence\":\"medium\"},"
                + "\"2\":{\"speaker\":\"李四\",\"addressee\":\"李四\"},"
                + "\"3\":{\"speaker\":\"幻觉\",\"addressee\":\"张三\"},"
                + "\"4\":\"我\"}\n```";
        Map<Integer, SlidingWindowSpeakerCache.Attribution> parsed =
                SlidingWindowSpeakerCache.parseAttributionObjects(out, known, false);
        assertEquals(3, parsed.size());
        assertEquals("张三", parsed.get(0).speaker);
        assertEquals("李四", parsed.get(0).addressee);
        assertEquals("high", parsed.get(0).confidence);
        // 受话人不能是旁白/自己；第三人称拒绝“我”
        assertEquals("", parsed.get(1).addressee);
        assertTrue(parsed.containsKey(2));
        assertEquals("", parsed.get(2).addressee);
        assertFalse(parsed.containsKey(3));
        assertFalse(parsed.containsKey(4));

        // 兼容旧版字符串输出
        Map<Integer, String> legacy = SlidingWindowSpeakerCache.parseAttributionJson(
                "{\"1\":\"张三\",\"2\":\"我\",\"3\":\"不确定\"}", known);
        assertEquals("张三", legacy.get(1));
        assertEquals("不确定", legacy.get(3));
    }

    @Test
    public void overlapLinesWithAddresseeScopeBothRoles() {
        Set<String> known = new HashSet<>(Arrays.asList("张三", "李四", "王五"));
        Set<String> present = SlidingWindowSpeakerCache.scopePresentRoles(
                known, "李四说了一句。", Arrays.asList("张三→李四: “你来了。”", "王五: “嗯。”"));
        assertTrue(present.contains("张三"));
        assertTrue(present.contains("李四"));
        assertTrue(present.contains("王五"));
    }

    @Test
    public void voiceCastingPolicyClassifiesCoreAndExtra() {
        BookRoleScanner.RoleCandidate lead = candidate("男主", "male", "male_lead", 0);
        assertTrue(isCandidateCore(lead.roleTier, lead.attributed, lead.dialogueHits, lead.mentions));
        BookRoleScanner.RoleCandidate major = candidate("重要配角", "female", "major", 12);
        assertTrue(isCandidateCore(major.roleTier, major.attributed, major.dialogueHits, major.mentions));
        BookRoleScanner.RoleCandidate lowMajor = candidate("低戏份配角", "female", "major", 2);
        assertFalse(isCandidateCore(lowMajor.roleTier, lowMajor.attributed, lowMajor.dialogueHits, lowMajor.mentions));
        assertTrue(isCandidateExtra(lowMajor.roleTier, lowMajor.attributed, lowMajor.dialogueHits));
        BookRoleScanner.RoleCandidate minor = candidate("龙套", "male", "minor", 1);
        assertTrue(isCandidateExtra(minor.roleTier, minor.attributed, minor.dialogueHits));
        assertTrue(sharingAllowed(
                isCandidateCore(lowMajor.roleTier, lowMajor.attributed, lowMajor.dialogueHits, lowMajor.mentions),
                isCandidateCore(minor.roleTier, minor.attributed, minor.dialogueHits, minor.mentions)));
        assertFalse(sharingAllowed(
                isCandidateCore(lead.roleTier, lead.attributed, lead.dialogueHits, lead.mentions),
                isCandidateCore(minor.roleTier, minor.attributed, minor.dialogueHits, minor.mentions)));
    }

    @Test
    public void healthCheckerOnlyCountsCoreClashesAsFaults() {
        BookRoleScanner.RoleCandidate minorA = candidate("龙套甲", "male", "minor", 2);
        BookRoleScanner.RoleCandidate minorB = candidate("龙套乙", "male", "minor", 1);
        minorA.voiceId = "shared_v";
        minorB.voiceId = "shared_v";
        BookHealthChecker.Report shared = BookHealthChecker.check(null, Arrays.asList(minorA, minorB));
        assertEquals(0, shared.voiceClashes);
        assertEquals(1, shared.sharedVoices);
        assertTrue(shared.healthy());

        BookRoleScanner.RoleCandidate lead = candidate("男主", "male", "male_lead", 0);
        lead.voiceId = "shared_v";
        BookHealthChecker.Report clash = BookHealthChecker.check(null, Arrays.asList(lead, minorA));
        assertEquals(1, clash.voiceClashes);
        assertEquals(0, clash.sharedVoices);
        assertFalse(clash.healthy());
    }

    @Test
    public void extraRoleReusesNonCoreVoiceInsteadOfConsumingNewOne() {
        List<BackgroundRoleAnalyzer.PoolVoice> pool = new ArrayList<>();
        pool.add(poolVoice("lead", "男声-主角", "male", "青年", false));
        pool.add(poolVoice("minor1", "男声-甲", "male", "青年", false));
        pool.add(poolVoice("unused", "男声-乙", "male", "青年", false));
        Map<String, Integer> usage = new LinkedHashMap<>();
        usage.put("lead", 1);
        usage.put("minor1", 2);
        Set<String> used = new LinkedHashSet<>(usage.keySet());
        Set<String> protectedVoices = new LinkedHashSet<>(Arrays.asList("lead"));
        Set<String> reusable = new LinkedHashSet<>(Arrays.asList("minor1"));
        String picked = RoleCastingStore.pickVoiceIdFromPool(
                pool, 0, "male", "young", usage, used, false, "",
                true, protectedVoices, reusable);
        assertEquals("minor1", picked);
    }

    private static BookRoleScanner.RoleCandidate candidate(String name, String gender, String tier, int evidence) {
        BookRoleScanner.RoleCandidate rc = new BookRoleScanner.RoleCandidate();
        rc.name = name;
        rc.gender = gender;
        rc.ageGroup = "young";
        rc.roleTier = tier;
        rc.attributed = evidence;
        return rc;
    }

    private static BackgroundRoleAnalyzer.PoolVoice poolVoice(String id, String name, String gender,
                                                               String ageGroup, boolean online) {
        BackgroundRoleAnalyzer.PoolVoice pv = new BackgroundRoleAnalyzer.PoolVoice();
        pv.id = id;
        pv.name = name;
        pv.gender = gender;
        pv.ageGroup = ageGroup;
        pv.isOnline = online;
        pv.isNarration = false;
        pv.isProtagonist = false;
        return pv;
    }
}