package org.nobody.multitts.cloud;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class Fix124VersionDisplayTest {

    @Test
    public void displayIsSingleSharedFormat() {
        assertEquals("v76 (内核 1.8.4/85)",
                AppUpdateChecker.formatVersionDisplay("1.8.4", 85L));
    }

    @Test
    public void stripsReleaseSuffixAndHandlesNull() {
        assertEquals("v76 (内核 1.8.4/85)",
                AppUpdateChecker.formatVersionDisplay("1.8.4-md3", 85L));
        assertEquals("v76 (内核 /85)",
                AppUpdateChecker.formatVersionDisplay(null, 85L));
    }
}