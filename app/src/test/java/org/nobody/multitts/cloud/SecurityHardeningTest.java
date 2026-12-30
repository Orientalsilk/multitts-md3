package org.nobody.multitts.cloud;

import org.junit.Assert;
import org.junit.Test;

public class SecurityHardeningTest {

    @Test
    public void cleartextPolicyAllowsOnlyLocalOrPrivateHttpHosts() {
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("127.0.0.1"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("localhost"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("[::1]"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("192.168.1.9"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("10.0.0.5"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("172.16.0.1"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("172.31.255.254"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("169.254.1.2"));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost("172.32.0.1"));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost("8.8.8.8"));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost("192.168.1.9.evil.com"));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost("example.com"));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost(""));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost(null));
    }

    @Test
    public void secretRedactorCleansJsonFieldsAndEmbeddedUrls() {
        String raw = "{\"providerType\":\"openai\",\"apiKey\":\"sk-1234567890abcdef\","
                + "\"secretKey\":\"sec-xyz\",\"baseUrl\":\"https://api.example.com/v1?key=abc123&x=1\"}";
        String out = SecretRedactor.redactJsonSecrets(raw);
        Assert.assertFalse(out.contains("sk-1234567890abcdef"));
        Assert.assertFalse(out.contains("sec-xyz"));
        Assert.assertFalse(out.contains("abc123"));
        Assert.assertTrue(out.contains("providerType"));
        Assert.assertTrue(out.contains("openai"));
        Assert.assertTrue(out.contains("***"));
    }

    @Test
    public void secretRedactorCleansFreeTextCredentials() {
        String out = SecretRedactor.redactFreeText("Authorization: Bearer sk-abcdef1234567890 secretKey=topsecret");
        Assert.assertFalse(out.contains("sk-abcdef1234567890"));
        Assert.assertFalse(out.contains("topsecret"));
    }
}
