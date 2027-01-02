package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CleartextHostPolicyTest {

    @Test
    public void acceptsLoopbackAndPrivateIpv4Ranges() {
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("127.0.0.1"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("localhost"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("printer.local"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("192.168.1.9"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("10.0.0.5"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("172.16.0.1"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("172.31.255.254"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("169.254.1.2"));
    }

    @Test
    public void rejectsPublicAndMalformedHosts() {
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost(null));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost(""));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost("172.32.0.1"));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost("8.8.8.8"));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost("192.168.1.9.evil.com"));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost("example.com"));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost("256.1.1.1"));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost("1.2.3"));
    }

    @Test
    public void classifiesIpv6SpecialAndMappedAddresses() {
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("[::1]"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("fd00::1"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("fe80::1"));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost("2001:4860:4860::8888"));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost("not:a:valid:host"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("::ffff:127.0.0.1"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("::ffff:192.168.1.10"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("::ffff:7f00:1"));
        assertTrue(CleartextHostPolicy.isLocalOrPrivateHost("::ffff:c0a8:10a"));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost("::ffff:8.8.8.8"));
        assertFalse(CleartextHostPolicy.isLocalOrPrivateHost("::ffff:808:808"));
    }

    @Test
    public void detectsHttpSchemeCaseInsensitively() {
        assertTrue(CleartextHostPolicy.isCleartextHttpUrl(" http://127.0.0.1:8080 "));
        assertTrue(CleartextHostPolicy.isCleartextHttpUrl("HTTP://example.com"));
        assertFalse(CleartextHostPolicy.isCleartextHttpUrl("https://example.com"));
        assertFalse(CleartextHostPolicy.isCleartextHttpUrl(null));
    }
}
