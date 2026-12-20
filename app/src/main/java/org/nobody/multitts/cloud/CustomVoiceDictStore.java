package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 用户自定义音色词典（YAML 格式，零外部依赖）。
 * 优先级：人工单条校对 (VoiceMetaStore manual) > 本自定义词典 (按完整 id > engine+code > platform+code) > 内置 VoiceNameDict > 自动分析。
 * 持久化到 filesDir/custom_voice_dict.yaml，升级 APK 不丢失，支持一键清空。
 */
public final class CustomVoiceDictStore {

    private static final String FILE_NAME = "custom_voice_dict.yaml";

    public static final class Entry {
        public final String id;          // 完整 voiceId，如 bdetts_xinlu1（推荐，零跨平台冲突）
        public final String engine;      // 引擎前缀，如 bdetts / microsoft / bytedance
        public final String platform;    // 平台名，如 微软 / 豆包 / 讯飞
        public final String code;        // 平台内短代号，如 xiaoyan / xinlu1
        public final String name;        // 中文显示名
        public final String gender;      // male / female / ""
        public final String ageGroup;    // child / teen / young / middle / elder / ""
        public final String tags;        // 逗号分隔的标准 10 个标签
        public final String baseGroup;   // 同源/近似音色组，如 Xiaoxuan（用于避免多角色串音）
        public final float confidence;   // 0.0~1.0，未填为 -1
        public final boolean reviewed;   // 是否已人工复核
        public final String hint;        // 听辨重点提示（可选）

        Entry(String id, String engine, String platform, String code, String name,
              String gender, String ageGroup, String tags, String baseGroup,
              float confidence, boolean reviewed, String hint) {
            this.id = safe(id);
            this.engine = safe(engine);
            this.platform = safe(platform);
            this.code = safe(code);
            this.name = safe(name);
            this.gender = safe(gender);
            this.ageGroup = safe(ageGroup);
            this.tags = safe(tags);
            this.baseGroup = safe(baseGroup);
            this.confidence = confidence;
            this.reviewed = reviewed;
            this.hint = safe(hint);
        }
    }

    public static final class ImportResult {
        public final int count;
        public final int skipped;
        public final String message;

        ImportResult(int count, int skipped, String message) {
            this.count = count;
            this.skipped = skipped;
            this.message = message;
        }
    }

    private static volatile boolean loaded = false;
    private static volatile Map<String, Entry> byId = new HashMap<>();
    private static volatile Map<String, Entry> byEngineCode = new HashMap<>();
    private static volatile Map<String, Entry> byPlatformCode = new HashMap<>();
    private static volatile int totalCount = 0;

    private CustomVoiceDictStore() {}

    public static synchronized void ensureLoaded(Context ctx) {
        if (loaded || ctx == null) return;
        loaded = true;
        File f = new File(ctx.getApplicationContext().getFilesDir(), FILE_NAME);
        if (!f.isFile()) return;
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) bos.write(buf, 0, n);
            applyParsed(parseYaml(bos.toString("UTF-8")));
        } catch (Throwable ignored) {}
    }

    public static synchronized int getEntryCount(Context ctx) {
        ensureLoaded(ctx);
        return totalCount;
    }

    public static Entry lookupCached(String voiceId, String displayName) {
        if (totalCount == 0) return null;
        if (!TextUtils.isEmpty(voiceId)) {
            String key = voiceId.trim().toLowerCase(Locale.ROOT);
            Entry e = byId.get(key);
            if (e != null) return e;
            e = byEngineCode.get(key);
            if (e != null) return e;
        }
        if (!TextUtils.isEmpty(displayName)) {
            String dKey = displayName.trim().toLowerCase(Locale.ROOT);
            Entry e = byId.get(dKey);
            if (e != null) return e;
            e = byPlatformCode.get(dKey);
            if (e != null) return e;
        }
        return null;
    }

    public static Entry lookup(Context ctx, String voiceId, String displayName) {
        ensureLoaded(ctx);
        return lookupCached(voiceId, displayName);
    }

    public static String getBaseGroupCached(String voiceId) {
        Entry e = lookupCached(voiceId, null);
        return e != null ? e.baseGroup : "";
    }

    public static synchronized ImportResult importYamlText(Context ctx, String rawYaml) {
        if (ctx == null) return new ImportResult(0, 0, "上下文为空");
        if (TextUtils.isEmpty(rawYaml) || rawYaml.trim().isEmpty()) {
            return new ImportResult(0, 0, "YAML 内容为空");
        }
        List<Map<String, String>> rawItems = parseYamlBlocks(rawYaml);
        List<Entry> entries = new ArrayList<>();
        int skipped = 0;
        for (Map<String, String> m : rawItems) {
            Entry e = buildEntry(m);
            if (e != null) {
                entries.add(e);
            } else {
                skipped++;
            }
        }
        if (entries.isEmpty()) {
            return new ImportResult(0, skipped, "未解析到有效条目（请检查是否包含 id 或 engine+code）");
        }
        try {
            File f = new File(ctx.getApplicationContext().getFilesDir(), FILE_NAME);
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(rawYaml.getBytes(StandardCharsets.UTF_8));
            }
            loaded = true;
            applyParsed(entries);
            BackgroundRoleAnalyzer.invalidatePoolSnapshot();
            return new ImportResult(entries.size(), skipped,
                    "已导入 " + entries.size() + " 条自定义音色"
                            + (skipped > 0 ? "（跳过 " + skipped + " 条无效项）" : ""));
        } catch (Throwable t) {
            return new ImportResult(0, skipped, "保存失败：" + t.getMessage());
        }
    }

    public static synchronized void clear(Context ctx) {
        byId = new HashMap<>();
        byEngineCode = new HashMap<>();
        byPlatformCode = new HashMap<>();
        totalCount = 0;
        loaded = true;
        if (ctx != null) {
            try {
                File f = new File(ctx.getApplicationContext().getFilesDir(), FILE_NAME);
                if (f.exists()) f.delete();
            } catch (Throwable ignored) {}
        }
        BackgroundRoleAnalyzer.invalidatePoolSnapshot();
    }

    public static String buildSampleYaml() {
        return "# 自定义音色词典模板（UTF-8，保存为 .yaml 或直接粘贴导入）\n"
                + "# 标签限定 10 个：低沉, 清亮, 沙哑, 磁性, 温柔, 轻快, 沉稳, 威严, 冷冽, 活泼\n"
                + "- id: bdetts_xinlu1\n"
                + "  engine: bdetts\n"
                + "  code: xinlu1\n"
                + "  name: 晓萱欢快\n"
                + "  gender: female\n"
                + "  age: young\n"
                + "  tags: [轻快, 清亮]\n"
                + "  base_group: Xiaoxuan\n"
                + "  confidence: 0.85\n"
                + "  reviewed: true\n"
                + "  hint: 确认是否偏少女\n"
                + "\n"
                + "- id: bdetts_xinlu2\n"
                + "  name: 晓萱冷静\n"
                + "  gender: female\n"
                + "  age: young\n"
                + "  tags: [沉稳, 冷冽]\n"
                + "  base_group: Xiaoxuan\n"
                + "  confidence: 0.85\n"
                + "  reviewed: false\n";
    }

    private static void applyParsed(List<Entry> entries) {
        Map<String, Entry> newById = new HashMap<>();
        Map<String, Entry> newByEng = new HashMap<>();
        Map<String, Entry> newByPlat = new HashMap<>();
        for (Entry e : entries) {
            if (!e.id.isEmpty()) {
                newById.put(e.id.toLowerCase(Locale.ROOT), e);
            }
            if (!e.engine.isEmpty() && !e.code.isEmpty()) {
                String k = (e.engine + "_" + e.code).toLowerCase(Locale.ROOT);
                newByEng.put(k, e);
            }
            if (!e.platform.isEmpty() && !e.code.isEmpty()) {
                String k = (e.platform + ":" + e.code).toLowerCase(Locale.ROOT);
                newByPlat.put(k, e);
            }
        }
        byId = newById;
        byEngineCode = newByEng;
        byPlatformCode = newByPlat;
        totalCount = entries.size();
    }

    private static List<Entry> parseYaml(String raw) {
        List<Entry> out = new ArrayList<>();
        for (Map<String, String> m : parseYamlBlocks(raw)) {
            Entry e = buildEntry(m);
            if (e != null) out.add(e);
        }
        return out;
    }

    private static List<Map<String, String>> parseYamlBlocks(String raw) {
        List<Map<String, String>> list = new ArrayList<>();
        if (TextUtils.isEmpty(raw)) return list;
        if (raw.startsWith("\uFEFF")) raw = raw.substring(1);
        String[] lines = raw.replace("\r\n", "\n").replace("\r", "\n").split("\n");
        Map<String, String> cur = null;
        for (String orig : lines) {
            if (orig == null) continue;
            String trimmed = stripComment(orig).trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.equals("voices:") || trimmed.equals("entries:") || trimmed.equals("---")) continue;
            if (trimmed.startsWith("- ")) {
                if (cur != null && !cur.isEmpty()) list.add(cur);
                cur = new LinkedHashMap<>();
                String rest = trimmed.substring(2).trim();
                putKv(cur, rest);
            } else if (cur != null) {
                putKv(cur, trimmed);
            }
        }
        if (cur != null && !cur.isEmpty()) list.add(cur);
        return list;
    }

    private static void putKv(Map<String, String> map, String line) {
        int idx = line.indexOf(':');
        if (idx <= 0) return;
        String k = line.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        String v = line.substring(idx + 1).trim();
        v = unquote(v);
        map.put(k, v);
    }

    private static Entry buildEntry(Map<String, String> m) {
        if (m == null || m.isEmpty()) return null;
        String id = firstNonEmpty(m, "id", "voice_id", "voiceid");
        String engine = firstNonEmpty(m, "engine", "engine_code", "prefix");
        String platform = firstNonEmpty(m, "platform", "provider");
        String code = firstNonEmpty(m, "code", "speaker", "voice");
        if (id.isEmpty() && !engine.isEmpty() && !code.isEmpty()) {
            id = engine + "_" + code;
        }
        if (id.isEmpty() && (platform.isEmpty() || code.isEmpty())) {
            return null;
        }
        String name = firstNonEmpty(m, "name", "display_name", "label");
        String gender = normalizeGender(firstNonEmpty(m, "gender", "sex"));
        String age = normalizeAge(firstNonEmpty(m, "age", "age_group", "agegroup"));
        String rawTags = firstNonEmpty(m, "tags", "traits", "style");
        if (rawTags.startsWith("[") && rawTags.endsWith("]")) {
            rawTags = rawTags.substring(1, rawTags.length() - 1);
        }
        String tags = VoiceTimbreAnalyzer.normalizeTagList(rawTags);
        String baseGroup = firstNonEmpty(m, "base_group", "basegroup", "family", "same_source");
        float conf = parseConfidence(firstNonEmpty(m, "confidence", "conf", "score"));
        boolean reviewed = parseBool(firstNonEmpty(m, "reviewed", "verified", "manual"));
        String hint = firstNonEmpty(m, "hint", "note", "focus");
        return new Entry(id, engine, platform, code, name, gender, age, tags, baseGroup, conf, reviewed, hint);
    }

    private static String normalizeGender(String g) {
        String s = safe(g).toLowerCase(Locale.ROOT);
        if (s.equals("male") || s.equals("m") || s.contains("男")) return "male";
        if (s.equals("female") || s.equals("f") || s.contains("女")) return "female";
        return "";
    }

    private static String normalizeAge(String a) {
        String s = safe(a).toLowerCase(Locale.ROOT);
        if (s.equals("child") || s.contains("童") || s.contains("幼")) return "child";
        if (s.equals("teen") || s.contains("少年") || s.contains("少女")) return "teen";
        if (s.equals("young") || s.contains("青年")) return "young";
        if (s.equals("middle") || s.contains("中年") || s.contains("成年")) return "middle";
        if (s.equals("elder") || s.contains("老年") || s.contains("老")) return "elder";
        return "";
    }

    private static float parseConfidence(String s) {
        if (TextUtils.isEmpty(s)) return -1f;
        try {
            float v = Float.parseFloat(s.trim());
            if (v > 1f && v <= 100f) v /= 100f;
            if (v >= 0f && v <= 1f) return v;
        } catch (Throwable ignored) {}
        return -1f;
    }

    private static boolean parseBool(String s) {
        String v = safe(s).toLowerCase(Locale.ROOT);
        return v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("是") || v.equals("已复核");
    }

    private static String stripComment(String line) {
        boolean inSingle = false, inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (c == '#' && !inSingle && !inDouble) return line.substring(0, i);
        }
        return line;
    }

    private static String unquote(String s) {
        if (s.length() >= 2) {
            if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
                return s.substring(1, s.length() - 1).trim();
            }
        }
        return s;
    }

    private static String firstNonEmpty(Map<String, String> m, String... keys) {
        for (String k : keys) {
            String v = m.get(k);
            if (!TextUtils.isEmpty(v)) return v.trim();
        }
        return "";
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
