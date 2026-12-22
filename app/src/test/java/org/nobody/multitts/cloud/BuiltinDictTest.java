package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * fix50：内置音色词典已从 dex 内嵌 base64 改为 assets/custom_voice_dict_seed.yaml（759 条）。
 * 这份表是打标「关键词」一路的唯一兜底数据源，读不出来 = 关键词永远 0 条。
 * JVM 单测没有 AssetManager，这里直接读同一份 assets 文件，保证和打包进去的内容一致。
 */
public class BuiltinDictTest {

    /** assets 种子文件（Gradle 跑在模块目录，手跑在工程根目录，两种都支持）。 */
    private static java.io.File seedAsset() {
        String[] paths = {
                "src/main/assets/" + BuiltinVoiceDict.ASSET,
                "app/src/main/assets/" + BuiltinVoiceDict.ASSET,
                "../app/src/main/assets/" + BuiltinVoiceDict.ASSET,
        };
        for (String p : paths) {
            java.io.File f = new java.io.File(p);
            if (f.isFile()) return f;
        }
        return null;
    }

    private static String seedText() throws Exception {
        java.io.File f = seedAsset();
        assertTrue("找不到 assets/" + BuiltinVoiceDict.ASSET, f != null);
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
        BuiltinVoiceDict.setOpener(new BuiltinVoiceDict.Opener() {
            @Override
            public java.io.InputStream open(String name) throws Exception {
                assertEquals(BuiltinVoiceDict.ASSET, name);
                return new java.io.ByteArrayInputStream(text.getBytes("UTF-8"));
            }
        });
        String yaml = BuiltinVoiceDict.yaml();
        assertTrue("assets 种子读取失败", yaml.length() > 10000);
        assertEquals(text, yaml);
        BuiltinVoiceDict.setOpener(null);
        int count = 0;
        int idx = 0;
        while ((idx = yaml.indexOf("- id:", idx)) >= 0) {
            count++;
            idx += 5;
        }
        assertEquals("assets 种子条数与校正结果不一致", 759, count);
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
        assertEquals(759, mirror.size());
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
}
