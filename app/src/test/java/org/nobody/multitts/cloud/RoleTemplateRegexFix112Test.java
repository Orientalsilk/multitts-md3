package org.nobody.multitts.cloud;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/** fix112：内置抽象模板不再把宽泛句正则写进宿主角色管理。 */
public class RoleTemplateRegexFix112Test {

    @Test
    public void builtinTemplatesAreRecognizedAndBroadRegexDetected() {
        assertTrue(RoleTemplateHelper.isBuiltinTemplateName("女性少年"));
        assertTrue(RoleTemplateHelper.isBuiltinTemplateName("男性主角"));
        assertFalse(RoleTemplateHelper.isBuiltinTemplateName("韩谦"));
        RoleTemplateHelper.RoleTemplateDef guild = null;
        for (RoleTemplateHelper.RoleTemplateDef d : RoleTemplateHelper.DEFAULT_ROLE_TEMPLATES) {
            if ("女性少年".equals(d.displayName)) { guild = d; break; }
        }
        assertNotNull(guild);
        assertTrue(RoleTemplateHelper.isBuiltinTemplateBroadRegex("女性少年", guild.regex));
        assertTrue(RoleTemplateHelper.isBuiltinTemplateBroadRegex("女性少年", "(?<!^(__ALLROLE__)[一-龥，。]{0,40})(?:少女|丫头)"));
        // 清理后宿主回填的字面角色名、用户自定义正则都不应被当成旧模板宽正则
        assertFalse(RoleTemplateHelper.isBuiltinTemplateBroadRegex("女性少年", "女性少年"));
        assertFalse(RoleTemplateHelper.isBuiltinTemplateBroadRegex("女性少年", "(?:少女|丫头)"));
        assertFalse(RoleTemplateHelper.isBuiltinTemplateBroadRegex("韩谦", guild.regex));
    }

    @Test
    public void completeRolesYamlWritesBlankRegexForBuiltinTemplates() throws Exception {
        File dir = Files.createTempDirectory("fix112-roles").toFile();
        File file = new File(dir, "roles.yaml");
        RoleTemplateHelper.SpeakerInfo sp = new RoleTemplateHelper.SpeakerInfo();
        sp.id = "sp_f_teen"; sp.name = "少女音"; sp.gender = "female"; sp.ageGroup = "女性少年";
        List<RoleTemplateHelper.SpeakerInfo> speakers = Arrays.asList(sp);
        int added = RoleTemplateHelper.completeRolesYaml(file, speakers);
        assertTrue(added >= 1);
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        assertFalse("不应再写入 __ALLROLE__ 宽泛模板正则", text.contains("__ALLROLE__"));
        assertTrue("应写入空正则", text.contains("regex: \"\""));
        assertTrue(text.contains("女性少年"));
    }
}
