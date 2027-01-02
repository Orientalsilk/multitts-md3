package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BookRoleCandidatePolicyTest {

    @Test
    public void keepThresholdsAndScore() {
        assertTrue(BookRoleCandidatePolicy.shouldKeep(2, 0));
        assertTrue(BookRoleCandidatePolicy.shouldKeep(1, 5));
        assertTrue(BookRoleCandidatePolicy.shouldKeep(0, 12));
        assertFalse(BookRoleCandidatePolicy.shouldKeep(1, 4));
        assertFalse(BookRoleCandidatePolicy.shouldKeep(0, 11));
        assertEquals(23, BookRoleCandidatePolicy.score(2, 1));
    }

    @Test
    public void genderAndAgeInference() {
        assertEquals("female", BookRoleCandidatePolicy.inferGender(2, 0));
        assertEquals("male", BookRoleCandidatePolicy.inferGender(1, 3));
        assertEquals("", BookRoleCandidatePolicy.inferGender(1, 2));
        assertEquals("elder", BookRoleCandidatePolicy.inferAgeGroup(3, 3, 0, 0));
        assertEquals("middle", BookRoleCandidatePolicy.inferAgeGroup(2, 3, 2, 0));
        assertEquals("child", BookRoleCandidatePolicy.inferAgeGroup(0, 0, 2, 3));
        assertEquals("teen", BookRoleCandidatePolicy.inferAgeGroup(0, 0, 3, 2));
        assertEquals("young", BookRoleCandidatePolicy.inferAgeGroup(0, 0, 2, 2));
    }

    @Test
    public void priorityAndImportanceMapping() {
        assertEquals("protagonist", BookRoleCandidatePolicy.rolePriorityToImportance("male_lead"));
        assertEquals("protagonist", BookRoleCandidatePolicy.rolePriorityToImportance("female_lead"));
        assertEquals("supporting", BookRoleCandidatePolicy.rolePriorityToImportance("major"));
        assertEquals("minor", BookRoleCandidatePolicy.rolePriorityToImportance("minor"));
        assertEquals("major", BookRoleCandidatePolicy.importanceToRolePriority("protagonist"));
        assertEquals("minor", BookRoleCandidatePolicy.importanceToRolePriority("minor"));
        assertEquals("major", BookRoleCandidatePolicy.importanceToRolePriority("supporting"));
    }

    @Test
    public void leadAssignmentRespectsOrderAndGender() {
        assertEquals("male_lead", BookRoleCandidatePolicy.roleTier(0, "male", false, false));
        assertEquals("major", BookRoleCandidatePolicy.roleTier(0, "male", true, false));
        assertEquals("female_lead", BookRoleCandidatePolicy.roleTier(3, "female", false, false));
        assertEquals("major", BookRoleCandidatePolicy.roleTier(4, "female", false, false));
        assertEquals("minor", BookRoleCandidatePolicy.roleTier(12, "male", true, true));
    }
}
