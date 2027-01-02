package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class ZipSafetyPolicyTest {

    @Test
    public void normalizesSeparatorsAndDetectsBackupArtifacts() {
        assertEquals("voice/a.yaml", ZipSafetyPolicy.normalizeEntryName("voice\\a.yaml"));
        assertTrue(ZipSafetyPolicy.isBackupArtifact("voice/a.bak.yaml"));
        assertFalse(ZipSafetyPolicy.isBackupArtifact("voice/a.yaml"));
        assertFalse(ZipSafetyPolicy.isBackupArtifact(null));
    }

    @Test
    public void rejectsAbsoluteOrNulAndPathsOutsideRoot() {
        assertTrue(ZipSafetyPolicy.isIllegalEntryName("/etc/passwd"));
        assertTrue(ZipSafetyPolicy.isIllegalEntryName("a\0b"));
        assertFalse(ZipSafetyPolicy.isIllegalEntryName("voice/a.yaml"));

        String root = "/data/voices";
        String prefix = root + "/";
        assertTrue(ZipSafetyPolicy.isWithinRoot(root, root, prefix));
        assertTrue(ZipSafetyPolicy.isWithinRoot("/data/voices/a.yaml", root, prefix));
        assertFalse(ZipSafetyPolicy.isWithinRoot("/data/voices_evil/a.yaml", root, prefix));
        assertFalse(ZipSafetyPolicy.isWithinRoot("/data/other", root, prefix));
    }

    @Test
    public void enforcesCountAndSizeCaps() {
        ZipSafetyPolicy.checkEntryCount(ZipSafetyPolicy.MAX_ENTRIES);
        try {
            ZipSafetyPolicy.checkEntryCount(ZipSafetyPolicy.MAX_ENTRIES + 1);
            fail("entry count should overflow");
        } catch (SecurityException expected) {
        }

        ZipSafetyPolicy.checkDeclaredSize(ZipSafetyPolicy.MAX_ENTRY_BYTES, "a");
        try {
            ZipSafetyPolicy.checkDeclaredSize(ZipSafetyPolicy.MAX_ENTRY_BYTES + 1, "a");
            fail("declared size should overflow");
        } catch (SecurityException expected) {
        }

        ZipSafetyPolicy.checkStreamingBytes(ZipSafetyPolicy.MAX_ENTRY_BYTES, ZipSafetyPolicy.MAX_TOTAL_BYTES);
        try {
            ZipSafetyPolicy.checkStreamingBytes(ZipSafetyPolicy.MAX_ENTRY_BYTES + 1, 1);
            fail("entry streaming size should overflow");
        } catch (SecurityException expected) {
        }
        try {
            ZipSafetyPolicy.checkStreamingBytes(1, ZipSafetyPolicy.MAX_TOTAL_BYTES + 1);
            fail("total streaming size should overflow");
        } catch (SecurityException expected) {
        }
    }
}
