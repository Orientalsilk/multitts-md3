package org.nobody.multitts.cloud;

import static org.junit.Assert.*;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** fix130：12 条角色模板全保留，男女主角是非抽象角色（regex 留空），旧抽象主角规则原地降级而非删除。 */
public class Fix127TemplateTest {

    private static RoleTemplateHelper.SpeakerInfo speaker(String id, String name, String gender, String age) {
        RoleTemplateHelper.SpeakerInfo sp = new RoleTemplateHelper.SpeakerInfo();
        sp.id = id; sp.name = name; sp.gender = gender; sp.ageGroup = age;
        return sp;
    }

    private static String blockFor(String yaml, String name) {
        String marker = "  name: " + name + "\n";
        int idx = yaml.indexOf(marker);
        if (idx < 0) return "";
        int start = yaml.lastIndexOf("- activate:", idx);
        int end = yaml.indexOf("\n- activate:", idx);
        return end < 0 ? yaml.substring(start) : yaml.substring(start, end);
    }

    @Test
    public void roleTemplateKeepsLeadsAsConcreteRoles() throws Exception {
        File dir = Files.createTempDirectory("fix130_tpl").toFile();
        try {
            File roles = new File(dir, "roles.yaml");
            List<RoleTemplateHelper.SpeakerInfo> speakers = Arrays.asList(
                    speaker("f_c", "女童", "female", "女童"),
                    speaker("m_c", "男童", "male", "男童"),
                    speaker("f_t", "少女", "female", "女性少年"),
                    speaker("m_t", "少年", "male", "男性少年"),
                    speaker("f_y", "女青年", "female", "女性青年"),
                    speaker("m_y", "男青年", "male", "男性青年"),
                    speaker("f_main", "女主晓晓", "female", "女性青年"),
                    speaker("m_main", "男主云希", "male", "男性青年"),
                    speaker("f_m", "中年女声", "female", "女性中年"),
                    speaker("m_m", "中年男声", "male", "男性中年"),
                    speaker("f_e", "老年女声", "female", "女性老年"),
                    speaker("m_e", "老年男声", "male", "男性老年"));
            int added = RoleTemplateHelper.completeRolesYaml(roles, speakers);
            assertEquals("12 条内置模板全部补齐", 12, added);
            String yaml = new String(Files.readAllBytes(roles.toPath()), StandardCharsets.UTF_8);
            String maleLead = blockFor(yaml, "男性主角");
            String femaleLead = blockFor(yaml, "女性主角");
            assertTrue(maleLead.contains("isAbstract: false"));
            assertTrue(femaleLead.contains("isAbstract: false"));
            assertTrue(maleLead.contains("regex: \"\""));
            assertTrue(femaleLead.contains("regex: \"\""));
            String femaleYoung = blockFor(yaml, "女性青年");
            assertTrue(femaleYoung.contains("isAbstract: true"));
            // 已使用的 speakerId 不重复分配
            int countFy = yaml.split("speakerId: f_y", -1).length - 1;
            assertTrue("同一个音色不能被多个模板重复占用", countFy <= 1);
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
    }

    @Test
    public void legacyLeadAbstractBlocksNormalizedNotDeleted() throws Exception {
        File dir = Files.createTempDirectory("fix130_legacy").toFile();
        try {
            File roles = new File(dir, "roles.yaml");
            String legacy = "!!org.nobody.multitts.tts.role.RoleConfig\nroles:\n"
                    + "- activate: true\n  group: 离线语音\n  isAbstract: true\n  name: 男性主角\n  regex: \"旧宽泛正则\"\n  speakerId: m1\n"
                    + "- activate: true\n  group: 离线语音\n  isAbstract: true\n  name: 女性主角\n  regex: \"\"\n  speakerId: f1\n"
                    + "- activate: true\n  group: 离线语音\n  isAbstract: false\n  name: 秦寿\n  regex: \"秦寿|唐潇\"\n  speakerId: m1\n";
            Files.write(roles.toPath(), legacy.getBytes(StandardCharsets.UTF_8));
            RoleTemplateHelper.completeRolesYaml(roles, Arrays.asList(
                    speaker("f_y", "女青年", "female", "女性青年"),
                    speaker("m_y", "男青年", "male", "男性青年")));
            String yaml = new String(Files.readAllBytes(roles.toPath()), StandardCharsets.UTF_8);
            String maleLead = blockFor(yaml, "男性主角");
            String femaleLead = blockFor(yaml, "女性主角");
            assertFalse(maleLead.isEmpty());
            assertFalse(femaleLead.isEmpty());
            assertTrue(maleLead.contains("isAbstract: false"));
            assertTrue(femaleLead.contains("isAbstract: false"));
            assertTrue(maleLead.contains("regex: \"\""));
            assertTrue(maleLead.contains("speakerId: m1"));
            assertTrue(femaleLead.contains("speakerId: f1"));
            assertTrue("具体人物规则必须保留", yaml.contains("name: 秦寿"));
            assertTrue("具体人物正则不能被清掉", yaml.contains("秦寿|唐潇"));
            assertTrue("其他分类模板继续补齐", yaml.contains("name: 女性青年"));
            assertEquals("主角块已存在，不应重复追加", 1, yaml.split("name: 男性主角", -1).length - 1);
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
    }

    @Test
    public void voicePoolStillHasLeadGroupsAsVoiceBuckets() throws Exception {
        File dir = Files.createTempDirectory("fix127_pool").toFile();
        try {
            File pool = new File(dir, "voice_pool.yaml");
            RoleTemplateHelper.completeVoicePoolYaml(pool, Arrays.asList(
                    speaker("f_y", "女青年", "female", "女性青年"),
                    speaker("m_y", "男青年", "male", "男性青年")));
            String yaml = new String(Files.readAllBytes(pool.toPath()), StandardCharsets.UTF_8);
            assertTrue("声音池保留女性主角音色槽", yaml.contains("女性主角:"));
            assertTrue("声音池保留男性主角音色槽", yaml.contains("男性主角:"));
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
    }

    @Test
    public void blockDetectorOnlyTargetsAbstractLeadRules() {
        assertTrue(RoleTemplateHelper.isLegacyLeadAbstractRoleBlock(Arrays.asList(
                "- activate: true", "  isAbstract: true", "  name: 男性主角")));
        assertTrue(RoleTemplateHelper.isLeadCategoryName("女主角"));
        assertFalse("男女主角模板默认不勾抽象角色", RoleTemplateHelper.templateIsAbstract("男性主角"));
        assertFalse("男女主角模板默认不勾抽象角色", RoleTemplateHelper.templateIsAbstract("女性主角"));
        assertTrue("其他分类模板保持抽象角色", RoleTemplateHelper.templateIsAbstract("男性青年"));
        assertFalse(RoleTemplateHelper.isLegacyLeadAbstractRoleBlock(Arrays.asList(
                "- activate: true", "  isAbstract: false", "  name: 男性主角")));
        assertFalse(RoleTemplateHelper.isLegacyLeadAbstractRoleBlock(Arrays.asList(
                "- activate: true", "  isAbstract: true", "  name: 秦寿")));
    }
}