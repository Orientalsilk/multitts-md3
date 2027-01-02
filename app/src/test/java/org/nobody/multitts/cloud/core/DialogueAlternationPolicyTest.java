package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class DialogueAlternationPolicyTest {

    @Test
    public void resolvesGenericDialoguePoolRotation() {
        assertEquals(-1, DialogueAlternationPolicy.resolveGenericDialoguePoolIndex(0, true, 0));
        assertEquals(-1, DialogueAlternationPolicy.resolveGenericDialoguePoolIndex(0, false, -1));
        assertEquals(0, DialogueAlternationPolicy.resolveGenericDialoguePoolIndex(-1, true, 3));
        assertEquals(1, DialogueAlternationPolicy.resolveGenericDialoguePoolIndex(0, true, 3));
        assertEquals(2, DialogueAlternationPolicy.resolveGenericDialoguePoolIndex(2, false, 3));
        assertEquals(0, DialogueAlternationPolicy.resolveGenericDialoguePoolIndex(2, true, 3));
        assertEquals(0, DialogueAlternationPolicy.resolveGenericDialoguePoolIndex(5, false, 3));
        assertEquals(0, DialogueAlternationPolicy.resolveGenericDialoguePoolIndex(5, true, 3));
    }

    @Test
    public void labelsSingleAndRotatingGenericDialoguePools() {
        assertEquals("通用对话", DialogueAlternationPolicy.genericDialogueDiagLabel(0));
        assertEquals("通用对话", DialogueAlternationPolicy.genericDialogueDiagLabel(1));
        assertEquals("通用对话轮换", DialogueAlternationPolicy.genericDialogueDiagLabel(2));
        assertEquals("通用对话轮换", DialogueAlternationPolicy.genericDialogueDiagLabel(3));
    }
}
