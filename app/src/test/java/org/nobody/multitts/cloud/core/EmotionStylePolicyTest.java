package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class EmotionStylePolicyTest {

    @Test
    public void mapsEmotionsToProviderStyles() {
        assertEquals("小声", EmotionStylePolicy.mapEmotionToMimoStyle("whisper"));
        assertEquals("开心", EmotionStylePolicy.mapEmotionToMimoStyle("cheerful"));
        assertEquals("", EmotionStylePolicy.mapEmotionToMimoStyle("neutral"));
        assertEquals("", EmotionStylePolicy.mapEmotionToMimoStyle(null));

        assertEquals("whispering", EmotionStylePolicy.mapEmotionToAzureStyle("whisper"));
        assertEquals("excited", EmotionStylePolicy.mapEmotionToAzureStyle("surprised"));
        assertEquals("sad", EmotionStylePolicy.mapEmotionToAzureStyle("sad"));
        assertEquals("", EmotionStylePolicy.mapEmotionToAzureStyle("unknown"));

        assertEquals("happy", EmotionStylePolicy.mapEmotionToVolcStyle("cheerful"));
        assertEquals("scared", EmotionStylePolicy.mapEmotionToVolcStyle("fearful"));
        assertEquals("", EmotionStylePolicy.mapEmotionToVolcStyle("whisper"));
        assertEquals("", EmotionStylePolicy.mapEmotionToVolcStyle(null));
    }
}
