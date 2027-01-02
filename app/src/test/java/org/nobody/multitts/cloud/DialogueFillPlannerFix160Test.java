package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.DialogueFillPlanner;
import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * fix160：对白块补位的角色只能沿证据传播，不能拿补位后的音色 ID 回查 A/B 槽位。
 */
public class DialogueFillPlannerFix160Test {

    public static class Seg {
        public boolean b;
        public boolean c;
        public String d;
        public String e;
        public String f;

        Seg(boolean dialogue, String text, String voice) {
            this.b = dialogue;
            this.d = text;
            this.e = voice;
        }
    }

    @After
    public void tearDown() {
        DialogueContextTracker.reset();
    }

    @Test
    public void anchorWithoutRoleDoesNotInventRole() {
        DialogueFillPlanner.Plan plan = DialogueFillPlanner.plan(
                new String[]{null, null, null}, null,
                "v_male_generic", "", "v_female_generic", "女主", false);
        assertEquals("v_male_generic", plan.voices[0]);
        assertEquals("v_female_generic", plan.voices[1]);
        assertEquals("", plan.roles[0]);
        assertEquals("女主", plan.roles[1]);
        assertEquals("", plan.roles[2]);
    }

    @Test
    public void blockVoiceRolePropagatesToFilledSlots() {
        Map<String, String> evidence = new HashMap<>();
        evidence.put("V_A", "林月");
        DialogueFillPlanner.Plan plan = DialogueFillPlanner.plan(
                new String[]{"V_A", null, null, "V_A"}, evidence,
                "V_A", "林月", "V_B", "", false);
        assertEquals("V_A", plan.voices[1]);
        assertEquals("V_B", plan.voices[2]);
        assertEquals("林月", plan.roles[1]);
        assertEquals("", plan.roles[2]);
    }

    @Test
    public void conflictingRoleEvidenceSuppressesRoleForWholeVoice() {
        Map<String, String> evidence = new HashMap<>();
        evidence.put("V_A", DialogueFillPlanner.CONFLICT);
        DialogueFillPlanner.Plan plan = DialogueFillPlanner.plan(
                new String[]{"V_A", null, "V_A"}, evidence,
                "V_A", "", null, "", false);
        assertEquals("V_A", plan.voices[1]);
        assertEquals("", plan.roles[1]);
    }

    @Test
    public void destroyedActivityOnlyDetachesItsOwnListener() {
        Object listener = new Object();
        Object activity = new Object();
        org.junit.Assert.assertTrue(AnchorCastListenerLifecycle.shouldDetachForDestroyedActivity(listener, activity, activity));
        org.junit.Assert.assertFalse(AnchorCastListenerLifecycle.shouldDetachForDestroyedActivity(listener, activity, new Object()));
        org.junit.Assert.assertFalse(AnchorCastListenerLifecycle.shouldDetachForDestroyedActivity(null, activity, activity));
        org.junit.Assert.assertFalse(AnchorCastListenerLifecycle.shouldDetachForDestroyedActivity(listener, null, activity));
    }

    @Test
    public void fillCoreWritesBlockRoleButNotUnknownFallbackRole() {
        Seg known = new Seg(true, "“你来了。”", "V_A");
        Seg gap = new Seg(true, "“嗯。”", null);
        Seg gap2 = new Seg(true, "“坐吧。”", null);
        Seg knownAgain = new Seg(true, "“好。”", "V_A");
        List<Object> list = new ArrayList<>();
        list.add(known); list.add(gap); list.add(gap2); list.add(knownAgain);
        DialogueContextTracker.setSegmentRoleHintForTest(known, "林月");
        DialogueContextTracker.setSegmentRoleHintForTest(knownAgain, "林月");
        int n = DialogueContextTracker.fillDialogueRunsCore(
                list, Seg.class, null, "测试书", "V_A", "林月", "V_B", "", false);
        assertEquals(2, n);
        assertEquals("V_A", gap.e);
        assertEquals("V_B", gap2.e);
        assertEquals("林月", DialogueContextTracker.getSegmentRoleHint(gap));
        assertNull(DialogueContextTracker.getSegmentRoleHint(gap2));
    }
}
