package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.DialogueAttributor;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 对白归属器单测：覆盖 v27 里全部丢掉的三类形态
 * （无冒号裸对白 / 带冒号无引号 / 第一人称），以及最容易误判的键值行。
 */
public class DialogueAttributorTest {

    private static DialogueAttributor build(String... surveyLines) {
        DialogueAttributor da = new DialogueAttributor("测试书");
        for (String l : surveyLines) da.survey(l);
        da.beginAttribute();
        return da;
    }

    private static int dialogueOf(DialogueAttributor.Report r, String name) {
        DialogueAttributor.Attr a = r.byName.get(name);
        return a == null ? -1 : a.dialogue;
    }

    @Test
    public void quoteWithCueIsAttributed() {
        DialogueAttributor da = build(
                "秦寿把茶杯一放，低声道：“我不去。”",
                "陈默：随你。",
                "秦寿说，我不去。");
        da.attribute("秦寿把茶杯一放，低声道：“我不去。”");
        DialogueAttributor.Report r = da.report();
        assertEquals("引号 + 前文 cue 应归给秦寿", 1, dialogueOf(r, "秦寿"));
        assertEquals(1, r.quoteDialogue);
    }

    @Test
    public void colonWithoutQuoteIsAttributed() {
        DialogueAttributor da = build("陈默：随你。", "秦寿：我不去。", "陈默：行。");
        da.attribute("陈默：随你。");
        da.attribute("秦寿：我不去。");
        DialogueAttributor.Report r = da.report();
        assertEquals(1, dialogueOf(r, "陈默"));
        assertEquals(1, dialogueOf(r, "秦寿"));
        assertEquals(2, r.colonDialogue);
        assertEquals(2, r.attributed);
    }

    @Test
    public void bareCueWithoutColonOrQuoteIsAttributed() {
        DialogueAttributor da = build("秦寿说，我不去。", "秦寿道，明天再说。", "陈默问，为什么。");
        da.attribute("秦寿说，我不去。");
        da.attribute("陈默问，为什么。");
        DialogueAttributor.Report r = da.report();
        assertEquals(1, dialogueOf(r, "秦寿"));
        assertEquals(1, dialogueOf(r, "陈默"));
        assertEquals(2, r.bareDialogue);
    }

    @Test
    public void headerLinesAreNotDialogue() {
        DialogueAttributor da = build("时间：2024年3月", "地点：云城", "备注：无", "陈默：到了。");
        da.attribute("时间：2024年3月");
        da.attribute("地点：云城");
        da.attribute("备注：无");
        DialogueAttributor.Report r = da.report();
        assertEquals("键值行不能算对白", 0, r.dialogueTotal);
    }

    @Test
    public void twoSpeakerAlternationFillsUnmarkedQuotes() {
        DialogueAttributor da = build(
                "秦寿：你来了。", "陈默：嗯。", "秦寿：坐。", "陈默：好。");
        da.attribute("秦寿：你来了。");
        da.attribute("陈默：嗯。");
        da.attribute("秦寿：坐。");
        // 无标记引号：应交给“非上一句说话人”
        da.attribute("“好。”");
        DialogueAttributor.Report r = da.report();
        assertEquals("陈默先有 1 句冒号对白，再加交替的 1 句", 2, dialogueOf(r, "陈默"));
        assertEquals(2, dialogueOf(r, "秦寿"));
        assertEquals(4, r.dialogueTotal);
        assertEquals(4, r.attributed);
    }

    @Test
    public void firstPersonQuotesGoToPov() {
        DialogueAttributor da = new DialogueAttributor("测试书");
        // 第一人称叙述：以“我”开头的行占多数，且给出“我叫X”
        String[] lines = {
                "我叫陈默，今年二十七。",
                "我推开门，屋里没人。",
                "我坐下，点了一支烟。",
                "“你是谁？”那人问。",
                "“我是陈默。”我答。",
        };
        for (String l : lines) da.survey(l);
        da.beginAttribute();
        for (String l : lines) da.attribute(l);
        DialogueAttributor.Report r = da.report();
        assertTrue("应判定为第一人称", r.firstPerson);
        assertEquals("陈默", r.povName);
        assertEquals("“我是陈默。”应归 POV", 1, dialogueOf(r, "陈默"));
        assertEquals(1, r.povAttributed);
    }

    @Test
    public void unresolvedFirstPersonDoesNotMisassign() {
        DialogueAttributor da = new DialogueAttributor("测试书");
        String[] lines = {
                "我推开门。",
                "我坐下。",
                "“走吧。”我说。",
        };
        for (String l : lines) da.survey(l);
        da.beginAttribute();
        for (String l : lines) da.attribute(l);
        DialogueAttributor.Report r = da.report();
        assertTrue(r.firstPerson);
        assertEquals("没有“我叫X”就不要瞎认", "", r.povName);
        assertEquals("未识别 POV 时不硬塞给任何人", 0, r.attributed);
        assertEquals(1, r.dialogueTotal);
    }

    @Test
    public void narrationAcrossLinesResolvesNextQuote() {
        DialogueAttributor da = build("秦寿：来了。", "陈默：嗯。", "秦寿：坐。");
        da.attribute("秦寿：来了。");
        da.attribute("陈默：嗯。");
        da.attribute("秦寿：坐。");
        da.attribute("秦寿把烟按灭在缸里，抬起眼。");
        da.attribute("“坐吧。”");
        DialogueAttributor.Report r = da.report();
        assertEquals("跨行叙述里的最近说话人应生效", 3, dialogueOf(r, "秦寿"));
        assertEquals(4, r.dialogueTotal);
        assertEquals(4, r.attributed);
    }

    @Test
    public void reportRateIsSane() {
        DialogueAttributor da = build("秦寿：一。", "陈默：二。");
        da.attribute("秦寿：一。");
        da.attribute("陈默：二。");
        da.attribute("远处传来一声闷响。");
        DialogueAttributor.Report r = da.report();
        assertEquals(2, r.dialogueTotal);
        assertEquals(2, r.attributed);
        assertEquals(1.0d, r.attributionRate(), 0.0001d);
        assertNotNull(r.byName);
    }

    // ---------------- 回归：POV 劫持与“说话动作当人名”（v28.1） ----------------

    @Test
    public void thirdPersonSelfIntroDoesNotHijackMe() {
        String intro = "秦寿：我是长乐乡的人。";
        String other = "贾蓉冷笑：“我可怜的寿儿！”";
        DialogueAttributor da = build(intro, other);
        da.attribute(intro);
        da.attribute(other);
        DialogueAttributor.Report r = da.report();
        assertEquals("第三人称里的自我介绍不能把全书判成第一人称", false, r.firstPerson);
        assertEquals("没有确认第一人称就不许有 POV", "", r.povName);
        assertEquals("带“我”的台词仍归显式说话人", 1, dialogueOf(r, "贾蓉"));
        assertEquals("不能被自我介绍者劫走", 1, dialogueOf(r, "秦寿"));
    }

    @Test
    public void supportingCastQuoteWithMeGoesToCueOwner() {
        String pov = "我叫陈默。";
        String other = "苏晴冷笑：“我才不管你。”";
        DialogueAttributor da = build(pov, "我推开门。", other);
        da.attribute(pov);
        da.attribute(other);
        DialogueAttributor.Report r = da.report();
        assertTrue(r.firstPerson);
        assertEquals("陈默", r.povName);
        assertEquals("配角的“我”不能被主角抢走", 1, dialogueOf(r, "苏晴"));
        assertEquals("主角本轮没说话", 0, dialogueOf(r, "陈默"));
    }

    @Test
    public void trailingQuietCueAfterQuoteIsAttributed() {
        String line = "“我才不管你。”苏晴冷笑。";
        DialogueAttributor da = build("苏晴：别走。", "秦寿：我不走。", line);
        da.attribute("苏晴：别走。");
        da.attribute("秦寿：我不走。");
        da.attribute(line);
        DialogueAttributor.Report r = da.report();
        assertEquals("引号后的“X冷笑”要认出来", 2, dialogueOf(r, "苏晴"));
    }

    @Test
    public void speechVerbIsNotPartOfName() {
        String line = "苏晴冷笑：“我才不管你。”";
        DialogueAttributor da = build(line, "苏晴：别走。");
        da.attribute(line);
        DialogueAttributor.Report r = da.report();
        assertEquals("“冷笑”不能被吞进人名", null, r.byName.get("苏晴冷笑"));
        assertEquals(1, dialogueOf(r, "苏晴"));
    }
}
