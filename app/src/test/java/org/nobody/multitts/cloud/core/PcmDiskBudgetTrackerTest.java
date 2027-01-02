package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class PcmDiskBudgetTrackerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void tracksIncrementalPublishesWithoutRescanningEveryTime() throws IOException {
        File dir = tmp.newFolder("pcm");
        PcmDiskBudgetTracker tracker = new PcmDiskBudgetTracker();
        assertEquals(0L, tracker.ensure(dir));

        assertEquals(100L, tracker.recordPublished(dir, 0L, 100L));
        assertEquals(160L, tracker.recordPublished(dir, 40L, 100L));
        assertEquals(60L, tracker.recordPublished(dir, 100L, 0L));
        assertEquals(0L, tracker.set(dir, -5L));
        assertEquals(160L, tracker.set(dir, 160L));
    }

    @Test
    public void rescansWhenDirectoryChangesOrAccountingGoesNegative() throws IOException {
        File dir = tmp.newFolder("pcm");
        writePcm(new File(dir, "a.pcm"), 10);
        writePcm(new File(dir, "b.pcm"), 20);
        new File(dir, "ignore.txt").createNewFile();

        PcmDiskBudgetTracker tracker = new PcmDiskBudgetTracker();
        assertEquals(30L, tracker.ensure(dir));
        assertEquals(30L, tracker.rescan(dir));
        assertEquals(30L, PcmDiskBudgetTracker.sumPcm(dir));
        assertEquals(0L, PcmDiskBudgetTracker.sumPcm(null));

        File other = tmp.newFolder("pcm2");
        writePcm(new File(other, "c.pcm"), 5);
        assertEquals(5L, tracker.ensure(other));
        tracker.reset(dir);
        assertEquals(0L, tracker.ensure(dir));
    }

    private static void writePcm(File file, int bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(new byte[bytes]);
        }
    }
}
