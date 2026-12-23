package org.nobody.multitts.cloud;

import org.junit.Test;

import org.nobody.multitts.tts.engine.Engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * fix116：双人交替自配对、第一人称性别线索、通用对话自有兜底与离线降级同引擎回归。
 */
public class Fix116DialogueOfflineTest {

    @Test
    public void repeatedSpeakerDoesNotCreateSelfPair() {
        DialogueContextTracker.reset();
        DialogueContextTracker.recordActiveSpeakerForTest("voiceA", "程处默");
        DialogueContextTracker.recordActiveSpeakerForTest("voiceA", "程处默");
        assertEquals("voiceA|-|voiceA", DialogueContextTracker.alternationStateForTest());

        DialogueContextTracker.recordActiveSpeakerForTest("voiceB", "程咬金");
        assertEquals("voiceB|voiceA|voiceB", DialogueContextTracker.alternationStateForTest());

        DialogueContextTracker.recordActiveSpeakerForTest("voiceA", "程处默");
        assertEquals("voiceA|voiceB|voiceA", DialogueContextTracker.alternationStateForTest());
        assertEquals("voiceB", DialogueContextTracker.inferNextSpeaker());
        DialogueContextTracker.reset();
    }

    @Test
    public void selfGenderCueRecognizesFemaleAndMaleClaims() {
        assertEquals("female", DialogueContextTracker.inferSelfGenderCue("你娘我觉得孙老山说的有理。"));
        assertEquals("female", DialogueContextTracker.inferSelfGenderCue("“老娘今天就不走了！”"));
        assertEquals("female", DialogueContextTracker.inferSelfGenderCue("本夫人说话算数"));
        assertEquals("male", DialogueContextTracker.inferSelfGenderCue("你爹我还能骗你不成"));
        assertEquals("male", DialogueContextTracker.inferSelfGenderCue("为父自有安排"));
        assertEquals("", DialogueContextTracker.inferSelfGenderCue("孙老山，你过来一下"));
    }

    @Test
    public void genericDialogueFallbackReusesCleanPairInsteadOfHostPool() {
        DialogueContextTracker.reset();
        DialogueContextTracker.recordActiveSpeakerForTest("voiceA", "程处默");
        DialogueContextTracker.recordActiveSpeakerForTest("voiceB", "程咬金");
        DialogueContextTracker.recordActiveSpeakerForTest("voiceB", "程咬金");
        String suggested = DialogueContextTracker.suggestDialogueFallbackVoice(null, "随便一句没有角色名的对白");
        assertEquals("voiceA", suggested);
        DialogueContextTracker.reset();
    }

    @Test
    public void offlineFallbackSkipsSameFailedEngineFamily() {
        Engine ms1 = new Engine("ms", "Microsoft");
        Engine ms2 = new Engine("ms", "微软语音");
        Engine xiaomi = new Engine("xiaomi", "小米语音");
        assertTrue(DirectTtsPipeline.sameEngineFamily(ms1, ms2));
        assertFalse(DirectTtsPipeline.sameEngineFamily(ms1, xiaomi));
        assertFalse(DirectTtsPipeline.sameEngineFamily(null, xiaomi));
    }

    @Test
    public void hostBridgeOwnAvailabilityRejectsBlankVoice() {
        assertFalse(HostBridge.isVoiceAvailable(null, null));
        assertFalse(HostBridge.isVoiceAvailable(null, "  "));
    }
}
