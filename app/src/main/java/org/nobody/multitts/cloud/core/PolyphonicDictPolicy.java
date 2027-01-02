package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * AI 多音字纠错词库的纯文本策略：安全校验、JSON 裁剪、YAML 片段渲染与规则计数。
 */
public final class PolyphonicDictPolicy {

    private PolyphonicDictPolicy() {
    }

    public static final class Entry {
        public final String original;
        public final String replacement;

        public Entry(String original, String replacement) {
            this.original = original;
            this.replacement = replacement;
        }
    }

    public static final class Rendered {
        public final int count;
        public final String yamlAppend;
        public final String previewText;

        Rendered(int count, String yamlAppend, String previewText) {
            this.count = count;
            this.yamlAppend = yamlAppend;
            this.previewText = previewText;
        }
    }

    public static boolean isSafePolyphonicPair(String k, String v) {
        if (k == null || v == null) return false;
        if (k.indexOf('\n') >= 0 || k.indexOf('\r') >= 0 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) return false;
        String kt = k.trim();
        String vt = v.trim();
        if (kt.isEmpty() || vt.isEmpty() || kt.equals(vt)) return false;
        return kt.matches("\\A[\\u4e00-\\u9fa5]{2,8}\\z") && vt.matches("\\A[\\u4e00-\\u9fa5]{2,8}\\z");
    }

    /** 去掉 AI 返回里的 Markdown 围栏或前后解释，只保留首个 { 到最后一个 } 的对象片段。 */
    public static String extractJsonObject(String content) {
        if (content == null) return "";
        int sIdx = content.indexOf('{');
        int eIdx = content.lastIndexOf('}');
        if (sIdx >= 0 && eIdx > sIdx) {
            return content.substring(sIdx, eIdx + 1);
        }
        return content;
    }

    public static Rendered render(Iterable<? extends Map.Entry<String, String>> pairs) {
        List<Entry> valid = new ArrayList<>();
        if (pairs != null) {
            for (Map.Entry<String, String> pair : pairs) {
                if (pair == null) continue;
                String k = pair.getKey() != null ? pair.getKey().trim() : "";
                String v = pair.getValue() != null ? pair.getValue().trim() : "";
                if (!isSafePolyphonicPair(k, v)) continue;
                valid.add(new Entry(k, v));
            }
        }
        return renderEntries(valid);
    }

    public static Rendered renderEntries(List<Entry> entries) {
        StringBuilder yamlAppend = new StringBuilder();
        StringBuilder preview = new StringBuilder();
        int validCount = 0;
        if (entries != null) {
            for (Entry e : entries) {
                if (e == null) continue;
                String k = e.original != null ? e.original.trim() : "";
                String v = e.replacement != null ? e.replacement.trim() : "";
                if (!isSafePolyphonicPair(k, v)) continue;
                validCount++;
                yamlAppend.append("\n- name: 'AI纠错-").append(k.replace("'", "''")).append("'")
                        .append("\n  pattern: '").append(k.replace("'", "''")).append("'")
                        .append("\n  replacement: '").append(v.replace("'", "''")).append("'")
                        .append("\n  enable: true\n");
                preview.append(validCount).append(". ").append(k).append("  →  ").append(v).append("\n");
            }
        }
        return new Rendered(validCount, yamlAppend.toString(), preview.toString().trim());
    }

    public static int countRules(String yamlText) {
        if (yamlText == null || yamlText.isEmpty()) return 0;
        int cnt = 0;
        for (String line : yamlText.split("\\r?\\n")) {
            if (line.trim().startsWith("- name:")) cnt++;
        }
        return cnt;
    }
}
