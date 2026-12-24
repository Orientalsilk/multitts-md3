package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** fix140：旁白高频人名补捞 + 拒绝地点名当说话人。 */
public class Fix140DiscoveredRoleNamesTest {

    @Before
    public void setUp() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList(
                "秦寿", "钱羽馨", "武媚娘", "长乐乡"));
    }

    @After
    public void tearDown() {
        DialogueContextTracker.setRoleLibraryForTest(null);
        DialogueContextTracker.reset();
    }

    @Test
    public void frequentNarrationNameIsDiscovered() {
        Set<String> names = DialogueContextTracker.discoverRoleNamesForTest(Arrays.asList(
                "李漱德意洋洋打断李慎的话，伸出手讨环债务。",
                "李漱不容置疑地一挥手，打断了李治的话。",
                "李漱德意洋洋一手揪着旺财，驱赶旺财去追。",
                "逐狼狈逃窜的李治和李慎，皇宫侍卫们见到这个画面。",
                "李漱一声放火，把秦寿吓了一跳。",
                "李漱身后的皇宫侍卫们更是惨不忍睹。"));
        assertTrue(names.contains("李漱"));
        assertFalse(names.contains("长乐乡"));
    }

    @Test
    public void placeNameNeverBecomesSpeakerEvenIfInLibrary() {
        assertNull(DialogueContextTracker.resolveTrustedRoleForVoiceForTest("长乐乡"));
    }

    @Test
    public void discoveredNameCanAttributePrecedingNarration() {
        DialogueContextTracker.discoverRoleNamesForTest(Arrays.asList(
                "李漱德意洋洋打断李慎的话。",
                "李漱不容置疑地一挥手。",
                "李漱德意洋洋一手揪着旺财。",
                "李漱一声放火，把秦寿吓了一跳。"));
        assertEquals("李漱", DialogueContextTracker.inferPrecedingNarrationSubject(
                "李漱德意洋洋一手揪着旺财，驱赶旺财去追。",
                "“跑啊，看你们今儿跑哪去？跑快点，本宫追上来了！”"));
        assertEquals("李漱", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("李漱"));
    }
}