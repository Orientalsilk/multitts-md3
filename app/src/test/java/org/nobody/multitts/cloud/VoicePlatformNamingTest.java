package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.VoicePlatformNaming;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

/** 声音池平台前缀统一：导出与模板补全都必须稳定生成「平台 · 音色名」。 */
public class VoicePlatformNamingTest {

    @Test
    public void resolvesCloudAndOfflinePlatforms() {
        assertEquals("cloud_gemini", VoicePlatformNaming.resolveEngineCode("cloud_gemini_Algieba"));
        assertEquals("cloud_azure", VoicePlatformNaming.resolveEngineCode("cloud_azure_zh-CN-Xiaoxiao"));
        assertEquals("cloud_openaicompat", VoicePlatformNaming.resolveEngineCode("cloud_openaicompat_custom_1"));
        assertEquals("cloud_openai", VoicePlatformNaming.resolveEngineCode("cloud_openai_tts_1"));
        assertEquals("xiaomi", VoicePlatformNaming.resolveEngineCode("xinghe_xinghe"));
        assertEquals("xiaomi", VoicePlatformNaming.resolveEngineCode("xiaomi_xinghe"));
        assertEquals("microsoft", VoicePlatformNaming.resolveEngineCode("msctts_zh-CN-Xiaoxiao"));
        assertEquals("bdetts", VoicePlatformNaming.resolveEngineCode("bdetts_guoxue24k"));
        assertEquals("bdotts", VoicePlatformNaming.resolveEngineCode("bdotts_zh_cn_1"));
        assertEquals("xfpeiyin", VoicePlatformNaming.resolveEngineCode("xfpeiyin_xiaoxuan"));
        assertEquals("volc_translate", VoicePlatformNaming.resolveEngineCode("volc_translate_1"));
        assertEquals("cloud_custom", VoicePlatformNaming.resolveEngineCode("cloud_custom_voice_1"));
        assertEquals("", VoicePlatformNaming.resolveEngineCode("custom_voice"));
        assertEquals("sogou", VoicePlatformNaming.resolveEngineCode("sougou_linglan"));
        assertEquals("bytedance", VoicePlatformNaming.resolveEngineCode("bytedance_BV107_24k"));
        assertEquals("bytedance", VoicePlatformNaming.resolveEngineCode("字节在线"));
        assertEquals("volc_translate", VoicePlatformNaming.resolveEngineCode("huoshan_tts_1"));
        assertEquals("", VoicePlatformNaming.resolveEngineCode("volcano_custom"));
        assertEquals("", VoicePlatformNaming.resolveEngineCode("voice_huoshan_narration"));
    }

    @Test
    public void stripsPlatformPrefixWithFullSeparatorLength() {
        assertEquals("Algieba", VoicePlatformNaming.stripPlatformPrefix("Google Gemini · Algieba"));
        assertEquals("Algieba", VoicePlatformNaming.stripPlatformPrefix("Google Gemini • Algieba"));
        assertEquals("Algieba", VoicePlatformNaming.stripPlatformPrefix("Google Gemini•Algieba"));
        assertEquals("国学大师24k", VoicePlatformNaming.stripPlatformPrefix("bdetts·国学大师24k"));
        assertEquals("晓晓", VoicePlatformNaming.stripPlatformPrefix("微软翻译｜晓晓"));
        assertEquals("晓晓", VoicePlatformNaming.stripPlatformPrefix("mstrans|晓晓"));
        assertEquals("男童-云亦·v2", VoicePlatformNaming.stripPlatformPrefix("男童-云亦·v2"));
    }

    @Test
    public void detectsAliasPrefixesWithoutDoublePrefix() {
        assertEquals("mstrans · 晓晓",
                VoicePlatformNaming.normalizeVoicePoolName("mstrans_zh-CN-XiaoxiaoNeural", "mstrans · 晓晓"));
        assertEquals("Azure · Xiaoxiao",
                VoicePlatformNaming.normalizeVoicePoolName("cloud_azure_zh-CN-Xiaoxiao", "Azure · Xiaoxiao"));
        assertEquals("xinghe · 星河",
                VoicePlatformNaming.normalizeVoicePoolName("xiaomi_xinghe", "xinghe · 星河"));
        assertEquals("小米 · 星河",
                VoicePlatformNaming.normalizeVoicePoolName("xiaomi_xinghe", "小米 · 星河"));
        assertEquals("Fish Audio · 女主",
                VoicePlatformNaming.normalizeVoicePoolName("cloud_fishaudio_1", "Fish Audio · 女主"));
        assertEquals("sougou · 玲兰",
                VoicePlatformNaming.normalizeVoicePoolName("sougou_linglan", "sougou · 玲兰"));
        assertEquals("云端 · custom · 音色",
                VoicePlatformNaming.normalizeVoicePoolName("cloud_custom_voice_1", "云端 · custom · 音色"));
    }

    @Test
    public void labelsAndFamiliesKeepDomainsConsistent() {
        assertEquals("字节离线", VoicePlatformNaming.platformDisplayName("bytedance"));
        assertEquals("family:bytedance", VoicePlatformNaming.platformFamilyKey("bytedance"));
        assertEquals("family:baidu", VoicePlatformNaming.platformFamilyKey("bdetts"));
        assertEquals("family:baidu", VoicePlatformNaming.platformFamilyKey("bdotts"));
        assertEquals("sogou", VoicePlatformNaming.platformFamilyKey("sougou"));
        assertEquals("Google Gemini", VoicePlatformNaming.platformLabel("cloud_gemini_Algieba", "Algieba"));
        assertEquals("Google Gemini", VoicePlatformNaming.platformLabel("unknown", "Google Gemini · Algieba"));
        assertEquals("Fish Audio", VoicePlatformNaming.platformLabel("unknown", "Fish Audio • 女主"));
        assertEquals("Amazon Polly", VoicePlatformNaming.platformLabel("unknown", "Amazon Polly · Joanna"));
        assertEquals("智谱 GLM", VoicePlatformNaming.platformLabel("unknown", "智谱 GLM · 清言"));
        assertEquals("Google Gemini", VoicePlatformNaming.namePrefix("Google Gemini · Algieba"));
    }

    @Test
    public void resolvesFriendlyEngineNamesAndPlaceholders() {
        assertEquals("", VoicePlatformNaming.friendlyEngineName(null));
        assertEquals("", VoicePlatformNaming.friendlyEngineName("   "));
        assertEquals("字节离线", VoicePlatformNaming.friendlyEngineName("bytedance"));
        assertEquals("微软翻译", VoicePlatformNaming.friendlyEngineName("mstrans"));
        assertEquals("微软翻译", VoicePlatformNaming.friendlyEngineName("ms_translate"));
        assertEquals("微软翻译", VoicePlatformNaming.friendlyEngineName("微软翻译"));
        assertEquals("微软离线", VoicePlatformNaming.friendlyEngineName("microsoft"));
        assertEquals("微软离线", VoicePlatformNaming.friendlyEngineName("msctts"));
        assertEquals("微软离线", VoicePlatformNaming.friendlyEngineName("微软语音"));
        assertEquals("Edge", VoicePlatformNaming.friendlyEngineName("edgetts"));
        assertEquals("Edge", VoicePlatformNaming.friendlyEngineName("EdgeTTS"));
        assertEquals("Edge", VoicePlatformNaming.friendlyEngineName("Edge接口"));
        assertEquals("微软在线", VoicePlatformNaming.friendlyEngineName("微软在线"));
        assertEquals("小米 MiMo", VoicePlatformNaming.friendlyEngineName("cloud_mimo"));
        assertEquals("custom_engine", VoicePlatformNaming.friendlyEngineName(" custom_engine "));

        assertTrue(VoicePlatformNaming.isPlaceholderEngineName(null, "ms"));
        assertTrue(VoicePlatformNaming.isPlaceholderEngineName("  ", "ms"));
        assertTrue(VoicePlatformNaming.isPlaceholderEngineName("未知引擎", "ms"));
        assertTrue(VoicePlatformNaming.isPlaceholderEngineName("未知", "ms"));
        assertTrue(VoicePlatformNaming.isPlaceholderEngineName("云端", "ms"));
        assertTrue(VoicePlatformNaming.isPlaceholderEngineName("ms", "MS"));
        assertTrue(!VoicePlatformNaming.isPlaceholderEngineName("微软翻译", "ms"));
        assertTrue(VoicePlatformNaming.isPlaceholderEngineName("cloud_mimo", "cloud_mimo "));
        assertTrue(!VoicePlatformNaming.isPlaceholderEngineName("小米 MiMo", "cloud_mimo"));
    }

    @Test
    public void normalizesOnlyUnprefixedNames() {
        assertEquals("Google Gemini · Algieba",
                VoicePlatformNaming.normalizeVoicePoolName("cloud_gemini_Algieba", "Algieba"));
        assertEquals("百度离线 · 国学大师24k",
                VoicePlatformNaming.normalizeVoicePoolName("bdetts_guoxue24k", "国学大师24k"));
        assertEquals("小米语音 · 星河",
                VoicePlatformNaming.normalizeVoicePoolName("xiaomi_xinghe", "星河"));
        assertEquals("讯飞配音 · 晓萱",
                VoicePlatformNaming.normalizeVoicePoolName("xfpeiyin_xiaoxuan", "晓萱"));
        // 已带前缀 / 无平台信息：原样保留，不重复叠前缀
        assertEquals("bdetts·国学大师24k",
                VoicePlatformNaming.normalizeVoicePoolName("bdetts_guoxue24k", "bdetts·国学大师24k"));
        assertEquals("Google Gemini · Algieba",
                VoicePlatformNaming.normalizeVoicePoolName("cloud_gemini_Algieba", "Google Gemini · Algieba"));
        assertEquals("自定义音色",
                VoicePlatformNaming.normalizeVoicePoolName("custom_voice", "自定义音色"));
        assertEquals("云端 · custom · 音色",
                VoicePlatformNaming.normalizeVoicePoolName("cloud_custom_voice_1", "音色"));
        assertEquals("云端 · custom · 音色",
                VoicePlatformNaming.normalizeVoicePoolName("cloud_custom_voice_1", "云端 · custom · 音色"));
    }

    @Test
    public void acceptsKnownPlatformKeysWithUnderscoreAndHyphenAsPrefix() {
        assertEquals("volc_translate", VoicePlatformNaming.resolveEngineCode("volc_translate"));
        assertEquals("microsoft_translate", VoicePlatformNaming.resolveEngineCode("ms_translate"));
        assertEquals("cloud_gemini", VoicePlatformNaming.resolveEngineCode("cloud_gemini"));
        assertEquals("cloud_gemini", VoicePlatformNaming.namePrefix("cloud_gemini · Algieba"));
        assertEquals("ms_translate", VoicePlatformNaming.namePrefix("ms_translate · 晓晓"));
        // 未知下划线前缀仍视为音色名本身，不拆
        assertEquals("", VoicePlatformNaming.namePrefix("voice_huoshan_narration"));
        assertEquals("百度离线", VoicePlatformNaming.platformLabel("bdetts_guoxue24k", "国学大师24k"));
        assertEquals("百度在线", VoicePlatformNaming.platformLabel("bdotts_zh_cn_1", "晓晓"));
    }

    @Test
    public void sharedPlatformContractStaysInSyncWithLegado() throws Exception {
        java.io.InputStream in = getClass().getClassLoader().getResourceAsStream("platform-naming-contract.tsv");
        assertTrue(in != null);
        java.util.List<String> lines = new java.util.ArrayList<>();
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) lines.add(line);
        }
        for (int i = 1; i < lines.size(); i++) {
            if (lines.get(i).trim().isEmpty()) continue;
            String[] f = lines.get(i).split("\t", -1);
            String alias = f[0];
            assertEquals("canonical for " + alias, f[1], VoicePlatformNaming.canonicalCode(alias));
            assertEquals("label for " + alias, f[2], VoicePlatformNaming.platformDisplayName(alias));
            assertEquals("family key for " + alias, f[3], VoicePlatformNaming.platformFamilyKey(alias));
            assertEquals("family label for " + alias, f[4], VoicePlatformNaming.platformFamilyName(alias));
        }
    }

    @Test
    public void roleTemplateCompleteNormalizesExistingAndAddedRows() throws Exception {
        File dir = Files.createTempDirectory("voice_platform_naming").toFile();
        try {
            File pool = new File(dir, "voice_pool.yaml");
            String seed = "男性青年:\n"
                    + "  - activate: true\n"
                    + "    group: 男性青年\n"
                    + "    name: Algieba\n"
                    + "    value: cloud_gemini_Algieba\n";
            RoleTemplateHelper.SpeakerInfo male = new RoleTemplateHelper.SpeakerInfo();
            male.id = "bdetts_guoxue24k";
            male.name = "国学大师24k";
            male.gender = "male";
            male.ageGroup = "青年";
            int added = RoleTemplateHelper.completeVoicePoolYaml(
                    pool, seed, Arrays.asList(male), true);
            assertTrue(added >= 1);
            String yaml = new String(Files.readAllBytes(pool.toPath()), StandardCharsets.UTF_8);
            assertTrue(yaml.contains("name: 'Google Gemini · Algieba'"));
            assertTrue(yaml.contains("name: '百度离线 · 国学大师24k'"));
        } finally {
            for (File f : dir.listFiles()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            //noinspection ResultOfMethodCallIgnored
            dir.delete();
        }
    }
}
