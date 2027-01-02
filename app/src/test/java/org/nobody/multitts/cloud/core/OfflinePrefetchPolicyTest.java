package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OfflinePrefetchPolicyTest {

    @Test
    public void prefetchesOnlyNextValidOfflineCue() {
        assertTrue(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 3, true, true, false, false, false, true, true, "下一句"));
        assertTrue(OfflinePrefetchPolicy.shouldPrefetchNext(
                1, 3, true, true, false, false, false, true, true, "最后一句"));
    }

    @Test
    public void rejectsOutOfRangeAndUnhealthyPipeline() {
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                -1, 3, true, true, false, false, false, true, true, "下一句"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                2, 3, true, true, false, false, false, true, true, "下一句"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 0, true, true, false, false, false, true, true, "下一句"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 3, true, true, false, false, false, false, true, "下一句"));
    }

    @Test
    public void rejectsOnlineBlockedOrAlreadyHandledCues() {
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 3, false, true, false, false, false, true, true, "下一句"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 3, true, false, false, false, false, true, true, "下一句"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 3, true, true, true, false, false, true, true, "下一句"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 3, true, true, false, true, false, true, true, "下一句"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 3, true, true, false, false, true, true, true, "下一句"));
    }

    @Test
    public void rejectsMissingSpeakerOrText() {
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 3, true, true, false, false, false, true, false, "下一句"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 3, true, true, false, false, false, true, true, null));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(
                0, 3, true, true, false, false, false, true, true, "   "));
    }
}
