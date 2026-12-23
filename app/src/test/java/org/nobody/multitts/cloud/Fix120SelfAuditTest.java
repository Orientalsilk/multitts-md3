package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Test;
import org.nobody.multitts.cloud.core.CoreStore;
import org.nobody.multitts.cloud.core.EngineCatalog;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.*;

/** fix120：自查回归——配对角色串名、引擎目录不归零、顶栏过滤不污染合成统计。 */
public class Fix120SelfAuditTest {

    @After
    public void tearDown() {
        DialogueContextTracker.reset();
        TtsDiagnostics.clear();
    }

    @Test
    public void testSharedVoicePairKeepsSlotRoleInsteadOfLaterSceneRole() {
        DialogueContextTracker.reset();
        DialogueContextTracker.recordActiveSpeakerForTest("v_shared", "秦电");
        DialogueContextTracker.recordActiveSpeakerForTest("v_he", "贺明");
        assertEquals("v_he|v_shared|v_he", DialogueContextTracker.alternationStateForTest());
        assertEquals("贺明|秦电", DialogueContextTracker.pairRolesForTest());

        // 场景里另一个角色「秦寿」共用同一个兜底音色，不能把配对槽位里的秦电改写成秦寿
        DialogueContextTracker.rememberSceneRoleForVoice("秦寿", "v_shared");
        assertEquals("贺明|秦电", DialogueContextTracker.pairRolesForTest());
        String summary = DialogueContextTracker.getTrackerSummary();
        assertTrue(summary.contains("秦电("));
        assertFalse(summary.contains("秦寿"));
    }

    @Test
    public void testEngineCatalogReloadDoesNotWipeMemoryOnUnreadableOrMissingFile() throws Exception {
        File dir = Files.createTempDirectory("mt-fix120-eng-").toFile();
        dir.deleteOnExit();
        CoreStore store = new CoreStore(dir);
        EngineCatalog catalog = new EngineCatalog(store);
        catalog.putEngine(new EngineCatalog.EngineRec("cloud_0877f78e", "智谱 GLM-TTS"));
        catalog.putSpeaker(new EngineCatalog.SpeakerRec("cloud_0877f78e_tongtong_1", "tongtong", "cloud_0877f78e", "男性儿童"));
        catalog.flush();
        // 文件被写坏 / 暂时不可读时 reload 保留内存目录，不能出现 engines:0
        Files.write(new File(dir, EngineCatalog.FILE).toPath(), "{broken".getBytes("UTF-8"));
        catalog.reload();
        assertEquals(1, catalog.engines().size());
        assertEquals("cloud_0877f78e", catalog.findSpeaker("cloud_0877f78e_tongtong_1").engineCode);
    }

    @Test
    public void testTopBarFilterDiagnosticsDoNotPolluteSynthesisEnginePerf() {
        TtsDiagnostics.clear();
        TtsDiagnostics.record("顶栏引擎", "", "过滤", "HostBridge", 0L, true, "保留 14/18");
        TtsDiagnostics.record("多角色分段", "测试", "旁白 → 云希", "MS", 123L, true, "ok");
        String report = TtsDiagnostics.buildReport();
        assertFalse(report.contains("HostBridge"));
        assertTrue(report.contains("MS"));
    }
}
