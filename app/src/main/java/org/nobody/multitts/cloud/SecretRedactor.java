package org.nobody.multitts.cloud;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 统一的敏感字段脱敏工具：配置分享、备份导出、URL 清洗共用同一套判定。 */
public final class SecretRedactor {

    private static final Pattern FREE_TEXT_KV = Pattern.compile(
            "(?i)((?<![A-Za-z0-9_])(?:apikeys?|api[_-]?keys?|secretkeys?|secret[_-]?keys?|accesskeys?|access[_-]?keys?|keys?|secrets?|tokens?|passwords?|passwds?|authorizations?|bearers?|signatures?)\\s*[:=]\\s*)([^\\s&\"]+)");
    private static final Pattern TOKEN_LIKE = Pattern.compile("(?i)(sk-[a-z0-9_\\-]{8,}|bearer\\s+[a-z0-9._\\-]{8,})");
    // 按分隔符、小写/数字→大写、连续大写→词首大写三类边界切词，避免 substring 命中 keyword/author/hotkey/bypass 等正常键名。
    private static final Pattern KEY_TOKEN_SPLIT = Pattern.compile(
            "[^A-Za-z0-9]+|(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    private static final java.util.Set<String> SENSITIVE_KEY_TOKENS = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList(
                    "key", "token", "secret", "password", "passwd", "pass", "auth",
                    "authorization", "bearer", "credential", "cookie", "signature",
                    "apikey", "accesskey", "secretkey", "clientsecret")));

    private SecretRedactor() {
    }

    public static boolean isSensitiveKey(String key) {
        if (key == null) return false;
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

    public static String redactJsonSecrets(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String trimmed = raw.trim();
        try {
            if (trimmed.startsWith("{")) {
                Object out = redactValue(new JSONObject(trimmed));
                return out instanceof JSONObject ? ((JSONObject) out).toString() : "";
            }
            if (trimmed.startsWith("[")) {
                Object out = redactValue(new JSONArray(trimmed));
                return out instanceof JSONArray ? ((JSONArray) out).toString() : "";
            }
        } catch (Throwable ignored) {
        }
        return redactFreeText(raw);
    }

    private static Object redactValue(Object value) {
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject) value;
            Iterator<String> keys = obj.keys();
            java.util.ArrayList<String> keyList = new java.util.ArrayList<>();
            while (keys.hasNext()) keyList.add(keys.next());
            for (String k : keyList) {
                if (isSensitiveKey(k)) {
                    try {
                        obj.put(k, "");
                    } catch (Throwable ignored) {
                    }
                    continue;
                }
                try {
                    Object v = obj.opt(k);
                    if (v instanceof JSONObject || v instanceof JSONArray) {
                        obj.put(k, redactValue(v));
                    } else if (v instanceof String) {
                        String s = ((String) v).trim();
                        if (s.startsWith("{") || s.startsWith("[")) {
                            try {
                                Object nested = redactValue(s.startsWith("{") ? new JSONObject(s) : new JSONArray(s));
                                obj.put(k, nested);
                            } catch (Throwable ignored) {
                                obj.put(k, redactFreeText((String) v));
                            }
                        } else if (!s.isEmpty()) {
                            obj.put(k, redactFreeText((String) v));
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return obj;
        }
        if (value instanceof JSONArray) {
            JSONArray arr = (JSONArray) value;
            for (int i = 0; i < arr.length(); i++) {
                try {
                    Object v = arr.opt(i);
                    if (v instanceof JSONObject || v instanceof JSONArray) {
                        arr.put(i, redactValue(v));
                    } else if (v instanceof String) {
                        String s = ((String) v).trim();
                        if (s.startsWith("{") || s.startsWith("[")) {
                            try {
                                arr.put(i, redactValue(s.startsWith("{") ? new JSONObject(s) : new JSONArray(s)));
                            } catch (Throwable ignored) {
                                arr.put(i, redactFreeText((String) v));
                            }
                        } else if (!s.isEmpty()) {
                            arr.put(i, redactFreeText((String) v));
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return arr;
        }
        return value;
    }

    public static String redactUrl(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            Uri u = Uri.parse(url);
            Uri.Builder b = new Uri.Builder();
            if (u.getScheme() != null) b.scheme(u.getScheme());
            String authority = u.getEncodedAuthority();
            if (authority != null) {
                int at = authority.lastIndexOf('@');
                b.encodedAuthority(at >= 0 ? authority.substring(at + 1) : authority);
            }
            String path = u.getEncodedPath();
            if (path != null && !path.isEmpty()) b.encodedPath(redactFreeText(path));
            if (u.getEncodedQuery() != null) {
                for (String name : u.getQueryParameterNames()) {
                    if (name == null || isSensitiveKey(name)) continue;
                    List<String> values = u.getQueryParameters(name);
                    if (values == null || values.isEmpty()) {
                        b.appendQueryParameter(name, "");
                    } else {
                        for (String v : values) b.appendQueryParameter(name, v);
                    }
                }
            }
            return b.build().toString();
        } catch (Throwable ignored) {
            return redactFreeText(url);
        }
    }
}