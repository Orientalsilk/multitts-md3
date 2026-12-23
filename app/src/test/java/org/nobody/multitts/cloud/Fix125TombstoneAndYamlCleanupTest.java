package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.*;

/** fix125：删除待确认音色后必须真正消失，不能再被引擎 speaker 扫描/词典合并/voice_pool.yaml 回退复活。 */
public class Fix125TombstoneAndYamlCleanupTest {

    @Test
    public void tombstonedVoiceNeverReentersMemEvenOnGetOrRecord() {
        String id = "http_fix125_ghost_default_1";
        VoiceMetaStore.allowVoiceAgain(null, id);
        VoiceMetaStore.markVoiceDeleted(null, id);
        try {
            assertTrue(VoiceMetaStore.isVoiceDeleted(null, id));
            VoiceMetaStore.Meta m = VoiceMetaStore.getOrRecord(null, id, "123 · 沉稳·威严", "", "male", "middle");
            assertNotNull(m);
            assertNull("墓碑音色不得被 getOrRecord 写回内存缓存", VoiceMetaStore.peekMeta(null, id));
        } finally {
            VoiceMetaStore.allowVoiceAgain(null, id);
            VoiceMetaStore.clearAllMetaIncludingManual(null);
        }
    }

    @Test
    public void pruneRemovesOnlyGuessGhostsAndKeepsActiveAndManual() {
        String active = "fix125_active_pool_1";
        String ghost = "fix125_stale_ghost_default_1";
        String manual = "fix125_manual_voice_1";
        try {
            VoiceMetaStore.allowVoiceAgain(null, active);
            VoiceMetaStore.allowVoiceAgain(null, ghost);
            VoiceMetaStore.allowVoiceAgain(null, manual);
            VoiceMetaStore.getOrRecord(null, active, "保留音色", "", "female", "young");
            VoiceMetaStore.getOrRecord(null, ghost, "废弃默认", "", "male", "middle");
            VoiceMetaStore.setManualOverride(null, manual, "female", "young");
            int n = VoiceMetaStore.pruneStaleAutoEntries(null, Collections.singleton(active));
            assertTrue(n >= 1);
            assertNotNull("活跃声音池里的条目必须保留", VoiceMetaStore.peekMeta(null, active));
            assertNull("不在声音池的自动猜测幽灵必须清掉", VoiceMetaStore.peekMeta(null, ghost));
            assertNotNull("人工校对过的条目即使不在池里也保留", VoiceMetaStore.peekMeta(null, manual));
        } finally {
            VoiceMetaStore.allowVoiceAgain(null, active);
            VoiceMetaStore.allowVoiceAgain(null, ghost);
            VoiceMetaStore.allowVoiceAgain(null, manual);
            VoiceMetaStore.clearAllMetaIncludingManual(null);
        }
    }

    @Test
    public void yamlCleanupRemovesOnlyTargetBlock() {
        String yaml = "女性老年:\n"
                + "- !!org.nobody.multitts.tts.role.VoiceItem\n"
                + "  activate: true\n"
                + "  group: 女性老年\n"
                + "  name: 温和说书奶奶\n"
                + "  value: http_c23c48de_keep_1\n"
                + "- !!org.nobody.multitts.tts.role.VoiceItem\n"
                + "  activate: true\n"
                + "  group: 女性老年\n"
                + "  name: fish\n"
                + "  value: http_c23c48de_18bff_1\n"
                + "男性中年:\n"
                + "- !!org.nobody.multitts.tts.role.VoiceItem\n"
                + "  activate: true\n"
                + "  group: 男性中年\n"
                + "  name: 中年沉稳\n"
                + "  value: cloud_keep_2\n";
        String cleaned = VoiceMetaStore.removeVoiceFromPoolYamlText(yaml, "http_c23c48de_18bff_1");
        assertFalse(cleaned.contains("18bff"));
        assertFalse(cleaned.contains("name: fish"));
        assertTrue(cleaned.contains("http_c23c48de_keep_1"));
        assertTrue(cleaned.contains("cloud_keep_2"));
        assertTrue(cleaned.contains("女性老年:"));
        assertTrue(cleaned.contains("男性中年:"));
        // 不存在的 ID 必须原样返回，避免误改文件
        assertEquals(yaml, VoiceMetaStore.removeVoiceFromPoolYamlText(yaml, "not_exists_1"));
    }
}
