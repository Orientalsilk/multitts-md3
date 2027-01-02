package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 引擎名称权威表的纯文本编解码与差异规划（从 EngineNameAuthority 抽离）：
 * 手写解析 yaml engines 段、计划数据库改名、生成诊断摘要/差异报告。无 Android/文件依赖。
 */
public final class EngineNameAuthorityPolicy {

    private EngineNameAuthorityPolicy() {
    }

    public static LinkedHashMap<String, String> parseEngineSection(String text) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        boolean inSection = false;
        String curCode = null;
        String curName = null;
        String[] lines = text.split("\n", -1);
        for (String raw : lines) {
            String line = stripCr(raw);
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (!inSection) {
                if (trimmed.equals("engines:") || trimmed.startsWith("engines: ")) {
                    inSection = true;
                }
                continue;
            }
            boolean topLevel = line.length() > 0 && !Character.isWhitespace(line.charAt(0)) && !line.startsWith("-");
            if (topLevel && !trimmed.startsWith("-")) {
                flush(out, curCode, curName);
                break;
            }
            if (trimmed.startsWith("- !") || trimmed.contains("tts.speaker.Speaker")) {
                flush(out, curCode, curName);
                break;
            }
            String body = trimmed;
            if (body.startsWith("- ")) {
                flush(out, curCode, curName);
                curCode = null;
                curName = null;
                body = body.substring(2).trim();
            }
            int colon = body.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = body.substring(0, colon).trim();
            String val = cleanScalar(body.substring(colon + 1));
            if ("code".equals(key)) {
                curCode = val;
            } else if ("name".equals(key)) {
                curName = val;
            }
        }
        flush(out, curCode, curName);
        return out;
    }

    private static void flush(Map<String, String> out, String code, String name) {
        if (code == null || code.isEmpty()) {
            return;
        }
        if (name == null || name.isEmpty()) {
            return;
        }
        out.put(code, name);
    }

    private static String cleanScalar(String v) {
        if (v == null) {
            return "";
        }
        String s = v.trim();
        if (s.isEmpty() || "null".equals(s) || "~".equals(s)) {
            return "";
        }
        if (s.length() >= 2) {
            char c0 = s.charAt(0);
            char c1 = s.charAt(s.length() - 1);
            if ((c0 == '\'' && c1 == '\'') || (c0 == '"' && c1 == '"')) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        if ("null".equals(s) || "~".equals(s)) {
            return "";
        }
        return s;
    }

    private static String stripCr(String s) {
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }

    /** 返回"需要按 yaml 权威名改写的行"，每项 {code, 库里名字, yaml 名字}。 */
    public static List<String[]> planRepairs(Map<String, String> db, Map<String, String> yaml) {
        List<String[]> out = new ArrayList<>();
        if (db == null || yaml == null) {
            return out;
        }
        for (Map.Entry<String, String> e : db.entrySet()) {
            String code = e.getKey();
            String dbName = e.getValue() == null ? "" : e.getValue();
            String yamlName = yaml.get(code);
            if (yamlName == null || yamlName.isEmpty()) {
                continue;
            }
            if (!yamlName.equals(dbName)) {
                out.add(new String[]{code, dbName, yamlName});
            }
        }
        return out;
    }

    public static String diffReport(Map<String, String> db, Map<String, String> yaml) {
        if (db == null || yaml == null) {
            return "引擎表·yaml 对比：数据不全";
        }
        List<String> ghosts = new ArrayList<>();
        for (Map.Entry<String, String> e : db.entrySet()) {
            if (!yaml.containsKey(e.getKey())) {
                ghosts.add(e.getKey() + "=" + (e.getValue() == null ? "" : e.getValue()));
            }
        }
        List<String> missing = new ArrayList<>();
        for (String code : yaml.keySet()) {
            if (!db.containsKey(code)) {
                missing.add(code);
            }
        }
        List<String[]> repairs = planRepairs(db, yaml);
        StringBuilder sb = new StringBuilder(160);
        sb.append("引擎表 ").append(db.size()).append(" 行 · yaml ").append(yaml.size()).append(" 个");
        sb.append(" · 幽灵行 ").append(ghosts.size());
        if (!ghosts.isEmpty()) {
            sb.append(limit(ghosts, 6));
        }
        sb.append(" · 未导入 ").append(missing.size());
        if (!missing.isEmpty()) {
            sb.append(limit(missing, 6));
        }
        sb.append(" · 改名冲突 ").append(repairs.size());
        if (!repairs.isEmpty()) {
            List<String> pairs = new ArrayList<>();
            for (String[] r : repairs) {
                pairs.add(r[0] + ":" + r[1] + "->" + r[2]);
            }
            sb.append(limit(pairs, 6));
        }
        return sb.toString();
    }

    public static String scanSummary(Map<String, ? extends Map<String, String>> scan) {
        if (scan == null || scan.isEmpty()) {
            return "files/ 下没扫到任何带 engines 段的 yaml";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, ? extends Map<String, String>> e : scan.entrySet()) {
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            Map<String, String> m = e.getValue();
            List<String> pairs = new ArrayList<>();
            for (Map.Entry<String, String> en : m.entrySet()) {
                pairs.add(en.getKey() + "=" + en.getValue());
            }
            sb.append(e.getKey()).append(": ").append(m.size()).append(" 个").append(limit(pairs, 14));
        }
        return sb.toString();
    }

    public static String dbSummary(Map<String, String> db) {
        if (db == null || db.isEmpty()) {
            return "数据库里没读到 engine 表";
        }
        List<String> pairs = new ArrayList<>();
        for (Map.Entry<String, String> e : db.entrySet()) {
            pairs.add(e.getKey() + "=" + (e.getValue() == null ? "" : e.getValue()));
        }
        return db.size() + " 行" + limit(pairs, 40);
    }

    private static String limit(List<String> list, int max) {
        StringBuilder sb = new StringBuilder(" [");
        int n = Math.min(max, list.size());
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(list.get(i));
        }
        if (list.size() > max) {
            sb.append(", …");
        }
        sb.append("]");
        return sb.toString();
    }
}
