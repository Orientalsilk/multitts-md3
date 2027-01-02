package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

import org.junit.Test;
import org.nobody.multitts.cloud.core.PcmDiskBudgetTracker;

/** fix159：磁盘缓存容量账本增量记账，发布/覆盖不再全目录扫描。 */
public class PcmDiskBudgetFix159Test {

    private static void write(File f, int bytes) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(new byte[bytes]);
        }
    }

    @Test
    public void ensureScansOnceThenTracksPublishAndOverwriteDeltas() throws Exception {
        File dir = Files.createTempDirectory("mt-disk-budget-").toFile();
        try {
            write(new File(dir, "a.pcm"), 100);
            write(new File(dir, "b.pcm"), 200);
            write(new File(dir, "c.tmp"), 50);
            PcmDiskBudgetTracker budget = new PcmDiskBudgetTracker();

            assertEquals(300L, budget.ensure(dir));
            // 增量记录：覆盖已有文件只加差值
            assertEquals(450L, budget.recordPublished(dir, 100L, 250L));
            // 新增文件
            assertEquals(540L, budget.recordPublished(dir, 0L, 90L));
            // clear 后重置为 0
            budget.reset(dir);
            assertEquals(0L, budget.ensure(dir));
            // 漂移后 rescan 回到真实目录大小
            assertEquals(300L, budget.rescan(dir));
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }
}