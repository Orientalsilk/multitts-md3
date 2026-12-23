package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class RolePasteFix114Test {

    private static final String SAMPLE =
            "- 陆阳：本作男主，穿越者，拥有变异剑灵根（单灵根），问道宗弟子，人称“陆地剑仙”。性格跳脱接地气，常以非常规方式打破修仙界规则，身兼不朽一脉二当家、天庭教少教主等多重身份，凝聚一品无敌丹与无敌婴，越阶战斗能力极强。\n" +
            "\n" +
            "主要配角\n" +
            "\n" +
            "- 孟景舟：陆阳的至交好友，孟家嫡系少爷，纯阳灵根拥有者。性格爽朗外放，是全书的捧哏担当，和陆阳并称“双贱合璧”。\n" +
            "​\n" +
            "- 云芝：问道宗大师姐，陆阳的修行引路人，半仙境界。面冷心热，是问道宗的实际核心支柱之一，始终全力支持陆阳。\n" +
            "- 黄豆豆：不朽教“不朽仙子”，上古五仙之首。实力深不可测，古灵精怪，与陆阳绑定了深厚的因果羁绊。\n" +
            "- 白铭：问道宗同届弟子，青州盛典年轻一代大比评委。性格稳重务实，修为扎实，是宗门年轻一代的中坚人物。\n" +
            "- 李浩然：问道宗同届弟子，入门考核第五名，秦浩然转世。与陆阳、孟景舟交情深厚，妻子为苏伊人，育有一女秦妍妍。\n" +
            "\n" +
            "宗门与势力相关人物\n" +
            "\n" +
            "问道宗\n" +
            "\n" +
            "- 兰亭：青州盛典评委，与白铭协同主持赛事评审\n" +
            "- 徐鑫：宗门年轻一代弟子\n" +
            "- 三长老、八长老：问道宗高层长老\n" +
            "- 戴不凡：任务大殿殿主\n" +
            "- 阎天志：青州盛典评委，性格寡言少语\n" +
            "\n" +
            "上古仙众/其他势力\n" +
            "\n" +
            "- 岁月仙：上古五仙之一，认可陆阳为“未来最强”\n" +
            "- 九重仙：上古仙众成员\n" +
            "- 应天仙：修仙界知名人物\n" +
            "- 武尧：宗门相关高层\n" +
            "- 朱天：仙门势力人物\n" +
            "- 姬凶：魔道/妖族相关角色\n" +
            "\n" +
            "其他次要人物\n" +
            "\n" +
            "周露露、姜明子、云梦梦、桃夭叶、敖灵、李父/李母（李浩然父母）、苏伊人、秦妍妍、晴空、小荷";

    @Test
    public void extractsNamesFromAiCharacterIntroductions() {
        List<ClipboardRoleImporter.Entry> entries = ClipboardRoleImporter.parse(SAMPLE);
        List<String> names = new ArrayList<>();
        for (ClipboardRoleImporter.Entry e : entries) names.add(e.name);

        assertTrue(names.contains("陆阳"));
        assertTrue(names.contains("孟景舟"));
        assertTrue(names.contains("云芝"));
        assertTrue(names.contains("黄豆豆"));
        assertTrue(names.contains("白铭"));
        assertTrue(names.contains("李浩然"));
        assertTrue(names.contains("兰亭"));
        assertTrue(names.contains("徐鑫"));
        assertTrue(names.contains("三长老"));
        assertTrue(names.contains("八长老"));
        assertTrue(names.contains("戴不凡"));
        assertTrue(names.contains("阎天志"));
        assertTrue(names.contains("岁月仙"));
        assertTrue(names.contains("姬凶"));
        assertTrue(names.contains("周露露"));
        assertTrue(names.contains("李父"));
        assertTrue(names.contains("李母"));
        assertTrue(names.contains("苏伊人"));
        assertTrue(names.contains("秦妍妍"));
        assertTrue(names.contains("小荷"));

        assertFalse(names.contains("主要配角"));
        assertFalse(names.contains("问道宗"));
        assertFalse(names.contains("宗门与势力相关人物"));
        assertFalse(names.contains("上古仙众/其他势力"));
        assertFalse(names.contains("其他次要人物"));
        assertEquals(29, entries.size());
    }

    @Test
    public void infersGenderAgeAndTraitsFromDescriptionsAndRelations() {
        List<ClipboardRoleImporter.Entry> entries = ClipboardRoleImporter.parse(SAMPLE);
        ClipboardRoleImporter.Entry luyang = find(entries, "陆阳");
        assertEquals("male", luyang.gender);
        assertTrue(luyang.traits.contains("主角"));
        assertEquals("male", find(entries, "孟景舟").gender);
        assertTrue(find(entries, "孟景舟").traits.contains("配角"));
        assertEquals("female", find(entries, "云芝").gender);
        assertEquals("female", find(entries, "黄豆豆").gender);
        assertTrue(find(entries, "三长老").ageGroup.contains("elder"));
        assertEquals("male", find(entries, "李浩然").gender);
        assertEquals("female", find(entries, "苏伊人").gender);
        assertEquals("female", find(entries, "秦妍妍").gender);
        assertEquals("male", find(entries, "李父").gender);
        assertEquals("female", find(entries, "李母").gender);
    }

    @Test
    public void keepsLegacyPlainNameFormatsWorking() {
        List<ClipboardRoleImporter.Entry> entries = ClipboardRoleImporter.parse("李丽质 女，秦寿 男主、月莺（女）、贺明");
        assertEquals(4, entries.size());
        assertEquals("female", find(entries, "李丽质").gender);
        assertEquals("male", find(entries, "秦寿").gender);
        assertTrue(find(entries, "秦寿").traits.contains("主角"));
        assertEquals("female", find(entries, "月莺").gender);
        assertEquals("", find(entries, "贺明").gender);
    }

    @Test
    public void metadataEngineLabelsAreVisible() {
        assertEquals("讯飞配音", VoiceMetaStore.engineLabelOf("xfpeiyin_laonian_1", "老年孙憨厚"));
        assertEquals("火山翻译", VoiceMetaStore.engineLabelOf("huoshan_tts.other.BV051_streaming_1", "男童-萌宝"));
        assertEquals("字节离线", VoiceMetaStore.engineLabelOf("bdetts_4114_112_1", "开朗学长"));
        assertEquals("BDoTTS", VoiceMetaStore.engineLabelOf("bdotts_along_4114_1", "测试"));
        assertEquals("Edge", VoiceMetaStore.engineLabelOf("edgetts_zh-CN-YunxiaNeural_1", "云夏"));
        assertEquals("未知引擎", VoiceMetaStore.engineLabelOf("unknown_voice_1", "未知"));
    }

    private static ClipboardRoleImporter.Entry find(List<ClipboardRoleImporter.Entry> list, String name) {
        for (ClipboardRoleImporter.Entry e : list) {
            if (name.equals(e.name)) return e;
        }
        fail("missing " + name);
        return new ClipboardRoleImporter.Entry();
    }
}
