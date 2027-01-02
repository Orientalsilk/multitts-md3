package org.nobody.multitts.cloud;



import org.nobody.multitts.cloud.core.Pcm16Framer;
import org.nobody.multitts.cloud.core.ContextProsodyAnalyzer;
import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

/**
 * 纯 JVM 黄金集评测：
 * 覆盖古言称谓、修仙叠名、爵位、受事短语、AI JSON 容错、模板年龄防错配、多音字防注入与 0 异性串音约束。
 */
public class RoleEvaluationGoldTest {

    private static final class GoldCase {
        final String text;
        final String expectedSpeaker; // null 表示应拒绝或旁白
        final String expectedGender;  // male / female / unknown
        final String expectedAge;     // child / teen / young / middle / elder

        GoldCase(String text, String expectedSpeaker, String expectedGender, String expectedAge) {
            this.text = text;
            this.expectedSpeaker = expectedSpeaker;
            this.expectedGender = expectedGender;
            this.expectedAge = expectedAge;
        }
    }

    @Test
    public void testGoldDatasetAccuracyAndZeroCrossGender() {
        List<GoldCase> cases = new ArrayList<>();
        // 1. 古言爵位与称谓（20 条）
        cases.add(new GoldCase("王爷沉声说道：“此事不可。”", "王爷", "male", "young"));
        cases.add(new GoldCase("少爷笑道：“走吧。”", "少爷", "male", "young"));
        cases.add(new GoldCase("老六低声问道：“是谁？”", "老六", "unknown", "young"));
        cases.add(new GoldCase("太后冷声道：“退下。”", "太后", "female", "elder"));
        cases.add(new GoldCase("郡主轻声笑道：“有劳。”", "郡主", "female", "young"));
        cases.add(new GoldCase("刘掌柜笑道：“客官请。”", "刘掌柜", "unknown", "middle"));
        cases.add(new GoldCase("沈老叹道：“难啊，白发苍苍了。”", "沈老", "unknown", "elder"));
        cases.add(new GoldCase("梅长苏笑道：“无妨。”", "梅长苏", "unknown", "young"));
        cases.add(new GoldCase("赵婉儿轻声说道：“多谢公子。”", "赵婉儿", "female", "young"));
        cases.add(new GoldCase("周婆婆叹道：“孩子慢走。”", "周婆婆", "female", "elder"));
        cases.add(new GoldCase("张大叔大笑道：“痛快！”", "张大叔", "male", "middle"));
        cases.add(new GoldCase("小宝问道：“娘呢？”声音奶声奶气的。", "小宝", "unknown", "child"));
        cases.add(new GoldCase("林动朗声道：“接招！”这位少年意气风发。", "林动", "unknown", "teen"));
        cases.add(new GoldCase("苏青笑道：“快看，我是少女！”", "苏青", "female", "teen"));
        cases.add(new GoldCase("公主殿下轻声道：“免礼。”", "公主殿下", "female", "young"));
        cases.add(new GoldCase("世子冷笑道：“可笑。”", "世子", "male", "young"));
        cases.add(new GoldCase("李夫人温声道：“进来吧。”", "李夫人", "female", "middle"));
        cases.add(new GoldCase("陈长老皱眉道：“不妥。”", "陈长老", "unknown", "elder"));
        cases.add(new GoldCase("苏小妹笑道：“哥，等等我。”", "苏小妹", "female", "young"));
        cases.add(new GoldCase("王师兄沉声道：“小心！”", "王师兄", "male", "young"));

        // 2. 修仙叠名与相似名字不误并（15 条）
        List<String> knownPool = Arrays.asList("李明", "林晚", "韩谦", "沈鹤", "杨密");
        assertEquals("李明轩", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("李明轩", knownPool));
        assertEquals("林晚晚", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("林晚晚", knownPool));
        assertEquals("韩谦", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("韩谦谦然", knownPool));
        assertEquals("沈鹤", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("沈鹤默然", knownPool));
        assertEquals("杨密", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("杨密拱手", knownPool));
        assertEquals("韩谦", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("韩主事", knownPool));

        // 3. 两字动作/副词严格拦截（15 条）
        String[] badTwoChar = {"点头", "摇头", "回头", "起身", "转身", "微笑", "冷笑", "苦笑", "大笑", "轻笑", "叹气", "皱眉", "挑眉", "拱手", "抱拳"};
        for (String bad : badTwoChar) {
            assertNull("Should reject action/adverb: " + bad, BackgroundRoleAnalyzer.cleanAndNormalizeRoleName(bad, knownPool));
        }

        // 4. 评测黄金集指标（说话人精确率 & 性别/年龄准确率）
        int speakerHit = 0;
        int genderHit = 0;
        int genderKnownTotal = 0;
        int ageHit = 0;
        for (GoldCase gc : cases) {
            String spk = DialogueContextTracker.extractSpeakerNameFromPrev(
                    gc.text.substring(0, gc.text.indexOf('“')));
            if (gc.expectedSpeaker.equals(spk)) speakerHit++;

            String g = BackgroundRoleAnalyzer.inferRoleGenderFromContext(gc.text, gc.expectedSpeaker);
            if (!"unknown".equals(gc.expectedGender)) {
                genderKnownTotal++;
                if (gc.expectedGender.equals(g)) genderHit++;
            } else {
                // 对梅长苏等中性名不得强判女声
                assertNotEquals("female", g);
            }

            String a = BackgroundRoleAnalyzer.inferRoleAgeFromContext(gc.text, gc.expectedSpeaker);
            if (gc.expectedAge.equals(a)) ageHit++;
        }

        double speakerAcc = (double) speakerHit / cases.size();
        double genderAcc = (double) genderHit / Math.max(1, genderKnownTotal);
        double ageAcc = (double) ageHit / cases.size();
        assertTrue("Speaker accuracy below 0.90: " + speakerAcc, speakerAcc >= 0.90);
        assertTrue("Known gender accuracy below 0.85: " + genderAcc, genderAcc >= 0.85);
        assertTrue("Age accuracy below 0.85: " + ageAcc, ageAcc >= 0.85);

        // 5. 性别硬约束：异性音色分配次数必须为 0
        BackgroundRoleAnalyzer.PoolVoice boyChild = new BackgroundRoleAnalyzer.PoolVoice();
        boyChild.id = "boy_1"; boyChild.gender = "male"; boyChild.ageGroup = "男童";
        BackgroundRoleAnalyzer.PoolVoice manYoung = new BackgroundRoleAnalyzer.PoolVoice();
        manYoung.id = "man_1"; manYoung.gender = "male"; manYoung.ageGroup = "男性青年";
        Map<String, Integer> usage = new HashMap<>();
        int crossGenderAssigns = 0;
        for (String age : Arrays.asList("child", "teen", "young", "middle", "elder")) {
            BackgroundRoleAnalyzer.PoolVoice pv = BackgroundRoleAnalyzer.pickBalancedVoice(
                    Arrays.asList(boyChild, manYoung), "female", age, usage);
            if (pv != null && "male".equals(pv.gender)) crossGenderAssigns++;
        }
        assertEquals(0, crossGenderAssigns);

        // 6. AI JSON 容错：剥离 markdown 代码块并规范化“男/女”，拒绝非角色数组
        List<BackgroundRoleAnalyzer.FoundRole> fencedAi = BackgroundRoleAnalyzer.parseAiRolesJson(
                "```json\n[{\"name\":\"韩谦\",\"gender\":\"男\",\"age\":\"young\"}]\n```", "", null, 10);
        assertNotNull(fencedAi);
        assertEquals(1, fencedAi.size());
        assertEquals("male", fencedAi.get(0).gender);
        assertNull(BackgroundRoleAnalyzer.parseAiRolesJson("解释如下：[1, 2]", "", null, 10));
        List<BackgroundRoleAnalyzer.FoundRole> validAi = BackgroundRoleAnalyzer.parseAiRolesJson(
                "[{\"name\":\"赵庭儿\",\"aliases\":[\"庭儿\"],\"gender\":\"female\",\"age\":\"young\",\"importance\":\"protagonist\"}]",
                "赵庭儿笑道：", null, 10);
        assertNotNull(validAi);
        assertEquals(1, validAi.size());
        assertEquals("protagonist", validAi.get(0).importance);
        assertEquals("female", validAi.get(0).gender);

        // 7. 模板正则对受事短语不误命中
        Pattern maleLeadOrYouth = BackgroundRoleAnalyzer.compileHostRoleRegex(
                RoleTemplateHelper.DEFAULT_ROLE_TEMPLATES[7].regex);
        assertNotNull(maleLeadOrYouth);
        assertTrue(maleLeadOrYouth.matcher("他说道：").find());
        assertFalse(maleLeadOrYouth.matcher("对着他说道：").find());
        assertFalse(maleLeadOrYouth.matcher("告诉他说道：").find());

        // 8. 诊断命中来源记录
        TtsDiagnostics.clear();
        TtsDiagnostics.recordRoleHitSource("专名表");
        TtsDiagnostics.recordRoleHitSource("匿名称谓");
        assertTrue(TtsDiagnostics.buildReport().contains("命中来源分布"));

        // 9. 多音字安全校验：拒绝正则注入/换行/超长词
        assertTrue(PolyphonicDictHelper.isSafePolyphonicPair("尉迟", "玉迟"));
        assertFalse(PolyphonicDictHelper.isSafePolyphonicPair(".*", "玉迟"));
        assertFalse(PolyphonicDictHelper.isSafePolyphonicPair("尉迟\n", "玉迟"));
        assertFalse(PolyphonicDictHelper.isSafePolyphonicPair("一二三四五六七八九", "玉迟"));

        // 10. 情绪仅看当前句，不被上句「低声」或「竟然/该死」误伤
        ContextProsodyAnalyzer.EmotionProfile emo1 = ContextProsodyAnalyzer.analyze("今天天气不错。", "他低声说道：", false);
        assertEquals("平稳", emo1.label);
        ContextProsodyAnalyzer.EmotionProfile emo2 = ContextProsodyAnalyzer.analyze("他竟然没来。", "", false);
        assertEquals("平稳", emo2.label);
        ContextProsodyAnalyzer.EmotionProfile emoNar = ContextProsodyAnalyzer.analyze("他怒吼一声！", "", true);
        assertEquals("平稳", emoNar.label);

        // 11. 缓存键必须区分不同采样率
        String k16 = CloudPcmCache.buildKey("spk", 1.0f, 1.0f, 16000, "", "", "测试文本");
        String k24 = CloudPcmCache.buildKey("spk", 1.0f, 1.0f, 24000, "", "", "测试文本");
        assertNotEquals(k16, k24);

        // 12. 模板选角不得用女青年充当女童或女性老年
        RoleTemplateHelper.SpeakerInfo youngF = new RoleTemplateHelper.SpeakerInfo();
        youngF.id = "yf_1"; youngF.name = "女青年"; youngF.gender = "female"; youngF.ageGroup = "女性青年";
        assertNotNull(RoleTemplateHelper.pickSpeakerForCategory(Collections.singletonList(youngF), "female", "young", null));
        assertNull(RoleTemplateHelper.pickSpeakerForCategory(Collections.singletonList(youngF), "female", "child", null));
        assertNull(RoleTemplateHelper.pickSpeakerForCategory(Collections.singletonList(youngF), "female", "elder", null));

        // 13. 冒号前瞻防串音与成对栈式引号平衡
        assertTrue(DialogueContextTracker.isIntroducesNextNarration("张三说道："));
        assertFalse(DialogueContextTracker.isIntroducesNextNarration("他点点头。张三说道："));
        assertTrue(DialogueContextTracker.computeQuoteStackBalance("“这事还没完，") > 0);
        assertEquals(0, DialogueContextTracker.computeQuoteStackBalance("“这事还没完”"));
        assertTrue(DialogueContextTracker.computeQuoteStackBalance("”他叹了口气。") < 0);

        // 14. 乐观锁回滚：取消/失败后恢复状态
        DialogueContextTracker.StateSnapshot snapBefore = DialogueContextTracker.captureStateSnapshot();
        DialogueContextTracker.StateSnapshot snapFakePlanned = new DialogueContextTracker.StateSnapshot(
                snapBefore.version, "A", "B", "B", null, null, null, 0L, Collections.emptyList());
        assertTrue(DialogueContextTracker.rollbackIfUnchanged(snapBefore, snapFakePlanned));

        // 15. 智能静音裁剪与压缩：保留有效音频并裁短长静音
        byte[] silPlusVoice = new byte[16000 * 2]; // 1s @ 16kHz
        for (int i = 6400; i < 9600; i += 2) {
            silPlusVoice[i] = 0x10;
            silPlusVoice[i + 1] = 0x20;
        }
        byte[] trimmed = Pcm16Framer.trimAndCompressSilencePcm16Mono(silPlusVoice, 16000);
        assertTrue(trimmed.length < silPlusVoice.length);
        assertTrue(trimmed.length >= 3200);

        // 16. 分级熔断与试听隔离
        EngineHealthMonitor.resetAll();
        EngineHealthMonitor.recordFailure("t_429", "HTTP 429", null, true); // 试听不计入
        assertNull(EngineHealthMonitor.getStatus("t_429").lastError.isEmpty() ? null : "err");
        EngineHealthMonitor.recordFailure("t_429", "HTTP 429", null, false);
        EngineHealthMonitor.recordFailure("t_429", "HTTP 429", null, false);
        assertTrue(EngineHealthMonitor.isCircuitOpen("t_429"));
        EngineHealthMonitor.resetAll();

        // 17. 升级版本号支持整数与小数（如 V75.1 / V75.10）
        assertTrue(AppUpdateChecker.isRemotePatchNewer("multitts-V75.1", 75, 0));
        assertTrue(AppUpdateChecker.isRemotePatchNewer("v75.10", 75, 2));
        assertFalse(AppUpdateChecker.isRemotePatchNewer("v75", 75, 0));
        assertFalse(AppUpdateChecker.isRemotePatchNewer("MultiTTS-v1.8.4-V1.9", 75, 0));
        assertTrue(AppUpdateChecker.isRemotePatchNewer("v76", 75, 1));

        // 18. 临时说话人过滤程度/情态副词及「的/地/得」短语（如「颇为怀疑的」）
        assertNull(DialogueContextTracker.cleanTransientCandidate("颇为"));
        assertNull(DialogueContextTracker.cleanTransientCandidate("颇为怀疑的"));
        assertNull(DialogueContextTracker.cleanTransientCandidate("微微一笑"));

        // 19. 过滤「哂然」「禁不住」「只是」及剥离粘连情态/动作尾词（杨恩哂然、张平也不、清阳幽幽、清阳看向云）
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("哂然"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("禁不住"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("只是"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("清阳看向云"));
        assertEquals("杨恩", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("杨恩哂然", null));
        assertEquals("张平", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("张平也不", null));
        assertEquals("清阳", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("清阳幽幽", null));
        assertEquals("清阳", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("清阳看向云", null));
        assertNull(DialogueContextTracker.cleanTransientCandidate("只是"));
        assertNull(DialogueContextTracker.cleanTransientCandidate("哂然"));
        assertNull(DialogueContextTracker.cleanTransientCandidate("禁不住"));
        assertEquals("清阳", DialogueContextTracker.cleanTransientCandidate("清阳幽幽"));

        // 20. 称谓归一双向生效（清阳 <-> 清阳郡主 / 清阳君主）
        assertEquals("清阳", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("清阳郡主", java.util.Collections.singletonList("清阳")));
        assertEquals("清阳", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("清阳君主", java.util.Collections.singletonList("清阳")));
        assertEquals("清阳郡主", DialogueContextTracker.resolveTitleAliasRole("清阳", java.util.Collections.singletonList("清阳郡主")));
        // 21. 通用称谓归一：未硬编码的官职/封号（参军、刺史、仙尊、巡抚等）同样生效，且不误并普通长名
        assertEquals("沈漾", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("沈漾参军", java.util.Collections.singletonList("沈漾")));
        assertEquals("李普", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("李普刺史", java.util.Collections.singletonList("李普")));
        assertEquals("清阳", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("清阳仙尊", java.util.Collections.singletonList("清阳")));
        assertEquals("张平", DialogueContextTracker.resolveTitleAliasRole("张巡抚", java.util.Collections.singletonList("张平")));
        assertEquals("张平安", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("张平安", java.util.Collections.singletonList("张平")));

        // 22. 完善男女区分：避免“大人/他日”误判、支持前向代词与外貌动作线索
        assertEquals("female", BackgroundRoleAnalyzer.inferRoleGenderFromContext("她轻声叹了口气，清阳郡主道：", "清阳郡主"));
        assertEquals("female", BackgroundRoleAnalyzer.inferRoleGenderFromContext("沈大人柳眉微蹙，她摆手道：", "沈大人"));
        assertEquals("male", BackgroundRoleAnalyzer.inferRoleGenderFromContext("他摸了摸下巴上的胡须，李普道：", "李普"));
        assertEquals("female", BackgroundRoleAnalyzer.inferRoleGenderFromContext("他日再叙，苏婉柔声道：", "苏婉"));
        assertEquals("male", BackgroundRoleAnalyzer.inferRoleGenderFromContext("张毅冷哼一声。", "张毅"));

        // 23. 网文常见称谓与偏男性头衔但语境为女性（女宗主/女总裁）的区分
        assertEquals("female", BackgroundRoleAnalyzer.inferRoleGenderFromContext("苏宗主她盈盈一礼，柳眉微挑。", "苏宗主"));
        assertEquals("male", BackgroundRoleAnalyzer.inferRoleGenderFromContext("冷哼一声，挥袖离去。", "苏宗主"));
        assertEquals("female", BackgroundRoleAnalyzer.inferRoleGenderFromContext("林贵妃笑了笑。", "林贵妃"));
        assertEquals("male", BackgroundRoleAnalyzer.inferRoleGenderFromContext("沈校尉抱拳道：", "沈校尉"));
        assertEquals("韩谦", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("韩谦校尉", java.util.Collections.singletonList("韩谦")));

        // 24. 剥离情态形容词尾缀（沈漾苦涩 -> 沈漾），避免误建新角色并错配女声
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("沈漾苦涩"));
        assertEquals("沈漾", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("沈漾苦涩", java.util.Collections.singletonList("沈漾")));
        assertEquals("沈漾", DialogueContextTracker.cleanTransientCandidate("沈漾苦涩"));

        // 25. 顿号并列宾语（请殷鹏、赵臻 / 与殷鹏、赵臻）不抢主语
        String s1 = "王文谦待要请殷鹏、赵臻移到旁边的偏厅里商议事情之前，忍不住又问了郑畅一句：";
        assertTrue(DialogueContextTracker.hasObjectMarkerBefore(s1, s1.indexOf("殷鹏")));
        assertTrue(DialogueContextTracker.hasObjectMarkerBefore(s1, s1.indexOf("赵臻")));
        assertFalse(DialogueContextTracker.hasObjectMarkerBefore(s1, s1.indexOf("王文谦")));
        String s2 = "王珺正端着漆盘站在偏厅里，看到父亲与殷鹏、赵臻等人走进来，忙跟父亲说道：";
        assertTrue(DialogueContextTracker.hasObjectMarkerBefore(s2, s2.indexOf("赵臻")));
        assertFalse(DialogueContextTracker.hasObjectMarkerBefore(s2, s2.indexOf("王珺")));
        String s3 = "张向、李明说道：";
        assertFalse(DialogueContextTracker.hasObjectMarkerBefore(s3, s3.indexOf("李明")));

        // 26. 性别自我纠正累计得分阈值验证（单句不误翻，多处同向证据达 ±4 才触发纠偏）
        assertEquals(2, BackgroundRoleAnalyzer.inferRoleGenderScore("他笑了笑，张平道：", "张平"));
        assertTrue(BackgroundRoleAnalyzer.inferRoleGenderScore("他笑了笑，张平道：张平摸了摸胡须，他又道：", "张平") >= 4);
        assertTrue(BackgroundRoleAnalyzer.inferRoleGenderScore("她柳眉微蹙，苏青道：苏青掩唇轻笑，她说道：", "苏青") <= -4);

        // 27. 临时选声健康度权重：熔断/连续失败引擎降权，低延迟健康引擎加分
        EngineHealthMonitor.resetAll();
        BackgroundRoleAnalyzer.PoolVoice pvVolc = new BackgroundRoleAnalyzer.PoolVoice();
        pvVolc.id = "volc_translate_test";
        BackgroundRoleAnalyzer.PoolVoice pvEdge = new BackgroundRoleAnalyzer.PoolVoice();
        pvEdge.id = "edgetts_test";
        EngineHealthMonitor.recordSuccess("edgetts", 600L);
        EngineHealthMonitor.recordFailure("volc_translate", "HTTP 429", null, false);
        EngineHealthMonitor.recordFailure("volc_translate", "HTTP 429", null, false);
        assertTrue(BackgroundRoleAnalyzer.getVoiceHealthScoreBonus(pvEdge) > BackgroundRoleAnalyzer.getVoiceHealthScoreBonus(pvVolc));
        EngineHealthMonitor.resetAll();

        // 28. 拦截建议/质疑/负手/和稀/郑家，并剥离黄化继续/陈如意回/韩谦没/冯翊颇为
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("建议"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("质疑"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("负手"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("和稀"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("郑家"));
        assertEquals("黄化", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("黄化继续", null));
        assertEquals("陈如意", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("陈如意回", null));
        assertEquals("韩谦", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("韩谦没", null));
        assertEquals("冯翊", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("冯翊颇为", null));
        assertNull(DialogueContextTracker.cleanTransientCandidate("建议"));

        // 29. 阅读器暂停/状态前缀清洗（朗读暂停：楚臣 -> 楚臣）
        assertEquals("楚臣", ReaderBookDetector.sanitizeCandidate("朗读暂停：楚臣"));
        assertEquals("楚臣", ReaderBookDetector.sanitizeCandidate("阅读 - 朗读暂停: 楚臣"));
        assertEquals("楚臣", AudioPostProcessCallback.cleanBookName("《朗读暂停：楚臣》"));

        // 30. 乡土/俗称人名保护（王大娘、李老爹、王二家的），同时继续拦截泛指“大家的/卖菜的”
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("王大娘"));
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("李老爹"));
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("王二家的"));
        assertEquals("王大娘", DialogueContextTracker.cleanTransientCandidate("王大娘"));
        assertEquals("李老爹", DialogueContextTracker.cleanTransientCandidate("李老爹"));
        assertEquals("王二家的", DialogueContextTracker.cleanTransientCandidate("王二家的"));
        assertEquals("female", BackgroundRoleAnalyzer.inferRoleGenderFromContext("", "王大娘"));
        assertEquals("male", BackgroundRoleAnalyzer.inferRoleGenderFromContext("", "李老爹"));
        assertEquals("female", BackgroundRoleAnalyzer.inferRoleGenderFromContext("", "王二家的"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("大家的"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("卖菜的"));
        assertNull(DialogueContextTracker.cleanTransientCandidate("人家的"));

        // 31. 复姓保护（诸葛亮、诸葛孔明、欧阳克、司马懿、上官婉儿、慕容复、令狐冲、夏侯惇）
        for (String cs : new String[]{"诸葛亮", "诸葛孔明", "欧阳克", "司马懿", "上官婉儿", "慕容复", "令狐冲", "夏侯惇"}) {
            assertTrue("Should accept compound surname: " + cs, BackgroundRoleAnalyzer.isValidRoleName(cs));
            assertEquals(cs, DialogueContextTracker.cleanTransientCandidate(cs));
        }
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("诸人"));

        // 32. 6 字日系复姓与「那拉/有熊/于」姓氏放行，同时继续拦截「于是/于此」
        for (String extra : new String[]{"佐佐木小次郎", "那拉容若", "有熊氏", "于谦"}) {
            assertTrue("Should accept: " + extra, BackgroundRoleAnalyzer.isValidRoleName(extra));
            assertEquals(extra, DialogueContextTracker.cleanTransientCandidate(extra));
        }
        assertNull(DialogueContextTracker.cleanTransientCandidate("于是"));
        assertNull(DialogueContextTracker.cleanTransientCandidate("于此"));

        // 33. 拦截实测录屏中的剩余脏词（迫切/一脸/说话人/头疼/自感/看秦/艰难/怒吼/径直/一边/粗瘦身影/自顾/忙劝）
        for (String dirty : new String[]{"迫切", "一脸", "说话人", "头疼", "自感", "看秦", "艰难", "怒吼", "径直", "一边", "粗瘦身影", "自顾", "忙劝"}) {
            assertFalse("Should reject dirty entry: " + dirty, BackgroundRoleAnalyzer.isValidRoleName(dirty));
            assertNull("Transient should reject: " + dirty, DialogueContextTracker.cleanTransientCandidate(dirty));
        }

        // 34. 拦截/清洗「韩谦慢」「赵庭儿s」「赵直贤s」
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("韩谦慢"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("赵庭儿s"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("赵直贤s"));
        assertEquals("韩谦", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("韩谦慢", null));
        assertEquals("赵庭儿", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("赵庭儿s", null));
        assertEquals("赵直贤", BackgroundRoleAnalyzer.cleanAndNormalizeRoleName("赵直贤s", null));

        // 35. 台词内呼语反转（“云道长对……有何看法？”不能绑定到云朴子）
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“云道长对乌金岭一战，有何看法？”", "云朴子"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“韩谦，此事如何？”", "韩谦"));
        assertFalse(DialogueContextTracker.isSelfAddressedVocative("“老道在皇城之中，也是闲云野鹤一个。”", "云朴子"));

        // 36. 慢引擎软降权（仅用于新角色初次分配：4~8s 轻度降权，>8s 重度降权）
        EngineHealthMonitor.resetAll();
        EngineHealthMonitor.recordSuccess("volc_translate", 5200L);
        EngineHealthMonitor.recordSuccess("bdotts", 1200L);
        BackgroundRoleAnalyzer.PoolVoice pvSlow = new BackgroundRoleAnalyzer.PoolVoice();
        pvSlow.id = "volc_translate_test";
        BackgroundRoleAnalyzer.PoolVoice pvFast = new BackgroundRoleAnalyzer.PoolVoice();
        pvFast.id = "bdotts_test";
        assertEquals(20, BackgroundRoleAnalyzer.getVoiceHealthScoreBonus(pvFast));
        assertEquals(-15, BackgroundRoleAnalyzer.getVoiceHealthScoreBonus(pvSlow));
        EngineHealthMonitor.resetAll();

        // 37. 泛化称谓根字呼语反转（姚宫使、赵织造、陈副使、林使君）
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“姚宫使是不是很是好奇我为何没事跑到罗山来？”", "姚惜水"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“赵织造，这批军械何时启运？”", "赵明"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“陈副使此言差矣。”", "陈平"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“林使君！”", "林远"));
        assertFalse(DialogueContextTracker.isSelfAddressedVocative("“昨日我已去过宫使衙门。”", "姚惜水"));

        // 38. 单次超时短时软冷却（20s）与新角色软降权
        EngineHealthMonitor.resetAll();
        EngineHealthMonitor.recordFailure("volc_translate", "火山翻译直连失败: timeout");
        assertTrue(EngineHealthMonitor.isInSoftCooldown("volc_translate"));
        assertFalse(EngineHealthMonitor.isInSoftCooldown("bdotts"));
        assertEquals(-200, BackgroundRoleAnalyzer.getVoiceHealthScoreBonus(pvSlow)); // -120 软冷却 + -80 连续失败1次
        EngineHealthMonitor.recordSuccess("volc_translate", 900L);
        assertFalse(EngineHealthMonitor.isInSoftCooldown("volc_translate"));
        EngineHealthMonitor.resetAll();

        // 39. 诊断报告新增「通用对话回退」与「看门狗放行」指标
        TtsDiagnostics.clear();
        TtsDiagnostics.record("多角色分段(原生)", "“你怎么认得我？”", "对话 → 小爱星河", "小米语音", 0L, true, "");
        TtsDiagnostics.record("多角色分段", "“原来是云和公主啊。”", "王辙 → 男青年聆明泽", "讯飞配音", 1200L, true, "");
        TtsDiagnostics.incWatchdogTriggered();
        assertEquals(1L, TtsDiagnostics.getWatchdogTriggered());
        String diagReport = TtsDiagnostics.buildReport();
        assertTrue(diagReport.contains("通用对话回退: 50% (1/2)"));
        assertTrue(diagReport.contains("看门狗放行: 1"));
        TtsDiagnostics.clear();

        // 40. 只读体检失效/空音色条目筛选逻辑（按书目隔离，不误报他书）
        assertTrue(BackgroundRoleAnalyzer.isUnresolvedVoiceEntryForBook("《楚臣》+张三", "", "楚臣", false));
        assertTrue(BackgroundRoleAnalyzer.isUnresolvedVoiceEntryForBook("《楚臣》+李四", "dead_voice_id", "楚臣", false));
        assertFalse(BackgroundRoleAnalyzer.isUnresolvedVoiceEntryForBook("《楚臣》+王五", "ok_voice_id", "楚臣", true));
        assertFalse(BackgroundRoleAnalyzer.isUnresolvedVoiceEntryForBook("《猛卒》+赵六", "dead_voice_id", "楚臣", false));
        assertTrue(BackgroundRoleAnalyzer.isUnresolvedVoiceEntryForBook("通用角色", "", "楚臣", false));

        // 41. 现代/都市高频呼语反转与防误判（单字职务需强边界，避免“王总算/周工作”误判）
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“王总，这份合同您过目一下。”", "王明"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“李哥你别急。”", "李强"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“林队，嫌疑人抓到了。”", "林远"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“张教授，这个问题怎么解？”", "张建国"));
        assertFalse(DialogueContextTracker.isSelfAddressedVocative("“王总算想起来了。”", "王明"));
        assertFalse(DialogueContextTracker.isSelfAddressedVocative("“周工作为项目负责人……”", "周明"));

        // 42. 官场/军旅/仙侠高频呼语补全与单字边界防误判
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“张书记，这件事还要您拍板。”", "张建国"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“李常委，请留步。”", "李明"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“王政委！”", "王强"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“陈厅，材料放您桌上了。”", "陈刚"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“赵团长，高地拿下来了！”", "赵铁柱"));
        assertTrue(DialogueContextTracker.isSelfAddressedVocative("“林仙子，请随我来。”", "林婉"));
        assertFalse(DialogueContextTracker.isSelfAddressedVocative("“陈厅里坐着三个人。”", "陈刚"));

        // 43. 形态学正则拦脏词（无需无限堆词）
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("微微停顿"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("沈曼一边"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("直接"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("半天"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("一面"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("哼哼"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("而是"));
        assertFalse(BackgroundRoleAnalyzer.isValidRoleName("一个女生"));
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("沈曼"));
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("颜雨峰"));
        assertTrue(BackgroundRoleAnalyzer.isValidRoleName("孙明"));

        // 44. 同书高频主语前缀归并（保留妻/父/母等明确亲属关系后缀）
        java.util.Map<String, Integer> rawCounts = new java.util.LinkedHashMap<>();
        rawCounts.put("孙明", 10);
        rawCounts.put("孙明接口", 1);
        rawCounts.put("孙明苦笑", 2);
        rawCounts.put("颜雨峰", 8);
        rawCounts.put("颜雨峰奇", 1);
        rawCounts.put("王学超", 6);
        rawCounts.put("王学超大", 1);
        rawCounts.put("赵直贤", 5);
        rawCounts.put("赵直贤妻", 2);
        java.util.Map<String, Integer> merged = BackgroundRoleAnalyzer.absorbLowFreqStickyVariants(rawCounts);
        assertTrue(merged.containsKey("孙明"));
        assertFalse(merged.containsKey("孙明接口"));
        assertFalse(merged.containsKey("孙明苦笑"));
        assertEquals(Integer.valueOf(13), merged.get("孙明"));
        assertFalse(merged.containsKey("颜雨峰奇"));
        assertFalse(merged.containsKey("王学超大"));
        assertTrue(merged.containsKey("赵直贤妻"));

        // 45. 单字亲属/职务后缀禁止独立成角（防晨姐/洋姐撞车成姐）
        assertTrue(DialogueContextTracker.isDisallowedSingleCharSuffixRole("姐"));
        assertTrue(DialogueContextTracker.isDisallowedSingleCharSuffixRole("总"));
        assertFalse(DialogueContextTracker.isDisallowedSingleCharSuffixRole("晨姐"));
        assertFalse(DialogueContextTracker.isDisallowedSingleCharSuffixRole("洋姐"));
    }
    @Test
    public void testStructuralPersonPriorAndModalStrip() {
        assertTrue(BackgroundRoleAnalyzer.hasStructuralPersonPrior("石磊"));
        assertTrue(BackgroundRoleAnalyzer.hasStructuralPersonPrior("朱慕云"));
        assertTrue(BackgroundRoleAnalyzer.hasStructuralPersonPrior("三公子"));
        assertTrue(BackgroundRoleAnalyzer.hasStructuralPersonPrior("赵直贤妻"));
        assertTrue(BackgroundRoleAnalyzer.hasStructuralPersonPrior("娜娜"));
        assertFalse(BackgroundRoleAnalyzer.hasStructuralPersonPrior("开口"));
        assertFalse(BackgroundRoleAnalyzer.hasStructuralPersonPrior("娇嗔"));
        assertFalse(BackgroundRoleAnalyzer.hasStructuralPersonPrior("摇头"));
        assertFalse(BackgroundRoleAnalyzer.hasStructuralPersonPrior("拒绝"));
        assertFalse(BackgroundRoleAnalyzer.hasStructuralPersonPrior("纠正"));
        assertEquals("赵庆红", BackgroundRoleAnalyzer.stripModalParticleTail("赵庆红呵"));
    }
}
