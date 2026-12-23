package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * fix95：覆盖音量进 PCM 缓存键、共用音色按实体去重计数、以及重名与缺失分离提示。
 */
public class VolumeCacheAndReviewPolishTest {

    @Test
    public void pcmCacheKeyIncludesVolumePermille() {
        String kNarration = CloudPcmCache.buildKey("edge_zh-CN-YunxiNeural", 0.95f, 1.0f, 24000, "", "", "同一句测试台词", 900);
        String kDialogue = CloudPcmCache.buildKey("edge_zh-CN-YunxiNeural", 0.95f, 1.0f, 24000, "", "", "同一句测试台词", 1000);
        String kDefault = CloudPcmCache.buildKey("edge_zh-CN-YunxiNeural", 0.95f, 1.0f, 24000, "", "", "同一句测试台词");
        assertNotEquals(kNarration, kDialogue);
        assertEquals(kDialogue, kDefault);
    }

    @Test
    public void sharedVoiceCountsDistinctRolesInSceneWindow() {
        DialogueContextTracker.resetSceneWindowForTest();
        DialogueContextTracker.recordActiveSpeakerForTest("shared_fallback", "秦寿");
        DialogueContextTracker.recordActiveSpeakerForTest("shared_fallback", "魏玉");
        assertEquals(2, DialogueContextTracker.countRecentSceneSpeakers());
        DialogueContextTracker.resetSceneWindowForTest();
    }

    @Test
    public void duplicateDisplayNamesAreFlaggedAmbiguousAndSummarySplitsReasons() {
        RoleTemplateHelper.SpeakerInfo a = new RoleTemplateHelper.SpeakerInfo();
        a.id = "id_1";
        a.name = "晓晓";
        RoleTemplateHelper.SpeakerInfo b = new RoleTemplateHelper.SpeakerInfo();
        b.id = "id_2";
        b.name = "晓晓";
        Set<String> amb = new HashSet<>();
        Map<String, RoleTemplateHelper.SpeakerInfo> unique = BookRoleScanner.buildUniqueSpeakerByNameMap(Arrays.asList(a, b), amb);
        assertFalse(unique.containsKey("晓晓"));
        assertTrue(amb.contains("晓晓"));
        String summary = BookRoleScanner.formatDroppedSummary(2, Collections.singletonList("不存在音色"), Collections.singletonList("晓晓"));
        assertTrue(summary.contains("缺失:不存在音色"));
        assertTrue(summary.contains("重名:晓晓"));
    }
}
