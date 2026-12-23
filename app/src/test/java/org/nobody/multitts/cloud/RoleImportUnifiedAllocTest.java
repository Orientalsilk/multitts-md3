package org.nobody.multitts.cloud;

import org.junit.Test;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 外部人物表导入统一走 BackgroundRoleAnalyzer.pickBalancedVoice() 的回归测试：
 *  1. 未知年龄（""）不再被 normalizeAgeBucket 静默兜底成 young，能在全成人池打散；
 *  2. 传入 usageCount 后遵循 minCnt 分桶，避免重复复用同一音色；
 *  3. 主配角标记 + F0 撞车避让链路打通。
 */
public class RoleImportUnifiedAllocTest {

    private static BackgroundRoleAnalyzer.PoolVoice pv(String id, String gender, String ageGroup, float quality) {
        BackgroundRoleAnalyzer.PoolVoice v = new BackgroundRoleAnalyzer.PoolVoice();
        v.id = id;
        v.name = id;
        v.gender = gender;
        v.ageGroup = ageGroup;
        v.quality = quality;
        v.confidence = 0.9f;
        return v;
    }

    /**
     * fix85：未知年龄只在非老年候选里打散。
     * 外部人物表普遍不写年龄（本书 144 个角色只有 1 条写了岁数），纯按次数硬轮转会把这些角色
     * （含 20 多岁的少妇、主要角色）分到老年声上；老年声只在人物表显式点名「老/翁/姥/奶/婆」时才用。
     */
    @Test
    public void unknownAgeAvoidsElderVoicesWhileOthersExist() {
        BackgroundRoleAnalyzer.PoolVoice vYoung = pv("m_young", "male", "男性青年", 80f);
        BackgroundRoleAnalyzer.PoolVoice vMid = pv("m_mid", "male", "男性中年", 75f);
        BackgroundRoleAnalyzer.PoolVoice vElder = pv("m_elder", "male", "男性老年", 70f);
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(vYoung, vMid, vElder);
        Map<String, Integer> usage = new HashMap<>();

        for (int i = 0; i < 10; i++) {
            BackgroundRoleAnalyzer.PoolVoice p = BackgroundRoleAnalyzer.pickBalancedVoice(pool, "male", "", usage, 0, false, "");
            assertNotNull(p);
            usage.put(p.id, usage.getOrDefault(p.id, 0) + 1);
        }
        assertEquals(0, (int) usage.getOrDefault("m_elder", 0));
        assertTrue("青年/中年都要用到：" + usage, usage.containsKey("m_young") && usage.containsKey("m_mid"));
    }

    /** fix85：池里只剩老年声时仍要兜底，不能返回 null 让角色分不到音色。 */
    @Test
    public void unknownAgeFallsBackToElderWhenItIsTheOnlyVoice() {
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(pv("m_elder", "male", "男性老年", 70f));
        BackgroundRoleAnalyzer.PoolVoice p = BackgroundRoleAnalyzer.pickBalancedVoice(pool, "male", "", new HashMap<>(), 0, false, "");
        assertNotNull(p);
        assertEquals("m_elder", p.id);
    }

    /** fix85：显式老年角色仍精确命中老年音色。 */
    @Test
    public void explicitElderStillHitsElderVoice() {
        BackgroundRoleAnalyzer.PoolVoice vYoung = pv("m_young", "male", "男性青年", 80f);
        BackgroundRoleAnalyzer.PoolVoice vMid = pv("m_mid", "male", "男性中年", 75f);
        BackgroundRoleAnalyzer.PoolVoice vElder = pv("m_elder", "male", "男性老年", 70f);
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(vYoung, vMid, vElder);
        assertEquals("m_elder", BackgroundRoleAnalyzer.pickBalancedVoice(pool, "male", "elder", new HashMap<>(), 0, false, "").id);
        assertEquals("m_mid", BackgroundRoleAnalyzer.pickBalancedVoice(pool, "male", "middle", new HashMap<>(), 0, false, "").id);
        assertEquals("m_young", BackgroundRoleAnalyzer.pickBalancedVoice(pool, "male", "young", new HashMap<>(), 0, false, "").id);
    }

    @Test
    public void leadGetsYoungVoiceAndDoesNotReuseOldVoice() {
        RoleTemplateHelper.SpeakerInfo spYoung = new RoleTemplateHelper.SpeakerInfo();
        spYoung.id = "sp_young";
        spYoung.name = "青年男";
        spYoung.gender = "male";
        spYoung.ageGroup = "男性青年";
        spYoung.quality = 82f;
        spYoung.confidence = 0.9f;

        RoleTemplateHelper.SpeakerInfo spElder = new RoleTemplateHelper.SpeakerInfo();
        spElder.id = "sp_elder";
        spElder.name = "老年男";
        spElder.gender = "male";
        spElder.ageGroup = "男性老年";
        spElder.quality = 90f;
        spElder.confidence = 0.95f;

        List<RoleTemplateHelper.SpeakerInfo> speakers = Arrays.asList(spYoung, spElder);
        Map<String, RoleTemplateHelper.SpeakerInfo> byId = new HashMap<>();
        byId.put(spYoung.id, spYoung);
        byId.put(spElder.id, spElder);
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(
                BookRoleScanner.toPoolVoice(spYoung),
                BookRoleScanner.toPoolVoice(spElder));

        BookRoleScanner.RoleCandidate lead = new BookRoleScanner.RoleCandidate();
        lead.name = "男主";
        lead.gender = "male";
        lead.roleTier = "male_lead";
        lead.ageGroup = "young";

        RoleTemplateHelper.SpeakerInfo picked = BookRoleScanner.pickSpeakerForRoleUnified(
                speakers, byId, pool, lead, new HashMap<>());
        assertNotNull(picked);
        assertEquals("sp_young", picked.id);
    }

    @Test
    public void leadPrefersVoicePoolProtagonistSlot() {
        RoleTemplateHelper.SpeakerInfo spLead = new RoleTemplateHelper.SpeakerInfo();
        spLead.id = "sp_lead_slot";
        spLead.name = "男主槽青年";
        spLead.gender = "male";
        spLead.ageGroup = "男性青年";
        spLead.quality = 75f;
        spLead.confidence = 0.9f;

        RoleTemplateHelper.SpeakerInfo spNormal = new RoleTemplateHelper.SpeakerInfo();
        spNormal.id = "sp_normal_slot";
        spNormal.name = "普通青年";
        spNormal.gender = "male";
        spNormal.ageGroup = "男性青年";
        spNormal.quality = 95f;
        spNormal.confidence = 0.95f;

        BackgroundRoleAnalyzer.PoolVoice pvLead = pv("sp_lead_slot", "male", "男性青年", 75f);
        pvLead.isProtagonist = true;
        BackgroundRoleAnalyzer.PoolVoice pvNormal = pv("sp_normal_slot", "male", "男性青年", 95f);
        pvNormal.isProtagonist = false;

        List<RoleTemplateHelper.SpeakerInfo> speakers = Arrays.asList(spLead, spNormal);
        Map<String, RoleTemplateHelper.SpeakerInfo> byId = new HashMap<>();
        byId.put(spLead.id, spLead);
        byId.put(spNormal.id, spNormal);
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(pvLead, pvNormal);

        BookRoleScanner.RoleCandidate lead = new BookRoleScanner.RoleCandidate();
        lead.name = "男主";
        lead.gender = "male";
        lead.roleTier = "male_lead";
        lead.ageGroup = "young";

        RoleTemplateHelper.SpeakerInfo picked = BookRoleScanner.pickSpeakerForRoleUnified(
                speakers, byId, pool, lead, new HashMap<>(), 0);
        assertNotNull(picked);
        assertEquals("sp_lead_slot", picked.id);
    }

    @Test
    public void strategyHardPriorityIsRespected() {
        RoleTemplateHelper.SpeakerInfo spOffline = new RoleTemplateHelper.SpeakerInfo();
        spOffline.id = "sp_offline";
        spOffline.name = "离线青年";
        spOffline.gender = "male";
        spOffline.ageGroup = "男性青年";
        spOffline.isOnline = false;
        spOffline.quality = 70f;

        RoleTemplateHelper.SpeakerInfo spOnline = new RoleTemplateHelper.SpeakerInfo();
        spOnline.id = "sp_online";
        spOnline.name = "在线青年";
        spOnline.gender = "male";
        spOnline.ageGroup = "男性青年";
        spOnline.isOnline = true;
        spOnline.quality = 95f;

        BackgroundRoleAnalyzer.PoolVoice pvOffline = pv("sp_offline", "male", "男性青年", 70f);
        pvOffline.isOnline = false;
        BackgroundRoleAnalyzer.PoolVoice pvOnline = pv("sp_online", "male", "男性青年", 95f);
        pvOnline.isOnline = true;

        List<RoleTemplateHelper.SpeakerInfo> speakers = Arrays.asList(spOffline, spOnline);
        Map<String, RoleTemplateHelper.SpeakerInfo> byId = new HashMap<>();
        byId.put(spOffline.id, spOffline);
        byId.put(spOnline.id, spOnline);
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(pvOffline, pvOnline);

        BookRoleScanner.RoleCandidate rc = new BookRoleScanner.RoleCandidate();
        rc.name = "男配";
        rc.gender = "male";
        rc.roleTier = "minor";
        rc.ageGroup = "young";

        RoleTemplateHelper.SpeakerInfo pOff = BookRoleScanner.pickSpeakerForRoleUnified(
                speakers, byId, pool, rc, new HashMap<>(), 1);
        assertNotNull(pOff);
        assertEquals("sp_offline", pOff.id);

        RoleTemplateHelper.SpeakerInfo pOn = BookRoleScanner.pickSpeakerForRoleUnified(
                speakers, byId, pool, rc, new HashMap<>(), 2);
        assertNotNull(pOn);
        assertEquals("sp_online", pOn.id);
    }
}
