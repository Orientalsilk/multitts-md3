package org.nobody.multitts.cloud.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** 统一的敏感字段脱敏纯策略：键名判定、偏好加密键判定、自由文本脱敏。 */
public final class SecretRedactionPolicy {

    private static final Pattern FREE_TEXT_KV = Pattern.compile(
            "(?i)((?<![A-Za-z0-9_])(?:apikeys?|api[_-]?keys?|secretkeys?|secret[_-]?keys?|accesskeys?|access[_-]?keys?|keys?|secrets?|tokens?|passwords?|passwds?|authorizations?|bearers?|signatures?)\\s*[:=]\\s*)([^\\s&\"]+)");
    private static final Pattern TOKEN_LIKE = Pattern.compile("(?i)(sk-[a-z0-9_\\-]{8,}|bearer\\s+[a-z0-9._\\-]{8,})");
    // 按分隔符、小写/数字→大写、连续大写→词首大写三类边界切词，避免 substring 命中 keyword/author/hotkey/bypass 等正常键名。
    private static final Pattern KEY_TOKEN_SPLIT = Pattern.compile(
            "[^A-Za-z0-9]+|(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    private static final Set<String> SENSITIVE_KEY_TOKENS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "key", "token", "secret", "password", "passwd", "pass", "auth",
                    "authorization", "bearer", "credential", "cookie", "signature",
                    "apikey", "accesskey", "secretkey", "clientsecret")));

    private SecretRedactionPolicy() {
    }

    private static final int KEY_CACHE_LIMIT = 512;
    private static final ConcurrentHashMap<String, Boolean> SENSITIVE_KEY_CACHE = new ConcurrentHashMap<>();

    public static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        Boolean cached = SENSITIVE_KEY_CACHE.get(key);
        if (cached != null) return cached;
        boolean result = isSensitiveKeyUncached(key);
        if (SENSITIVE_KEY_CACHE.size() < KEY_CACHE_LIMIT) {
            Boolean previous = SENSITIVE_KEY_CACHE.putIfAbsent(key, result);
            if (previous != null) return previous;
        }
        return result;
    }

    private static boolean isSensitiveKeyUncached(String key) {
        for (String tok : KEY_TOKEN_SPLIT.split(key)) {
            if (tok.isEmpty()) continue;
            String lower = tok.toLowerCase(Locale.US);
            if (SENSITIVE_KEY_TOKENS.contains(lower)) return true;
            // 复数形式（keys/tokens/passwords/secrets/cookies/credentials/apiKeys/accessTokens）
            // 在词尾剥离一个 s 后归一到同一词表，避免漏脱敏。
            if (lower.length() > 3 && lower.endsWith("s")
                    && SENSITIVE_KEY_TOKENS.contains(lower.substring(0, lower.length() - 1))) {
                return true;
            }
        }
        return false;
    }

    public static boolean shouldEncryptPrefKey(String key) {
        if (key == null) return false;
        String low = key.toLowerCase(Locale.US);
        return isSensitiveKey(key)
                || low.startsWith("ai_pool_custom_json")
                || low.startsWith("polyphonic_ai_key");
    }

    public static String redactFreeText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String out = raw;
        try {
            out = FREE_TEXT_KV.matcher(out).replaceAll("$1***");
            out = TOKEN_LIKE.matcher(out).replaceAll("***");
        } catch (Throwable ignored) {
        }
        return out;
    }
}
