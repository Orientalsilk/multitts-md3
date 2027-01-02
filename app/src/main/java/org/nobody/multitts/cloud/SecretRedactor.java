package org.nobody.multitts.cloud;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.List;

/** 统一的敏感字段脱敏工具：配置分享、备份导出、URL 清洗共用同一套判定。 */
public final class SecretRedactor {

    private SecretRedactor() {
    }

    public static boolean isSensitiveKey(String key) {
        return org.nobody.multitts.cloud.core.SecretRedactionPolicy.isSensitiveKey(key);
    }

    public static boolean shouldEncryptPrefKey(String key) {
        return org.nobody.multitts.cloud.core.SecretRedactionPolicy.shouldEncryptPrefKey(key);
    }

    public static String redactFreeText(String raw) {
        return org.nobody.multitts.cloud.core.SecretRedactionPolicy.redactFreeText(raw);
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