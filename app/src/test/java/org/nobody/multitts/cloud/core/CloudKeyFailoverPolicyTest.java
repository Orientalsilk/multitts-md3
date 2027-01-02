package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CloudKeyFailoverPolicyTest {

    @Test
    public void computesStartAndWrappedIndices() {
        assertEquals(0, CloudKeyFailoverPolicy.startIndex(null, 3));
        assertEquals(1, CloudKeyFailoverPolicy.startIndex(4, 3));
        assertEquals(2, CloudKeyFailoverPolicy.startIndex(-1, 3));
        assertEquals(0, CloudKeyFailoverPolicy.startIndex(2, 0));
        assertEquals(0, CloudKeyFailoverPolicy.indexForOffset(2, 1, 3));
        assertEquals(1, CloudKeyFailoverPolicy.indexForOffset(2, 2, 3));
        assertEquals(0, CloudKeyFailoverPolicy.indexForOffset(2, 0, 0));
    }

    @Test
    public void decidesRetryForTimeoutAndOtherFailures() {
        assertTrue(CloudKeyFailoverPolicy.shouldRetryTimeout(1, 0, 3));
        assertFalse(CloudKeyFailoverPolicy.shouldRetryTimeout(2, 0, 3));
        assertFalse(CloudKeyFailoverPolicy.shouldRetryTimeout(1, 2, 3));

        assertTrue(CloudKeyFailoverPolicy.shouldRetryOtherFailure(true, false, 0, 3));
        assertTrue(CloudKeyFailoverPolicy.shouldRetryOtherFailure(false, true, 0, 3));
        assertFalse(CloudKeyFailoverPolicy.shouldRetryOtherFailure(false, false, 0, 3));
        assertFalse(CloudKeyFailoverPolicy.shouldRetryOtherFailure(true, true, 2, 3));
    }
}
