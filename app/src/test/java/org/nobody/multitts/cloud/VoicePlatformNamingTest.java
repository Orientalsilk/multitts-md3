package org.nobody.multitts.cloud;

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
    }

    @Test
    public void normalizesOnlyUnprefixedNames() {
        assertEquals("Google Gemini · Algieba",
                VoicePlatformNaming.normalizeVoicePoolName("cloud_gemini_Algieba", "Algieba"));
        assertEquals("bdetts · 国学大师24k",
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
            assertTrue(yaml.contains("name: 'bdetts · 国学大师24k'"));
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
