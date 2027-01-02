package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PipelineIdentityPolicyTest {

    @Test
    public void comparesEngineFamilyAndIdentities() {
        assertTrue(PipelineIdentityPolicy.sameEngineFamily(" edge ", "X", "EDGE", "Y"));
        assertTrue(PipelineIdentityPolicy.sameEngineFamily("", "Microsoft", "", " microsoft "));
        assertFalse(PipelineIdentityPolicy.sameEngineFamily("", "", "", ""));
        assertFalse(PipelineIdentityPolicy.sameEngineFamily("a", "A", "b", "B"));

        assertTrue(PipelineIdentityPolicy.sameSpeakerIdentity("id1", "a", "g", "id1", "b", "h"));
        assertFalse(PipelineIdentityPolicy.sameSpeakerIdentity("id1", "a", "g", "id2", "a", "g"));
        assertTrue(PipelineIdentityPolicy.sameSpeakerIdentity("", "a", "g", "", "a", "g"));
        assertFalse(PipelineIdentityPolicy.sameSpeakerIdentity("", "a", "g", "", "a", "h"));

        assertTrue(PipelineIdentityPolicy.sameEngineIdentity("c1", "a", "t", "c1", "b", "u"));
        assertTrue(PipelineIdentityPolicy.sameEngineIdentity("", "a", "t", "", "a", "t"));
        assertFalse(PipelineIdentityPolicy.sameEngineIdentity("", "a", "t", "", "a", "u"));
    }

    @Test
    public void joinsOnlyAdjacentAsciiWordTokens() {
        assertEquals("你好世界。", PipelineIdentityPolicy.joinMergedSegmentText("你好", "世界。"));
        assertEquals("hello world", PipelineIdentityPolicy.joinMergedSegmentText("hello", "world"));
        assertEquals("abc", PipelineIdentityPolicy.joinMergedSegmentText("", "abc"));
        assertEquals("abc", PipelineIdentityPolicy.joinMergedSegmentText("abc", null));
        assertEquals("a b", PipelineIdentityPolicy.joinMergedSegmentText("a", " b"));
        assertEquals("a-b", PipelineIdentityPolicy.joinMergedSegmentText("a", "-b"));
    }

    @Test
    public void buildsLengthPrefixedSpeakerGainKeys() {
        assertEquals("3:tts|4:edge|2:v1|1:2|3:grp|",
                PipelineIdentityPolicy.buildSpeakerGainKey("tts", "edge", true, "v1", "c1", "n1", 2, "grp"));
        assertEquals("3:tts|4:edge|2:c1|1:2|3:grp|",
                PipelineIdentityPolicy.buildSpeakerGainKey("tts", "edge", true, "", "c1", "n1", 2, "grp"));
        assertEquals("3:tts|4:edge|2:n1|1:0|0:|",
                PipelineIdentityPolicy.buildSpeakerGainKey("tts", "edge", true, null, null, "n1", 0, null));
        assertEquals("3:tts|4:edge|7:default|",
                PipelineIdentityPolicy.buildSpeakerGainKey("tts", "edge", false, "v1", "c1", "n1", 2, "grp"));
    }

    @Test
    public void classifiesHostBridgeOfflineCandidates() {
        assertTrue(PipelineIdentityPolicy.isHostBridgeOfflineCandidate("bdetts", "", "", "", true, 0, ""));
        assertTrue(PipelineIdentityPolicy.isHostBridgeOfflineCandidate("", "", "星河", "", true, 1, ""));
        assertTrue(PipelineIdentityPolicy.isHostBridgeOfflineCandidate("", "", "", "microsoft_huihui", true, 1, ""));
        assertTrue(PipelineIdentityPolicy.isHostBridgeOfflineCandidate("ms", "", "", "", false, 0, ""));
        assertTrue(PipelineIdentityPolicy.isHostBridgeOfflineCandidate("bytedance", "", "", "", true, 0, ""));
        assertFalse(PipelineIdentityPolicy.isHostBridgeOfflineCandidate("bytedance", "", "", "", true, 1, ""));
        assertFalse(PipelineIdentityPolicy.isHostBridgeOfflineCandidate("bytedance", "", "", "", false, 0, ""));
        assertFalse(PipelineIdentityPolicy.isHostBridgeOfflineCandidate("ms", "", "", "", true, 0, "https://example.com"));
        assertFalse(PipelineIdentityPolicy.isHostBridgeOfflineCandidate("local", "", "", "", true, 0, ""));
        assertFalse(PipelineIdentityPolicy.isHostBridgeOfflineCandidate(null, null, null, null, false, 0, null));
    }

    @Test
    public void classifiesOfflineBuiltInCandidates() {
        assertTrue(PipelineIdentityPolicy.isOfflineBuiltInCandidate("sherpa", "", "", "", false, 0, ""));
        assertTrue(PipelineIdentityPolicy.isOfflineBuiltInCandidate("ms", "", "", "", false, 0, ""));
        assertTrue(PipelineIdentityPolicy.isOfflineBuiltInCandidate("bdetts", "", "", "", false, 0, "https://example.com"));
        assertFalse(PipelineIdentityPolicy.isOfflineBuiltInCandidate("ms", "", "", "", false, 0, "https://example.com"));
        assertFalse(PipelineIdentityPolicy.isOfflineBuiltInCandidate("edge", "", "", "", false, 0, ""));
        assertFalse(PipelineIdentityPolicy.isOfflineBuiltInCandidate("bytedance", "", "", "", true, 1, ""));
        assertTrue(PipelineIdentityPolicy.isOfflineBuiltInCandidate("bytedance", "", "", "", true, 0, ""));
        assertFalse(PipelineIdentityPolicy.isOfflineBuiltInCandidate(null, null, null, null, false, 0, null));
    }

    @Test
    public void recognizesBlankSpeakTextGenericRolesShortCacheHintsAndXiaomi() {
        assertTrue(PipelineIdentityPolicy.isBlankSpeakText(null));
        assertTrue(PipelineIdentityPolicy.isBlankSpeakText(""));
        assertTrue(PipelineIdentityPolicy.isBlankSpeakText("  ，。！？……—（）【】  "));
        assertFalse(PipelineIdentityPolicy.isBlankSpeakText("你好，世界！"));
        assertFalse(PipelineIdentityPolicy.isBlankSpeakText("Hello."));

        assertTrue(PipelineIdentityPolicy.isGenericRoleLabel(null));
        assertTrue(PipelineIdentityPolicy.isGenericRoleLabel(""));
        assertTrue(PipelineIdentityPolicy.isGenericRoleLabel("对话"));
        assertTrue(PipelineIdentityPolicy.isGenericRoleLabel("旁白"));
        assertFalse(PipelineIdentityPolicy.isGenericRoleLabel("张三"));

        assertFalse(PipelineIdentityPolicy.shouldBlankShortCacheHints(true, "你好"));
        assertFalse(PipelineIdentityPolicy.shouldBlankShortCacheHints(false, "七个字的短句子"));
        assertTrue(PipelineIdentityPolicy.shouldBlankShortCacheHints(false, " 你好 "));
        assertFalse(PipelineIdentityPolicy.shouldBlankShortCacheHints(false, null));

        assertTrue(PipelineIdentityPolicy.isXiaomiVoiceSpeaker("Xiaomi", "", ""));
        assertTrue(PipelineIdentityPolicy.isXiaomiVoiceSpeaker("", "xinghe_female", ""));
        assertTrue(PipelineIdentityPolicy.isXiaomiVoiceSpeaker("", "", "小米星河"));
        assertFalse(PipelineIdentityPolicy.isXiaomiVoiceSpeaker("微软离线", "edge_x", "晓晓"));
        assertFalse(PipelineIdentityPolicy.isXiaomiVoiceSpeaker(null, null, null));
    }
}
