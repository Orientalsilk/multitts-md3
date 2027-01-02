package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.ContextProsodyAnalyzer;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

/** Legado 主导、MultiTTS 从属发声协议的纯 JVM 回归测试。 */
public class LegadoSlaveProtocolTest {

    @Test
    public void roleTypeControlsNarrationFlag() {
        CallerProtocol.Request character = CallerProtocol.fromFields(
                "voice-1", "林黛玉", "character", "cheerful",
                true, 0, "", "");
        assertTrue(character.slave);
        assertFalse(character.isNarration());
        assertEquals("林黛玉", character.roleName);

        CallerProtocol.Request thought = CallerProtocol.fromFields(
                "voice-1", "林黛玉", "thought", "whispering",
                true, 0, "", "");
        assertFalse(thought.isNarration());

        CallerProtocol.Request narrator = CallerProtocol.fromFields(
                "voice-2", "旁白", "narrator", "neutral",
                true, 0, "", "");
        assertTrue(narrator.isNarration());

        CallerProtocol.Request unknown = CallerProtocol.fromFields(
                "voice-2", "", "unknown", "",
                false, 0, "", "");
        assertTrue(unknown.isNarration());
    }

    @Test
    public void callerBookNameIsCarriedBySlaveRequest() {
        CallerProtocol.Request withBook = CallerProtocol.fromFields(
                "voice-1", "角色", "character", "",
                true, 0, "", "", "贞观大闲人");
        assertTrue(withBook.slave);
        assertEquals("贞观大闲人", withBook.bookName);

        CallerProtocol.Request legacy = CallerProtocol.fromFields(
                "voice-1", "角色", "character", "",
                true, 0, "", "");
        assertEquals("", legacy.bookName);
    }

    @Test
    public void callerEmotionMapsToProsodyAndProviderHints() {
        ContextProsodyAnalyzer.EmotionProfile happy = CallerProtocol.emotionProfile("cheerful");
        assertEquals("cheerful", happy.styleHint);
        assertTrue(happy.speedDelta > 0f);
        assertTrue(happy.pitchDelta > 0f);

        ContextProsodyAnalyzer.EmotionProfile sad = CallerProtocol.emotionProfile("悲伤");
        assertEquals("sad", sad.styleHint);
        assertTrue(sad.speedDelta < 0f);

        ContextProsodyAnalyzer.EmotionProfile whisper = CallerProtocol.emotionProfile("whisper");
        assertEquals("whisper", whisper.styleHint);
        assertTrue(whisper.speedDelta < 0f);

        assertEquals(ContextProsodyAnalyzer.NEUTRAL, CallerProtocol.emotionProfile("neutral"));
        assertEquals(ContextProsodyAnalyzer.NEUTRAL, CallerProtocol.emotionProfile("not-an-emotion"));
    }

    @Test
    public void emotionProfileUsesCallerStyleAndAppendsInstruction() {
        CallerProtocol.Request req = CallerProtocol.fromFields(
                "voice-1", "角色", "character", "sad",
                true, 0, "gentle", "角色性格：外冷内热");
        ContextProsodyAnalyzer.EmotionProfile profile = CallerProtocol.emotionProfile(req);
        assertEquals("gentle", profile.styleHint);
        assertTrue(profile.instructionHint.contains("伤感"));
        assertTrue(profile.instructionHint.contains("外冷内热"));
        assertTrue(profile.speedDelta < 0f);
    }

    @Test
    public void explicitZeroPauseIsPreservedAsCallerOwned() {
        CallerProtocol.Request zero = CallerProtocol.fromFields(
                "voice-1", "角色", "character", "",
                true, 0, "", "");
        assertTrue(zero.hasPause);
        assertEquals(0, zero.pauseAfterMs);

        CallerProtocol.Request negative = CallerProtocol.fromFields(
                "voice-1", "角色", "character", "",
                true, -20, "", "");
        assertEquals(0, negative.pauseAfterMs);

        CallerProtocol.Request huge = CallerProtocol.fromFields(
                "voice-1", "角色", "character", "",
                true, 99999, "", "");
        assertEquals(5000, huge.pauseAfterMs);
    }

    @Test
    public void singlePlanUsesCallerRoleNameAndNarrationInsteadOfVoiceName() {
        DirectTtsPipeline.HostParams host = new DirectTtsPipeline.HostParams();
        host.text = "宝玉，你来了。";
        host.speed = 54f;
        host.pitch = 47f;
        Speaker speaker = new Speaker();
        speaker.name = "女青年-晓晓";
        speaker.speed = 1.2f;
        speaker.pitch = 1.1f;
        Engine engine = new Engine("edgetts", "Edge");

        CallerProtocol.Request caller = CallerProtocol.fromFields(
                "女青年-晓晓", "林黛玉", "character", "cheerful",
                true, 0, "", "");
        DirectTtsPipeline.SegmentPlan plan =
                DirectTtsPipeline.buildSinglePlan(host, speaker, engine, caller);
        assertEquals("从属单音色", plan.modeLabel);
        assertEquals("林黛玉", plan.roleName);
        assertFalse(plan.isNarration);
        assertNotNull(plan.caller);
        assertTrue(plan.caller.slave);

        CallerProtocol.Request narration = CallerProtocol.fromFields(
                "旁白音色", "旁白", "narrator", "",
                true, 0, "", "");
        DirectTtsPipeline.SegmentPlan narrationPlan =
                DirectTtsPipeline.buildSinglePlan(host, speaker, engine, narration);
        assertEquals("旁白", narrationPlan.roleName);
        assertTrue(narrationPlan.isNarration);
    }

    @Test
    public void slaveModeDisablesMultiTtsPunctuationProsody() {
        PunctuationProsody.Profile slave = DirectTtsPipeline.resolvePunctuationProfile(
                true, null, "太好了！！！", false);
        assertTrue(slave.isNeutral());
        assertEquals(0f, slave.speedDelta, 0.001f);
        assertEquals(0f, slave.pitchDelta, 0.001f);
        assertEquals(0, slave.pauseMs);

        PunctuationProsody.Profile legacy = DirectTtsPipeline.resolvePunctuationProfile(
                false, null, "太好了！！！", false);
        assertFalse(legacy.isNeutral());
        assertTrue(legacy.speedDelta > 0f);
        assertTrue(legacy.pitchDelta > 0f);
    }

    @Test
    public void slaveShortUtteranceCacheKeepsEmotionAndPerformance() {
        assertFalse(DirectTtsPipeline.shouldBlankShortCacheHints(true, "好。"));
        assertTrue(DirectTtsPipeline.shouldBlankShortCacheHints(false, "好。"));

        CallerProtocol.Request angry = CallerProtocol.fromFields(
                "voice-1", "角色", "character", "angry",
                true, 0, "", "");
        CallerProtocol.Request whisper = CallerProtocol.fromFields(
                "voice-1", "角色", "character", "whisper",
                true, 0, "", "");
        assertFalse(DirectTtsPipeline.callerCacheKeySuffix(angry)
                .equals(DirectTtsPipeline.callerCacheKeySuffix(whisper)));
    }

    @Test
    public void slaveModeForcesNeutralPostProcessVolumeScale() {
        assertEquals(1.0f, AudioPostProcessCallback.effectiveVolumeScale(true, 2.5f), 0.001f);
        assertEquals(2.5f, AudioPostProcessCallback.effectiveVolumeScale(false, 2.5f), 0.001f);
        assertEquals(3.0f, AudioPostProcessCallback.effectiveVolumeScale(false, 9.0f), 0.001f);
    }

    @Test
    public void clearRemovesCurrentRequestContext() throws Exception {
        java.lang.reflect.Field field = CallerProtocol.class.getDeclaredField("CURRENT");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        ThreadLocal<CallerProtocol.Request> current =
                (ThreadLocal<CallerProtocol.Request>) field.get(null);
        current.set(CallerProtocol.fromFields(
                "voice-1", "角色", "character", "sad",
                true, 0, "", ""));
        assertNotNull(CallerProtocol.current());
        assertTrue(CallerProtocol.isSlaveMode());

        CallerProtocol.clear();
        assertNull(CallerProtocol.current());
        assertFalse(CallerProtocol.isSlaveMode());
    }

    @Test
    public void legacySinglePlanStaysNarrationAndHasNoCaller() {
        DirectTtsPipeline.HostParams host = new DirectTtsPipeline.HostParams();
        host.text = "旧路径";
        Speaker speaker = new Speaker();
        speaker.name = "默认音色";
        DirectTtsPipeline.SegmentPlan plan =
                DirectTtsPipeline.buildSinglePlan(host, speaker, new Engine("x", "x"), null);
        assertEquals("默认音色", plan.roleName);
        assertEquals("单音色", plan.modeLabel);
        assertTrue(plan.isNarration);
        assertNull(plan.caller);
    }
}