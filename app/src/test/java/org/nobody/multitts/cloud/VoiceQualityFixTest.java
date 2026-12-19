package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * ux-v24 回归：修的是上游（v20）带进来的五个真问题，这里逐条钉住，防止回退。
 */
public class VoiceQualityFixTest {

    /** 1. 纯音/单音被自相关八度错误拉大方差，误标「活泼」。 */
    @Test
    public void pureToneIsNotTaggedLively() {
        byte[] pcm = tone(200.0, 24000, 1.0);
        String tags = VoiceTimbreAnalyzer.analyzePcmTags(pcm, 24000);
        assertFalse("纯净 200Hz 单音不该被判成活泼：" + tags, tags.contains("活泼"));
        assertFalse("纯净 200Hz 单音不该被判成轻快：" + tags, tags.contains("轻快"));
    }

    /** 1b. 纯音换到 320Hz 也不该因为八度跳变被判活泼。 */
    @Test
    public void pureToneHighPitchStaysStable() {
        byte[] pcm = tone(320.0, 24000, 1.0);
        String tags = VoiceTimbreAnalyzer.analyzePcmTags(pcm, 24000);
        assertFalse("320Hz 单音不该被判成活泼：" + tags, tags.contains("活泼"));
    }

    /** 2. 「少年」是年龄段，不是性别；女声少年音不能被当成男声。 */
    @Test
    public void teenIsNotMale() {
        VoiceAgeGender.Info teen = VoiceAgeGender.resolve("少年音", "", "", "");
        assertEquals(VoiceAgeGender.AGE_TEEN, teen.age);
        assertEquals("少年不含性别信息，不能默认男性", "", teen.gender);

        VoiceAgeGender.Info boy = VoiceAgeGender.resolve("少男音", "", "", "");
        assertEquals("male", boy.gender);
    }

    /** 3. 年龄词表缺口：成年/阿姨/叔叔/小姐姐 以前全落到「未知」。 */
    @Test
    public void ageWordsCovered() {
        assertEquals(VoiceAgeGender.AGE_YOUNG, VoiceAgeGender.resolve("成年男声", "", "", "").age);
        assertEquals(VoiceAgeGender.AGE_MIDDLE, VoiceAgeGender.resolve("阿姨", "", "", "").age);
        assertEquals(VoiceAgeGender.AGE_MIDDLE, VoiceAgeGender.resolve("隔壁叔叔", "", "", "").age);
        assertEquals(VoiceAgeGender.AGE_YOUNG, VoiceAgeGender.resolve("小姐姐", "", "", "").age);
        assertEquals(VoiceAgeGender.AGE_ELDER, VoiceAgeGender.resolve("姥爷", "", "", "").age);
    }

    /** 4. 别名把名称里已有的标签再拼一遍：「女老年-沉稳 · 沉稳」。 */
    @Test
    public void aliasDoesNotRepeatExistingTag() {
        assertEquals("女老年-沉稳", VoiceMetaStore.buildTaggedAlias("女老年-沉稳", "沉稳"));
        assertEquals("女老年-沉稳 · 温柔", VoiceMetaStore.buildTaggedAlias("女老年-沉稳", "沉稳,温柔"));
        assertEquals("晓晓 · 温柔·轻快", VoiceMetaStore.buildTaggedAlias("晓晓", "温柔,轻快"));
        assertEquals("晓晓 · 温柔·轻快", VoiceMetaStore.buildTaggedAlias("晓晓 · 温柔·轻快", "温柔,轻快"));
    }

    /** 5. 字典 32% 条目没性别：靠代号/名称补，且不许把男声补成女声。 */
    @Test
    public void dictionaryGenderBackfilledConservatively() {
        VoiceNameDict.Entry yunzhe = VoiceNameDict.lookup("zh-CN-YunzheNeural");
        assertNotNull(yunzhe);
        assertEquals("云哲", yunzhe.name);
        assertEquals("male", yunzhe.gender);

        VoiceNameDict.Entry xiaotong = VoiceNameDict.lookup("zh-CN-XiaotongNeural");
        assertNotNull(xiaotong);
        assertEquals("female", xiaotong.gender);

        VoiceNameDict.Entry volcMale = VoiceNameDict.lookup("zh_male_ruyaqingnian_mars_bigtts");
        assertNotNull(volcMale);
        assertEquals("代号里写着 male 就必须是男声", "male", volcMale.gender);

        VoiceNameDict.Entry aliXiaoyan = VoiceNameDict.lookup("aliyun_xiaoyan");
        assertNotNull(aliXiaoyan);
        assertEquals("小颜", aliXiaoyan.name);
        assertEquals("female", aliXiaoyan.gender);

        VoiceNameDict.Entry xfXiaoyan = VoiceNameDict.lookup("xf_xiaoyan");
        assertNotNull(xfXiaoyan);
        assertEquals("小燕", xfXiaoyan.name);
    }

    /** 6. 字典 v7：豆包 / 海豚配音（纯数字代号）/ 微软繁中 都能命中。 */
    @Test
    public void dictionaryV7CoversDoubaoHaitunAndTraditionalChinese() {
        VoiceNameDict.Entry doubao = VoiceNameDict.lookup("bdetts_multi_female_tuanzi_v3_uranus_bigtts");
        assertNotNull(doubao);
        assertEquals("团子", doubao.name);
        assertEquals("female", doubao.gender);

        VoiceNameDict.Entry haitun = VoiceNameDict.lookup("haitun_2");
        assertNotNull("纯数字代号不能被「去序号」吃掉", haitun);
        assertEquals("宇祥-多情感", haitun.name);
        assertEquals("male", haitun.gender);

        VoiceNameDict.Entry hk = VoiceNameDict.lookup("zh-HK-WanLungNeural");
        assertNotNull(hk);
        assertEquals("male", hk.gender);

        VoiceNameDict.Entry tw = VoiceNameDict.lookup("zh-TW-HsiaoChenNeural");
        assertNotNull(tw);
        assertEquals("female", tw.gender);
    }

    private static byte[] tone(double hz, int sampleRate, double seconds) {
        int n = (int) (sampleRate * seconds);
        byte[] out = new byte[n * 2];
        for (int i = 0; i < n; i++) {
            short v = (short) (Math.sin(2 * Math.PI * hz * i / sampleRate) * 8000);
            out[2 * i] = (byte) (v & 0xFF);
            out[2 * i + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }
}
