package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;
import org.nobody.multitts.cloud.core.CoreStore;
import org.nobody.multitts.cloud.core.VoicePoolStore;

/** fix159：存储层对重复音色做确定性归并，主角分组不可被覆盖。 */
public class VoicePoolMergeFix159Test {

    @Test
    public void replaceAllMergesDuplicatesWithProtagonistPriority() throws Exception {
        File dir = Files.createTempDirectory("mt-pool-merge-").toFile();
        try {
            CoreStore store = new CoreStore(dir);
            VoicePoolStore pool = new VoicePoolStore(store);
            pool.replaceAll(Arrays.asList(
                    new VoicePoolStore.Entry("ms_xiaoxiao", "晓晓", "女性青年", false),
                    new VoicePoolStore.Entry("ms_xiaoxiao", "女主晓晓", "女性主角", true)));

            List<VoicePoolStore.Entry> all = pool.all();
            assertEquals(1, all.size());
            VoicePoolStore.Entry e = all.get(0);
            assertEquals("女性主角", e.group);
            assertEquals("女主晓晓", e.name);
            assertTrue(e.enabled);
            assertTrue(pool.isAvailable("ms_xiaoxiao"));

            // 落盘后重新加载仍是同一份归并结果
            VoicePoolStore reloaded = new VoicePoolStore(store);
            assertEquals(1, reloaded.size());
            assertEquals("女性主角", reloaded.all().get(0).group);
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }

    @Test
    public void disabledOrdinaryEntryDoesNotDisableEnabledProtagonistEntry() throws Exception {
        File dir = Files.createTempDirectory("mt-pool-merge2-").toFile();
        try {
            VoicePoolStore pool = new VoicePoolStore(new CoreStore(dir));
            pool.replaceAll(Arrays.asList(
                    new VoicePoolStore.Entry("v1", "音色", "男性主角", true),
                    new VoicePoolStore.Entry("v1", "音色", "男性青年", false)));
            assertEquals(1, pool.all().size());
            assertTrue(pool.all().get(0).enabled);
            assertEquals("男性主角", pool.all().get(0).group);
            assertEquals(1, pool.enabledEntries().size());
            assertFalse(pool.enabledEntries().isEmpty());
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }
}