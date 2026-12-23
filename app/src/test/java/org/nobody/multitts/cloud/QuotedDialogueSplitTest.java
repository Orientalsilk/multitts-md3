package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * fix106：旁白段内嵌引号台词的句级拆分（为对话角色匹配铺路，原文逐字保留）。
 */
public class QuotedDialogueSplitTest {

    private static String join(List<DialogueContextTracker.SpeechSpan> spans) {
        StringBuilder sb = new StringBuilder();
        for (DialogueContextTracker.SpeechSpan sp : spans) sb.append(sp.text);
        return sb.toString();
    }

    @Test
    public void narrationWithTwoQuotedSpeechesSplitsIntoFourSpans() {
        String text = "张三冷冷道：“你来了。”李四笑道：“我来了。”";
        List<DialogueContextTracker.SpeechSpan> spans = DialogueContextTracker.splitQuotedNarration(text);
        assertEquals(4, spans.size());
        assertFalse(spans.get(0).dialogue);
        assertEquals("张三冷冷道：", spans.get(0).text);
        assertTrue(spans.get(1).dialogue);
        assertEquals("“你来了。”", spans.get(1).text);
        assertFalse(spans.get(2).dialogue);
        assertEquals("李四笑道：", spans.get(2).text);
        assertTrue(spans.get(3).dialogue);
        assertEquals("“我来了。”", spans.get(3).text);
        assertEquals(text, join(spans));
    }

    @Test
    public void wholeSegmentQuoteBecomesSingleDialogueSpan() {
        List<DialogueContextTracker.SpeechSpan> spans = DialogueContextTracker.splitQuotedNarration("“滚出去！”");
        assertEquals(1, spans.size());
        assertTrue(spans.get(0).dialogue);
        assertEquals("“滚出去！”", spans.get(0).text);
    }

    @Test
    public void unclosedQuoteStaysWholeNarration() {
        String text = "他低声道：“还没说完";
        List<DialogueContextTracker.SpeechSpan> spans = DialogueContextTracker.splitQuotedNarration(text);
        assertEquals(1, spans.size());
        assertFalse(spans.get(0).dialogue);
        assertEquals(text, spans.get(0).text);
    }

    @Test
    public void cornerAndDoubleCornerQuotesAreSupported() {
        String text = "他念道：「一。」随后又道：『二。』";
        List<DialogueContextTracker.SpeechSpan> spans = DialogueContextTracker.splitQuotedNarration(text);
        assertEquals(4, spans.size());
        assertEquals("「一。」", spans.get(1).text);
        assertTrue(spans.get(1).dialogue);
        assertEquals("『二。』", spans.get(3).text);
        assertTrue(spans.get(3).dialogue);
        assertEquals(text, join(spans));
    }

    @Test
    public void whitespaceBetweenQuotesDoesNotGetLostOrBecomeBlankNarration() {
        String text = "“一。” “二。”";
        List<DialogueContextTracker.SpeechSpan> spans = DialogueContextTracker.splitQuotedNarration(text);
        assertEquals(2, spans.size());
        assertTrue(spans.get(0).dialogue);
        assertTrue(spans.get(1).dialogue);
        assertEquals(text, join(spans));
    }

    /** 与宿主 S6.c 字段/构造器同形的测试段落。 */
    public static final class QSeg {
        public boolean a;
        public boolean b;
        public boolean c;
        public String d;
        public String e;
        public String f;

        public QSeg(String text, boolean dialogue, boolean ignoreExplicit) {
            this.d = text;
            this.b = dialogue;
            this.c = ignoreExplicit;
            this.a = true;
        }

        public QSeg(StringBuilder sb, boolean dialogue, boolean a) {
            this(sb.toString(), dialogue, !dialogue);
            this.a = a;
            sb.setLength(0);
        }
    }

    @Test
    public void enhanceSegmentsLiftsQuotedSpeechFromNarration() {
        DialogueContextTracker.reset();
        String text = "张三冷冷道：“你来了。”李四笑道：“我来了。”";
        java.util.List<QSeg> segs = new java.util.ArrayList<>();
        segs.add(new QSeg(text, false, true));
        DialogueContextTracker.enhanceSegments(null, segs);
        assertEquals(4, segs.size());
        assertFalse(segs.get(0).b);
        assertTrue(segs.get(1).b);
        assertFalse(segs.get(2).b);
        assertTrue(segs.get(3).b);
        StringBuilder all = new StringBuilder();
        for (QSeg s : segs) all.append(s.d);
        assertEquals(text, all.toString());
        DialogueContextTracker.reset();
    }

    @Test
    public void enhanceSegmentsLeavesHostExplicitSpeakerNarrationUntouched() {
        DialogueContextTracker.reset();
        String text = "他淡淡道“随你。”";
        java.util.List<QSeg> segs = new java.util.ArrayList<>();
        QSeg bound = new QSeg(text, false, false);
        bound.e = "云希";
        segs.add(bound);
        DialogueContextTracker.enhanceSegments(null, segs);
        assertEquals(1, segs.size());
        assertFalse(segs.get(0).b);
        assertEquals("云希", segs.get(0).e);
        assertEquals(text, segs.get(0).d);
        DialogueContextTracker.reset();
    }

    @Test
    public void plainNarrationStaysUnchanged() {
        String text = "天色渐渐暗了下来，院子里只剩风声。";
        List<DialogueContextTracker.SpeechSpan> spans = DialogueContextTracker.splitQuotedNarration(text);
        assertEquals(1, spans.size());
        assertFalse(spans.get(0).dialogue);
        assertEquals(text, spans.get(0).text);
    }
}
