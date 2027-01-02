package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.DialogueSceneMemory;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/** fix136：AI 归因延迟绑定到已规划段落。 */
public class Fix136LateBindingTest {

    @Test
    public void applyLateBindingRefreshesRecentSegmentAndSceneMemory() {
        DialogueSceneMemory.clearAll();
        String text = "“贫道听着，秦某尽管放马过来！”";
        DialogueContextTracker.noteSegment(text, "", "对话", "dialogue", "");
        DialogueContextTracker.applyLateBinding(null, text, "", "老道", "老道音色", "秦寿");

        List<DialogueContextTracker.RecentSegment> recent = DialogueContextTracker.getRecentSegments();
        assertNotNull(recent);
        DialogueContextTracker.RecentSegment hit = null;
        for (DialogueContextTracker.RecentSegment s : recent) {
            if (text.equals(s.text)) {
                hit = s;
                break;
            }
        }
        assertNotNull(hit);
        assertEquals("老道", hit.role);
        assertEquals("老道音色", hit.voice);
        assertEquals("秦寿", hit.addressee);
        assertNotNull(DialogueSceneMemory.lastTurn(""));
        assertEquals("老道", DialogueSceneMemory.lastTurn("").speaker);
    }
}