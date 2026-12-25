package org.nobody.multitts.cloud;

import org.junit.Test;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SelfTitlePairFix169Test {
    @Test
    public void strongSelfTitlesAreRecognized() {
        assertTrue(DialogueContextTracker.isStrongSelfTitleCue("“嗯，没事了，你先回家吧，本将军只是…”"));
        assertTrue(DialogueContextTracker.isStrongSelfTitleCue("“本官自有主张！”"));
        assertFalse(DialogueContextTracker.isStrongSelfTitleCue("“本夫人可以教那些孩童打架！”"));
    }

    @Test
    public void explicitNarrationBeatsStrongSelfTitlePair() {
        assertEquals("秦寿", DialogueContextTracker.chooseNarratedOrStrongPair(
                "秦寿", "星河", "刘仁轨", "老年孙憨厚"));
    }

    @Test
    public void strongPairOnlyOverridesWhenNarrationPickedLastPairMember() {
        assertEquals("秦寿", DialogueContextTracker.chooseNarratedOrStrongPair(
                "斐玉", "斐玉音色", "秦寿", "斐玉音色"));
        assertEquals("秦寿", DialogueContextTracker.chooseNarratedOrStrongPair(
                null, null, "秦寿", "斐玉音色"));
        assertEquals("斐玉", DialogueContextTracker.chooseNarratedOrStrongPair(
                "斐玉", "另一音色", "秦寿", "斐玉音色"));
    }

    @Test
    public void sharedVoiceStillResolvesEachPairSlot() {
        Map<String, String> map = new HashMap<>();
        map.put("韦小豹", "老年孙憨厚");
        map.put("喻敨", "老年孙憨厚");
        map.put("老年孙憨厚", "老年孙憨厚");
        assertEquals("韦小豹", DialogueContextTracker.pairRoleForVoice(
                "老年孙憨厚", "老年孙憨厚", "韦小豹", "中年男阿龙", "喻敨", map));
        assertEquals("喻敨", DialogueContextTracker.pairRoleForVoice(
                "老年孙憨厚", "中年男阿龙", "韦小豹", "老年孙憨厚", "喻敨", map));
    }
}
