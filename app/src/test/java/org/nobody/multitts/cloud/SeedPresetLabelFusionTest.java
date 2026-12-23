package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * fix82：seed 的 gender/age 采用「引擎预设标签 > 声学测量」的融合规则。
 *
 * 背景：两张权威表里的「声学性别/声学年龄」是 F0 反推的，对童声/少年与偏中性音色必然误判
 * （实测 8 条 hooshan「男童-*」被判成女、40+ 条「女青年-*」被判成少女童声）。而引擎预设名
 * 是厂商对音色的第一手定义，如「男童-云亦」「女中年-帕梅拉」「女青年-方言-美丫」。
 * 规则：带预设前缀时以预设为准；童声/少年段再用名字名词兜底；其余沿用声学值（F0 对成人可靠）。
 */
public class SeedPresetLabelFusionTest {

    private static String seedText() throws Exception {
        String[] paths = {
                "src/main/assets/" + BuiltinVoiceDict.ASSET,
                "app/src/main/assets/" + BuiltinVoiceDict.ASSET,
                "../app/src/main/assets/" + BuiltinVoiceDict.ASSET,
        };
        File f = null;
        for (String p : paths) {
            File c = new File(p);
            if (c.isFile()) { f = c; break; }
        }
        assertTrue("找不到 assets/" + BuiltinVoiceDict.ASSET, f != null);
        InputStream in = new FileInputStream(f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
        in.close();
        return bos.toString("UTF-8");
    }

    private static Map<String, CustomVoiceDictStore.Entry> index() throws Exception {
        List<CustomVoiceDictStore.Entry> list = CustomVoiceDictStore.parseYamlForTest(seedText());
        Map<String, CustomVoiceDictStore.Entry> m = new HashMap<>();
        for (CustomVoiceDictStore.Entry e : list) m.put(e.id, e);
        return m;
    }

    @Test
    public void maleChildPresetsAreMaleChildren() throws Exception {
        Map<String, CustomVoiceDictStore.Entry> m = index();
        assertEquals("male", m.get("huoshan_tts.other.BV061_streaming").gender);   // 男童-云亦
        assertEquals("child", m.get("huoshan_tts.other.BV061_streaming").ageGroup);
        assertEquals("male", m.get("xfpeiyin_ningning_16").gender);               // 男童-宁宁
        assertEquals("child", m.get("xfpeiyin_ningning_16").ageGroup);
    }

    @Test
    public void femaleMiddlePresetsAreFemaleMiddle() throws Exception {
        Map<String, CustomVoiceDictStore.Entry> m = index();
        assertEquals("female", m.get("huoshan_tts.other.BV146_streaming").gender); // 女中年-帕梅拉
        assertEquals("middle", m.get("huoshan_tts.other.BV146_streaming").ageGroup);
    }

    @Test
    public void femaleYoungPresetsAreYoung() throws Exception {
        Map<String, CustomVoiceDictStore.Entry> m = index();
        assertEquals("young", m.get("huoshan_tts.other.BV064_streaming").ageGroup); // 女青年-心怡
        assertEquals("young", m.get("huoshan_tts.other.BV025_streaming").ageGroup); // 女青年-方言-仙玉
    }

    /** fix83：昵称类音色（名字里带男/女但没有预设前缀）按引擎标签判定，声学只做兜底。 */
    @Test
    public void engineLabelWinsOverAcousticsForNicknames() throws Exception {
        Map<String, CustomVoiceDictStore.Entry> m = index();
        assertEquals("male", m.get("bdetts_SDM01").gender);    // 千禧播报男（F0 223Hz）
        assertEquals("female", m.get("bdetts_YF01").gender);   // 夜惊魂旁白女1（F0 170Hz）
    }

    /** fix83：元数据本身错配的两条（显示名与官方参考指向不同音色）按实测声学裁定。 */
    @Test
    public void metadataMismatchFallsBackToAcoustics() throws Exception {
        Map<String, CustomVoiceDictStore.Entry> m = index();
        assertEquals("male", m.get("msctts_xiaowei").gender);  // 显示名「康铭」，参考却是「小薇」
        assertEquals("female", m.get("bdetts_xiaoxi").gender); // 参考标「成年男声」，实测 F0 314Hz
    }

    /** fix83：标签说童声/少年但 F0 落在成人男声区（讯飞「大灰狼」119Hz）时不采信标签。 */
    @Test
    public void childLabelWithAdultF0FallsBackToAcousticAge() throws Exception {
        Map<String, CustomVoiceDictStore.Entry> m = index();
        assertEquals("middle", m.get("bdetts_x20f8").ageGroup);        // 大灰狼，标童年男声，F0 119Hz
        assertEquals("middle", m.get("msctts_dahuilang").ageGroup);    // 同名在线版
    }

    /** 名称明确带年龄的预设（奶奶/叔叔）按标签走到对应档。 */
    @Test
    public void namedElderPresetsAreElder() throws Exception {
        Map<String, CustomVoiceDictStore.Entry> m = index();
        assertEquals("elder", m.get("bdetts_he-ai-nai-nai").ageGroup);  // 女·老年·慷慨
        assertEquals("elder", m.get("bdetts_lao-lao").ageGroup);
        assertEquals("middle", m.get("bdetts_zong-cai-da-shu").ageGroup); // 男·中年·坚定
    }

    @Test
    public void seedStillComplete() throws Exception {
        Map<String, CustomVoiceDictStore.Entry> m = index();
        assertEquals(1310, m.size());
        assertEquals("female", m.get("bdetts_YCF01").gender);
        assertEquals("teen", m.get("bdetts_YCF01").ageGroup);
    }
}
