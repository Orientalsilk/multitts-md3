package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

/**
 * fillDialogueRuns 的反射层回归：用带 b/c/d/e/f 公有字段的假段落，
 * 直接跑真实块切分 + 回写逻辑。光测纯函数 planDialogueRunFill 是拦不住这些问题的。
 */
public class DialogueRunFillIntegrationTest {

    /** 与宿主 R6/p 段落同构：b=是否对话，c=忽略宿主给的角色，d=文本，e=音色，f=角色标签。 */
    public static class Seg {
        public boolean b;
        public boolean c;
        public String d;
        public String e;
        public String f;

        Seg(boolean dialogue, String text, String voice) {
            this.b = dialogue;
            this.d = text;
            this.e = voice;
        }
    }

    private static List<Object> segs(Object... items) {
        List<Object> list = new ArrayList<>();
        for (Object o : items) list.add(o);
        return list;
    }

    @Test
    public void shortNarrationGapKeepsFollowingDialogue() {
        // 对话0 + 短旁白1 + 对话2：以前 cursor+=2 会把对话2 整句漏掉，len<2 直接不补
        List<Object> list = segs(
                new Seg(true, "“你来了。”", null),
                new Seg(false, "侯军冷笑", null),
                new Seg(true, "“嗯。”", null));
        int n = DialogueContextTracker.fillDialogueRunsCore(
                list, Seg.class, null, "测试书", "V_A", "V_B", false);
        assertEquals(2, n);
        assertEquals("V_A", ((Seg) list.get(0)).e);
        assertEquals("V_B", ((Seg) list.get(2)).e);
        // 旁白不能被写成对话
        assertEquals(false, ((Seg) list.get(1)).b);
    }

    @Test
    public void rejectedHostVoiceIsNotTreatedAsConfirmed() {
        Seg d0 = new Seg(true, "“混账！”", "V_BAD");
        d0.c = true;                       // 主循环已否决这个说话人
        List<Object> list = segs(
                d0,
                new Seg(false, "侯军一皱眉", null),
                new Seg(true, "“滚。”", null));
        int n = DialogueContextTracker.fillDialogueRunsCore(
                list, Seg.class, null, "测试书", "V_A", "V_B", false);
        assertEquals(2, n);
        assertNotEquals("V_BAD", ((Seg) list.get(0)).e);
        assertEquals("V_A", ((Seg) list.get(0)).e);
        assertEquals("V_B", ((Seg) list.get(2)).e);
        assertEquals(false, ((Seg) list.get(0)).c);   // 补位后要放开忽略标记
    }

    @Test
    public void tailAnchorDoesNotLeakIntoSecondBlock() {
        String longNarration = "这一日长安城内外戒严，禁军自朱雀门一直排到明德门，"
                + "沿街百姓被驱到两侧廊下，谁也不敢抬头多看一眼，气氛压抑得让人喘不上气来。";
        List<Object> list = segs(
                new Seg(true, "“一。”", null),
                new Seg(true, "“二。”", null),
                new Seg(true, "“三。”", null),
                new Seg(true, "“四。”", null),
                new Seg(false, longNarration, null),
                new Seg(true, "“五。”", null),
                new Seg(true, "“六。”", null),
                new Seg(true, "“七。”", null),
                new Seg(true, "“八。”", null));
        int n = DialogueContextTracker.fillDialogueRunsCore(
                list, Seg.class, null, "测试书", "V_A", "V_B", true);
        assertEquals(8, n);
        // 第一块有块尾锚点 → 从后往前：最后一句落在 A，首句是 B
        assertEquals("V_B", ((Seg) list.get(0)).e);
        assertEquals("V_A", ((Seg) list.get(3)).e);
        // 第二块不能再继承块尾方向 → 从前往后：首句是 A
        assertEquals("V_A", ((Seg) list.get(5)).e);
    }

    @Test
    public void chapterTitleDoesNotSpliceTwoChapters() {
        List<Object> list = segs(
                new Seg(true, "“上一章最后一句。”", null),
                new Seg(false, "第十章 长安", null),
                new Seg(true, "“下一章第一句。”", null));
        int n = DialogueContextTracker.fillDialogueRunsCore(
                list, Seg.class, null, "测试书", "V_A", "V_B", false);
        assertEquals(0, n);
        assertNull(((Seg) list.get(2)).e);
    }

    @Test
    public void singleDialogueBlockIsLeftAlone() {
        List<Object> list = segs(
                new Seg(true, "“就一句。”", null),
                new Seg(false, "很长的一段旁白，长度明显超过六十个字，用来把前后两个对白块隔开，"
                        + "这样它们就不会被当成同一个块拼接在一起了，测试也就不受跨度影响。", null));
        int n = DialogueContextTracker.fillDialogueRunsCore(
                list, Seg.class, null, "测试书", "V_A", "V_B", false);
        assertEquals(0, n);
        assertNull(((Seg) list.get(0)).e);
    }
}
