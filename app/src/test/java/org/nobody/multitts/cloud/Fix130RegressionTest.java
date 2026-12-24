package org.nobody.multitts.cloud;

import static org.junit.Assert.*;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** fix130：角色识别/标签/云端解码等回归。 */
public class Fix130RegressionTest {

    @Test
    public void closerShortNestedNameBeatsFartherLongName() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList("李丽", "李丽质"));
        String before = "李丽质说道：“早些休息。”李丽说道：";
        assertEquals("更靠近引号的短名应被选中",
                "李丽", DialogueContextTracker.resolveSingleSpeakerFromContextForTest(before, ""));
        DialogueContextTracker.reset();
    }

    @Test
    public void abstractLabelsArePlainTextAndNoEmoji() {
        String f = DialogueContextTracker.formatAbstractRoleLabel("female", "young", false);
        String lead = DialogueContextTracker.formatAbstractRoleLabel("male", "young", true);
        assertEquals("女性青年", f);
        assertEquals("男性主角", lead);
        assertFalse(f.codePoints().anyMatch(cp -> cp >= 0x1F000));
        assertEquals("女性中年", DialogueContextTracker.formatAbstractRoleLabel("female", "middle", false));
    }

    @Test
    public void deadVoiceRebindGenderHints() {
        assertEquals("female", BackgroundRoleAnalyzer.genderFromRoleHint("女性主角"));
        assertEquals("female", BackgroundRoleAnalyzer.genderFromRoleHint("女性中年"));
        assertEquals("male", BackgroundRoleAnalyzer.genderFromRoleHint("男性少年"));
        assertEquals("unknown", BackgroundRoleAnalyzer.genderFromRoleHint("秦寿"));
        assertEquals("中年", BackgroundRoleAnalyzer.ageHintFromLabel("女性中年"));
        assertEquals("儿童", BackgroundRoleAnalyzer.ageHintFromLabel("女童"));
    }

    @Test
    public void wavExtensibleHeaderIsParsed() {
        int dataBytes = 8;
        int fmtSize = 40;
        ByteBuffer b = ByteBuffer.allocate(12 + 8 + fmtSize + 8 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes());
        b.putInt(4 + 8 + fmtSize + 8 + dataBytes);
        b.put("WAVE".getBytes());
        b.put("fmt ".getBytes());
        b.putInt(fmtSize);
        b.putShort((short) 0xFFFE);
        b.putShort((short) 1);
        b.putInt(16000);
        b.putInt(32000);
        b.putShort((short) 2);
        b.putShort((short) 16);
        b.putShort((short) 22);
        b.putShort((short) 16);
        b.putInt(4);
        b.put(new byte[]{1, 0, 0, 0, 0, 0, 0x10, 0, (byte) 0x80, 0, 0, (byte) 0xAA, 0, 0x38, (byte) 0x9B, 0x71});
        b.put("data".getBytes());
        b.putInt(dataBytes);
        b.putShort((short) 1000);
        b.putShort((short) -1000);
        b.putShort((short) 500);
        b.putShort((short) -500);
        CloudAiTtsEngine.WavData data = CloudAudioDecoder.tryParseWavToPcm16Mono(b.array());
        assertNotNull(data);
        assertEquals(16000, data.sampleRate);
        assertEquals(dataBytes, data.pcm.length);
    }

    @Test
    public void manualLabelClearApiIsSafeWithoutContext() {
        DialogueContextTracker.clearRoleAbstractLabelManual(null, "男性主角+韩谦");
        assertEquals("", DialogueContextTracker.getRoleAbstractLabel(null, "男性主角+韩谦"));
        assertFalse(DialogueContextTracker.isRoleAbstractLabelManual(null, "男性主角+韩谦"));
    }

    @Test
    public void abstractRoleOptionsKeepLeadsAndCommonGroup() {
        java.util.ArrayList<String> raw = new java.util.ArrayList<>(Arrays.asList("男性青年", "女性青年"));
        java.util.ArrayList<String> out = org.nobody.multitts.cloud.ui.BookAssignUiHelper.augmentAbstractRoleOptions(raw);
        assertTrue(out.contains("男性青年"));
        assertTrue(out.contains("男性主角"));
        assertTrue(out.contains("女性主角"));
        assertTrue(out.contains("通用角色"));
        int before = out.size();
        org.nobody.multitts.cloud.ui.BookAssignUiHelper.augmentAbstractRoleOptions(out);
        assertEquals("补充候选必须幂等", before, out.size());
    }
}