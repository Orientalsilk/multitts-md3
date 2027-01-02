package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ReaderPackageClassifierTest {

    @Test
    public void excludesNonReaderAndEmptyPackages() {
        assertTrue(ReaderPackageClassifier.isExcludedPackage(null));
        assertTrue(ReaderPackageClassifier.isExcludedPackage("  "));
        assertTrue(ReaderPackageClassifier.isExcludedPackage("org.nobody.multitts"));
        assertTrue(ReaderPackageClassifier.isExcludedPackage("com.android.systemui"));
        assertTrue(ReaderPackageClassifier.isExcludedPackage("com.android.chrome"));
        assertTrue(ReaderPackageClassifier.isExcludedPackage("com.miui.player"));
        assertFalse(ReaderPackageClassifier.isExcludedPackage("io.legado.app"));
    }

    @Test
    public void recognizesKnownAndSemanticReaderPackages() {
        assertTrue(ReaderPackageClassifier.isKnownReaderPackage("io.legado.app"));
        assertTrue(ReaderPackageClassifier.isKnownReaderPackage("com.tencent.weread"));
        assertTrue(ReaderPackageClassifier.isKnownReaderPackage("com.example.novel"));
        assertTrue(ReaderPackageClassifier.isKnownReaderPackage("org.foo.reader"));
        assertTrue(ReaderPackageClassifier.isKnownReaderPackage("com.fanqie.read"));
        assertFalse(ReaderPackageClassifier.isKnownReaderPackage(null));
        assertFalse(ReaderPackageClassifier.isKnownReaderPackage("com.tencent.mm"));
    }

    @Test
    public void identifiesMoonReaderPackages() {
        assertTrue(ReaderPackageClassifier.isMoonReaderPackage("com.flyersoft.moonreader"));
        assertTrue(ReaderPackageClassifier.isMoonReaderPackage("com.flyersoft.moonreaderp"));
        assertTrue(ReaderPackageClassifier.isMoonReaderPackage("com.custom.moonreader.pro"));
        assertFalse(ReaderPackageClassifier.isMoonReaderPackage("io.legado.app"));
        assertFalse(ReaderPackageClassifier.isMoonReaderPackage(null));
    }
}
