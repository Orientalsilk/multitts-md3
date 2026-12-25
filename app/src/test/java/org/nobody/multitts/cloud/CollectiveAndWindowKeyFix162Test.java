package org.nobody.multitts.cloud;

import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CollectiveAndWindowKeyFix162Test {
    @Test
    public void collectiveRolesAreNotConcreteSpeakers() {
        assertTrue(DialogueContextTracker.isCollectiveRoleName("蚕农们"));
        assertTrue(DialogueContextTracker.isCollectiveRoleName("商贾们"));
        assertTrue(DialogueContextTracker.isCollectiveRoleName("群臣"));
        assertFalse(DialogueContextTracker.isCollectiveCharacterRoleForTest("蚕农们"));
        assertFalse(DialogueContextTracker.isCollectiveCharacterRoleForTest("商贾们"));
        assertTrue(DialogueContextTracker.isConcreteCharacterRole("李漱"));
        assertTrue(DialogueContextTracker.isConcreteCharacterRole("潘安"));
    }

    @Test
    public void windowScheduleSupportsRealInitialPrev() throws Exception {
        Method m = SlidingWindowSpeakerCache.class.getMethod("scheduleWindowAnalysis",
                android.content.Context.class, String.class, java.util.List.class, java.util.Set.class,
                boolean.class, java.util.Collection.class, String.class);
        assertTrue(m.getParameterTypes().length == 7);
        Method m2 = SlidingWindowSpeakerCache.class.getMethod("scheduleWindowAnalysis",
                android.content.Context.class, String.class, java.util.List.class, java.util.Set.class,
                boolean.class, java.util.Collection.class, String.class, int.class);
        assertTrue(m2.getParameterTypes().length == 8);
    }
}
