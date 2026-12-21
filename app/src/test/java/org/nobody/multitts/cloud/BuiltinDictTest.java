package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * fix44：内置音色词典必须能在 JVM 里解出来（gzip + base64 内嵌，840 条）。
 * 这份表是打标「关键词」一路的唯一兜底数据源，解不出来 = 关键词永远 0 条。
 */
public class BuiltinDictTest {

    @Test
    public void testDecodesAllEntries() {
        String yaml = BuiltinVoiceDict.yaml();
        assertTrue("内置词典解压失败", yaml.length() > 10000);
        int count = 0;
        int idx = 0;
        while ((idx = yaml.indexOf("- id:", idx)) >= 0) {
            count++;
            idx += 5;
        }
        assertEquals("内置词典条数与 v11 总表不一致", 840, count);
        assertTrue(yaml.contains("engine: bdetts"));
        assertTrue(yaml.contains("tags: ["));
    }

    @Test
    public void testStripIndexSuffix() {
        assertEquals("xfpeiyin_guanshan", CustomVoiceDictStore.stripIndexSuffix("xfpeiyin_guanshan_1"));
        assertEquals("microsoft_Xiaoxiao", CustomVoiceDictStore.stripIndexSuffix("microsoft_Xiaoxiao_2"));
        assertEquals("bdetts_YCF01", CustomVoiceDictStore.stripIndexSuffix("bdetts_YCF01"));
        assertEquals("", CustomVoiceDictStore.stripIndexSuffix(""));
        assertEquals("_1", CustomVoiceDictStore.stripIndexSuffix("_1"));
    }

    @Test
    public void testNameNormalizeAndChineseRuns() {
        assertEquals("聆关山", CustomVoiceDictStore.normalizeName("聆关山(推)"));
        assertEquals("关山", CustomVoiceDictStore.normalizeName("关山（男·中年）"));
        assertTrue(CustomVoiceDictStore.chineseRuns("[原生字段] 中年男关山").contains("中年男关山"));
        assertEquals("关山", CustomVoiceDictStore.tailName("中年男关山", 2));
        assertTrue(CustomVoiceDictStore.chineseRuns("中年男关山").contains("中年男关山"));
        assertTrue(CustomVoiceDictStore.chineseRuns("xfpeiyin_guanshan_1").isEmpty());
    }

    /** fix45：引擎显示名怎么变都无所谓 —— 只认唯一 code，`_序号` 也能匹配。 */
    @Test
    public void testCodeOnlyMatchIgnoresEngineName() {
        CustomVoiceDictStore.addAutoEntry("xfpeiyin_guanshan_1", "xfpeiyin", "guanshan",
                "关山", "male", "middle", "男性中年", "");
        assertTrue(CustomVoiceDictStore.lookupCached("xfpeiyin_guanshan_1", "") != null);
        // 引擎前缀不同（huoshan_guanshan_2）也能按唯一 code 对上
        assertTrue(CustomVoiceDictStore.lookupCached("huoshan_guanshan_2", "") != null);
        // 名称路径：显示名带性别年龄前缀，尾部汉字命中
        assertTrue(CustomVoiceDictStore.lookupCached("", "[原生字段] 中年男关山") != null);
        assertEquals("male", CustomVoiceDictStore.lookupCached("xfpeiyin_guanshan_1", "").gender);
        assertEquals("middle", CustomVoiceDictStore.lookupCached("xfpeiyin_guanshan_1", "").ageGroup);
    }
}
