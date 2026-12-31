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
        String plural = SecretRedactor.redactFreeText("tokens=abc123 secrets=def456 apiKeys=ghi789");
        Assert.assertFalse(plural.contains("abc123"));
        Assert.assertFalse(plural.contains("def456"));
        Assert.assertFalse(plural.contains("ghi789"));
    }

    @Test
    public void sensitiveKeyUsesTokenMatchingWithoutFalsePositives() {
        Assert.assertTrue(SecretRedactor.isSensitiveKey("apiKey"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("secretKey"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("access_token"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("accessToken"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("appSecret"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("Authorization"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("clientSecret"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("cookie"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("keyword"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("hotkey"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("author"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("bypass"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("monkey"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("tokenizer"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("keyboard"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("providerType"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("appId"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("baseUrl"));
        // 复数键名与连续大写缩写不能漏脱敏
        Assert.assertTrue(SecretRedactor.isSensitiveKey("keys"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("tokens"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("passwords"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("secrets"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("cookies"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("credentials"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("apiKeys"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("accessTokens"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("APIToken"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("OAuthToken"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("JWTKey"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("APIKeys"));
        Assert.assertTrue(SecretRedactor.isSensitiveKey("refreshTokens"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("monkeys"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("authors"));
        Assert.assertFalse(SecretRedactor.isSensitiveKey("status"));
    }

    @Test
    public void ipv4MappedIpv6IsTreatedAsLocalOrPrivate() {
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("::ffff:127.0.0.1"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("::ffff:192.168.1.10"));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost("::ffff:8.8.8.8"));
        // 十六进制与未压缩形式的 IPv4-mapped IPv6
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("::ffff:7f00:1"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("0:0:0:0:0:ffff:127.0.0.1"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("::ffff:c0a8:10a"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("::ffff:a9fe:102"));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost("::ffff:808:808"));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost("0:0:0:0:0:ffff:8.8.8.8"));
        // IPv6 loopback / ULA / link-local / 公网地址
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("[::1]"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("fd00::1"));
        Assert.assertTrue(CleartextPolicy.isLocalOrPrivateHost("fe80::1"));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost("2001:4860:4860::8888"));
        Assert.assertFalse(CleartextPolicy.isLocalOrPrivateHost("not:a:valid:host"));
    }

    @Test
    public void cloudPrefsOnlyInvalidatesKeyCacheForKeyFailures() {
        Assert.assertTrue(CloudPrefs.isKeyInvalidation(new java.security.InvalidKeyException("invalidated")));
        Assert.assertTrue(CloudPrefs.isKeyInvalidation(
                new RuntimeException(new java.security.UnrecoverableKeyException("lost"))));
        Assert.assertFalse(CloudPrefs.isKeyInvalidation(new javax.crypto.AEADBadTagException("corrupt ciphertext")));
        Assert.assertFalse(CloudPrefs.isKeyInvalidation(new IllegalArgumentException("bad iv")));
    }

    @Test
    public void cleanBookNameFlattensWhitespaceAndTruncates() {
        Assert.assertEquals("贞观 大闲人",
                AudioPostProcessCallback.cleanBookName("正在朗读\n《贞观\r\n大闲人》\t"));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) sb.append('书');
        Assert.assertEquals(120, AudioPostProcessCallback.cleanBookName(sb.toString()).length());
        Assert.assertEquals("", AudioPostProcessCallback.cleanBookName("未分组"));
    }
}
