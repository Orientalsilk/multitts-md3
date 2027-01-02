package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class DialogueFillPlannerTest {

    @Test
    public void emptyOrNullVoicesReturnEmptyPlan() {
        DialogueFillPlanner.Plan nullPlan = DialogueFillPlanner.plan(null, null, "A", "甲", null, null, false);
        assertNull(nullPlan.voices);
        assertNull(nullPlan.roles);

        DialogueFillPlanner.Plan empty = DialogueFillPlanner.plan(new String[0], null, "A", "甲", null, null, false);
        assertEquals(0, empty.voices.length);
        assertEquals(0, empty.roles.length);
    }

    @Test
    public void fillsAlternatingSlotsFromAnchorWithoutInventingRole() {
        DialogueFillPlanner.Plan plan = DialogueFillPlanner.plan(
                new String[]{null, null, null}, null,
                "v_male_generic", "", "v_female_generic", "女主", false);
        assertEquals("v_male_generic", plan.voices[0]);
        assertEquals("v_female_generic", plan.voices[1]);
        assertEquals("v_male_generic", plan.voices[2]);
        assertEquals("", plan.roles[0]);
        assertEquals("女主", plan.roles[1]);
        assertEquals("", plan.roles[2]);
    }

    @Test
    public void anchorAtTailFillsBackwards() {
        DialogueFillPlanner.Plan plan = DialogueFillPlanner.plan(
                new String[]{null, null, null}, null,
                "male", "甲", "female", "乙", true);
        assertEquals("male", plan.voices[2]);
        assertEquals("female", plan.voices[1]);
        assertEquals("male", plan.voices[0]);
        assertEquals("甲", plan.roles[2]);
        assertEquals("乙", plan.roles[1]);
        assertEquals("甲", plan.roles[0]);
    }

    @Test
    public void propagatesRoleEvidenceAndSuppressesConflictedVoice() {
        Map<String, String> evidence = new HashMap<>();
        evidence.put("V_A", "林月");
        evidence.put("V_B", "老周");
        DialogueFillPlanner.Plan plan = DialogueFillPlanner.plan(
                new String[]{"V_A", "V_B", "V_A"}, evidence,
                "V_A", "林月", "V_B", "阿青", false);
        assertEquals("V_A", plan.voices[0]);
        assertEquals("V_B", plan.voices[1]);
        assertEquals("林月", plan.roles[0]);
        assertEquals("", plan.roles[1]);
        assertEquals("林月", plan.roles[2]);
    }

    @Test
    public void threeDistinctVoicesOnlyMapEvidenceWithoutRefilling() {
        Map<String, String> evidence = new HashMap<>();
        evidence.put("V_A", DialogueFillPlanner.CONFLICT);
        evidence.put("V_C", "丙");
        DialogueFillPlanner.Plan plan = DialogueFillPlanner.plan(
                new String[]{"V_A", null, "V_B", "V_C"}, evidence,
                "V_A", "甲", "V_B", "乙", false);
        assertEquals("V_A", plan.voices[0]);
        assertNull(plan.voices[1]);
        assertEquals("V_B", plan.voices[2]);
        assertEquals("V_C", plan.voices[3]);
        assertEquals("", plan.roles[0]);
        assertEquals("", plan.roles[1]);
        assertEquals("乙", plan.roles[2]);
        assertEquals("丙", plan.roles[3]);
    }

    @Test
    public void alternateOfHandlesMissingSecondAndNullFirst() {
        assertEquals("a", DialogueFillPlanner.alternateOf("a", "a", null));
        assertEquals("b", DialogueFillPlanner.alternateOf("a", "a", "b"));
        assertEquals("a", DialogueFillPlanner.alternateOf("b", "a", "b"));
        assertNull(DialogueFillPlanner.alternateOf(null, null, "b"));
    }
}
