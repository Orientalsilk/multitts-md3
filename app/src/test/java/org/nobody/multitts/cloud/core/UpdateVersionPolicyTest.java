package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UpdateVersionPolicyTest {

    @Test
    public void formatsSharedVersionLabelAndStripsReleaseSuffix() {
        assertEquals("v79 (内核 1.8.4/85)",
                UpdateVersionPolicy.formatVersionDisplay("v79", "1.8.4", 85L));
        assertEquals("v79 (内核 1.8.4/85)",
                UpdateVersionPolicy.formatVersionDisplay("v79", "1.8.4-md3", 85L));
        assertEquals("v79 (内核 /85)",
                UpdateVersionPolicy.formatVersionDisplay("v79", null, 85L));
    }

    @Test
    public void comparesPatchTagsIncludingSuffixAndMinorVersions() {
        assertTrue(UpdateVersionPolicy.isRemotePatchNewer("v59", 58));
        assertFalse(UpdateVersionPolicy.isRemotePatchNewer("v58", 58));
        assertFalse(UpdateVersionPolicy.isRemotePatchNewer("v54", 58));
        assertFalse(UpdateVersionPolicy.isRemotePatchNewer("MultiTTS-v1.8.4-V1.9", 58));
        assertTrue(UpdateVersionPolicy.isRemotePatchNewer("multitts-V75.1", 75, 0));
        assertTrue(UpdateVersionPolicy.isRemotePatchNewer("v75.10", 75, 2));
        assertFalse(UpdateVersionPolicy.isRemotePatchNewer("v75", 75, 0));
        assertFalse(UpdateVersionPolicy.isRemotePatchNewer("", 75));
        assertFalse(UpdateVersionPolicy.isRemotePatchNewer("release", 75));
    }

    @Test
    public void sanitizesDownloadedApkFileNames() {
        assertEquals("MultiTTS_update.apk", UpdateVersionPolicy.sanitizeApkFileName(null));
        assertEquals("MultiTTS_update.apk", UpdateVersionPolicy.sanitizeApkFileName("readme.txt"));
        assertEquals("MultiTTS_update.apk", UpdateVersionPolicy.sanitizeApkFileName("   "));
        assertEquals("app-release.apk", UpdateVersionPolicy.sanitizeApkFileName("../app-release.apk"));
        assertEquals("Multi_TTS_1.8.4.apk",
                UpdateVersionPolicy.sanitizeApkFileName("C:\\tmp\\Multi TTS 1.8.4.APK"));
        assertEquals("MultiTTS_update.apk", UpdateVersionPolicy.sanitizeApkFileName(".hidden.apk"));
    }
}
