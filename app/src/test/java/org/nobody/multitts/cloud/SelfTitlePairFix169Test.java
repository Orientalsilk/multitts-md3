package org.nobody.multitts.cloud;

import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SelfTitlePairFix169Test {
    @Test
    public void strongSelfTitlesAreRecognized() {
        assertTrue(DialogueContextTracker.isStrongSelfTitleCue("“嗯，没事了，你先回家吧，本将军只是…”"));
        assertTrue(DialogueContextTracker.isStrongSelfTitleCue("“本官自有主张！”"));
        assertFalse(DialogueContextTracker.isStrongSelfTitleCue("“本夫人可以教那些孩童打架！”"));
    }
}
