package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * fix96/fix97：两处口径的回归锁。
 *  1. 场景窗口存「已解析实体」：共用音色的不同角色要算 2 个；单参调用要用已学到的角色名，而不是退回音色 ID；
 *     抽象标签（第一人称「我」/「交替对另一人」）本来就不是角色，继续落音色 ID，不得凭空多算一个人。
 *  2. 主角槽不再无视显式年龄：男主写了 middle 就要在主角槽里挑中年声。
 */
public class SceneEntityAndLeadAgeTest {

    private static BackgroundRoleAnalyzer.PoolVoice pv(String id, String name, String gender,
                                                       String ageGroup, boolean protagonist) {
        BackgroundRoleAnalyzer.PoolVoice v = new BackgroundRoleAnalyzer.PoolVoice();
        v.id = id;
        v.name = name;
        v.gender = gender;
        v.ageGroup = ageGroup;
        v.isProtagonist = protagonist;
        v.quality = 80f;
        v.confidence = 0.9f;
        return v;
    }

    // ---------- 场景实体计数 ----------

    @Test
    public void sharedVoiceWithTwoExplicitRolesCountsTwoEntities() {
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
        DialogueContextTracker.recordActiveSpeakerForTest("shared_voice", "秦寿");
        DialogueContextTracker.recordActiveSpeakerForTest("shared_voice", "魏玉");
        assertEquals(2, DialogueContextTracker.countRecentSceneSpeakers());
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }

    @Test
    public void singleArgRecordUsesLearnedRoleInsteadOfVoiceId() {
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
        // 该音色已经学过属于「贾蓉」：单参调用不得再以音色 ID 另算一个人
        DialogueContextTracker.rememberSceneRoleForVoice("贾蓉", "v_shared");
        DialogueContextTracker.recordActiveSpeakerForTest("v_shared");
        assertEquals(1, DialogueContextTracker.countRecentSceneSpeakers());
        // 同一角色再以显式角色名入窗，也不新增
        DialogueContextTracker.recordActiveSpeakerForTest("v_shared", "贾蓉");
        assertEquals(1, DialogueContextTracker.countRecentSceneSpeakers());
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }

    @Test
    public void abstractLabelsStayOnVoiceIdAndDoNotAddEntity() {
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
        DialogueContextTracker.recordActiveSpeakerForTest("v_self", SlidingWindowSpeakerCache.LABEL_SELF);
        DialogueContextTracker.recordActiveSpeakerForTest("v_self", "交替对另一人");
        assertEquals(1, DialogueContextTracker.countRecentSceneSpeakers());
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }

    @Test
    public void sceneWindowKeepsOnlyLatestTenEntities() {
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
        for (int i = 0; i < 14; i++) {
            DialogueContextTracker.recordActiveSpeakerForTest("v" + i, "角色" + i);
        }
        assertEquals(10, DialogueContextTracker.countRecentSceneSpeakers());
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }

    // ---------- 主角槽 + 显式年龄 ----------

    @Test
    public void leadWithExplicitMiddleAgeGetsMiddleProtagonistVoice() {
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(
                pv("male_young_lead", "男性主角·青", "male", "男性青年", true),
                pv("male_middle_lead", "男性主角·中", "male", "男性中年", true));
        BackgroundRoleAnalyzer.PoolVoice p = BackgroundRoleAnalyzer.pickBalancedVoice(
                pool, "male", "middle", new HashMap<>(), 0, true, "");
        assertNotNull(p);
        assertEquals("male_middle_lead", p.id);
    }

    @Test
    public void leadWithUnknownAgeStillUsesProtagonistSlot() {
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(
                pv("male_young_lead", "男性主角·青", "male", "男性青年", true),
                pv("male_middle_lead", "男性主角·中", "male", "男性中年", true),
                pv("male_young_bg", "配角·青", "male", "男性青年", false));
        BackgroundRoleAnalyzer.PoolVoice p = BackgroundRoleAnalyzer.pickBalancedVoice(
                pool, "male", "", new HashMap<>(), 0, true, "");
        assertNotNull(p);
        // 未知年龄不受年龄过滤，但必须留在主角槽内
        assertEquals(true, p.isProtagonist);
    }

    @Test
    public void leadWithExplicitElderFallsBackToAdjacentAgeInsideSlot() {
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(
                pv("male_young_lead", "男性主角·青", "male", "男性青年", true),
                pv("male_middle_lead", "男性主角·中", "male", "男性中年", true));
        BackgroundRoleAnalyzer.PoolVoice p = BackgroundRoleAnalyzer.pickBalancedVoice(
                pool, "male", "elder", new HashMap<>(), 0, true, "");
        assertNotNull(p);
        // 槽内没有老年声，只能放宽到相邻的中年，不能给青年
        assertEquals("male_middle_lead", p.id);
    }

    @Test
    public void leadAdjacentFallbackUsesAgeGroupAndSkipsUnknown() {
        BackgroundRoleAnalyzer.PoolVoice young = pv("v_y", "阿青", "male", "男性青年", true);
        young.group = "男性主角";
        BackgroundRoleAnalyzer.PoolVoice middle = pv("v_m", "阿明", "male", "男性中年", true);
        middle.group = "男性主角";
        BackgroundRoleAnalyzer.PoolVoice unknown = pv("v_u", "主角甲", "male", "男性主角", true);
        unknown.group = "男性主角";
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(young, unknown, middle);
        BackgroundRoleAnalyzer.PoolVoice p = BackgroundRoleAnalyzer.pickBalancedVoice(
                pool, "male", "elder", new HashMap<>(), 0, true, "");
        assertNotNull(p);
        // 槽内无老年时应依据 ageGroup 选中相邻的中年声，跳过青年和未知年龄条目
        assertEquals("v_m", p.id);
    }

    @Test
    public void leadWithUnknownAgeSkipsElderProtagonistVoice() {
        BackgroundRoleAnalyzer.PoolVoice young = pv("lead_y", "主角A", "male", "男性青年", true);
        BackgroundRoleAnalyzer.PoolVoice elder = pv("lead_e", "主角B", "male", "男性老年", true);
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(elder, young);
        BackgroundRoleAnalyzer.PoolVoice p = BackgroundRoleAnalyzer.pickBalancedVoice(
                pool, "male", "", new HashMap<>(), 0, true, "");
        assertNotNull(p);
        assertEquals("lead_y", p.id);
    }

    @Test
    public void duplicateVoiceInNormalAndProtagonistGroupUpgradesToProtagonist() {
        BackgroundRoleAnalyzer.PoolVoice existing = pv("ms_xiaoxiao", "MS · 女主晓晓", "female", "女性少年", false);
        existing.group = "女性少年";
        BackgroundRoleAnalyzer.mergeProtagonistSlot(existing, "女性主角", "MS · 女主晓晓");
        assertEquals(true, existing.isProtagonist);
        assertEquals("女性主角", existing.group);
    }
}
