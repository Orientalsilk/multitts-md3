package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

/** fix56：vcge 声学软评分接入自动分配（候选池 + 角色模板）的回归测试。 */
public class AcousticScoringTest {

    private static BackgroundRoleAnalyzer.PoolVoice pv(String id, String gender, String age, String tags) {
        BackgroundRoleAnalyzer.PoolVoice v = new BackgroundRoleAnalyzer.PoolVoice();
        v.id = id;
        v.name = id;
        v.group = "";
        v.gender = gender;
        v.ageGroup = age;
        v.tags = tags == null ? "" : tags;
        v.isOnline = false;
        v.isNarration = false;
        v.isProtagonist = false;
        return v;
    }

    /** 旧词典/旧 YAML（无声学字段）时，评分必须与 fix55 原逻辑完全一致。 */
    @Test
    public void neutralAcousticFieldsKeepOldBalanceBehavior() {
        BackgroundRoleAnalyzer.PoolVoice a = pv("a", "female", "女性青年", "");
        BackgroundRoleAnalyzer.PoolVoice b = pv("b", "female", "女性青年", "");
        Map<String, Integer> usage = new HashMap<>();
        usage.put("a", 1);
        usage.put("b", 0);
        BackgroundRoleAnalyzer.PoolVoice picked = BackgroundRoleAnalyzer.pickBalancedVoice(
                Arrays.asList(a, b), "female", "young", usage, 0, false, "");
        assertEquals("旧行为：优先使用次数少的", "b", picked.id);

        // 标签命中仍按 -2/命中 生效
        BackgroundRoleAnalyzer.PoolVoice plain = pv("plain", "female", "女性青年", "");
        BackgroundRoleAnalyzer.PoolVoice tagHit = pv("tagHit", "female", "女性青年", "温柔");
        assertEquals("tagHit", BackgroundRoleAnalyzer.pickBalancedVoice(
                Arrays.asList(plain, tagHit), "female", "young", new HashMap<String, Integer>(),
                0, false, "温柔").id);
    }

    @Test
    public void higherQualityAndConfidenceWinsAtEqualUsage() {
        BackgroundRoleAnalyzer.PoolVoice low = pv("low", "male", "男性青年", "");
        low.quality = 42f;
        low.confidence = 0.35f;
        low.hnr = 11f;
        low.shimmer = 10f;
        BackgroundRoleAnalyzer.PoolVoice high = pv("high", "male", "男性青年", "");
        high.quality = 86f;
        high.confidence = 0.90f;
        high.hnr = 18f;
        high.shimmer = 4.5f;
        BackgroundRoleAnalyzer.PoolVoice picked = BackgroundRoleAnalyzer.pickBalancedVoice(
                Arrays.asList(low, high), "male", "young", new HashMap<String, Integer>(),
                0, false, "");
        assertEquals("高质量高置信度应优先", "high", picked.id);
        // 低质量并非硬过滤：只有一个候选时仍可兜底
        assertEquals("low", BackgroundRoleAnalyzer.pickBalancedVoice(
                Arrays.asList(low), "male", "young", new HashMap<String, Integer>(),
                0, false, "").id);
    }

    @Test
    public void sceneMatchAndRatePreferSuitableVoice() {
        BackgroundRoleAnalyzer.PoolVoice news = pv("news", "female", "女性青年", "");
        news.quality = 80f;
        news.confidence = 0.85f;
        news.scenes = "新闻,知识讲解,旁白";
        news.rateCps = 7.8f;
        BackgroundRoleAnalyzer.PoolVoice anime = pv("anime", "female", "女性青年", "");
        anime.quality = 80f;
        anime.confidence = 0.85f;
        anime.scenes = "动画,儿童内容,活泼短句,短视频";
        anime.rateCps = 8.3f;

        assertEquals("活泼/少女角色应优先动画场景", "anime", BackgroundRoleAnalyzer.pickBalancedVoice(
                Arrays.asList(news, anime), "female", "teen", new HashMap<String, Integer>(),
                0, false, "活泼").id);
        assertEquals("沉稳/旁白角色应优先新闻场景", "news", BackgroundRoleAnalyzer.pickBalancedVoice(
                Arrays.asList(news, anime), "female", "young", new HashMap<String, Integer>(),
                0, false, "沉稳").id);
    }

    /** 关键缺口修复：词典里的 age 必须真正进入候选 PoolVoice（之前只认 manual）。 */
    @Test
    public void dictionaryMetaInjectsAgeGenderAndAcousticIntoPoolVoice() {
        Map<String, String> m = new HashMap<>();
        m.put("id", "unit_dict_voice");
        m.put("engine", "unit_dict");
        m.put("code", "voice");
        m.put("gender", "female");
        m.put("age", "middle");
        m.put("quality", "77.5");
        m.put("scenes", "[新闻, 旁白]");
        m.put("confidence", "0.80");
        m.put("rate_cps", "7.2");
        m.put("hnr", "17.0");
        m.put("jitter", "1.4");
        m.put("shimmer", "4.8");
        CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.buildEntry(m);
        assertNotNull(ce);
        BackgroundRoleAnalyzer.PoolVoice v = pv("unit_dict_voice", "unknown", "通用", "");
        BackgroundRoleAnalyzer.applyDictionaryEntry(v, ce);
        assertEquals("female", v.gender);
        assertEquals("女性中年", v.ageGroup);
        assertEquals(77.5f, v.quality, 0.01f);
        assertEquals(0.80f, v.confidence, 0.01f);
        assertEquals("新闻,旁白", v.scenes);
        assertEquals(7.2f, v.rateCps, 0.01f);
        assertEquals(17.0f, v.hnr, 0.01f);
    }

    @Test
    public void roleTemplatePicksHigherAcousticCandidate() {
        RoleTemplateHelper.SpeakerInfo low = new RoleTemplateHelper.SpeakerInfo();
        low.id = "tpl_low"; low.name = "低质"; low.gender = "female"; low.ageGroup = "女性青年";
        low.tags = ""; low.quality = 40f; low.confidence = 0.35f; low.scenes = "新闻";
        RoleTemplateHelper.SpeakerInfo high = new RoleTemplateHelper.SpeakerInfo();
        high.id = "tpl_high"; high.name = "高质"; high.gender = "female"; high.ageGroup = "女性青年";
        high.tags = ""; high.quality = 86f; high.confidence = 0.90f; high.scenes = "动画,儿童内容";
        List<RoleTemplateHelper.SpeakerInfo> list = new ArrayList<>(Arrays.asList(low, high));
        RoleTemplateHelper.SpeakerInfo picked = RoleTemplateHelper.pickSpeakerForCategory(
                list, "female", "young", null, "活泼");
        assertNotNull(picked);
        assertEquals("tpl_high", picked.id);
        // 无声学字段的旧对象仍按原分数正常选择
        RoleTemplateHelper.SpeakerInfo plain = new RoleTemplateHelper.SpeakerInfo();
        plain.id = "tpl_plain"; plain.name = "旧"; plain.gender = "male"; plain.ageGroup = "男性青年";
        RoleTemplateHelper.SpeakerInfo pickedPlain = RoleTemplateHelper.pickSpeakerForCategory(
                Arrays.asList(plain), "male", "young", null, "");
        assertNotNull(pickedPlain);
        assertEquals("tpl_plain", pickedPlain.id);
    }

    @Test
    public void dialectVoicePenalizedUnlessRequested() {
        BackgroundRoleAnalyzer.PoolVoice cn = pv("v_cn", "female", "女性青年", "清亮");
        cn.quality = 75f; cn.confidence = 0.80f; cn.locale = "zh-CN";
        BackgroundRoleAnalyzer.PoolVoice hk = pv("v_hk", "female", "女性青年", "清亮");
        hk.quality = 75f; hk.confidence = 0.80f; hk.locale = "zh-HK";
        double pCn = BackgroundRoleAnalyzer.acousticPenalty(cn, "清亮", "young", false);
        double pHk = BackgroundRoleAnalyzer.acousticPenalty(hk, "清亮", "young", false);
        assertTrue("普通角色应避让粤语音色", pHk > pCn);
        double pHkWant = BackgroundRoleAnalyzer.acousticPenalty(hk, "粤语", "young", false);
        assertEquals("明确要求粤语时不应惩罚", pCn, pHkWant, 0.01);
    }

    @Test
    public void f0CollisionPenalizesNearPitch() {
        BackgroundRoleAnalyzer.PoolVoice clash = pv("v_clash", "female", "女性青年", "活泼");
        clash.quality = 75f; clash.confidence = 0.80f; clash.f0Med = 225f;
        BackgroundRoleAnalyzer.PoolVoice spread = pv("v_spread", "female", "女性青年", "活泼");
        spread.quality = 75f; spread.confidence = 0.80f; spread.f0Med = 265f;
        List<Float> used = Arrays.asList(222f);
        double pClash = BackgroundRoleAnalyzer.acousticPenalty(clash, "活泼", "young", false, used);
        double pSpread = BackgroundRoleAnalyzer.acousticPenalty(spread, "活泼", "young", false, used);
        assertTrue("应避让与已用音色基频接近的候选", pClash > pSpread);
    }

    @Test
    public void expressivenessAdaptsCalmVsLively() {
        BackgroundRoleAnalyzer.PoolVoice calm = pv("v_calm", "male", "男性老年", "沉稳");
        calm.quality = 75f; calm.confidence = 0.80f; calm.expressiveness = 30f;
        BackgroundRoleAnalyzer.PoolVoice lively = pv("v_lively", "male", "男性老年", "沉稳");
        lively.quality = 75f; lively.confidence = 0.80f; lively.expressiveness = 70f;
        assertTrue("沉稳/老年角色应偏好低起伏",
                BackgroundRoleAnalyzer.acousticPenalty(calm, "沉稳", "elder", false)
                        < BackgroundRoleAnalyzer.acousticPenalty(lively, "沉稳", "elder", false));
        assertTrue("活泼角色应偏好高起伏",
                BackgroundRoleAnalyzer.acousticPenalty(lively, "活泼", "teen", false)
                        < BackgroundRoleAnalyzer.acousticPenalty(calm, "活泼", "teen", false));
    }

    @Test
    public void spreadsTenRolesAcrossFiveVoicesEvenly() {
        List<BackgroundRoleAnalyzer.PoolVoice> pool = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            BackgroundRoleAnalyzer.PoolVoice v = pv("m_young_" + i, "male", "男性青年", "沉稳");
            // 故意让 0 号音色质量远高于其余 4 条，验证仍按 minCnt 均匀打散而非全薅 0 号
            v.quality = (i == 0) ? 95f : 55f;
            v.confidence = (i == 0) ? 0.90f : 0.65f;
            pool.add(v);
        }
        java.util.Map<String, Integer> usage = new java.util.HashMap<>();
        for (int r = 0; r < 10; r++) {
            BackgroundRoleAnalyzer.PoolVoice p = BackgroundRoleAnalyzer.pickBalancedVoice(
                    pool, "male", "young", usage, 0, false, "沉稳");
            assertNotNull(p);
            usage.put(p.id, usage.getOrDefault(p.id, 0) + 1);
        }
        assertEquals(5, usage.size());
        for (int c : usage.values()) {
            assertEquals("10 角色分 5 音色应各占 2 次", 2, c);
        }
    }

    @Test
    public void offlineStrategyStaysOnOfflineEvenAfterReuse() {
        BackgroundRoleAnalyzer.PoolVoice off = pv("off_1", "male", "男性青年", "沉稳");
        off.isOnline = false; off.quality = 80f; off.confidence = 0.85f;
        BackgroundRoleAnalyzer.PoolVoice on = pv("on_1", "male", "男性青年", "沉稳");
        on.isOnline = true; on.quality = 80f; on.confidence = 0.85f;
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(off, on);
        java.util.Map<String, Integer> usage = new java.util.HashMap<>();
        BackgroundRoleAnalyzer.PoolVoice p1 = BackgroundRoleAnalyzer.pickBalancedVoice(
                pool, "male", "young", usage, 1, false, "沉稳");
        assertEquals("off_1", p1.id);
        usage.put(p1.id, 1);
        BackgroundRoleAnalyzer.PoolVoice p2 = BackgroundRoleAnalyzer.pickBalancedVoice(
                pool, "male", "young", usage, 1, false, "沉稳");
        assertEquals("离线优先模式下应继续保持离线音色", "off_1", p2.id);
    }
}
