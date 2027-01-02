package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DialogueReferencePolicyTest {

    @Test
    public void detectsObjectMarkersAndDirectiveVerbs() {
        assertFalse(DialogueReferencePolicy.hasObjectMarkerBefore(null, 1));
        assertFalse(DialogueReferencePolicy.hasObjectMarkerBefore("林若川说", 0));
        assertTrue(DialogueReferencePolicy.hasObjectMarkerBefore("他拍了拍林若川", 4));
        assertTrue(DialogueReferencePolicy.hasObjectMarkerBefore("他对着林若川说", 4));
        assertTrue(DialogueReferencePolicy.hasObjectMarkerBefore("请殷鹏、赵臻：", 4));
        assertFalse(DialogueReferencePolicy.hasObjectMarkerBefore("张向、李明：", 3));
        assertTrue(DialogueReferencePolicy.isObjectMarkerChar('对'));
        assertFalse(DialogueReferencePolicy.isObjectMarkerChar('说'));
        assertTrue(DialogueReferencePolicy.isDirectiveClauseVerb("韩谦又吩咐道"));
        assertFalse(DialogueReferencePolicy.isDirectiveClauseVerb("韩谦笑了笑"));
    }

    @Test
    public void distinguishesSubjectAndObjectPositionInNarration() {
        String t = "不明所以的李漱";
        assertFalse(DialogueReferencePolicy.isNarrationSubjectObjectPosition(t, t.indexOf("李漱")));
        String possessive = "他的张三";
        assertTrue(DialogueReferencePolicy.isNarrationSubjectObjectPosition(possessive, possessive.indexOf("张三")));
        String hit = "他拍了拍张三";
        assertTrue(DialogueReferencePolicy.isNarrationSubjectObjectPosition(hit, hit.indexOf("张三")));
        assertFalse(DialogueReferencePolicy.isNarrationSubjectObjectPosition(null, 0));
    }

    @Test
    public void detectsMentionObjectsAndNarrationSubstance() {
        assertTrue(DialogueReferencePolicy.isMentionObject("他想起林若川", 3));
        assertFalse(DialogueReferencePolicy.isMentionObject("他看见林若川", 3));
        assertFalse(DialogueReferencePolicy.isMentionObject(null, 0));

        assertTrue(DialogueReferencePolicy.isSubstantiveNarration("张三"));
        assertTrue(DialogueReferencePolicy.isSubstantiveNarration("ab"));
        assertFalse(DialogueReferencePolicy.isSubstantiveNarration("……"));
        assertFalse(DialogueReferencePolicy.isSubstantiveNarration(""));
        assertFalse(DialogueReferencePolicy.isSubstantiveNarration(null));
    }

    @Test
    public void identifiesShortNeutralReplies() {
        assertTrue(DialogueReferencePolicy.isShortNeutralReply("嗯"));
        assertTrue(DialogueReferencePolicy.isShortNeutralReply("这…"));
        assertFalse(DialogueReferencePolicy.isShortNeutralReply("好的我完全明白了"));
        assertFalse(DialogueReferencePolicy.isShortNeutralReply("……"));
        assertFalse(DialogueReferencePolicy.isShortNeutralReply(null));
    }
}
