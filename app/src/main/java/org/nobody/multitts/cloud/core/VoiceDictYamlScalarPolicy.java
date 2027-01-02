package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自定义音色词典的 YAML 标量解析与字段归一化（纯 Java）。
 */
public final class VoiceDictYamlScalarPolicy {

    private static final Pattern NUMBER_PATTERN = Pattern.compile("-?\\d+(?:\\.\\d+)?");

    private VoiceDictYamlScalarPolicy() {
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    public static String unquote(String s) {
        String v = s == null ? "" : s;
        if (v.length() >= 2) {
            if ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'"))) {
                return v.substring(1, v.length() - 1).trim();
            }
        }
        return v;
    }

    /** fix56：推荐场景归一（去括号、拆分中英文分隔符、去重，内部统一逗号分隔）。 */
    public static String normalizeScenes(String raw) {
        String s = safe(raw);
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length() - 1);
        if (s.isEmpty()) return "";
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String part : s.split("[,，、;；/]+")) {
            String t = safe(unquote(part));
            if (!t.isEmpty()) out.add(t);
        }
        return String.join(",", out);
    }

    /** fix56：宽松数字解析，兼容 "10.2 st" / "256.7 Hz" / "16.8dB" 这类带单位文本。 */
    public static float parseFloatLoose(String s, float def) {
        if (s == null || s.trim().isEmpty()) return def;
        String t = s.trim();
        try {
            float v = Float.parseFloat(t);
            return Float.isNaN(v) || Float.isInfinite(v) ? def : v;
        } catch (Throwable ignored) {
        }
        Matcher m = NUMBER_PATTERN.matcher(t);
        if (m.find()) {
            try {
                float v = Float.parseFloat(m.group());
                return Float.isNaN(v) || Float.isInfinite(v) ? def : v;
            } catch (Throwable ignored) {
            }
        }
        return def;
    }

    public static int parseIntLoose(String s, int def) {
        float v = parseFloatLoose(s, Float.NaN);
        return Float.isNaN(v) ? def : Math.round(v);
    }

    public static String normalizeGender(String g) {
        String s = safe(g).toLowerCase(Locale.ROOT);
        if (s.equals("male") || s.equals("m") || s.contains("男")) return "male";
        if (s.equals("female") || s.equals("f") || s.contains("女")) return "female";
        return "";
    }

    public static String normalizeAge(String a) {
        String s = safe(a).toLowerCase(Locale.ROOT);
        if (s.equals("child") || s.contains("童") || s.contains("幼")) return "child";
        if (s.equals("teen") || s.contains("少年") || s.contains("少女")) return "teen";
        // “成年”在本书库口径里是青年（v12-v15 已统一），不是中年
        if (s.equals("young") || s.contains("青年") || s.contains("成年")) return "young";
        if (s.equals("middle") || s.contains("中年") || s.contains("壮年")) return "middle";
        if (s.equals("elder") || s.contains("老年") || s.contains("老人") || s.contains("老太太")
                || s.contains("老爷子") || s.contains("老翁") || s.contains("老朽") || s.contains("年迈")) return "elder";
        return "";
    }

    public static float parseConfidence(String s) {
        if (s == null || s.trim().isEmpty()) return -1f;
        try {
            float v = Float.parseFloat(s.trim());
            if (v > 1f && v <= 100f) v /= 100f;
            if (v >= 0f && v <= 1f) return v;
        } catch (Throwable ignored) {}
        return -1f;
    }

    public static boolean parseBool(String s) {
        String v = safe(s).toLowerCase(Locale.ROOT);
        return v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("是") || v.equals("已复核");
    }

    public static String stripComment(String line) {
        if (line == null) return "";
        boolean inSingle = false, inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (c == '#' && !inSingle && !inDouble) return line.substring(0, i);
        }
        return line;
    }

    public static String quote(String v) {
        String s = v == null ? "" : v;
        if (s.isEmpty()) return "''";
        boolean need = s.contains(":") || s.contains("#") || s.startsWith(" ") || s.endsWith(" ")
                || s.startsWith("-") || s.startsWith("[") || s.startsWith("{") || s.startsWith("'")
                || s.startsWith("\"");
        if (!need) return s;
        return "'" + s.replace("'", "''") + "'";
    }

    public static boolean sameFloat(float a, float b) {
        return Math.abs(a - b) < 0.0001f;
    }

    /** 任一方没填才视为不一致；任一方缺省（-1/空）时按兼容处理。 */
    public static boolean sameConfidenceCompat(float a, float b) {
        if (a < 0f || b < 0f) return true;
        return sameFloat(a, b);
    }

    /**
     * 扁平 YAML 块解析：支持
     *   - id: xxx / 缩进下一行 key: value
     *   tags: [a, b]
     *   tags:
     *     - a
     *     - b        ← 标准块式列表（v23-fix1 会静默丢标签，这里补上）
     * 不支持嵌套对象/多文档——够用且零依赖。
     */
    public static List<Map<String, String>> parseYamlBlocks(String raw) {
        List<Map<String, String>> list = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return list;
        if (raw.startsWith("\uFEFF")) raw = raw.substring(1);
        String[] lines = raw.replace("\r\n", "\n").replace("\r", "\n").split("\n");
        Map<String, String> cur = null;
        String listKey = null;
        for (String orig : lines) {
            if (orig == null) continue;
            String noComment = stripComment(orig);
            String trimmed = noComment.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.equals("voices:") || trimmed.equals("entries:") || trimmed.equals("---")) continue;
            int indent = leadingSpaces(noComment);
            if (trimmed.startsWith("- ")) {
                String rest = trimmed.substring(2).trim();
                boolean blockItem = listKey != null && indent > 0 && rest.indexOf(':') < 0;
                if (blockItem && cur != null) {
                    appendListValue(cur, listKey, rest);
                    continue;
                }
                if (cur != null && !cur.isEmpty()) list.add(cur);
                cur = new LinkedHashMap<>();
                listKey = null;
                putKv(cur, rest);
                continue;
            }
            if (cur == null) continue;
            putKv(cur, trimmed);
            int c = trimmed.indexOf(':');
            if (c > 0 && trimmed.substring(c + 1).trim().isEmpty()) {
                listKey = trimmed.substring(0, c).trim().toLowerCase(Locale.ROOT);
            } else {
                listKey = null;
            }
        }
        if (cur != null && !cur.isEmpty()) list.add(cur);
        return list;
    }

    private static int leadingSpaces(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return i;
    }

    private static void appendListValue(Map<String, String> map, String key, String value) {
        String v = unquote(value);
        if (v == null || v.isEmpty()) return;
        String prev = map.get(key);
        if (prev == null || prev.isEmpty()) {
            map.put(key, v);
        } else {
            map.put(key, prev + "," + v);
        }
    }

    private static void putKv(Map<String, String> map, String line) {
        int idx = line.indexOf(':');
        if (idx <= 0) return;
        String k = line.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        String v = line.substring(idx + 1).trim();
        v = unquote(v);
        map.put(k, v);
    }
}
