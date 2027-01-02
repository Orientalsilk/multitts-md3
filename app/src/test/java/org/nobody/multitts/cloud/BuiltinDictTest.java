package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.nobody.multitts.cloud.core.BuiltinVoiceDictSource;

/**
 * fix50：内置音色词典已从 dex 内嵌 base64 改为 assets/custom_voice_dict_seed.yaml（seed v26，1255 条）。
 * 这份表是打标「关键词」一路的唯一兜底数据源，读不出来 = 关键词永远 0 条。
 * JVM 单测没有 AssetManager，这里直接读同一份 assets 文件，保证和打包进去的内容一致。
 */
public class BuiltinDictTest {

    /** assets 种子文件（Gradle 跑在模块目录，手跑在工程根目录，两种都支持）。 */
    private static java.io.File seedAsset() {
        String[] paths = {
                "src/main/assets/" + BuiltinVoiceDictSource.ASSET,
                "app/src/main/assets/" + BuiltinVoiceDictSource.ASSET,
                "../app/src/main/assets/" + BuiltinVoiceDictSource.ASSET,
        };
        for (String p : paths) {
            java.io.File f = new java.io.File(p);
            if (f.isFile()) return f;
        }
        return null;
    }

    private static String seedText() throws Exception {
        java.io.File f = seedAsset();
        assertTrue("找不到 assets/" + BuiltinVoiceDictSource.ASSET, f != null);
        java.io.InputStream in = new java.io.FileInputStream(f);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
        in.close();
        return bos.toString("UTF-8");
    }

    @Test
    public void testReadsAssetSeed() throws Exception {
        // 真机路径：opener 注入后必须能读到同一份内容
        final String text = seedText();
        BuiltinVoiceDictSource.setOpener(new BuiltinVoiceDictSource.Opener() {
            @Override
            public java.io.InputStream open(String name) throws Exception {
                assertEquals(BuiltinVoiceDictSource.ASSET, name);
                return new java.io.ByteArrayInputStream(text.getBytes("UTF-8"));
            }
        });
        String yaml = BuiltinVoiceDictSource.yaml();
        assertTrue("assets 种子读取失败", yaml.length() > 10000);
        assertEquals(text, yaml);
        BuiltinVoiceDictSource.setOpener(null);
        int count = 0;
        int idx = 0;
        while ((idx = yaml.indexOf("- id:", idx)) >= 0) {
            count++;
            idx += 5;
        }
        assertEquals("assets 种子条数与新表不一致", 1255, count);
        assertTrue(yaml.contains("engine: bdetts"));
        assertTrue(yaml.contains("tags: ["));
        // fix56：合并 vcge 声学字段与在线新引擎
        assertTrue(yaml.contains("quality:"));
        assertTrue(yaml.contains("scenes: ["));
        assertTrue(yaml.contains("engine: bdotts"));
        assertTrue(yaml.contains("engine: xfpeiyin"));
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

    /** fix47：词典必须落在用户能看到的 externalFilesDir，拿不到才退回内部目录。 */
    @Test
    public void testPickDirPrefersExternal() throws Exception {
        java.io.File ext = java.nio.file.Files.createTempDirectory("ext").toFile();
        java.io.File inner = java.nio.file.Files.createTempDirectory("inner").toFile();
        assertEquals(ext.getAbsolutePath(), CustomVoiceDictStore.pickDir(ext, inner).getAbsolutePath());
        assertEquals(inner.getAbsolutePath(), CustomVoiceDictStore.pickDir(null, inner).getAbsolutePath());
        java.io.File gone = new java.io.File(ext, "not-there");
        assertEquals(inner.getAbsolutePath(), CustomVoiceDictStore.pickDir(gone, inner).getAbsolutePath());
    }

    /** fix48：整份 dump 出来的 external 文件与内置层重复，必须识别成"镜像"并忽略。 */
    @Test
    public void testMirrorDetection() throws Exception {
        // 用真实内置表解析出的条目构造"整份镜像"
        java.util.List<CustomVoiceDictStore.Entry> mirror = CustomVoiceDictStore.parseYamlForTest(seedText());
        assertEquals(1255, mirror.size());
        assertTrue(CustomVoiceDictStore.isBuiltinMirror(mirror, mirror));
        // 只取一半条目 → 不算镜像（那是用户真正的差异层）
        java.util.List<CustomVoiceDictStore.Entry> half = new java.util.ArrayList<>(mirror.subList(0, 100));
        assertTrue(!CustomVoiceDictStore.isBuiltinMirror(half, mirror));
    }

    /** fix49：词典把讯飞配音的「聆关山」错挂在 bdetts 下、code 还带前缀，池子里的 xfpeiyin_guanshan_1 必须能命中。 */
    @Test
    public void testCodeFuzzyMatchAcrossEngines() {
        CustomVoiceDictStore.addAutoEntry("bdetts_lingguanshan", "bdetts", "lingguanshan",
                "聆关山(推)", "male", "middle", "男性中年", "");
        CustomVoiceDictStore.Entry hit = CustomVoiceDictStore.lookupCached("xfpeiyin_guanshan_1", "");
        assertTrue("词典 code 带前缀时也必须能对上池子 id", hit != null);
        assertEquals("聆关山(推)", hit.name);
        // 模糊匹配只在唯一命中时生效：再加一条尾部相同的就会放弃猜测
        CustomVoiceDictStore.addAutoEntry("huoshan_xguanshan", "huoshan", "xguanshan",
                "另一个关山", "male", "middle", "", "");
        assertTrue(CustomVoiceDictStore.codeFuzzyMatch("guanshan") == null);
    }

    /** seed v26：抽查保留的人工复核条目 + 在线引擎新条目（旧声学字段与在线新引擎保留）。 */
    @Test
    public void testSeedV26MergedAcousticEntry() throws Exception {
        java.util.List<CustomVoiceDictStore.Entry> entries = CustomVoiceDictStore.parseYamlForTest(seedText());
        CustomVoiceDictStore.Entry guoxue = null, bd = null;
        for (CustomVoiceDictStore.Entry e : entries) {
            if ("bdetts_guoxuedashi".equals(e.id)) guoxue = e;
            if ("bdotts_miduo".equals(e.id)) bd = e;
        }
        assertTrue("人工复核条目必须保留", guoxue != null);
        assertEquals("female", guoxue.gender);
        assertEquals("elder", guoxue.ageGroup);
        assertTrue(guoxue.tags.contains("沉稳"));
        assertTrue(!guoxue.scenes.contains("儿童内容"));
        // 声学字段保留
        assertTrue(guoxue.quality > 0f);
        assertTrue(guoxue.hnr > 0f);
        assertEquals(24000, guoxue.sampleRate);
        assertTrue("bdotts 在线新条目必须并入", bd != null);
        assertEquals("bdotts", bd.engine);
        assertEquals("miduo", bd.code);
        assertEquals("female", bd.gender);
        assertEquals("child", bd.ageGroup);
        assertTrue(bd.quality > 0f);
        assertTrue(bd.scenes.contains("短视频"));
        assertTrue("旧词典历史兜底条目必须清理", !eHasLegacy(entries));
    }

    /** seed v26：人工复核/自动校正后的字段完整性与典型纠错抽查。 */
    @Test
    public void testSeedV26Corrections() throws Exception {
        java.util.List<CustomVoiceDictStore.Entry> entries = CustomVoiceDictStore.parseYamlForTest(seedText());
        java.util.Set<String> ages = new java.util.HashSet<>(java.util.Arrays.asList(
                "child", "teen", "young", "middle", "elder"));
        java.util.Set<String> tags = new java.util.HashSet<>(java.util.Arrays.asList(
                "低沉", "清亮", "沙哑", "磁性", "温柔", "轻快", "沉稳", "威严", "冷冽", "活泼"));
        CustomVoiceDictStore.Entry guoxue = null;
        for (CustomVoiceDictStore.Entry e : entries) {
            assertTrue(e.id + " 性别必须为 male/female",
                    "male".equals(e.gender) || "female".equals(e.gender));
            assertTrue(e.id + " 年龄必须为合法值", ages.contains(e.ageGroup));
            String[] ts = e.tags == null ? new String[0] : e.tags.split(",");
            assertTrue(e.id + " 标签数应为 1~3", ts.length >= 1 && ts.length <= 3);
            for (String t : ts) {
                assertTrue(e.id + " 非法标签 " + t, tags.contains(t.trim()));
            }
            if ("bdetts_guoxuedashi".equals(e.id)) guoxue = e;
        }
        assertTrue("人工复核条目必须保留", guoxue != null);
        assertEquals("female", guoxue.gender);
        assertEquals("elder", guoxue.ageGroup);
        assertTrue(guoxue.reviewed);
        assertTrue(guoxue.tags.contains("沉稳"));
        assertTrue(!guoxue.scenes.contains("儿童内容"));
    }

    private static boolean eHasLegacy(java.util.List<CustomVoiceDictStore.Entry> entries) {
        for (CustomVoiceDictStore.Entry e : entries) {
            if (e.id != null && (e.id.startsWith("http_sougou_") || e.id.startsWith("http_yx520_"))) {
                return true;
            }
        }
        return false;
    }
}
