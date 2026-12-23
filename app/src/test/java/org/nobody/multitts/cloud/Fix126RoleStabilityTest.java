package org.nobody.multitts.cloud;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** fix126：主角/别名/性别稳定，避免主角音色乱跳或错配成女声。 */
public class Fix126RoleStabilityTest {

    @Test
    public void importedLeadMetaKeepsProtagonistGenderAndAliases() {
        String yaml = "meta:\n"
                + "  book_title: 初唐大地主\n"
                + "roles:\n"
                + "- name: 秦寿\n"
                + "  aliases: [唐潇, 秦猊, 小秦子]\n"
                + "  gender: 男\n"
                + "  role_type: 主角\n"
                + "  description: 穿越到大唐的男主。\n";
        List<BookRoleScanner.RoleCandidate> roles = BookRoleScanner.parseBookRolesText(yaml);
        assertEquals(1, roles.size());
        BookRoleScanner.RoleCandidate rc = roles.get(0);
        BookRoleScanner.RoleMeta meta = BookRoleScanner.metaFromCandidate(rc);
        assertEquals("秦寿", meta.name);
        assertEquals("male", meta.gender);
        assertTrue(meta.isProtagonist());
        assertTrue(meta.aliases.contains("唐潇"));
        assertTrue(meta.aliases.contains("小秦子"));

        Map<String, BookRoleScanner.RoleMeta> map = Collections.singletonMap("秦寿", meta);
        assertSame(meta, BookRoleScanner.findRoleMeta(map, "秦寿", null));
        assertSame("别名也能定位回同一位主角，不能另建一个声音", meta,
                BookRoleScanner.findRoleMeta(map, "唐潇", Collections.singletonList("唐潇")));
    }

    @Test
    public void fullTextPronounInferenceFixesUnknownMaleLeadAndFemaleLead() {
        String maleText = "秦寿大步走进院子，他皱眉道：“这事我来办。”\n"
                + "众人看着秦寿，他又补了一句。\n";
        assertEquals("male", BackgroundRoleAnalyzer.inferRoleGenderFromText(
                maleText, "秦寿", Arrays.asList("唐潇", "小秦子")));

        String femaleText = "林晚低头整理衣袖，她轻声道：“我先回去。”\n"
                + "林晚转身离开，她脸上有些发白。\n";
        assertEquals("female", BackgroundRoleAnalyzer.inferRoleGenderFromText(
                femaleText, "林晚", Collections.<String>emptyList()));
    }

    @Test
    public void scopedAliasResolvesToCanonicalLead() {
        DialogueContextTracker.putAliasForTest("初唐大地主|唐潇", "秦寿");
        DialogueContextTracker.putAliasForTest("初唐大地主|小秦子", "秦寿");
        assertEquals("秦寿", DialogueContextTracker.lookupAliasMainRoleForTest("初唐大地主", "唐潇"));
        assertEquals("秦寿", DialogueContextTracker.lookupAliasMainRoleForTest("《初唐大地主》", "小秦子"));
        assertNull(DialogueContextTracker.lookupAliasMainRoleForTest("别的书", "唐潇"));
    }

    @Test
    public void autoBindQueuesProtagonistBeforeAlphabeticallyEarlierRoles() {
        List<RoleCastingStore.RoleRow> rows = new ArrayList<>();
        RoleCastingStore.RoleRow a = new RoleCastingStore.RoleRow();
        a.name = "阿福"; a.missing = true; a.available = false; a.isProtagonist = false;
        RoleCastingStore.RoleRow b = new RoleCastingStore.RoleRow();
        b.name = "秦寿"; b.missing = true; b.available = false; b.isProtagonist = true;
        RoleCastingStore.RoleRow c = new RoleCastingStore.RoleRow();
        c.name = "赵四"; c.missing = true; c.available = false; c.isProtagonist = false;
        rows.add(a); rows.add(b); rows.add(c);
        List<RoleCastingStore.RoleRow> ordered = RoleCastingStore.orderForAutoBind(rows);
        assertEquals("秦寿", ordered.get(0).name);
        assertEquals("阿福", ordered.get(1).name);
        assertEquals("赵四", ordered.get(2).name);
    }

    @Test
    public void knownGenderProtagonistGetsMainSlotAndNeverFemaleVoice() {
        BackgroundRoleAnalyzer.PoolVoice maleMain = new BackgroundRoleAnalyzer.PoolVoice();
        maleMain.id = "pm_main"; maleMain.name = "星河"; maleMain.gender = "male";
        maleMain.ageGroup = "男性青年"; maleMain.group = "男性主角"; maleMain.isProtagonist = true;
        BackgroundRoleAnalyzer.PoolVoice maleSub = new BackgroundRoleAnalyzer.PoolVoice();
        maleSub.id = "pm_sub"; maleSub.name = "男青年"; maleSub.gender = "male";
        maleSub.ageGroup = "男性青年"; maleSub.group = "男性青年"; maleSub.isProtagonist = false;
        BackgroundRoleAnalyzer.PoolVoice femaleMain = new BackgroundRoleAnalyzer.PoolVoice();
        femaleMain.id = "pf_main"; femaleMain.name = "晓晓"; femaleMain.gender = "female";
        femaleMain.ageGroup = "女性青年"; femaleMain.group = "女性主角"; femaleMain.isProtagonist = true;
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(femaleMain, maleMain, maleSub);
        String picked = RoleCastingStore.pickVoiceIdFromPool(pool, 0, "male", "young",
                new java.util.HashMap<String, Integer>(), new java.util.LinkedHashSet<String>(),
                true, "");
        assertEquals("pm_main", picked);
        // 主角槽已被占用后，其余男角只从普通男声里挑，绝不落到女声
        java.util.Set<String> used = new java.util.LinkedHashSet<String>();
        used.add("pm_main");
        String second = RoleCastingStore.pickVoiceIdFromPool(pool, 0, "male", "young",
                new java.util.HashMap<String, Integer>(), used, false, "");
        assertEquals("pm_sub", second);
        assertNotEquals("pf_main", second);
    }
}
