package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.RoleNameSanitizer;
import org.junit.After;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * fix88：验证当前场景音色-角色绑定（sLastRoleByVoice）与滑窗活跃场景缩圈兜底。
 */
public class SceneVoiceBindingTest {

    @After
    public void tearDown() {
        DialogueContextTracker.clearSceneRoleCacheForTest();
    }

    @Test
    public void ignoresGenericLabelsAndRecordsConcreteRole() {
        DialogueContextTracker.rememberSceneRoleForVoice("旁白", "v_narr");
        DialogueContextTracker.rememberSceneRoleForVoice("对话", "v_dlg");
        DialogueContextTracker.rememberSceneRoleForVoice("交替对另一人", "v_alt");
        DialogueContextTracker.rememberSceneRoleForVoice("我", "v_self");
        assertNull(DialogueContextTracker.getSceneRoleForVoiceForTest("v_narr"));
        assertNull(DialogueContextTracker.getSceneRoleForVoiceForTest("v_dlg"));
        assertNull(DialogueContextTracker.getSceneRoleForVoiceForTest("v_alt"));
        assertNull(DialogueContextTracker.getSceneRoleForVoiceForTest("v_self"));

        DialogueContextTracker.rememberSceneRoleForVoice("《初唐大地主 精校版》+秦寿", "v_q");
        assertEquals("秦寿", DialogueContextTracker.getSceneRoleForVoiceForTest("v_q"));
    }

    @Test
    public void scopePresentRolesFallsBackToRecentSceneRolesWhenWindowHasNoNames() {
        Set<String> known = new LinkedHashSet<>(Arrays.asList("秦寿", "贾蓉", "魏玉", "聂明"));
        Set<String> recent = new LinkedHashSet<>(Arrays.asList("《初唐大地主 精校版》+秦寿", "贾蓉", "不存在角色"));
        Set<String> present = SlidingWindowSpeakerCache.scopePresentRoles(
                known,
                "“娘，孩儿饿了！”",
                Collections.emptyList(),
                recent
        );
        assertEquals(2, present.size());
        assertTrue(present.contains("秦寿"));
        assertTrue(present.contains("贾蓉"));
        assertFalse(present.contains("魏玉"));
        assertFalse(present.contains("不存在角色"));
    }

    @Test
    public void explicitTextMatchStillBeatsRecentSceneFallback() {
        Set<String> known = new LinkedHashSet<>(Arrays.asList("秦寿", "贾蓉", "李世民"));
        Set<String> recent = new LinkedHashSet<>(Arrays.asList("秦寿", "贾蓉"));
        Set<String> present = SlidingWindowSpeakerCache.scopePresentRoles(
                known,
                "李世民抬眼望向殿外。",
                Collections.emptyList(),
                recent
        );
        assertEquals(1, present.size());
        assertTrue(present.contains("李世民"));
        assertFalse(present.contains("秦寿"));
    }

    @Test
    public void rejectsFirstPersonLabelInSceneRoleMemory() {
        DialogueContextTracker.rememberSceneRoleForVoice("第一人称（我）", "v_fp");
        DialogueContextTracker.rememberSceneRoleForVoice("第一人称", "v_fp2");
        assertNull(DialogueContextTracker.getSceneRoleForVoiceForTest("v_fp"));
        assertNull(DialogueContextTracker.getSceneRoleForVoiceForTest("v_fp2"));
    }

    @Test
    public void slidingWindowSpeakerCountRecoversAfterSceneShift() {
        DialogueContextTracker.resetSceneWindowForTest();
        for (int i = 0; i < 6; i++) {
            DialogueContextTracker.recordActiveSpeakerForTest("v_old_" + i);
        }
        assertEquals(6, DialogueContextTracker.countRecentSceneSpeakers());
        // 切换成双人对话连续 10 句后，滑窗里只剩 2 人，不再永久卡死「同场景6人以上」
        for (int i = 0; i < 10; i++) {
            DialogueContextTracker.recordActiveSpeakerForTest(i % 2 == 0 ? "v_qin" : "v_nie");
        }
        assertEquals(2, DialogueContextTracker.countRecentSceneSpeakers());
        DialogueContextTracker.resetSceneWindowForTest();
    }

    @Test
    public void sanitizerRejectsAppearanceFragmentsAndKeepsRealNames() {
        assertEquals("", RoleNameSanitizer.sanitize("双目精光乍"));
        assertEquals("", RoleNameSanitizer.sanitize("冷笑一声"));
        assertEquals("秦寿", RoleNameSanitizer.sanitize("秦寿"));
        assertEquals("贾蓉", RoleNameSanitizer.sanitize("贾蓉"));
        assertEquals("钱羽馨", RoleNameSanitizer.sanitize("钱羽馨"));
        assertEquals("长孙无忌", RoleNameSanitizer.sanitize("长孙无忌"));
        assertEquals("唐友翁", RoleNameSanitizer.sanitize("唐友翁"));
    }
}
