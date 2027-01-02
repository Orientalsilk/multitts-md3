package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Test;

public class BuiltinVoiceDictSourceTest {

    @After
    public void reset() {
        BuiltinVoiceDictSource.setOpener(null);
    }

    @Test
    public void cachesUtf8YamlUntilInvalidatedOrOpenerReplaced() {
        AtomicInteger opens = new AtomicInteger();
        BuiltinVoiceDictSource.setOpener(name -> {
            assertEquals(BuiltinVoiceDictSource.ASSET, name);
            opens.incrementAndGet();
            return new ByteArrayInputStream("code: 中文\n".getBytes(StandardCharsets.UTF_8));
        });
        assertTrue(BuiltinVoiceDictSource.hasOpener());
        assertEquals("code: 中文\n", BuiltinVoiceDictSource.yaml());
        assertEquals("code: 中文\n", BuiltinVoiceDictSource.yaml());
        assertEquals(1, opens.get());

        BuiltinVoiceDictSource.invalidate();
        assertEquals("code: 中文\n", BuiltinVoiceDictSource.yaml());
        assertEquals(2, opens.get());

        BuiltinVoiceDictSource.setOpener(null);
        assertFalse(BuiltinVoiceDictSource.hasOpener());
        assertEquals("", BuiltinVoiceDictSource.yaml());
    }

    @Test
    public void toleratesNullStreamAndOpenFailure() {
        BuiltinVoiceDictSource.setOpener(name -> null);
        assertEquals("", BuiltinVoiceDictSource.yaml());

        BuiltinVoiceDictSource.setOpener(name -> {
            throw new IOException("asset missing");
        });
        assertEquals("", BuiltinVoiceDictSource.yaml());
    }
}
