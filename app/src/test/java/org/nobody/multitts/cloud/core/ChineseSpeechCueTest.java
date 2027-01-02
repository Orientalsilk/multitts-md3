package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.regex.Pattern;

import org.junit.Test;

public class ChineseSpeechCueTest {

    @Test
    public void nameCueRegexMatchesLongCuesBeforeSingleCharacters() {
        String regex = ChineseSpeechCue.nameCueRegex();
        Pattern p = Pattern.compile(regex);
        assertTrue(p.matcher("低声道").matches());
        assertTrue(p.matcher("轻声说").matches());
        assertTrue(p.matcher("冷笑一声").matches());
        assertTrue(p.matcher("道").matches());

        int longIdx = regex.indexOf("\\Q低声道\\E");
        int shortIdx = regex.indexOf("\\Q道\\E");
        assertTrue(longIdx >= 0 && shortIdx > longIdx);

        String sentence = "他低声道：走吧";
        java.util.regex.Matcher m = p.matcher(sentence);
        assertTrue(m.find());
        assertTrue(longIdx >= 0 && "低声道".length() == m.end() - m.start());
    }

    @Test
    public void anonymousTitlesTrimAndExactMatchOnly() {
        assertTrue(ChineseSpeechCue.isAnonymousTitle("师兄"));
        assertTrue(ChineseSpeechCue.isAnonymousTitle("  掌柜 "));
        assertFalse(ChineseSpeechCue.isAnonymousTitle("师兄大人"));
        assertFalse(ChineseSpeechCue.isAnonymousTitle("李素"));
        assertFalse(ChineseSpeechCue.isAnonymousTitle(null));
        assertFalse(ChineseSpeechCue.isAnonymousTitle(""));
    }

    @Test
    public void cueListKeepsCommonSpeechVerbs() {
        boolean foundSay = false;
        boolean foundShout = false;
        for (String cue : ChineseSpeechCue.CUES) {
            if ("说道".equals(cue)) foundSay = true;
            if ("怒喝道".equals(cue)) foundShout = true;
        }
        assertTrue(foundSay);
        assertTrue(foundShout);
    }
}
