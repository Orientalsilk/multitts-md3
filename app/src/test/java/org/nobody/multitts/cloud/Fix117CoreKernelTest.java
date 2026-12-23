package org.nobody.multitts.cloud;

import org.junit.Test;
import org.nobody.multitts.cloud.core.CoreKernel;
import org.nobody.multitts.cloud.core.CorePreferences;
import org.nobody.multitts.cloud.core.CoreStore;
import org.nobody.multitts.cloud.core.EngineCatalog;
import org.nobody.multitts.cloud.core.RoleBindingStore;
import org.nobody.multitts.cloud.core.RoleRuleStore;
import org.nobody.multitts.cloud.core.TextSegmenter;
import org.nobody.multitts.cloud.core.TtsRuntime;
import org.nobody.multitts.cloud.core.VoicePoolStore;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** fix117：自有 TTS 内核（声音池/目录/角色/偏好/线程池/分句）的纯 JVM 回归。 */
public class Fix117CoreKernelTest {

    private File newDir() throws Exception {
        File dir = Files.createTempDirectory("mt-core-fix117-").toFile();
        dir.deleteOnExit();
        return dir;
    }

    @Test
    public void testCoreStoreAtomicRoundTripAndCorruptedRecovery() throws Exception {
        File dir = newDir();
        CoreStore store = new CoreStore(new File(dir, "mt_core"));
        org.json.JSONObject obj = new org.json.JSONObject();
        obj.put("schema", 1);
        obj.put("name", "中文测试");
        assertTrue(store.save("sample.json", obj));
        assertTrue(store.has("sample.json"));
        assertEquals("中文测试", store.load("sample.json").optString("name"));
        // 写坏后读取不抛异常，返回空对象
        Files.write(new File(store.dir(), "sample.json").toPath(), "{broken".getBytes("UTF-8"));
        assertEquals(0, store.load("sample.json").length());
        assertFalse(store.load("not-exists.json").has("x"));
    }

    @Test
    public void testVoicePoolStoreOwnsAvailabilityGroupingAndPersistence() throws Exception {
        File dir = newDir();
        CoreStore store = new CoreStore(dir);
        VoicePoolStore pool = new VoicePoolStore(store);
        pool.upsert(new VoicePoolStore.Entry("ms-xiaoxiao", "晓晓", "女性青年", true));
        pool.upsert(new VoicePoolStore.Entry("bd-xiaoyu", "小雨", "女童", true));
        pool.upsert(new VoicePoolStore.Entry("off-voice", "停用音色", "男性青年", false));

        assertTrue(pool.isAvailable("ms-xiaoxiao"));
        assertTrue(pool.isAvailable("晓晓"));
        assertTrue(pool.isAvailable("off-voice")); // 与宿主口径一致：池里存在即算“有该音色”
        assertEquals(3, pool.size());
        assertEquals(2, pool.enabledEntries().size()); // enabledEntries 只返回启用项
    }

    @Test
    public void testEngineCatalogSpeakerDirectoryAndPersistence() throws Exception {
        File dir = newDir();
        CoreStore store = new CoreStore(dir);
        EngineCatalog catalog = new EngineCatalog(store);
        catalog.putEngine(new EngineCatalog.EngineRec("microsoft", "微软离线"));
        catalog.putEngine(new EngineCatalog.EngineRec("edgetts", "Edge"));
        catalog.putSpeakers(Arrays.asList(
                new EngineCatalog.SpeakerRec("ms-xiaoxiao", "晓晓", "microsoft", "女性青年"),
                new EngineCatalog.SpeakerRec("edge-yunxi", "云希", "edgetts", "男性青年")));
        catalog.flush();

        EngineCatalog reopened = new EngineCatalog(store);
        assertEquals(2, reopened.engines().size());
        assertEquals("微软离线", reopened.findEngine("microsoft").name);
        assertEquals("edge-yunxi", reopened.findSpeaker("云希").id);
        assertEquals(1, reopened.speakersOfEngine("microsoft", true).size());
        assertTrue(reopened.engineCodesWithSpeakers().contains("edgetts"));
        assertTrue(reopened.engineNamesWithSpeakers().contains("Edge"));

        // replaceEngineSpeakers 应替换该引擎下的旧音色而不动其他引擎
        reopened.replaceEngineSpeakers("microsoft", Arrays.asList(
                new EngineCatalog.SpeakerRec("ms-yunyang", "云扬", "microsoft", "男性青年")));
        assertNull(reopened.findSpeaker("ms-xiaoxiao"));
        assertNotNull(reopened.findSpeaker("ms-yunyang"));
        assertNotNull(reopened.findSpeaker("edge-yunxi"));
    }

    @Test
    public void testRoleBindingAndRuleStoresOwnBookScopedRoles() throws Exception {
        File dir = newDir();
        CoreStore store = new CoreStore(dir);
        RoleBindingStore roles = new RoleBindingStore(store);
        roles.put("《初唐》+李德奖", "voice-a");
        roles.put("《初唐》+李德奖", "voice-b");
        roles.put("《楚臣》+韩谦", "voice-c");
        assertEquals("voice-b", roles.get("《初唐》+李德奖"));
        assertEquals(Arrays.asList("李德奖"), roles.listRoleNamesForBook("初唐"));
        assertEquals(Arrays.asList("韩谦"), roles.listRoleNamesForBook("楚臣"));
        assertEquals("voice-b", roles.bookRoles("初唐").get("李德奖"));
        assertEquals(2, roles.listBooks().size());

        RoleBindingStore reopened = new RoleBindingStore(store);
        assertEquals("voice-c", reopened.get("《楚臣》+韩谦"));

        RoleRuleStore rules = new RoleRuleStore(store);
        rules.put(new RoleRuleStore.Rule("李德奖", "voice-b", "李德奖(?:说道|笑道)", false));
        rules.put(new RoleRuleStore.Rule("女性少年", "voice-a", "", true));
        rules.flush();
        RoleRuleStore reopenedRules = new RoleRuleStore(store);
        assertEquals(2, reopenedRules.size());
        assertEquals(2, reopenedRules.enabled().size());
        assertEquals("voice-b", reopenedRules.all().get(0).speakerId);
    }

    @Test
    public void testCorePreferencesPersistenceAndReloadGeneration() throws Exception {
        File dir = newDir();
        CorePreferences prefs = new CorePreferences(new CoreStore(dir));
        prefs.putString("voice_search", "晓晓");
        prefs.putBoolean("auto_follow", true);
        prefs.putInt("count", 3);
        prefs.putFloat("global_volume", 62.5f);

        CorePreferences reopened = new CorePreferences(new CoreStore(dir));
        assertEquals("晓晓", reopened.getString("voice_search", ""));
        assertTrue(reopened.getBoolean("auto_follow", false));
        assertEquals(3, reopened.getInt("count", 0));
        assertEquals(62.5f, reopened.getFloat("global_volume", 0f), 0.01f);

        CoreKernel kernel = CoreKernel.forDir(dir);
        assertEquals(0, kernel.voicePool().size());
        final AtomicBoolean called = new AtomicBoolean(false);
        Runnable listener = () -> called.set(true);
        CoreKernel.registerReloadListener(listener);
        try {
            long g0 = CoreKernel.generation();
            // reloadAll 只作用于静态内核；无静态实例时也应递增 generation 并通知
            long g1 = CoreKernel.reloadAll();
            assertEquals(g0 + 1, g1);
            assertTrue(called.get());
        } finally {
            CoreKernel.unregisterReloadListener(listener);
        }
    }

    @Test
    public void testTextSegmenterParagraphDialogueAndSentence() {
        String text = "第一段旁白。\n\n“你娘我觉得孙老山……”她低声说道。然后转身离开！第二句？\n结尾";
        List<String> paragraphs = TextSegmenter.splitParagraphs(text);
        assertEquals(3, paragraphs.size());

        List<TextSegmenter.Segment> blocks = TextSegmenter.splitDialogueAndNarration(paragraphs.get(1));
        assertEquals(2, blocks.size());
        assertEquals("你娘我觉得孙老山……", blocks.get(0).text);
        assertTrue(blocks.get(0).dialogue);
        assertFalse(blocks.get(1).dialogue);
        assertTrue(blocks.get(1).text.contains("她低声说道"));
        assertTrue(blocks.get(1).text.contains("然后转身离开"));
        assertEquals(3, TextSegmenter.splitSentences(blocks.get(1).text, 120).size());

        List<String> sentences = TextSegmenter.splitSentences("第一句。第二句！第三句？“引号里。”后面还有。", 120);
        assertEquals(5, sentences.size());
        assertEquals("第一句。", sentences.get(0));
        assertEquals("第三句？", sentences.get(2));
        assertEquals("“引号里。”", sentences.get(3));

        List<TextSegmenter.Segment> all = TextSegmenter.split(text, 12);
        assertTrue(all.size() > 3);
        for (TextSegmenter.Segment s : all) {
            assertFalse(s.text.trim().isEmpty());
            assertTrue(s.text.length() <= 12 || !s.text.contains("，"));
        }
    }

    @Test
    public void testTtsRuntimeAndPoolGuardUseOwnExecutorWithoutHost() throws Exception {
        final CountDownLatch latch = new CountDownLatch(3);
        final AtomicInteger n = new AtomicInteger();
        TtsRuntime.submitTts(() -> { n.incrementAndGet(); latch.countDown(); });
        TtsRuntime.submitIo(() -> { n.incrementAndGet(); latch.countDown(); });
        TtsRuntime.submitReload(() -> { n.incrementAndGet(); latch.countDown(); });
        assertTrue(latch.await(3, TimeUnit.SECONDS));
        assertEquals(3, n.get());
        assertTrue(TtsRuntime.status().contains("tts="));

        // PoolGuard.submit 即使传入 null（宿主池不存在）也必须落到自有重载池并执行完，不抛异常
        final CountDownLatch pg = new CountDownLatch(1);
        PoolGuard.submit(null, pg::countDown);
        assertTrue(pg.await(3, TimeUnit.SECONDS));
        assertFalse(PoolGuard.installed()); // 测试环境没有宿主 h7.e，不应假装已安装
    }

    @Test
    public void testRoleBindingRemoveBookAndUniqueLookup() throws Exception {
        File dir = newDir();
        RoleBindingStore roles = new RoleBindingStore(new CoreStore(dir));
        roles.put("《甲》+张三", "v1");
        roles.put("《乙》+张三", "v1");
        roles.put("《甲》+李四", "v2");
        assertEquals("v1", roles.findUniqueVoiceByRoleName("张三"));
        roles.put("《乙》+张三", "v9");
        assertNull(roles.findUniqueVoiceByRoleName("张三"));
        assertEquals(2, roles.removeBook("甲"));
        assertEquals(1, roles.size());
        assertEquals("v9", roles.get("《乙》+张三"));
    }

    @Test
    public void testMigratedStyleBookKeysAreNormalizedWithStatusPrefix() {
        assertEquals("初唐", RoleBindingStore.extractBookName("《初唐》+李德奖"));
        assertEquals("初唐", RoleBindingStore.cleanBookName("正在朗读：初唐"));
        assertEquals("李德奖", RoleBindingStore.stripBookPrefix("《初唐》+李德奖"));
        assertEquals("", RoleBindingStore.extractBookName("没有书"));
    }
}