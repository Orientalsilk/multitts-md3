package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** fix110：AI 批量写入与自动补音色必须只从勾选的声音池选，并优先主角槽/避免撞音。 */
public class RolePoolFix110Test {

    private static BackgroundRoleAnalyzer.PoolVoice voice(String id, String name, String gender,
                                                          String ageGroup, String group, boolean protagonist) {
        BackgroundRoleAnalyzer.PoolVoice pv = new BackgroundRoleAnalyzer.PoolVoice();
        pv.id = id;
        pv.name = name;
        pv.gender = gender;
        pv.ageGroup = ageGroup;
        pv.group = group;
        pv.tags = "";
        pv.isProtagonist = protagonist;
        return pv;
    }

    @Test
    public void picksOnlyFromSelectedPoolAndPrefersProtagonistSlotThenUnused() {
        BackgroundRoleAnalyzer.PoolVoice maleMain = voice("pm_main", "主角男声", "male", "男性青年", "男性主角", true);
        BackgroundRoleAnalyzer.PoolVoice maleSub = voice("pm_sub", "配角男声", "male", "男性青年", "男性配角", false);
        BackgroundRoleAnalyzer.PoolVoice femaleMain = voice("pf_main", "主角女声", "female", "女性青年", "女性主角", true);
        BackgroundRoleAnalyzer.PoolVoice femaleSub = voice("pf_sub", "配角女声", "female", "女性青年", "女性配角", false);
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Arrays.asList(maleMain, maleSub, femaleMain, femaleSub);

        Map<String, Integer> usage = new HashMap<>();
        Set<String> used = new LinkedHashSet<>();
        String firstMale = RoleCastingStore.pickVoiceIdFromPool(pool, 0, "male", "young", usage, used, true, "");
        assertEquals("pm_main", firstMale);
        String secondMale = RoleCastingStore.pickVoiceIdFromPool(pool, 0, "male", "young", usage, used, true, "");
        assertEquals("pm_sub", secondMale);
        String firstFemale = RoleCastingStore.pickVoiceIdFromPool(pool, 0, "female", "young", usage, used, true, "");
        assertEquals("pf_main", firstFemale);
        assertTrue(used.contains("pm_main") && used.contains("pm_sub") && used.contains("pf_main"));
    }

    @Test
    public void emptyPoolNeverFallsBackToAllSpeakersAndExhaustedPoolReusesOnlyPoolVoice() {
        assertEquals("", RoleCastingStore.pickVoiceIdFromPool(Collections.emptyList(), 0,
                "male", "young", new HashMap<>(), new LinkedHashSet<>(), true, ""));

        BackgroundRoleAnalyzer.PoolVoice only = voice("only", "唯一男声", "male", "男性青年", "男性配角", false);
        List<BackgroundRoleAnalyzer.PoolVoice> pool = Collections.singletonList(only);
        Map<String, Integer> usage = new HashMap<>();
        Set<String> used = new LinkedHashSet<>();
        assertEquals("only", RoleCastingStore.pickVoiceIdFromPool(pool, 0, "male", "young", usage, used, true, ""));
        // 池内只有这一条时允许复用，但仍不会跳出声音池
        assertEquals("only", RoleCastingStore.pickVoiceIdFromPool(pool, 0, "male", "young", usage, used, true, ""));
        // 池里没有女声时返回空，不拿男声凑数
        assertEquals("", RoleCastingStore.pickVoiceIdFromPool(pool, 0, "female", "young", usage, used, true, ""));
    }

    @Test
    public void existingProtagonistBindingPreventsSecondRoleTakingAnotherMainSlot() {
        BackgroundRoleAnalyzer.PoolVoice maleMain = voice("pm_main", "主角男声", "male", "男性青年", "男性主角", true);
        BackgroundRoleAnalyzer.PoolVoice maleSub = voice("pm_sub", "配角男声", "male", "男性青年", "男性配角", false);
        List<BackgroundRoleAnalyzer.PoolVoice> pool = new ArrayList<>(Arrays.asList(maleMain, maleSub));

        Set<String> leadGenderDone = new LinkedHashSet<>();
        RoleCastingStore.markLeadGenderIfProtagonist(pool, "pm_sub", leadGenderDone);
        assertTrue(leadGenderDone.isEmpty());
        RoleCastingStore.markLeadGenderIfProtagonist(pool, "pm_main", leadGenderDone);
        assertTrue(leadGenderDone.contains("male"));
        // 已有男主绑定主角槽后，调用方不再给第二个男角 preferProtagonist，应落到配角槽
        Map<String, Integer> usage = new HashMap<>();
        usage.put("pm_main", 1);
        Set<String> used = new LinkedHashSet<>(Collections.singletonList("pm_main"));
        boolean preferForSecond = leadGenderDone.add("male");
        assertEquals(false, preferForSecond);
        assertEquals("pm_sub", RoleCastingStore.pickVoiceIdFromPool(pool, 0,
                "male", "young", usage, used, preferForSecond, ""));
    }
}
