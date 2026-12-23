package org.nobody.multitts.cloud;

import org.junit.Test;
import android.text.TextUtils;

import static org.junit.Assert.*;

public class Fix121VoiceDataConsistencyTest {

    public static final class FakeO6g {
        public String a;
        public String b;
        public String c;
        public String d;
        FakeO6g(String a, String b, String c, String d) {
            this.a = a; this.b = b; this.c = c; this.d = d;
        }
    }

    @Test
    public void bookScopedEditKeepsBookPrefixAndShowsAbstractRole() {
        FakeO6g row = new FakeO6g("秦鸿", "《初唐大地主 精校版》", "女青年-橘风", "v1");
        assertEquals("《初唐大地主 精校版》",
                org.nobody.multitts.cloud.ui.BookAssignUiHelper.resolveEditGroupOnSave(row, "男性中年"));
        String shown = org.nobody.multitts.cloud.ui.BookAssignUiHelper.editGroupText(null, row);
        assertFalse(TextUtils.isEmpty(shown));
        assertFalse(shown.contains("《"));
        assertTrue(shown.contains("女性青年"));
        assertEquals("男性青年",
                org.nobody.multitts.cloud.ui.BookAssignUiHelper.resolveEditGroupOnSave(
                        new FakeO6g("路人", "男性中年", "男青年-测试", "v2"), "男性青年"));
    }

    @Test
    public void hintFromSeedIsSanitizedAndNeverFlipsGender() {
        String female = CustomVoiceDictStore.displayHint("female", "young", "确认青年男声；注意气声与句尾下滑");
        assertTrue(female.contains("提示与性别不一致"));
        assertFalse(female.contains("男声"));
        String male = CustomVoiceDictStore.displayHint("male", "child", "确认是童声还是高音女声，注意齿音");
        assertFalse(male.contains("女声"));
        assertTrue(male.contains("少年男声"));
        assertTrue(CustomVoiceDictStore.hintConflictsGender("female", "确认青年男声"));
        assertFalse(CustomVoiceDictStore.hintConflictsGender("female", "确认成年女声厚度"));
    }

    @Test
    public void groupsCannotOverrideConflictingGenderOrAgeAndChildAliasWorks() {
        CustomVoiceDictStore.Entry narrator = new CustomVoiceDictStore.Entry(
                "cloud_7bf1751c_narrator_1", "cloud_7bf1751c", "", "narrator", "中年男narrator",
                "male", "middle", "", "", "男性老年", 0.5f, false, "");
        assertFalse("middle-aged male must not match elder group", narrator.hasGroup("男性老年"));
        CustomVoiceDictStore.Entry normal = new CustomVoiceDictStore.Entry(
                "cloud_ok", "cloud", "", "ok", "中年男正常",
                "male", "middle", "", "", "男性中年", 0.5f, false, "");
        assertTrue(normal.hasGroup("男性中年"));

        CustomVoiceDictStore.Entry child = new CustomVoiceDictStore.Entry(
                "huoshan_child", "huoshan", "", "child", "男童-萌宝",
                "male", "child", "", "", "儿童", 0.5f, false, "");
        assertTrue(child.hasGroup("男童"));
        assertFalse(child.hasGroup("女童"));
    }

    @Test
    public void userEntryWithMissingAgeDoesNotEraseSeedAge() {
        CustomVoiceDictStore.Entry user = new CustomVoiceDictStore.Entry(
                "bdetts_x", "bdetts", "", "x", "测试", "male", "", "", "", "", 0.5f, false, "");
        CustomVoiceDictStore.Entry seed = new CustomVoiceDictStore.Entry(
                "bdetts_x", "bdetts", "", "x", "测试", "male", "young", "", "", "", 0.9f, false, "hint");
        CustomVoiceDictStore.Entry merged = CustomVoiceDictStore.mergeMissingAcoustic(user, seed);
        assertEquals("young", merged.ageGroup);
        assertEquals("male", merged.gender);
        assertEquals("hint", merged.hint);
    }
}
