package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SecretAndDisplayPolicyTest {

    @Test
    public void detectsSensitiveKeysAndEncryptionTargets() {
        assertTrue(SecretRedactionPolicy.isSensitiveKey("apiKey"));
        assertTrue(SecretRedactionPolicy.isSensitiveKey("auth_tokens"));
        assertTrue(SecretRedactionPolicy.isSensitiveKey("clientSecret"));
        assertTrue(SecretRedactionPolicy.isSensitiveKey("passwords"));
        assertFalse(SecretRedactionPolicy.isSensitiveKey("keyword"));
        assertFalse(SecretRedactionPolicy.isSensitiveKey("author"));
        assertFalse(SecretRedactionPolicy.isSensitiveKey(null));
        assertTrue(SecretRedactionPolicy.shouldEncryptPrefKey("ai_pool_custom_json_v1"));
        assertTrue(SecretRedactionPolicy.shouldEncryptPrefKey("polyphonic_ai_key"));
        assertFalse(SecretRedactionPolicy.shouldEncryptPrefKey("theme_mode"));
    }

    @Test
    public void redactsFreeTextSecrets() {
        assertEquals("", SecretRedactionPolicy.redactFreeText(null));
        assertEquals("api_key=***", SecretRedactionPolicy.redactFreeText("api_key=abcd1234"));
        assertEquals("token: ***", SecretRedactionPolicy.redactFreeText("token: xyz98765"));
        assertEquals("use *** now",
                SecretRedactionPolicy.redactFreeText("use Bearer abcdefgh123456 now"));
        String sanitized = SecretRedactionPolicy.redactFreeText("use sk-abcdefgh12345678 now");
        assertFalse(sanitized.contains("abcdefgh12345678"));
        assertTrue(sanitized.contains("***"));
    }

    @Test
    public void formatsVoiceSubtitle() {
        assertEquals("火山翻译 · 男性青年 · 男声 · young · 在线",
                VoiceDisplayFormatPolicy.formatVoiceSubtitle("火山翻译", "男性青年", "male", "young", true));
        assertEquals("女声", VoiceDisplayFormatPolicy.formatVoiceSubtitle("", "", "female", "", false));
        assertEquals("云哲", VoiceDisplayFormatPolicy.formatVoiceSubtitle(null, "云哲", "", null, false));
        assertEquals("", VoiceDisplayFormatPolicy.formatVoiceSubtitle("", "", "", "", false));
    }
}
