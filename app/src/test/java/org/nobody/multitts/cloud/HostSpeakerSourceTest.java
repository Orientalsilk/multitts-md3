package org.nobody.multitts.cloud;

import org.junit.Test;

import static org.junit.Assert.*;

/** fix147：宿主 f/e 来源分类的纯 JVM 回归。 */
public class HostSpeakerSourceTest {

    @Test
    public void testLanguageTagWinsEvenWhenVoicePresent() {
        assertEquals(HostSpeakerSource.Source.LANGUAGE_TAG,
                HostSpeakerSource.classify("lang:zh", "af_heart", false));
        assertEquals(HostSpeakerSource.Source.LANGUAGE_TAG,
                HostSpeakerSource.classify(" LANG:en ", null, true));
        assertTrue(HostSpeakerSource.isIgnored(HostSpeakerSource.Source.LANGUAGE_TAG));
    }

    @Test
    public void testEmptyAndRuleClassification() {
        assertEquals(HostSpeakerSource.Source.NONE,
                HostSpeakerSource.classify(null, "  ", false));
        assertEquals(HostSpeakerSource.Source.HOST_RULE,
                HostSpeakerSource.classify("李世民", "voice_li", true));
        assertTrue(HostSpeakerSource.isUserRule(HostSpeakerSource.Source.HOST_RULE));
        assertFalse(HostSpeakerSource.isCandidateOnly(HostSpeakerSource.Source.HOST_RULE));
    }

    @Test
    public void testNonRuleExplicitIsCandidateOnly() {
        assertEquals(HostSpeakerSource.Source.HOST_NER,
                HostSpeakerSource.classify("长孙冲", "voice_zhang", false));
        assertEquals(HostSpeakerSource.Source.HOST_NER,
                HostSpeakerSource.classify(null, "voice_zhang", false));
        assertEquals(HostSpeakerSource.Source.HOST_NER,
                HostSpeakerSource.classify("长孙冲", null, true));
        assertTrue(HostSpeakerSource.isCandidateOnly(HostSpeakerSource.Source.HOST_NER));
        assertFalse(HostSpeakerSource.isUserRule(HostSpeakerSource.Source.HOST_NER));
    }
}