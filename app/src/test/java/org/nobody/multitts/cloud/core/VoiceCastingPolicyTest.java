package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VoiceCastingPolicyTest {

    @Test
    public void candidateCoreTierUsesDialogueEvidenceAndMentionsFallback() {
        assertTrue(VoiceCastingPolicy.isCandidateCore("male_lead", 0, 0, 0));
        assertTrue(VoiceCastingPolicy.isCandidateCore("female_lead", 0, 0, 0));
        assertTrue(VoiceCastingPolicy.isCandidateCore("major", 0, 10, 0));
        assertTrue(VoiceCastingPolicy.isCandidateCore("major", 0, 0, 80));
        assertFalse(VoiceCastingPolicy.isCandidateCore("major", 9, 9, 79));
        assertFalse(VoiceCastingPolicy.isCandidateCore("supporting", 100, 100, 500));
        assertFalse(VoiceCastingPolicy.isCandidateCore(null, 100, 100, 500));
    }

    @Test
    public void rowCoreTreatsProtagonistAndLeadTiersAsCore() {
        assertTrue(VoiceCastingPolicy.isRowCore(true, null, 0));
        assertTrue(VoiceCastingPolicy.isRowCore(false, " male_lead ", 0));
        assertTrue(VoiceCastingPolicy.isRowCore(false, "LEAD", 0));
        assertTrue(VoiceCastingPolicy.isRowCore(false, "Major", 10));
        assertFalse(VoiceCastingPolicy.isRowCore(false, "Major", 9));
        assertFalse(VoiceCastingPolicy.isRowCore(false, "supporting", 100));
        assertTrue(VoiceCastingPolicy.isTierCore("core", false));
        assertTrue(VoiceCastingPolicy.isTierCore(null, true));
        assertFalse(VoiceCastingPolicy.isTierCore(null, false));
    }

    @Test
    public void extrasAndSharingFollowBoundaries() {
        assertTrue(VoiceCastingPolicy.isCandidateExtra("minor", 100, 100));
        assertTrue(VoiceCastingPolicy.isCandidateExtra("supporting", 0, 14));
        assertFalse(VoiceCastingPolicy.isCandidateExtra("supporting", 15, 15));
        assertTrue(VoiceCastingPolicy.isRowExtra("MINOR", 100));
        assertTrue(VoiceCastingPolicy.isRowExtra("supporting", 14));
        assertFalse(VoiceCastingPolicy.isRowExtra("supporting", 15));
        assertEquals(7, VoiceCastingPolicy.dialogueEvidence(7, 3));

        assertTrue(VoiceCastingPolicy.sharingAllowed(false, false));
        assertFalse(VoiceCastingPolicy.sharingAllowed(true, false));
        assertFalse(VoiceCastingPolicy.sharingAllowed(false, true));
        assertTrue(VoiceCastingPolicy.preferOfflineForExtra(0, true));
        assertFalse(VoiceCastingPolicy.preferOfflineForExtra(1, true));
        assertFalse(VoiceCastingPolicy.preferOfflineForExtra(0, false));
    }
}
