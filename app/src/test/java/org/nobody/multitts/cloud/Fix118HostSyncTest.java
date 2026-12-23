package org.nobody.multitts.cloud;

import org.junit.Test;
import org.nobody.multitts.cloud.core.CoreStore;
import org.nobody.multitts.cloud.core.EngineCatalog;
import org.nobody.multitts.cloud.core.RoleBindingStore;
import org.nobody.multitts.cloud.core.RoleRuleStore;
import org.nobody.multitts.cloud.core.VoicePoolStore;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.*;

/** fix118：宿主 -> mt_core 同步阀与清空/整表替换回归。 */
public class Fix118HostSyncTest {

    private File newDir() throws Exception {
        File dir = Files.createTempDirectory("mt-core-fix118-").toFile();
        dir.deleteOnExit();
        return dir;
    }

    @Test
    public void testVoicePoolReplaceAllWithEmptyClearsAndPersists() throws Exception {
        File dir = newDir();
        CoreStore store = new CoreStore(dir);
        VoicePoolStore pool = new VoicePoolStore(store);
        pool.upsert(new VoicePoolStore.Entry("ms-xiaoxiao", "晓晓", "女性青年", true));
        assertTrue(pool.hasAny());

        pool.replaceAll(null);
        assertFalse(pool.hasAny());
        assertEquals(0, pool.size());
        assertEquals(0, new VoicePoolStore(store).size());
        // 整表替换非空列表：旧音色要被移除，而不是只做增量 merge
        pool.replaceAll(Arrays.asList(
                new VoicePoolStore.Entry("bd-xiaoyu", "小雨", "女童", true),
                new VoicePoolStore.Entry("ms-yunxi", "云希", "男性青年", false)));
        assertEquals(2, pool.size());
        assertFalse(pool.isAvailable("ms-xiaoxiao"));
        assertTrue(pool.isAvailable("bd-xiaoyu"));
        assertEquals(1, new VoicePoolStore(store).enabledEntries().size());
    }

    @Test
    public void testCatalogReplaceAllSpeakersWithEmptyClears() throws Exception {
        File dir = newDir();
        CoreStore store = new CoreStore(dir);
        EngineCatalog catalog = new EngineCatalog(store);
        catalog.putSpeakers(Arrays.asList(
                new EngineCatalog.SpeakerRec("ms-xiaoxiao", "晓晓", "microsoft", "女性青年"),
                new EngineCatalog.SpeakerRec("edge-yunxi", "云希", "edgetts", "男性青年")));
        assertEquals(2, catalog.speakers().size());
        catalog.replaceAllSpeakers(null);
        assertEquals(0, catalog.speakers().size());
        assertEquals(0, new EngineCatalog(store).speakers().size());
    }

    @Test
    public void testRoleStoresReplaceAllClearsAllEntries() throws Exception {
        File dir = newDir();
        CoreStore store = new CoreStore(dir);
        RoleBindingStore roles = new RoleBindingStore(store);
        roles.put("《初唐》+李德奖", "voice-a");
        roles.replaceAll(null);
        assertFalse(roles.hasAny());
        assertEquals(0, new RoleBindingStore(store).size());

        RoleRuleStore rules = new RoleRuleStore(store);
        rules.put(new RoleRuleStore.Rule("李德奖", "voice-b", "李德奖说道", false));
        rules.replaceAll(null);
        assertEquals(0, rules.size());
        assertEquals(0, new RoleRuleStore(store).size());
    }

    @Test
    public void testHostBridgeClearValvesAreSafeWithoutHostRuntime() {
        // 纯 JVM 没有 Android 上下文与宿主混淆类：安全阀必须静默失败，不抛异常、不误伤已有数据
        HostBridge.clearCoreRoleBindings();
        HostBridge.clearCoreVoicePool();
        HostBridge.clearCoreRoleRules();
        HostBridge.syncCoreFromHost(null, true);
        HostBridge.resyncCoreFromHost(null);
    }
}
