package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.*;

/** fix175：清幽灵必须同步移除声音池并立墓碑，刷新后不能再被 loadPoolVoices 种回。 */
public class Fix175OrphanPurgeTest {

    @Test
    public void orphanCandidatesSkipLiveAndManualTagged() {
        Set<String> live = new HashSet<>(Arrays.asList("live_1", "edge_zh_1"));
        assertFalse("存活声音池里的音色不能当幽灵清掉",
                VoiceMetaStore.isOrphanVoiceCandidate("live_1", null, live));
        assertFalse("空 ID 不得进入幽灵列表",
                VoiceMetaStore.isOrphanVoiceCandidate("", null, live));
        assertFalse("null ID 不得进入幽灵列表",
                VoiceMetaStore.isOrphanVoiceCandidate(null, null, live));

        VoiceMetaStore.Meta manualTagged = new VoiceMetaStore.Meta(
                "female", "young", VoiceMetaStore.SRC_NATIVE, 1L,
                "人工已校", "温柔", VoiceMetaStore.SRC_MANUAL);
        assertFalse("人工校对过标签的音色必须保留",
                VoiceMetaStore.isOrphanVoiceCandidate("manual_1", manualTagged, live));

        VoiceMetaStore.Meta manualSource = new VoiceMetaStore.Meta(
                "female", "young", VoiceMetaStore.SRC_MANUAL, 1L,
                "人工改过性别年龄", "", "");
        assertFalse("只人工改过性别/年龄（source=manual）的音色也必须保留",
                VoiceMetaStore.isOrphanVoiceCandidate("manual_2", manualSource, live));

        VoiceMetaStore.Meta autoMeta = new VoiceMetaStore.Meta(
                "male", "middle", VoiceMetaStore.SRC_GUESS, 1L, "幽灵", "", "");
        assertTrue("不在宿主存活集合且非人工的自动条目才是幽灵",
                VoiceMetaStore.isOrphanVoiceCandidate("ghost_1", autoMeta, live));
        assertTrue("无元数据的失效条目同样应进入清理列表",
                VoiceMetaStore.isOrphanVoiceCandidate("ghost_2", null, live));
    }

    @Test
    public void pruneOrphansWithoutContextIsNoOp() {
        assertEquals(0, VoiceMetaStore.pruneOrphans(null, new HashSet<>(Arrays.asList("live_1"))));
    }
}