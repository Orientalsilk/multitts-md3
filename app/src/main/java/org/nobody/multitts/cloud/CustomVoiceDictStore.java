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
import java.util.LinkedHashSet;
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
        public final String groups;      // 自定义角色分组，逗号分隔（如 男性主角,男性青年 / 女性中年,女性主角）
        public final float confidence;   // 0.0~1.0，未填为 -1
        public final boolean reviewed;   // 是否已人工复核
        public final String hint;        // 听辨重点提示（可选）

        Entry(String id, String engine, String platform, String code, String name,
              String gender, String ageGroup, String tags, String baseGroup,
              float confidence, boolean reviewed, String hint) {
            this(id, engine, platform, code, name, gender, ageGroup, tags, baseGroup, "", confidence, reviewed, hint);
        }

        Entry(String id, String engine, String platform, String code, String name,
              String gender, String ageGroup, String tags, String baseGroup, String groups,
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
            this.groups = safe(groups);
            this.confidence = confidence;
            this.reviewed = reviewed;
            this.hint = safe(hint);
        }

        public boolean hasGroup(String target) {
            String t = normalizeSingleGroup(target);
            if (t.isEmpty() || groups.isEmpty()) return false;
            for (String g : groups.split("[,，]+")) {
                if (t.equals(normalizeSingleGroup(g))) return true;
            }
            return false;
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
        File f = new File(ctx.getApplicationContext().getFilesDir(), FILE_NAME);
        if (!f.isFile()) {
            loaded = true;
            return;
        }
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) bos.write(buf, 0, n);
            applyParsed(parseYaml(bos.toString("UTF-8")));
            loaded = true;   // 只有解析成功才算加载完成，坏文件下次还能重试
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
        List<Entry> incoming = new ArrayList<>();
        int skipped = 0;
        for (Map<String, String> m : rawItems) {
            Entry e = buildEntry(m);
            if (e != null) {
                incoming.add(e);
            } else {
                skipped++;
            }
        }
        if (incoming.isEmpty()) {
            return new ImportResult(0, skipped, "未解析到有效条目（请检查是否包含 id 或 engine+code）");
        }
        try {
            // 追加合并：同键（id / engine+code / platform:code）用新值覆盖，其余保留，避免第二批把第一批清掉
            Map<String, Entry> merged = new LinkedHashMap<>();
            File f = new File(ctx.getApplicationContext().getFilesDir(), FILE_NAME);
            if (f.isFile()) {
                try (FileInputStream fis = new FileInputStream(f)) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = fis.read(buf)) >= 0) bos.write(buf, 0, n);
                    for (Entry old : parseYaml(bos.toString("UTF-8"))) merged.put(keyOf(old), old);
                } catch (Throwable ignored) {}
            }
            int added = 0, updated = 0;
            for (Entry e : incoming) {
                String k = keyOf(e);
                if (merged.containsKey(k)) updated++;
                else added++;
                merged.put(k, e);
            }
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(serialize(new ArrayList<>(merged.values())).getBytes(StandardCharsets.UTF_8));
            }
            loaded = true;
            applyParsed(new ArrayList<>(merged.values()));
            BackgroundRoleAnalyzer.invalidatePoolSnapshot();
            return new ImportResult(merged.size(), skipped,
                    "已导入：新增 " + added + " / 更新 " + updated + "，当前共 " + merged.size() + " 条"
                            + (skipped > 0 ? "（跳过 " + skipped + " 条无效项）" : ""));
        } catch (Throwable t) {
            return new ImportResult(0, skipped, "保存失败：" + t.getMessage());
        }
    }

    private static String keyOf(Entry e) {
        if (e == null) return "";
        if (!e.id.isEmpty()) return "id:" + e.id.toLowerCase(Locale.ROOT);
        if (!e.engine.isEmpty() && !e.code.isEmpty()) {
            return "ec:" + (e.engine + "_" + e.code).toLowerCase(Locale.ROOT);
        }
        return "pc:" + (e.platform + ":" + e.code).toLowerCase(Locale.ROOT);
    }

    /** 把内存里的条目写成规范 YAML（导入后落盘用，字段顺序固定、可直接再导入）。 */
    static String serialize(List<Entry> entries) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 自定义音色词典（由 MultiTTS 自动生成，可继续手工编辑再导入）\n");
        for (Entry e : entries) {
            if (e == null) continue;
            sb.append("-");
            if (!e.id.isEmpty()) sb.append(" id: ").append(quote(e.id));
            sb.append("\n");
            if (!e.engine.isEmpty()) sb.append("  engine: ").append(quote(e.engine)).append("\n");
            if (!e.platform.isEmpty()) sb.append("  platform: ").append(quote(e.platform)).append("\n");
            if (!e.code.isEmpty()) sb.append("  code: ").append(quote(e.code)).append("\n");
            if (!e.name.isEmpty()) sb.append("  name: ").append(quote(e.name)).append("\n");
            if (!e.gender.isEmpty()) sb.append("  gender: ").append(e.gender).append("\n");
            if (!e.ageGroup.isEmpty()) sb.append("  age: ").append(e.ageGroup).append("\n");
            if (!e.tags.isEmpty()) sb.append("  tags: [").append(e.tags.replace(",", ", ")).append("]\n");
            if (!e.baseGroup.isEmpty()) sb.append("  base_group: ").append(quote(e.baseGroup)).append("\n");
            if (!e.groups.isEmpty()) sb.append("  groups: [").append(e.groups).append("]\n");
            if (e.confidence >= 0f) sb.append("  confidence: ").append(e.confidence).append("\n");
            sb.append("  reviewed: ").append(e.reviewed).append("\n");
            if (!e.hint.isEmpty()) sb.append("  hint: ").append(quote(e.hint)).append("\n");
        }
        return sb.toString();
    }

    private static String quote(String v) {
        String s = v == null ? "" : v;
        if (s.isEmpty()) return "''";
        boolean need = s.contains(":") || s.contains("#") || s.startsWith(" ") || s.endsWith(" ")
                || s.startsWith("-") || s.startsWith("[") || s.startsWith("{") || s.startsWith("'")
                || s.startsWith("\"");
        if (!need) return s;
        return "'" + s.replace("'", "''") + "'";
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

    /** 导出"合并词典"：自定义层覆盖内置层后，按 id 输出一份可直接再导入的 YAML。 */
    public static synchronized String exportMergedYaml(Context ctx) {
        ensureLoaded(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append("# MultiTTS 音色词典导出（当前生效的自定义层，可再导入）\n");
        sb.append("# 可直接再导入，用于换设备/换账号后恢复同一套音色标注\n");
        java.util.Map<String, Entry> merged = new java.util.LinkedHashMap<>(byId);
        for (Entry e : merged.values()) {
            if (e == null || e.id == null || e.id.isEmpty()) continue;
            sb.append("- id: ").append(e.id).append('\n');
            if (!e.name.isEmpty()) sb.append("  name: ").append(e.name).append('\n');
            if (!e.gender.isEmpty()) sb.append("  gender: ").append(e.gender).append('\n');
            if (!e.ageGroup.isEmpty()) sb.append("  age: ").append(e.ageGroup).append('\n');
            if (!e.baseGroup.isEmpty()) sb.append("  base: ").append(e.baseGroup).append('\n');
            if (!e.groups.isEmpty()) sb.append("  groups: [").append(e.groups).append("]\n");
            if (!e.tags.isEmpty()) sb.append("  tags: [").append(e.tags).append("]\n");
            if (!e.hint.isEmpty()) sb.append("  hint: ").append(e.hint).append('\n');
            sb.append("  reviewed: ").append(e.reviewed).append('\n');
        }
        return sb.toString();
    }

    /** 导出到应用私有目录，返回绝对路径；失败返回 null。 */
    public static synchronized String exportMergedYamlToFile(Context ctx) {
        if (ctx == null) return null;
        try {
            String yaml = exportMergedYaml(ctx);
            java.io.File dir = new java.io.File(ctx.getFilesDir(), "exports");
            if (!dir.exists() && !dir.mkdirs()) return null;
            java.io.File out = new java.io.File(dir, "multitts_dict_merged.yaml");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
            fos.write(yaml.getBytes("UTF-8"));
            fos.close();
            return out.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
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

    static void applyParsed(List<Entry> entries) {
        Map<String, Entry> newById = new LinkedHashMap<>();
        Map<String, Entry> newByEng = new LinkedHashMap<>();
        Map<String, Entry> newByPlat = new LinkedHashMap<>();
        int count = 0;
        for (Entry e : entries) {
            if (e == null) continue;
            count++;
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
        byId = new HashMap<>(newById);
        byEngineCode = new HashMap<>(newByEng);
        byPlatformCode = new HashMap<>(newByPlat);
        totalCount = count;
    }

    private static List<Entry> parseYaml(String raw) {
        List<Entry> out = new ArrayList<>();
        for (Map<String, String> m : parseYamlBlocks(raw)) {
            Entry e = buildEntry(m);
            if (e != null) out.add(e);
        }
        return out;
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
    static List<Map<String, String>> parseYamlBlocks(String raw) {
        List<Map<String, String>> list = new ArrayList<>();
        if (TextUtils.isEmpty(raw)) return list;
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
        if (TextUtils.isEmpty(v)) return;
        String prev = map.get(key);
        if (TextUtils.isEmpty(prev)) {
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

    static Entry buildEntry(Map<String, String> m) {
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
        String rawGroups = firstNonEmpty(m, "groups", "group", "role_group", "role", "bucket", "buckets");
        if (rawGroups.startsWith("[") && rawGroups.endsWith("]")) {
            rawGroups = rawGroups.substring(1, rawGroups.length() - 1);
        }
        String groups = normalizeGroups(rawGroups);
        float conf = parseConfidence(firstNonEmpty(m, "confidence", "conf", "score"));
        boolean reviewed = parseBool(firstNonEmpty(m, "reviewed", "verified", "manual"));
        String hint = firstNonEmpty(m, "hint", "note", "focus");
        return new Entry(id, engine, platform, code, name, gender, age, tags, baseGroup, groups, conf, reviewed, hint);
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
        // “成年”在本书库口径里是青年（v12-v15 已统一），不是中年
        if (s.equals("young") || s.contains("青年") || s.contains("成年")) return "young";
        if (s.equals("middle") || s.contains("中年") || s.contains("壮年")) return "middle";
        if (s.equals("elder") || s.contains("老年") || s.contains("老人") || s.contains("老太太")
                || s.contains("老爷子") || s.contains("老翁") || s.contains("老朽") || s.contains("年迈")) return "elder";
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

    /**
     * 从系统文件选择器返回的 Uri 读取并按 id 合并导入自定义词典。
     * 支持 .yaml / .yml 文本文件，以及 .zip 压缩包（优先读取 *voice_dict*.yaml / *custom_voice_dict*.yaml / *dict*.yaml，
     * 其次读取第一个非 config.yaml 的 .yaml/.yml，兜底读取任意 .yaml/.yml）。
     */
    public static ImportResult importFromUri(Context ctx, android.net.Uri uri) {
        if (ctx == null || uri == null) {
            return new ImportResult(0, 0, "未选择文件");
        }
        String fileName = queryDisplayName(ctx, uri);
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        try {
            byte[] raw;
            try (java.io.InputStream is = ctx.getContentResolver().openInputStream(uri)) {
                if (is == null) return new ImportResult(0, 0, "无法打开所选文件");
                raw = readAllBytes(is, 8 * 1024 * 1024);
            }
            if (raw.length == 0) return new ImportResult(0, 0, "所选文件为空");
            boolean isZip = lower.endsWith(".zip")
                    || (raw.length >= 4 && raw[0] == 0x50 && raw[1] == 0x4B);
            String yamlText;
            String pickedName = fileName;
            if (isZip) {
                String[] found = extractBestYamlFromZip(raw);
                if (found == null) {
                    return new ImportResult(0, 0, "ZIP 包内未找到 .yaml / .yml 词典文件");
                }
                pickedName = found[0];
                yamlText = found[1];
            } else {
                yamlText = new String(raw, StandardCharsets.UTF_8);
            }
            ImportResult res = importYamlText(ctx, yamlText);
            if (res.count > 0 && !TextUtils.isEmpty(pickedName)) {
                return new ImportResult(res.count, res.skipped, "[" + pickedName + "] " + res.message);
            }
            if (res.count == 0 && isZip) {
                // 明确告诉用户挑中的是哪个文件，避免把 config.yaml / 说明文件当词典还毫无提示
                return new ImportResult(0, res.skipped,
                        "[" + pickedName + "] " + res.message + "（压缩包内未挑到有效词典，建议只把 *voice_dict*.yaml 打进去）");
            }
            return res;
        } catch (Throwable t) {
            return new ImportResult(0, 0, "读取文件失败：" + t.getMessage());
        }
    }

    private static String[] extractBestYamlFromZip(byte[] zipBytes) throws Exception {
        String bestName = null;
        String bestText = null;
        int bestRank = -1;
        try (java.util.zip.ZipInputStream zis =
                     new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zipBytes))) {
            java.util.zip.ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                if (ze.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String name = ze.getName();
                String low = name == null ? "" : name.toLowerCase(Locale.ROOT);
                if (low.endsWith(".yaml") || low.endsWith(".yml")) {
                    String base = low;
                    int slash = base.lastIndexOf('/');
                    if (slash >= 0) base = base.substring(slash + 1);
                    int rank;
                    if (base.contains("custom_voice_dict") || base.contains("voice_dict")) rank = 4;
                    else if (base.contains("dict")) rank = 3;
                    else if (!base.equals("config.yaml") && !base.equals("config.yml")) rank = 2;
                    else rank = 1;
                    if (rank > bestRank) {
                        byte[] data = readAllBytes(zis, 6 * 1024 * 1024);
                        bestRank = rank;
                        bestName = name;
                        bestText = new String(data, StandardCharsets.UTF_8);
                    }
                }
                zis.closeEntry();
            }
        }
        return bestText != null ? new String[]{bestName, bestText} : null;
    }

    private static String queryDisplayName(Context ctx, android.net.Uri uri) {
        try (android.database.Cursor c = ctx.getContentResolver().query(
                uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Throwable ignored) {}
        return uri.getLastPathSegment();
    }

    private static byte[] readAllBytes(java.io.InputStream is, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = is.read(buf)) >= 0) {
            total += n;
            if (total > maxBytes) {
                throw new IllegalArgumentException("文件超过大小上限 (" + (maxBytes / 1024 / 1024) + " MB)");
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    public static String normalizeSingleGroup(String raw) {
        String s = safe(raw);
        if (s.isEmpty()) return "";
        String lower = s.toLowerCase(Locale.ROOT);
        if (s.equals("男主") || s.equals("男主角") || s.equals("男性主角") || lower.equals("male_lead")) return "男性主角";
        if (s.equals("女主") || s.equals("女主角") || s.equals("女性主角") || lower.equals("female_lead")) return "女性主角";
        if (s.equals("女少年") || s.equals("女性少年") || s.equals("少女") || lower.equals("female_teen")) return "女性少年";
        if (s.equals("男少年") || s.equals("男性少年") || s.equals("少年") || lower.equals("male_teen")) return "男性少年";
        if (s.equals("女青年") || s.equals("女性青年") || lower.equals("female_young")) return "女性青年";
        if (s.equals("男青年") || s.equals("男性青年") || lower.equals("male_young")) return "男性青年";
        if (s.equals("女中年") || s.equals("女性中年") || s.equals("女中") || lower.equals("female_middle")) return "女性中年";
        if (s.equals("男中年") || s.equals("男性中年") || s.equals("男中") || lower.equals("male_middle")) return "男性中年";
        if (s.equals("女老年") || s.equals("女性老年") || s.equals("女老") || lower.equals("female_elder")) return "女性老年";
        if (s.equals("男老年") || s.equals("男性老年") || s.equals("男老") || lower.equals("male_elder")) return "男性老年";
        if (s.contains("童") || s.contains("娃") || lower.equals("child")) return "儿童";
        if (s.contains("旁白") || s.contains("解说") || lower.equals("narrator")) return "旁白";
        return s;
    }

    public static String normalizeGroups(String raw) {
        String s = safe(raw);
        if (s.isEmpty()) return "";
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String part : s.split("[,，/、;；\\s]+")) {
            String norm = normalizeSingleGroup(unquote(part));
            if (!norm.isEmpty()) out.add(norm);
        }
        return out.isEmpty() ? "" : TextUtils.join(",", out);
    }
}
