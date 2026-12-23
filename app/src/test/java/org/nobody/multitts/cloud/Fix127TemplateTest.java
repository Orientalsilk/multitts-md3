package org.nobody.multitts.cloud;

import static org.junit.Assert.*;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** fix127：男女主角不再作为「角色管理」抽象规则补全，声音池的音色槽分组保留。 */
public class Fix127TemplateTest {

    private static RoleTemplateHelper.SpeakerInfo speaker(String id, String name, String gender, String age) {
        RoleTemplateHelper.SpeakerInfo sp = new RoleTemplateHelper.SpeakerInfo();
        sp.id = id; sp.name = name; sp.gender = gender; sp.ageGroup = age;
        return sp;
    }

    @Test
    public void roleTemplateNeverAddsLeadAbstractRoles() throws Exception {
        File dir = Files.createTempDirectory("fix127_tpl").toFile();
        try {
            File roles = new File(dir, "roles.yaml");
            List<RoleTemplateHelper.SpeakerInfo> speakers = Arrays.asList(
                    speaker("f_y", "女青年", "female", "女性青年"),
                    speaker("m_y", "男青年", "male", "男性青年"),
                    speaker("girl", "女童", "female", "女童"));
            int added = RoleTemplateHelper.completeRolesYaml(roles, speakers);
            assertTrue(added > 0);
            String yaml = new String(Files.readAllBytes(roles.toPath()), StandardCharsets.UTF_8);
            assertFalse("男性主角不能进角色管理抽象模板", yaml.contains("name: 男性主角"));
            assertFalse("女性主角不能进角色管理抽象模板", yaml.contains("name: 女性主角"));
            assertTrue(yaml.contains("name: 女性青年"));
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
    }

    @Test
    public void legacyLeadAbstractBlocksRemovedButConcreteRoleKept() throws Exception {
        File dir = Files.createTempDirectory("fix127_legacy").toFile();
        try {
            File roles = new File(dir, "roles.yaml");
            String legacy = "!!org.nobody.multitts.tts.role.RoleConfig\nroles:\n"
                    + "- activate: true\n  group: 离线语音\n  isAbstract: true\n  name: 男性主角\n  regex: \"\"\n  speakerId: m1\n"
                    + "- activate: true\n  group: 离线语音\n  isAbstract: true\n  name: 女性主角\n  regex: \"\"\n  speakerId: f1\n"
                    + "- activate: true\n  group: 离线语音\n  isAbstract: false\n  name: 秦寿\n  regex: \"秦寿|唐潇\"\n  speakerId: m1\n";
            Files.write(roles.toPath(), legacy.getBytes(StandardCharsets.UTF_8));
            RoleTemplateHelper.completeRolesYaml(roles, Arrays.asList(
                    speaker("f_y", "女青年", "female", "女性青年"),
                    speaker("m_y", "男青年", "male", "男性青年")));
            String yaml = new String(Files.readAllBytes(roles.toPath()), StandardCharsets.UTF_8);
            assertFalse(yaml.contains("name: 男性主角"));
            assertFalse(yaml.contains("name: 女性主角"));
            assertTrue("具体人物规则必须保留", yaml.contains("name: 秦寿"));
            assertTrue("其他分类模板继续补齐", yaml.contains("name: 女性青年"));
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
        assertFalse(RoleTemplateHelper.isLegacyLeadAbstractRoleBlock(Arrays.asList(
                "- activate: true", "  isAbstract: false", "  name: 男性主角")));
        assertFalse(RoleTemplateHelper.isLegacyLeadAbstractRoleBlock(Arrays.asList(
                "- activate: true", "  isAbstract: true", "  name: 秦寿")));
    }
}
