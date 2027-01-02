package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.After;
import org.junit.Test;

public class KinshipVocativeMemoryTest {

    @After
    public void tearDown() {
        KinshipVocativeMemory.clear();
    }

    @Test
    public void remembersRoleAndVoiceForVocativeTerms() {
        KinshipVocativeMemory.note("父皇，儿臣这就去办。", "《初唐》+李丽质", "v_female");
        assertEquals("李丽质", KinshipVocativeMemory.roleFor("啊！父皇您怎么来了"));
        assertEquals("v_female", KinshipVocativeMemory.voiceFor("父皇，您听我说"));
    }

    @Test
    public void ignoresSelfReferenceAndPlainMentions() {
        KinshipVocativeMemory.note("父皇，朕自有主张。", "李丽质", "v_female");
        assertNull(KinshipVocativeMemory.roleFor("父皇，朕自有主张。"));
        assertNull(KinshipVocativeMemory.roleFor("父皇，寡人知道了"));
        assertNull(KinshipVocativeMemory.roleFor("父皇驾崩之后"));
        assertNull(KinshipVocativeMemory.roleFor(null));
        assertNull(KinshipVocativeMemory.voiceFor("父皇驾崩之后"));
    }

    @Test
    public void ignoresTooShortRoleNamesAndClearsState() {
        KinshipVocativeMemory.note("母后，您来了", "李", "v_female");
        assertNull(KinshipVocativeMemory.roleFor("母后，您来了"));

        KinshipVocativeMemory.note("母后，您来了", "长孙皇后", "v_elder");
        assertEquals("长孙皇后", KinshipVocativeMemory.roleFor("母后啊，安康"));
        KinshipVocativeMemory.clear();
        assertNull(KinshipVocativeMemory.roleFor("母后啊，安康"));
        assertNull(KinshipVocativeMemory.voiceFor("母后啊，安康"));
    }
}
