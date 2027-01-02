package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.OfflinePrefetchPolicy;
import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OfflinePrefetchPolicyFix166Test {
    @Test
    public void prefetchesOnlyStrictNextOfflineSentence() {
        assertTrue(OfflinePrefetchPolicy.shouldPrefetchNext(0, 3, true, true, false, false, false,
                true, true, "下一句"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(2, 3, true, true, false, false, false,
                true, true, "已是末句"));
    }

    @Test
    public void skipsCachedLateBindOrAlreadyPrefetchedNext() {
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(0, 3, true, true, false, false, true,
                true, true, "已缓存"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(0, 3, true, true, true, false, false,
                true, true, "泛化对话等待AI延迟绑定"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(0, 3, true, true, false, true, false,
                true, true, "已在预取"));
        assertFalse(OfflinePrefetchPolicy.shouldPrefetchNext(0, 3, false, true, false, false, false,
                true, true, "非离线段"));
    }
}
