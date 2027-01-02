package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DialogueTurnPolicyTest {

    @Test
    public void detectsReportAndAddressOpenings() {
        assertTrue(DialogueTurnPolicy.isAddressOrReportOpening("启禀陛下，此事不妥。"));
        assertTrue(DialogueTurnPolicy.isAddressOrReportOpening("“皇上，微臣不敢。”"));
        assertTrue(DialogueTurnPolicy.isAddressOrReportOpening("这，皇上，微臣没试过。"));
        assertTrue(DialogueTurnPolicy.isAddressOrReportOpening("秦爱卿，此事你怎么看？"));
        assertFalse(DialogueTurnPolicy.isAddressOrReportOpening("今日天气不错。"));
        assertFalse(DialogueTurnPolicy.isAddressOrReportOpening(null));
        assertFalse(DialogueTurnPolicy.isAddressOrReportOpening("“”"));
    }

    @Test
    public void detectsHypotheticalNarration() {
        assertTrue(DialogueTurnPolicy.isHypotheticalNarration("要是李世民在这里，事情就难办了。"));
        assertTrue(DialogueTurnPolicy.isHypotheticalNarration("“如果明天不下雨，我们就出发。"));
        assertFalse(DialogueTurnPolicy.isHypotheticalNarration("李世民点了点头。"));
        assertFalse(DialogueTurnPolicy.isHypotheticalNarration("   "));
    }

    @Test
    public void detectsDeferentialRepliesAndInnerThoughtCues() {
        assertTrue(DialogueTurnPolicy.isDeferentialReply("“是！师父。”"));
        assertTrue(DialogueTurnPolicy.isDeferentialReply("“遵命！”"));
        assertTrue(DialogueTurnPolicy.isDeferentialReply("属下明白，大人。"));
        assertFalse(DialogueTurnPolicy.isDeferentialReply("“是！师父今天有点晚了。”"));
        assertFalse(DialogueTurnPolicy.isDeferentialReply(null));
        assertFalse(DialogueTurnPolicy.isDeferentialReply("   "));

        assertTrue(DialogueTurnPolicy.isInnerThoughtCue("他心中暗道："));
        assertTrue(DialogueTurnPolicy.isInnerThoughtCue("赵明远心想，"));
        assertTrue(DialogueTurnPolicy.isInnerThoughtCue("很长的一段旁白" + "甲".repeat(30) + "暗忖"));
        assertFalse(DialogueTurnPolicy.isInnerThoughtCue("赵明远说道："));
        assertFalse(DialogueTurnPolicy.isInnerThoughtCue(null));
        assertFalse(DialogueTurnPolicy.isInnerThoughtCue("   "));
    }

    @Test
    public void detectsSameSpeakerExclamationRun() {
        assertFalse(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun("太好啦！", "真好呀！"));
        assertTrue(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun("这高度真吓人！", "比山还高得多！"));
        assertFalse(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun("这高度真吓人，真的！", "比山还高得多！"));
        assertFalse(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun("这高度真吓人！", "明白，我这就去！"));
        assertFalse(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun("这高度真吓人。", "比山还高得多。"));
        assertFalse(DialogueTurnPolicy.looksLikeSameSpeakerExclamationRun(null, null));
    }
}
