package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.widget.Toast;

import org.nobody.multitts.cloud.ui.CloudThemeHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 全本图书人物本地预扫 &amp; 外部书本人物表（book_roles.yaml / .json / .zip）互通工具。
 * - 流式逐行读取 TXT（自动识别 UTF-8 BOM / UTF-8 / GB18030）与 EPUB（ZipInputStream 逐章去标签）。
 * - 基于对话动作锚点提取高频主要人物，统计出现次数、对话次数、性别/年龄线索与代表句。
 * - 与外部工具（如 qubxdeal）共用 book_roles.yaml / .json 协议，直接写入宿主 O6.d.k 与 roles.yaml。
 */
public final class BookRoleScanner {

    private static final int MAX_BOOK_ROLES_BYTES = 8 * 1024 * 1024;
    private static final int MAX_ZIP_ENTRY_BYTES = 6 * 1024 * 1024;
    private static final int MAX_TOP_CHARACTERS = 50;
    private static final int MAX_SAMPLES_PER_CHAR = 3;
    private static final int MAX_SCAN_CHARS = 25_000_000;

    private static final String PREF_BOOK_ROLES_STORE = "book_roles_store_v1";
    private static final String KEY_LAST_YAML = "last_book_roles_yaml";
    /** fix126：按书缓存人物表里的性别/重要度/别名，重新分析/自动补音色时不再靠猜。 */
    private static final String PREF_BOOK_META_STORE = "book_role_meta_v1";

    // 说明：v76 里 PAT_SPEAKER_BEFORE_QUOTE / PAT_SPEAKER_AFTER_QUOTE 两个正则定义了却从未被引用，
    // 容易让人误以为"旁白说话人锚点"在生效。这里删除死代码，真正生效的是 DialogueAttributor 的
    // nameBeforeLastCue / nameBeforeFirstCue / 跨行唯一人名 三级判定。

    private static final Pattern PAT_HTML_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern PAT_SCRIPT_STYLE = Pattern.compile("(?is)<(script|style)[^>]*>.*?</\\1>");
    private static final Pattern PAT_QUOTE_BLOCK = Pattern.compile("[“\"「『][^”\"」』]{1,120}[”\"」』]");

    private static final Set<String> STOP_WORDS = new HashSet<>();
    static final Set<String> FEMALE_CUES = new HashSet<>();
    static final Set<String> MALE_CUES = new HashSet<>();
    static final Set<String> CHILD_CUES = new HashSet<>();
    static final Set<String> TEEN_CUES = new HashSet<>();
    static final Set<String> MIDDLE_CUES = new HashSet<>();
    static final Set<String> ELDER_CUES = new HashSet<>();
    // fix68：死亡/高龄强线索，用于 description 里没有显式 age 字段时补年龄
    static final Set<String> DEATH_AGE_CUES = new HashSet<>();
    // fix68：标准音色分组白名单——YAML 里的 group 若是「阵营/关系」而不是这 12 类之一，就忽略它、按性别年龄重推
    static final Set<String> STANDARD_VOICE_GROUPS = new HashSet<>();

    static {
        String[] stops = {
                "众人", "大家", "他们", "她们", "我们", "你们", "自己", "对方", "两人", "三人", "几人",
                "有人", "无人", "旁人", "众人", "此时", "此刻", "忽然", "突然", "连忙", "赶紧", "立刻",
                "马上", "随即", "随后", "然后", "接着", "但是", "可是", "不过", "只是", "虽然", "如果",
                "因为", "所以", "听到", "听见", "看到", "看见", "觉得", "感觉", "想到", "想起", "知道",
                "明白", "发现", "好像", "似乎", "应该", "可能", "一定", "绝对", "真的", "果然", "原来",
                "其实", "甚至", "而且", "于是", "因此", "这个", "那个", "这样", "那样", "这里", "那里",
                "什么", "怎么", "为什么", "如何", "哪里", "多少", "时候", "现在", "以前", "以后", "今天",
                "明天", "昨天", "一边", "一面", "心里", "心中", "暗暗", "默默", "微微", "轻轻", "淡淡",
                "冷冷", "缓缓", "渐渐", "慢慢", "突然间", "一会儿", "两个人", "一个人", "说话", "开口",
                "脸色", "神色", "眼神", "目光", "眉头", "嘴角", "声音", "语气", "态度", "表情", "身影",
                "房间", "屋里", "屋外", "门口", "外面", "里面", "前面", "后面", "上面", "下面", "手里",
                "身上", "脸上", "眼中", "耳边", "心头", "不禁", "不由", "无奈", "疑惑", "惊讶", "震惊",
                "开心", "高兴", "愤怒", "生气", "害怕", "担心", "紧张", "失望", "满意", "点头", "摇头",
                "叹气", "微笑", "冷笑", "苦笑", "大笑", "轻笑", "笑道", "说道", "问道", "答道", "喊道"
        };
        Collections.addAll(STOP_WORDS, stops);

        Collections.addAll(FEMALE_CUES, "她", "女", "娘", "母", "妇", "姑娘", "少女", "小姐", "丫鬟",
                "婢女", "夫人", "姨", "姐", "妹", "婆", "妃", "公主", "皇后", "未婚妻", "妻", "妻子",
                "女子", "女人", "女生", "美妇", "老妇", "大娘", "大婶", "嫂", "奶");
        Collections.addAll(MALE_CUES, "他", "男", "爹", "父", "汉子", "少年", "青年", "男子", "男人",
                "公子", "少爷", "大叔", "大伯", "叔", "舅", "兄", "弟", "爷", "老头", "老者", "老爷",
                "大人", "将军", "掌柜", "小二", "和尚", "道士", "皇帝", "王爷", "太子", "男儿", "孩儿");
        Collections.addAll(CHILD_CUES, "孩童", "小孩", "儿童", "娃娃", "奶娃", "幼童", "小丫头", "小男孩", "小女孩", "萌娃");
        Collections.addAll(TEEN_CUES, "少女", "少年", "小姑娘", "小伙", "书生", "小丫鬟");
        Collections.addAll(MIDDLE_CUES, "中年", "妇人", "妇女", "大娘", "大婶", "大叔", "大伯", "掌柜");
        Collections.addAll(ELDER_CUES, "老者", "老人", "老头", "老妇", "老太太", "老汉", "爷爷", "奶奶", "婆婆", "老爷子", "太上", "年迈", "苍老", "白发");
        Collections.addAll(DEATH_AGE_CUES, "病逝", "临终", "逝世", "去世", "年事已高", "暮年", "高龄", "年老", "白发苍苍");
        Collections.addAll(STANDARD_VOICE_GROUPS, "男性主角", "女性主角", "男性少年", "女性少年",
                "男性青年", "女性青年", "男性中年", "女性中年", "男性老年", "女性老年", "儿童", "旁白");
    }

    /** fix126：可从 book_roles 表/上次 AI 分析持久读取的稳定人物元数据。 */
    public static final class RoleMeta {
        public String name = "";
        public String gender = "";
        public String ageGroup = "";
        public String importance = "supporting";
        /** fix134：保留原始层级与对白证据量，供分配表/体检统一判定核心角色。 */
        public String roleTier = "";
        public int evidence = 0;
        public List<String> aliases = new ArrayList<>();
        public boolean isProtagonist() { return "protagonist".equalsIgnoreCase(importance); }
    }

    public static String rolePriorityToImportance(String roleTier) {
        if ("male_lead".equals(roleTier) || "female_lead".equals(roleTier)) return "protagonist";
        if ("major".equals(roleTier)) return "supporting";
        return "minor";
    }

    private static String importanceToRolePriority(String importance) {
        if ("protagonist".equalsIgnoreCase(importance)) return "major";
        if ("minor".equalsIgnoreCase(importance)) return "minor";
        return "major";
    }

    public static RoleMeta metaFromCandidate(RoleCandidate rc) {
        RoleMeta rm = new RoleMeta();
        if (rc == null) return rm;
        rm.name = rc.name == null ? "" : rc.name.trim();
        rm.gender = rc.gender == null ? "" : rc.gender.trim().toLowerCase(java.util.Locale.ROOT);
        rm.ageGroup = rc.ageGroup == null ? "" : rc.ageGroup.trim().toLowerCase(java.util.Locale.ROOT);
        rm.importance = rolePriorityToImportance(rc.roleTier);
        rm.roleTier = rc.roleTier == null ? "" : rc.roleTier;
        rm.evidence = Math.max(rc.attributed, rc.dialogueHits);
        if (rc.aliases != null) rm.aliases.addAll(rc.aliases);
        return rm;
    }

    /** fix126：保存当前书的人物元数据（性别/主角层级/别名），供重新分析与自动补音色复用。 */
    public static void saveRoleMeta(Context ctx, String book, List<RoleCandidate> roles) {
        if (ctx == null || roles == null || roles.isEmpty()) return;
        String cleanBook = AudioPostProcessCallback.cleanBookName(book);
        if (cleanBook.isEmpty()) return;
        List<RoleMeta> metas = new ArrayList<>();
        for (RoleCandidate rc : roles) {
            if (rc == null || TextUtils.isEmpty(rc.name)) continue;
            metas.add(metaFromCandidate(rc));
        }
        saveRoleMetaList(ctx, cleanBook, metas);
    }

    public static void saveRoleMetaList(Context ctx, String book, List<RoleMeta> metas) {
        if (ctx == null || metas == null || metas.isEmpty()) return;
        String cleanBook = AudioPostProcessCallback.cleanBookName(book);
        if (cleanBook.isEmpty()) return;
        try {
            JSONObject root = new JSONObject();
            for (RoleMeta rm : metas) {
                if (rm == null || TextUtils.isEmpty(rm.name)) continue;
                JSONObject o = new JSONObject();
                o.put("gender", rm.gender == null ? "" : rm.gender);
                o.put("age", rm.ageGroup == null ? "" : rm.ageGroup);
                o.put("importance", rm.importance == null ? "supporting" : rm.importance);
                o.put("role_tier", rm.roleTier == null ? "" : rm.roleTier);
                o.put("evidence", rm.evidence);
                JSONArray arr = new JSONArray();
                if (rm.aliases != null) for (String a : rm.aliases) if (!TextUtils.isEmpty(a)) arr.put(a);
                o.put("aliases", arr);
                root.put(rm.name, o);
            }
            if (root.length() == 0) return;
            ctx.getApplicationContext().getSharedPreferences(PREF_BOOK_META_STORE, Context.MODE_PRIVATE)
                    .edit().putString("book:" + cleanBook, root.toString()).apply();
        } catch (Throwable ignored) {}
    }

    /** fix126：读取当前书元数据；没有缓存时尝试从上次导入的 book_roles.yaml 自动迁移。 */
    public static Map<String, RoleMeta> loadRoleMeta(Context ctx, String book) {
        Map<String, RoleMeta> out = new LinkedHashMap<>();
        if (ctx == null) return out;
        String cleanBook = AudioPostProcessCallback.cleanBookName(book);
        if (cleanBook.isEmpty()) return out;
        try {
            String json = ctx.getApplicationContext().getSharedPreferences(PREF_BOOK_META_STORE, Context.MODE_PRIVATE)
                    .getString("book:" + cleanBook, "");
            if (!TextUtils.isEmpty(json)) {
                JSONObject root = new JSONObject(json);
                java.util.Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String name = it.next();
                    JSONObject o = root.optJSONObject(name);
                    if (o == null) continue;
                    RoleMeta rm = new RoleMeta();
                    rm.name = name;
                    rm.gender = o.optString("gender", "");
                    rm.ageGroup = o.optString("age", "");
                    rm.importance = o.optString("importance", "supporting");
                    rm.roleTier = o.optString("role_tier", "");
                    rm.evidence = o.optInt("evidence", 0);
                    JSONArray arr = o.optJSONArray("aliases");
                    if (arr != null) for (int i = 0; i < arr.length(); i++) {
                        String a = arr.optString(i, "");
                        if (!TextUtils.isEmpty(a) && !a.equals(name)) rm.aliases.add(a);
                    }
                    out.put(name, rm);
                }
            }
        } catch (Throwable ignored) {}
        if (!out.isEmpty()) return out;
        // 升级后一次性迁移：用户之前导入过 book_roles.yaml，但旧版没保存主角层级/别名；直接按书名匹配恢复
        try {
            String lastYaml = ctx.getApplicationContext().getSharedPreferences(PREF_BOOK_ROLES_STORE, Context.MODE_PRIVATE)
                    .getString(KEY_LAST_YAML, "");
            if (!TextUtils.isEmpty(lastYaml)) {
                String yamlBook = extractBookNameFromYaml(lastYaml);
                if (cleanBook.equals(yamlBook)) {
                    List<RoleCandidate> roles = parseBookRolesText(lastYaml);
                    for (RoleCandidate rc : roles) {
                        if (rc == null || TextUtils.isEmpty(rc.name)) continue;
                        out.put(rc.name, metaFromCandidate(rc));
                    }
                    if (!out.isEmpty()) {
                        List<RoleMeta> metas = new ArrayList<>(out.values());
                        saveRoleMetaList(ctx, cleanBook, metas);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static RoleMeta findRoleMeta(Map<String, RoleMeta> metas, String name, List<String> aliases) {
        if (metas == null || metas.isEmpty()) return null;
        if (!TextUtils.isEmpty(name)) {
            RoleMeta rm = metas.get(name.trim());
            if (rm != null) return rm;
        }
        if (aliases != null) {
            for (String a : aliases) {
                if (TextUtils.isEmpty(a)) continue;
                RoleMeta rm = metas.get(a.trim());
                if (rm != null) return rm;
            }
        }
        if (!TextUtils.isEmpty(name)) {
            for (RoleMeta rm : metas.values()) {
                if (rm == null) continue;
                if (!TextUtils.isEmpty(name) && rm.aliases != null && rm.aliases.contains(name.trim())) return rm;
                if (aliases != null) for (String a : aliases) {
                    if (!TextUtils.isEmpty(a) && rm.aliases != null && rm.aliases.contains(a.trim())) return rm;
                }
            }
        }
        return null;
    }

    /** fix126：把人物表的别名和性别/主角标签写进 DialogueContextTracker，避免主角换个别名就换音色。 */
    public static void syncRoleMetaToTracker(Context ctx, String book, List<RoleCandidate> roles) {
        if (ctx == null || roles == null || roles.isEmpty()) return;
        String cleanBook = AudioPostProcessCallback.cleanBookName(book);
        if (cleanBook.isEmpty()) return;
        String prefix = AudioPostProcessCallback.formatBookGroupPrefix(cleanBook);
        try {
            for (RoleCandidate rc : roles) {
                if (rc == null || TextUtils.isEmpty(rc.name)) continue;
                if (rc.aliases != null && !rc.aliases.isEmpty()) {
                    DialogueContextTracker.recordRoleAliases(ctx, cleanBook, rc.name, rc.aliases, true);
                }
                boolean isProt = "male_lead".equals(rc.roleTier) || "female_lead".equals(rc.roleTier);
                if (isProt || !TextUtils.isEmpty(rc.gender) || !TextUtils.isEmpty(rc.ageGroup)) {
                    String key = prefix.isEmpty() ? rc.name : (prefix + "+" + rc.name);
                    DialogueContextTracker.recordRoleAbstractLabel(ctx, key,
                            DialogueContextTracker.formatAbstractRoleLabel(rc.gender, rc.ageGroup, isProt));
                }
            }
            DialogueContextTracker.invalidateVoicePairCache();
        } catch (Throwable ignored) {}
    }

    /** 从已保存的 RoleMeta 恢复别名映射（修复旧版导入过但没登记别名的主角）。 */
    public static int syncSavedAliasesToTracker(Context ctx, String book) {
        if (ctx == null) return 0;
        String cleanBook = AudioPostProcessCallback.cleanBookName(book);
        if (cleanBook.isEmpty()) return 0;
        Map<String, RoleMeta> metas = loadRoleMeta(ctx, cleanBook);
        if (metas.isEmpty()) return 0;
        String prefix = AudioPostProcessCallback.formatBookGroupPrefix(cleanBook);
        int n = 0;
        try {
            for (RoleMeta rm : metas.values()) {
                if (rm == null || TextUtils.isEmpty(rm.name)) continue;
                if (rm.aliases != null && !rm.aliases.isEmpty()) {
                    DialogueContextTracker.recordRoleAliases(ctx, cleanBook, rm.name, rm.aliases, true);
                    n++;
                }
                String key = prefix.isEmpty() ? rm.name : (prefix + "+" + rm.name);
                boolean isProt = rm.isProtagonist();
                DialogueContextTracker.recordRoleAbstractLabel(ctx, key,
                        DialogueContextTracker.formatAbstractRoleLabel(rm.gender, rm.ageGroup, isProt));
            }
            if (n > 0) DialogueContextTracker.invalidateVoicePairCache();
        } catch (Throwable ignored) {}
        return n;
    }

    private BookRoleScanner() {}

    public static final class RoleCandidate {
        public String name = "";
        public List<String> aliases = new ArrayList<>();
        public String roleTier = "minor";   // male_lead / female_lead / major / minor
        public String gender = "";          // male / female / ""
        public String ageGroup = "";        // child / teen / young / middle / elder / ""
        public String group = "";           // 男性主角 / 女性主角 / 女性青年 / 男性青年 / 女性中年 / 男性中年 / 女性老年 / 男性老年 / ...
        public String tags = "";            // 逗号分隔音色标签
        public String voiceId = "";         // 可选：指定音色 ID
        public int mentions = 0;
        public int attributed = 0;          // 全书已归属对白句数（同一本书内恒定）
        public int dialogueTotal = 0;       // 全书识别出的对白句数
        public double confidence = 0d;      // 全书归属率，低置信时提示人工复核
        public boolean pov = false;         // 是否为第一人称视角角色
        public int dialogueHits = 0;
        public List<String> samples = new ArrayList<>();

        public String buildRegex() {
            // 统一走清洗：名字里混进 * ? + [ ] 之类字符时，宿主 O6.d.c 会把 name 当正则编译并抛异常，
            // 一条坏规则会让整批角色规则失效，所以这里必须保证每个词都被 Pattern.quote 包住。
            return RoleNameSanitizer.buildSafeRegex(name, aliases);
        }

        /** 清洗自身名字与别名，返回 false 表示这个名字不可用。 */
        public boolean normalizeName() {
            String clean = RoleNameSanitizer.sanitize(name);
            if (clean.isEmpty()) return false;
            name = clean;
            aliases = RoleNameSanitizer.sanitizeAliases(name, aliases);
            return true;
        }

        public String effectiveGroup() {
            // fix68：group 若是「阵营/关系」（如 大唐重臣与将领）而不是标准音色分组，就忽略它，
            // 否则会把阵营名当成音色分组去匹配词典、永远匹配不到，最终退化成全员青年。
            String norm = CustomVoiceDictStore.normalizeSingleGroup(group);
            if (STANDARD_VOICE_GROUPS.contains(norm)) return norm;
            if ("male_lead".equals(roleTier)) return "男性主角";
            if ("female_lead".equals(roleTier)) return "女性主角";
            if ("child".equals(ageGroup)) return "儿童";
            if ("female".equals(gender)) {
                if ("teen".equals(ageGroup)) return "女性少年";
                if ("middle".equals(ageGroup)) return "女性中年";
                if ("elder".equals(ageGroup)) return "女性老年";
                if ("young".equals(ageGroup)) return "女性青年";
                return "";
            }
            if ("male".equals(gender)) {
                if ("teen".equals(ageGroup)) return "男性少年";
                if ("middle".equals(ageGroup)) return "男性中年";
                if ("elder".equals(ageGroup)) return "男性老年";
                if ("young".equals(ageGroup)) return "男性青年";
                return "";
            }
            return "";
        }
    }

    public static final class ScanResult {
        public final String bookName;
        public final int totalChars;
        public final int totalLines;
        public final int chapterCount;
        public final List<RoleCandidate> roles;
        public final String message;

        ScanResult(String bookName, int totalChars, int totalLines, int chapterCount,
                   List<RoleCandidate> roles, String message) {
            this.bookName = bookName == null ? "" : bookName;
            this.totalChars = totalChars;
            this.totalLines = totalLines;
            this.chapterCount = chapterCount;
            this.roles = roles == null ? new ArrayList<>() : roles;
            this.message = message == null ? "" : message;
        }
    }

    public static final class ApplyResult {
        public final int addedHost;
        public final int addedYaml;
        public final int skipped;
        public final String message;

        ApplyResult(int addedHost, int addedYaml, int skipped, String message) {
            this.addedHost = addedHost;
            this.addedYaml = addedYaml;
            this.skipped = skipped;
            this.message = message == null ? "" : message;
        }
    }

    public interface ProgressCallback {
        void onProgress(int charsRead, int chaptersRead, int candidateCount);
    }

    public static ScanResult scanBookUri(Context ctx, Uri uri, ProgressCallback cb) {
        if (ctx == null || uri == null) {
            return new ScanResult("", 0, 0, 0, Collections.emptyList(), "参数无效");
        }
        String fileName = queryDisplayName(ctx, uri);
        String lower = fileName.toLowerCase(Locale.ROOT);
        boolean isEpub = lower.endsWith(".epub");

        try {
            if (!isEpub) {
                try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
                    if (is != null) {
                        BufferedInputStream bis = new BufferedInputStream(is);
                        bis.mark(4);
                        byte[] head = new byte[4];
                        int n = bis.read(head);
                        bis.reset();
                        if (n >= 4 && head[0] == 'P' && head[1] == 'K' && head[2] == 3 && head[3] == 4) {
                            isEpub = true;
                        }
                    }
                } catch (Throwable ignored) {}
            }

            if (isEpub) {
                return scanEpub(ctx, uri, fileName, cb);
            } else {
                return scanTxt(ctx, uri, fileName, cb);
            }
        } catch (Throwable t) {
            return new ScanResult(fileName, 0, 0, 0, Collections.emptyList(), "扫描失败：" + t.getMessage());
        }
    }

    private interface LineSink {
        void onLine(String line);
    }

    /** 第一遍 + 第二遍都要走同一个流，抽出来复用。返回 {字数, 行数}。 */
    private static int[] pumpTxt(Context ctx, Uri uri, Charset cs, LineSink sink, ProgressCallback cb) throws Exception {
        int totalChars = 0;
        int totalLines = 0;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return new int[]{0, 0};
            BufferedReader br = new BufferedReader(new InputStreamReader(is, cs), 16384);
            String line;
            while ((line = br.readLine()) != null) {
                totalLines++;
                if (totalLines == 1 && line.startsWith("\uFEFF")) line = line.substring(1);
                String t = line.trim();
                if (t.isEmpty()) continue;
                totalChars += t.length();
                if (sink != null) sink.onLine(t);
                if (cb != null && totalLines % 500 == 0) cb.onProgress(totalChars, 1, 0);
                if (totalChars >= MAX_SCAN_CHARS) break;
            }
        }
        return new int[]{totalChars, totalLines};
    }

    private static ScanResult scanTxt(Context ctx, Uri uri, String fileName, ProgressCallback cb) throws Exception {
        Charset cs = detectTxtCharset(ctx, uri);
        final String title = cleanBookTitle(stripExt(fileName));
        final DialogueAttributor da = new DialogueAttributor(title);

        // 第一遍：人名频次 / 第一人称比例 / “我叫X”
        int[] first = pumpTxt(ctx, uri, cs, da::survey, cb);
        if (first[0] == 0) {
            return new ScanResult(title, 0, 0, 0, Collections.emptyList(), "文件为空或无法读取");
        }
        da.beginAttribute();
        // 第二遍：逐句归属
        int[] second = pumpTxt(ctx, uri, cs, da::attribute, cb);
        // 有些文件提供方（阅读器占着文件、云盘只给一次性句柄）第二次 open 会返回空流，
        // 这时归属永远是 0 句，用户只会看到"分析完成但一句没标"。宁可报错，也别假装成功。
        if (second[1] == 0) {
            return new ScanResult(title, first[0], first[1], 1, Collections.emptyList(),
                    "第二次读取失败：文件被其它应用占用或只允许读取一次，请关闭阅读器后重试（已读到 "
                            + (first[0] / 10000) + " 万字但未能分析对白）");
        }

        DialogueAttributor.Report rep = da.report();
        List<RoleCandidate> roles = finalizeCandidates(rep);
        String msg = "扫描完成：" + (first[0] / 10000) + " 万字，提取 " + roles.size() + " 位主要人物"
                + "；对白 " + rep.dialogueTotal + " 句，归属 " + rep.attributed + " 句（"
                + Math.round(rep.attributionRate() * 100) + "%）"
                + (rep.firstPerson ? "；第一人称" + (rep.povName.isEmpty() ? "（未识别视角角色名）" : "：" + rep.povName) : "");
        return new ScanResult(title, first[0], first[1], 1, roles, msg);
    }

    private static ScanResult scanEpub(Context ctx, Uri uri, String fileName, ProgressCallback cb) throws Exception {
        final String title = cleanBookTitle(stripExt(fileName));
        final DialogueAttributor da = new DialogueAttributor(title);
        final int[] totalChars = new int[]{0};
        final int[] totalLines = new int[]{0};
        final int[] chapters = new int[]{0};

        pumpEpub(ctx, uri, line -> {
            totalLines[0]++;
            totalChars[0] += line.length();
            da.survey(line);
        }, cb, chapters);

        if (totalChars[0] == 0) {
            return new ScanResult(title, 0, 0, 0, Collections.emptyList(), "EPUB 内未读到正文");
        }

        da.beginAttribute();
        final int[] chapters2 = new int[]{0};
        pumpEpub(ctx, uri, da::attribute, cb, chapters2);
        if (chapters2[0] == 0) {
            return new ScanResult(title, totalChars[0], totalLines[0], chapters[0], Collections.emptyList(),
                    "第二次读取 EPUB 失败：文件可能被其它应用占用，请关闭阅读器后重试");
        }

        DialogueAttributor.Report rep = da.report();
        List<RoleCandidate> roles = finalizeCandidates(rep);
        String msg = "EPUB 扫描完成：" + chapters[0] + " 章 / " + (totalChars[0] / 10000) + " 万字，提取 "
                + roles.size() + " 位主要人物；对白 " + rep.dialogueTotal + " 句，归属 " + rep.attributed
                + " 句（" + Math.round(rep.attributionRate() * 100) + "%）"
                + (rep.firstPerson ? "；第一人称" + (rep.povName.isEmpty() ? "（未识别视角角色名）" : "：" + rep.povName) : "");
        return new ScanResult(title, totalChars[0], totalLines[0], chapters[0], roles, msg);
    }

    private static void pumpEpub(Context ctx, Uri uri, LineSink sink, ProgressCallback cb, int[] chapterCounter) throws Exception {
        int totalChars = 0;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return;
            ZipInputStream zis = new ZipInputStream(new BufferedInputStream(is));
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String en = entry.getName().toLowerCase(Locale.ROOT);
                if (en.endsWith(".xhtml") || en.endsWith(".html") || en.endsWith(".htm")) {
                    byte[] raw = readStreamCapped(zis, MAX_ZIP_ENTRY_BYTES);
                    String html = new String(raw, StandardCharsets.UTF_8);
                    String text = stripHtmlToLines(html);
                    chapterCounter[0]++;
                    for (String line : text.split("\\r?\\n")) {
                        String t = line.trim();
                        if (t.isEmpty()) continue;
                        totalChars += t.length();
                        if (sink != null) sink.onLine(t);
                        if (totalChars >= MAX_SCAN_CHARS) break;
                    }
                    if (cb != null) cb.onProgress(totalChars, chapterCounter[0], 0);
                }
                zis.closeEntry();
                if (totalChars >= MAX_SCAN_CHARS) break;
            }
        }
    }

    private static String cleanCandidateName(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        // 去掉常见动词/助词前缀，如 "听到秦寿" -> "秦寿"
        String[] stripPrefixes = {"听到", "听见", "看到", "看见", "却是", "只是", "正是", "对着", "朝向", "看着", "望着", "听着", "跟着", "向着"};
        for (String p : stripPrefixes) {
            if (s.startsWith(p) && s.length() - p.length() >= 2) {
                s = s.substring(p.length());
            }
        }
        while (s.length() > 2 && (s.startsWith("对") || s.startsWith("向") || s.startsWith("让") || s.startsWith("被") || s.startsWith("把") || s.startsWith("和") || s.startsWith("与") || s.startsWith("见") || s.startsWith("听") || s.startsWith("看"))) {
            s = s.substring(1);
        }
        while (s.length() > 2 && (s.endsWith("却") || s.endsWith("也") || s.endsWith("便") || s.endsWith("就") || s.endsWith("还") || s.endsWith("又") || s.endsWith("已") || s.endsWith("正") || s.endsWith("微") || s.endsWith("轻") || s.endsWith("低") || s.endsWith("冷") || s.endsWith("忽"))) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.length() < 2 || s.length() > 4) return null;
        if (STOP_WORDS.contains(s)) return null;
        if (s.contains("的") || s.contains("了") || s.contains("着") || s.contains("过") || s.contains("不") || s.contains("是") || s.contains("在")) {
            return null;
        }
        return s;
    }

    /**
     * 由归属报告收敛出角色表。
     * 权重改成 dialogue + 0.3 * mentions：主角名字满书都是，mentions 权重过高会把所有对白吸到主角身上。
     */
    private static List<RoleCandidate> finalizeCandidates(DialogueAttributor.Report rep) {
        List<DialogueAttributor.Attr> list = new ArrayList<>(rep.byName.values());
        List<DialogueAttributor.Attr> keep = new ArrayList<>();
        for (DialogueAttributor.Attr a : list) {
            if (a.dialogue >= 2 || (a.dialogue >= 1 && a.mentions >= 5) || a.mentions >= 12) {
                keep.add(a);
            }
        }
        keep.sort((x, y) -> Integer.compare(score(y), score(x)));
        if (keep.size() > MAX_TOP_CHARACTERS) {
            keep = new ArrayList<>(keep.subList(0, MAX_TOP_CHARACTERS));
        }

        double rate = rep.attributionRate();
        List<RoleCandidate> out = new ArrayList<>();
        boolean assignedMaleLead = false;
        boolean assignedFemaleLead = false;
        for (int i = 0; i < keep.size(); i++) {
            DialogueAttributor.Attr st = keep.get(i);
            RoleCandidate rc = new RoleCandidate();
            rc.name = RoleNameSanitizer.sanitize(st.name);
            if (rc.name.isEmpty()) continue;
            rc.mentions = st.mentions;
            rc.dialogueHits = st.dialogue;
            rc.attributed = rep.attributed;
            rc.dialogueTotal = rep.dialogueTotal;
            rc.confidence = rate;
            if (!rep.povName.isEmpty() && rep.povName.equals(st.name)) rc.pov = true;
            for (int k = 0; k < st.samples.size() && k < MAX_SAMPLES_PER_CHAR; k++) {
                rc.samples.add(st.samples.get(k));
            }

            // 性别判定：明确线索差 2 以上才下结论，宁缺毋滥
            if (st.femaleHits > st.maleHits + 1) rc.gender = "female";
            else if (st.maleHits > st.femaleHits + 1) rc.gender = "male";

            // 年龄段
            if (st.elderHits >= 3 && st.elderHits >= st.middleHits) rc.ageGroup = "elder";
            else if (st.middleHits >= 3 && st.middleHits >= st.teenHits) rc.ageGroup = "middle";
            else if (st.childHits >= 3) rc.ageGroup = "child";
            else if (st.teenHits >= 3) rc.ageGroup = "teen";
            else rc.ageGroup = "young";

            // 主配角层级
            if (i < 3 && "male".equals(rc.gender) && !assignedMaleLead) {
                rc.roleTier = "male_lead";
                assignedMaleLead = true;
            } else if (i < 4 && "female".equals(rc.gender) && !assignedFemaleLead) {
                rc.roleTier = "female_lead";
                assignedFemaleLead = true;
            } else if (i < 12) {
                rc.roleTier = "major";
            } else {
                rc.roleTier = "minor";
            }

            rc.group = rc.effectiveGroup();
            out.add(rc);
        }
        return out;
    }

    private static int score(DialogueAttributor.Attr a) {
        return a.dialogue * 10 + a.mentions * 3;
    }

    public static String serializeBookRolesYaml(String bookName, List<RoleCandidate> roles) {
        StringBuilder sb = new StringBuilder();
        sb.append("# MultiTTS 书本人物表 (book_roles.yaml)\n");
        sb.append("# 可与外部工具（如 qubxdeal）互通，导入后直接写入角色库与 aliases 正则\n");
        if (!TextUtils.isEmpty(bookName)) {
            sb.append("book: ").append(bookName).append("\n");
        }
        sb.append("roles:\n");
        for (RoleCandidate rc : roles) {
            if (rc == null || TextUtils.isEmpty(rc.name)) continue;
            sb.append("  - name: ").append(rc.name).append("\n");
            if (!rc.aliases.isEmpty()) {
                sb.append("    aliases: [").append(TextUtils.join(", ", rc.aliases)).append("]\n");
            }
            if (!TextUtils.isEmpty(rc.roleTier)) {
                sb.append("    role_tier: ").append(rc.roleTier).append("\n");
            }
            if (!TextUtils.isEmpty(rc.gender)) {
                sb.append("    gender: ").append(rc.gender).append("\n");
            }
            if (!TextUtils.isEmpty(rc.ageGroup)) {
                sb.append("    age: ").append(rc.ageGroup).append("\n");
            }
            String grp = rc.effectiveGroup();
            if (!TextUtils.isEmpty(grp)) {
                sb.append("    group: ").append(grp).append("\n");
            }
            if (!TextUtils.isEmpty(rc.tags)) {
                sb.append("    tags: [").append(rc.tags).append("]\n");
            }
            if (!TextUtils.isEmpty(rc.voiceId)) {
                sb.append("    voice: ").append(rc.voiceId).append("\n");
            }
            if (rc.dialogueHits > 0) {
                sb.append("    dialogue: ").append(rc.dialogueHits).append("\n");
            }
            if (rc.mentions > 0) {
                sb.append("    mentions: ").append(rc.mentions).append("\n");
            }
            if (rc.confidence > 0d) {
                sb.append("    confidence: ").append(round2(rc.confidence)).append("\n");
            }
            if (rc.pov) {
                sb.append("    pov: true\n");
            }
        }
        return sb.toString();
    }

    public static List<RoleCandidate> parseBookRolesText(String text) {
        if (TextUtils.isEmpty(text)) return Collections.emptyList();
        String trimmed = text.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return parseBookRolesJson(trimmed);
        }
        return parseBookRolesYaml(trimmed);
    }

    private static List<RoleCandidate> parseBookRolesJson(String jsonText) {
        List<RoleCandidate> out = new ArrayList<>();
        try {
            JSONArray arr;
            if (jsonText.startsWith("[")) {
                arr = new JSONArray(jsonText);
            } else {
                JSONObject obj = new JSONObject(jsonText);
                arr = obj.optJSONArray("roles");
                if (arr == null) arr = obj.optJSONArray("characters");
                if (arr == null) arr = obj.optJSONArray("items");
            }
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                RoleCandidate rc = new RoleCandidate();
                rc.name = RoleNameSanitizer.sanitize(firstJsonStr(o, "name", "role", "character"));
                if (rc.name.isEmpty()) continue;
                rc.gender = normalizeGender(firstJsonStr(o, "gender", "sex"));
                rc.roleTier = mapRoleTier(firstJsonStr(o, "role_tier", "tier", "role_type", "type"), rc.gender);
                rc.ageGroup = normalizeAge(firstJsonStr(o, "age", "age_group", "ageGroup"));
                if (rc.ageGroup.isEmpty()) {
                    if ("male_lead".equals(rc.roleTier) || "female_lead".equals(rc.roleTier)) {
                        // 男女主角无显式 age 时默认青年，避免简介里提及长辈/逝世线索把主角判成老年
                        rc.ageGroup = "young";
                    } else {
                        rc.ageGroup = inferAgeGroup(rc.name, firstJsonStr(o, "description", "desc", "bio"));
                    }
                }
                rc.group = CustomVoiceDictStore.normalizeSingleGroup(firstJsonStr(o, "group", "bucket", "role_group"));
                rc.voiceId = firstJsonStr(o, "voice", "voice_id", "speakerId", "speaker_id");
                rc.tags = VoiceTimbreAnalyzer.normalizeTagList(readJsonListOrString(o, "tags", "traits"));
                String aliasStr = readJsonListOrString(o, "aliases", "alias", "nicknames");
                if (!aliasStr.isEmpty()) {
                    for (String a : aliasStr.split("[,，、;；\\s]+")) {
                        String s = RoleNameSanitizer.sanitizeAlias(a);
                        if (!s.isEmpty() && !s.equals(rc.name) && !rc.aliases.contains(s)) {
                            rc.aliases.add(s);
                        }
                    }
                }
                if (rc.group.isEmpty()) rc.group = rc.effectiveGroup();
                out.add(rc);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static List<RoleCandidate> parseBookRolesYaml(String yaml) {
        List<RoleCandidate> out = new ArrayList<>();
        Map<String, String> cur = null;
        String listKey = null;
        List<Map<String, String>> blocks = new ArrayList<>();

        for (String raw : yaml.split("\\r?\\n")) {
            String noComment = raw;
            int hash = findCommentHash(raw);
            if (hash >= 0) noComment = raw.substring(0, hash);
            String trimmed = noComment.trim();
            if (trimmed.isEmpty() || trimmed.equals("---") || trimmed.equals("roles:") || trimmed.equals("characters:") || trimmed.startsWith("book:")) {
                continue;
            }
            int indent = 0;
            while (indent < noComment.length() && (noComment.charAt(indent) == ' ' || noComment.charAt(indent) == '\t')) indent++;
            if (trimmed.startsWith("- ")) {
                String rest = trimmed.substring(2).trim();
                // fix81：列表项本身可能带冒号（如 relationships 里「夫/未婚妻:秦寿」），
                // 旧逻辑一刀切把含冒号的项当成新角色块，导致 description 整段被甩进幽灵块而丢失。
                // 现在只有「冒号前是角色字段名」才视为新角色块，其余都算当前列表的项。
                boolean blockItem = listKey != null && indent > 0
                        && (rest.indexOf(':') < 0 || !isRoleFieldKeyPrefix(rest));
                if (blockItem && cur != null) {
                    String prev = cur.get(listKey);
                    String v = unquote(rest);
                    cur.put(listKey, TextUtils.isEmpty(prev) ? v : (prev + "," + v));
                    continue;
                }
                if (cur != null && !cur.isEmpty()) blocks.add(cur);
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
        if (cur != null && !cur.isEmpty()) blocks.add(cur);

        for (Map<String, String> m : blocks) {
            String name = firstMapStr(m, "name", "role", "character");
            if (name.isEmpty()) continue;
            RoleCandidate rc = new RoleCandidate();
            // 书名里/外部工具里常带 * ? [ ] 与括号注释，这里先清洗；清洗后为空直接丢弃
            rc.name = RoleNameSanitizer.sanitize(name);
            if (rc.name.isEmpty()) continue;
            rc.gender = normalizeGender(firstMapStr(m, "gender", "sex"));
            rc.roleTier = mapRoleTier(firstMapStr(m, "role_tier", "tier", "role_type", "type"), rc.gender);
            rc.ageGroup = normalizeAge(firstMapStr(m, "age", "age_group", "agegroup"));
            if (rc.ageGroup.isEmpty()) {
                if ("male_lead".equals(rc.roleTier) || "female_lead".equals(rc.roleTier)) {
                    // 男女主角无显式 age 时默认青年，避免简介里提及长辈/逝世线索把主角判成老年
                    rc.ageGroup = "young";
                } else {
                    // fix68：外部人物表常常没有显式 age，从 description + name 推断，避免全员兜底成 young
                    rc.ageGroup = inferAgeGroup(rc.name, firstMapStr(m, "description", "desc", "bio"));
                }
            }
            rc.group = CustomVoiceDictStore.normalizeSingleGroup(firstMapStr(m, "group", "bucket", "role_group"));
            rc.voiceId = firstMapStr(m, "voice", "voice_id", "speakerid", "speaker_id");
            String rawTags = firstMapStr(m, "tags", "traits", "style");
            if (rawTags.startsWith("[") && rawTags.endsWith("]")) rawTags = rawTags.substring(1, rawTags.length() - 1);
            rc.tags = VoiceTimbreAnalyzer.normalizeTagList(rawTags);
            String rawAliases = firstMapStr(m, "aliases", "alias", "nicknames");
            if (rawAliases.startsWith("[") && rawAliases.endsWith("]")) rawAliases = rawAliases.substring(1, rawAliases.length() - 1);
            if (!rawAliases.isEmpty()) {
                for (String a : rawAliases.split("[,，、;；]+")) {
                    String s = RoleNameSanitizer.sanitizeAlias(unquote(a.trim()));
                    if (!s.isEmpty() && !s.equals(rc.name) && !rc.aliases.contains(s)) {
                        rc.aliases.add(s);
                    }
                }
            }
            String dia = firstMapStr(m, "dialogue", "dialoguehits", "dialogues");
            if (!dia.isEmpty()) {
                try { rc.dialogueHits = Integer.parseInt(dia.trim()); } catch (Throwable ignored) {}
            }
            String men = firstMapStr(m, "mentions", "mention");
            if (!men.isEmpty()) {
                try { rc.mentions = Integer.parseInt(men.trim()); } catch (Throwable ignored) {}
            }
            String conf = firstMapStr(m, "confidence", "attribution_rate");
            if (!conf.isEmpty()) {
                try { rc.confidence = Double.parseDouble(conf.trim()); } catch (Throwable ignored) {}
            }
            rc.pov = "true".equalsIgnoreCase(firstMapStr(m, "pov", "first_person"));
            if (rc.group.isEmpty()) rc.group = rc.effectiveGroup();
            out.add(rc);
        }
        return out;
    }

    private static String round2(double v) {
        long x = Math.round(v * 100d);
        return (x / 100) + "." + String.format(Locale.ROOT, "%02d", Math.abs(x % 100));
    }

    public static ApplyResult importBookRolesFromUri(Context ctx, Uri uri) {
        return importBookRolesFromUri(ctx, uri, "", false);
    }

    public static ApplyResult importBookRolesFromUri(Context ctx, Uri uri, String bookName, boolean alsoGlobal) {
        return importBookRolesFromUri(ctx, uri, bookName, alsoGlobal, false);
    }

    public static ApplyResult importBookRolesFromUri(Context ctx, Uri uri, String bookName, boolean alsoGlobal, boolean overwriteExisting) {
        if (ctx == null || uri == null) return new ApplyResult(0, 0, 0, "参数无效");
        try {
            String text = readBookRolesTextFromUri(ctx, uri);
            if (TextUtils.isEmpty(text)) return new ApplyResult(0, 0, 0, "没在文件里找到人物表（支持 .yaml / .json / .zip）");
            List<RoleCandidate> roles = parseBookRolesText(text);
            if (roles.isEmpty()) return new ApplyResult(0, 0, 0, "人物表里一个角色都没解析出来，请检查格式或编码");
            String book = AudioPostProcessCallback.cleanBookName(bookName);
            if (book.isEmpty()) book = extractBookNameFromYaml(text);
            if (book.isEmpty()) book = AudioPostProcessCallback.getActiveBookName(ctx);
            ctx.getApplicationContext().getSharedPreferences(PREF_BOOK_ROLES_STORE, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LAST_YAML, serializeBookRolesYaml(book, roles)).apply();
            saveRoleMeta(ctx, book, roles);
            return applyRolesToHost(ctx, roles, book, alsoGlobal, overwriteExisting);
        } catch (Throwable t) {
            return new ApplyResult(0, 0, 0, "导入失败：" + t.getMessage());
        }
    }

    /** 从 book_roles.yaml 头部的 {@code book: 《书名》} 读书名。 */
    private static String extractBookNameFromYaml(String text) {
        if (TextUtils.isEmpty(text)) return "";
        for (String line : text.split("\r?\n")) {
            String t = line.trim();
            if (t.startsWith("book:") || t.startsWith("书名:") || t.startsWith("book_title:")) {
                String v = unquote(t.substring(t.indexOf(':') + 1).trim());
                v = v.replace("《", "").replace("》", "").trim();
                return AudioPostProcessCallback.cleanBookName(v);
            }
            if (t.startsWith("- ") || t.startsWith("roles:") || t.startsWith("characters:")) break;
        }
        return "";
    }

    /**
     * 导入人物表前的确认框：先问清楚「写到哪本书」，再问要不要同时写全局角色管理。
     * 默认只写当前书的分配表，避免再把全局角色管理撑到几十上百条。
     */
    public static void promptImportBookRoles(final Activity act, final Uri uri) {
        if (act == null || act.isFinishing() || uri == null) return;
        String active = AudioPostProcessCallback.getActiveBookName(act);
        CloudThemeHelper.showInput(act, "导入到哪本书？",
                "角色会写进「分配表」，只在本书生效；不同书的同名角色互不干扰。",
                "例如：初唐大地主", active, 1, "下一步", book -> {
                    final String bookName = book == null ? "" : book.trim();
                    CloudThemeHelper.showMessage(act, "选择导入范围",
                            "全局规则对所有书生效，不同书的同名角色会互相覆盖，条数多了还会拖慢朗读。\n\n只有「通用模板角色」才建议写全局。",
                            new CloudThemeHelper.MsgAction("只写本书（保留已有）", true, () -> doImportAsync(act, uri, bookName, false, false)),
                            new CloudThemeHelper.MsgAction("只写本书（覆盖重分）", false, () -> doImportAsync(act, uri, bookName, false, true)),
                            new CloudThemeHelper.MsgAction("本书 + 全局（保留已有）", false, () -> doImportAsync(act, uri, bookName, true, false)));
                }, null);
    }

    /** 结果框关闭（含返回键）都要结束当前分析页，和原来的 setOnCancelListener 行为一致。 */
    private static void finishOnCancel(final Activity act, final android.app.Dialog dialog) {
        if (dialog != null) dialog.setOnCancelListener(d -> act.finish());
    }

    private static void doImportAsync(final Activity act, final Uri uri, final String book, final boolean alsoGlobal) {
        doImportAsync(act, uri, book, alsoGlobal, false);
    }

    private static void doImportAsync(final Activity act, final Uri uri, final String book,
                                      final boolean alsoGlobal, final boolean overwriteExisting) {
        SynthesisLimiter.runBackground(() -> {
            final ApplyResult ar = importBookRolesFromUri(act, uri, book, alsoGlobal, overwriteExisting);
            act.runOnUiThread(() -> {
                String title = overwriteExisting ? "导入结果（覆盖重分）" : (alsoGlobal ? "导入结果（含全局）" : "导入结果");
                finishOnCancel(act, CloudThemeHelper.alert(act, title, ar.message, act::finish));
            });
        });
    }

    public static ApplyResult applyRolesToHost(Context ctx, List<RoleCandidate> roles) {
        return applyRolesToHost(ctx, roles, "", false);
    }

    /**
     * 写入角色分配。
     *
     * <p>默认只写「分配表」（VoicePair，键为 {@code 《书名》+人名}），按书隔离：
     * 不同书里的同名角色互不覆盖，也不会让全局「角色管理」越滚越大。
     *
     * @param bookName   目标书名；空串表示用"当前在听书目"
     * @param alsoGlobal 是否同时写全局「角色管理」（默认 false）
     */
    public static ApplyResult applyRolesToHost(Context ctx, List<RoleCandidate> roles,
                                               String bookName, boolean alsoGlobal) {
        return applyRolesToHost(ctx, roles, bookName, alsoGlobal, false);
    }

    public static ApplyResult applyRolesToHost(Context ctx, List<RoleCandidate> roles,
                                               String bookName, boolean alsoGlobal, boolean overwriteExisting) {
        if (ctx == null || roles == null || roles.isEmpty()) {
            return new ApplyResult(0, 0, 0, "没有可写入的角色");
        }
        // 0) 先体检：老规则里的坏正则（名字带 * 等）会让整批规则失效，顺手修掉
        try {
            HostRoleDoctor.ensureHealthy(ctx);
        } catch (Throwable ignored) {
        }

        String book = AudioPostProcessCallback.cleanBookName(bookName);
        if (book.isEmpty()) book = AudioPostProcessCallback.getActiveBookName(ctx);
        if (book.isEmpty()) book = "未命名书目";

        // 1) 名字清洗 + 去重
        List<RoleCandidate> clean = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int dropped = 0;
        for (RoleCandidate rc : roles) {
            if (rc == null) { dropped++; continue; }
            if (!rc.normalizeName()) { dropped++; continue; }
            if (!seen.add(rc.name)) { dropped++; continue; }
            clean.add(rc);
        }
        if (clean.isEmpty()) {
            return new ApplyResult(0, 0, dropped,
                    "角色名去掉符号后都是空的，没有写入（例如 " + (roles.get(0) == null ? "" : String.valueOf(roles.get(0).name)) + "）");
        }

        List<RoleTemplateHelper.SpeakerInfo> speakers = RoleTemplateHelper.loadAllSpeakers(ctx);
        if (speakers.isEmpty()) {
            return new ApplyResult(0, 0, clean.size(),
                    "没有检测到可用音色：请先到「声音池」导入音色或启用一个语音引擎，再来分配");
        }

        // 2) 逐个角色挑音色：已有绑定且音色仍可用的先保留（避免导入覆盖掉之前扫书得到的正确选角），
        //    剩下没绑定的再按「同分组 → 同性别年龄 → 未知年龄全池打散」挑。
        Map<String, String> existingBindings = overwriteExisting
                ? Collections.emptyMap()
                : BookHealthChecker.loadBookBindings(book);
        Map<String, RoleTemplateHelper.SpeakerInfo> speakerById = new HashMap<>();
        for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
            if (sp != null && !TextUtils.isEmpty(sp.id)) speakerById.put(sp.id, sp);
        }
        // 统一分配：先按重要度排序（主角 -> 核心 -> 配角，同档按对白/提及数降序），
        // 再把已有绑定先计入 usageCount，让新角色统一走 BackgroundRoleAnalyzer.pickBalancedVoice()。
        List<RoleCandidate> ordered = new ArrayList<>(clean);
        Collections.sort(ordered, (a, b) -> {
            int pa = rolePriority(a.roleTier);
            int pb = rolePriority(b.roleTier);
            if (pa != pb) return Integer.compare(pa, pb);
            if (a.dialogueHits != b.dialogueHits) return Integer.compare(b.dialogueHits, a.dialogueHits);
            return Integer.compare(b.mentions, a.mentions);
        });
        java.util.Set<String> ambiguousNames = new java.util.HashSet<>();
        Map<String, RoleTemplateHelper.SpeakerInfo> speakerByName = buildUniqueSpeakerByNameMap(speakers, ambiguousNames);
        List<BackgroundRoleAnalyzer.PoolVoice> poolVoices = BackgroundRoleAnalyzer.loadPoolVoices(ctx);
        boolean usingVoicePool = false;
        int droppedPoolVoices = 0;
        List<String> droppedMissing = new ArrayList<>();
        List<String> droppedAmbiguous = new ArrayList<>();
        if (poolVoices != null && !poolVoices.isEmpty()) {
            List<BackgroundRoleAnalyzer.PoolVoice> available = new ArrayList<>(poolVoices.size());
            for (BackgroundRoleAnalyzer.PoolVoice pv : poolVoices) {
                if (pv == null || TextUtils.isEmpty(pv.id)) continue;
                RoleTemplateHelper.SpeakerInfo resolved = resolveSpeakerForPoolVoice(speakerById, speakerByName, pv);
                if (resolved != null) {
                    // fix93：仅在唯一显示名兜底命中时复制对象，不原地改写缓存里的 pv.id
                    if (!speakerById.containsKey(pv.id) && !TextUtils.isEmpty(resolved.id)) {
                        available.add(pv.copyWithId(resolved.id));
                    } else {
                        available.add(pv);
                    }
                } else {
                    droppedPoolVoices++;
                    String label = !TextUtils.isEmpty(pv.name) ? pv.name : pv.id;
                    String normName = !TextUtils.isEmpty(pv.name) ? pv.name.trim().toLowerCase(Locale.ROOT) : "";
                    if (!normName.isEmpty() && ambiguousNames.contains(normName)) {
                        if (droppedAmbiguous.size() < 3) droppedAmbiguous.add(label);
                    } else {
                        if (droppedMissing.size() < 3) droppedMissing.add(label);
                    }
                }
            }
            if (!available.isEmpty()) {
                poolVoices = available;
                usingVoicePool = true;
            }
        }
        if (!usingVoicePool) {
            poolVoices = new ArrayList<>(speakers.size());
            for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
                if (sp != null && !TextUtils.isEmpty(sp.id)) poolVoices.add(toPoolVoice(sp));
            }
        }
        int poolStrategy = BackgroundRoleAnalyzer.getVoicePoolStrategy(ctx);

        int keptBindings = 0;
        Map<String, RoleTemplateHelper.SpeakerInfo> pickedByRole = new LinkedHashMap<>();
        Map<String, Integer> usageCount = new HashMap<>();
        int reused = 0;

        // 先锁定已有绑定并计入 usageCount（避免后续角色撞到已占音色或相近 F0）
        Set<String> coreVoiceIds = new HashSet<>();
        List<RoleCandidate> pending = new ArrayList<>();
        for (RoleCandidate rc : ordered) {
            String keepVoice = existingBindings.get(rc.name);
            if (!TextUtils.isEmpty(keepVoice)) {
                RoleTemplateHelper.SpeakerInfo kept = speakerById.get(keepVoice);
                if (kept != null) {
                    pickedByRole.put(rc.name, kept);
                    usageCount.put(kept.id, usageCount.getOrDefault(kept.id, 0) + 1);
                    if (VoiceCastingPolicy.isCore(rc)) coreVoiceIds.add(kept.id);
                    keptBindings++;
                    continue;
                }
            }
            pending.add(rc);
        }
        for (RoleCandidate rc : pending) {
            RoleTemplateHelper.SpeakerInfo picked = null;
            // fix134：龙套/低戏份配角优先复用“非核心已占用”的共享音色池（尽量同性别/年龄、混合策略下偏离线），
            // 不再每个虾米角色都独占新音色；核心角色音色受保护。
            if (VoiceCastingPolicy.isExtra(rc) && poolVoices != null && !poolVoices.isEmpty()) {
                List<BackgroundRoleAnalyzer.PoolVoice> shared = new ArrayList<>();
                List<BackgroundRoleAnalyzer.PoolVoice> sharedOffline = new ArrayList<>();
                for (BackgroundRoleAnalyzer.PoolVoice pv : poolVoices) {
                    if (pv == null || TextUtils.isEmpty(pv.id) || pv.isProtagonist) continue;
                    if (coreVoiceIds.contains(pv.id)) continue;
                    if (usageCount.getOrDefault(pv.id, 0) <= 0) continue;
                    shared.add(pv);
                    if (!pv.isOnline) sharedOffline.add(pv);
                }
                List<BackgroundRoleAnalyzer.PoolVoice> sharedChoice =
                        (poolStrategy == 0 && !sharedOffline.isEmpty()) ? sharedOffline : shared;
                if (!sharedChoice.isEmpty()) {
                    String age = rc.ageGroup == null ? "" : rc.ageGroup;
                    String traits = VoiceTimbreAnalyzer.extractRoleTraits(rc.name + " " + age);
                    BackgroundRoleAnalyzer.PoolVoice pvPicked = BackgroundRoleAnalyzer.pickBalancedVoice(
                            sharedChoice, rc.gender == null ? "" : rc.gender,
                            age, usageCount, poolStrategy, false, traits);
                    if (pvPicked == null && !age.isEmpty()) {
                        pvPicked = BackgroundRoleAnalyzer.pickBalancedVoice(sharedChoice, rc.gender == null ? "" : rc.gender,
                                "", usageCount, poolStrategy, false, traits);
                    }
                    if (pvPicked != null && speakerById.containsKey(pvPicked.id)) {
                        picked = speakerById.get(pvPicked.id);
                    }
                }
            }
            if (picked == null) {
                picked = pickSpeakerForRoleUnified(speakers, speakerById, poolVoices, rc, usageCount, poolStrategy);
            }
            if (picked == null) continue;
            if (usageCount.getOrDefault(picked.id, 0) > 0) reused++;
            usageCount.put(picked.id, usageCount.getOrDefault(picked.id, 0) + 1);
            if (VoiceCastingPolicy.isCore(rc)) coreVoiceIds.add(picked.id);
            pickedByRole.put(rc.name, picked);
        }
        if (pickedByRole.isEmpty()) {
            return new ApplyResult(0, 0, clean.size(), "音色池里没有匹配的角色音色，请先导入音色或到「音色元数据校对」补性别年龄");
        }

        // 3) 同一本书重扫：先清掉旧绑定，否则换了音色还是按老绑定播（保留的绑定会原样重写回来，不丢）
        int cleared = 0;
        try {
            cleared = HostBridge.deleteBookVoicePairs(ctx, book);
        } catch (Throwable ignored) {
        }

        // 4) 写入按书隔离的分配表
        int bound = writeBookVoicePairs(book, pickedByRole);
        // fix126：别名/主角层级必须同步进上下文追踪；否则主角叫“秦寿”/“唐潇”/“小秦子”时会各自被塞不同音色
        saveRoleMeta(ctx, book, clean);
        syncRoleMetaToTracker(ctx, book, clean);

        // 5) 可选：同时写全局角色管理
        int globalAdded = 0;
        StringBuilder errors = new StringBuilder();
        int globalTotal = HostRoleDoctor.countRules();
        if (alsoGlobal) {
            globalAdded = writeGlobalRules(ctx, clean, pickedByRole, errors);
            globalTotal = HostRoleDoctor.countRules();
        }

        // fix71：记录本次导入的真实池分布与策略，直接定位“为何只用到少数音色”
        int pvOnline = 0, pvOffline = 0, protF = 0, protM = 0;
        int mYoung = 0, mMid = 0, mOld = 0, mTeen = 0, fYoung = 0, fMid = 0, fOld = 0, fTeen = 0;
        for (BackgroundRoleAnalyzer.PoolVoice pv : poolVoices) {
            if (pv == null || pv.isNarration) continue;
            if (pv.isProtagonist) {
                if ("female".equalsIgnoreCase(pv.gender)) protF++;
                else if ("male".equalsIgnoreCase(pv.gender)) protM++;
            }
            if (pv.isOnline) pvOnline++; else pvOffline++;
            String g = pv.gender != null ? pv.gender : "";
            String a = pv.ageGroup != null ? pv.ageGroup : "";
            if ("male".equalsIgnoreCase(g)) {
                if (a.contains("老")) mOld++;
                else if (a.contains("中")) mMid++;
                else if (a.contains("少")) mTeen++;
                else if (a.contains("青")) mYoung++;
            } else if ("female".equalsIgnoreCase(g)) {
                if (a.contains("老")) fOld++;
                else if (a.contains("中")) fMid++;
                else if (a.contains("少")) fTeen++;
                else if (a.contains("青")) fYoung++;
            }
        }
        String poolStat = "池" + poolVoices.size() + "(在" + pvOnline + "/离" + pvOffline + ")"
                + " 策略=" + poolStrategy
                + " 男(青" + mYoung + "/中" + mMid + "/老" + mOld + "/少" + mTeen + ")"
                + " 女(青" + fYoung + "/中" + fMid + "/老" + fOld + "/少" + fTeen + ")"
                + " 主槽(女" + protF + "/男" + protM + ")"
                + formatDroppedSummary(droppedPoolVoices, droppedMissing, droppedAmbiguous)
                + " 实选=" + usageCount.size() + "音色";
        try {
            TtsDiagnostics.record("导入分配", book, "池分布", "BookRoleScanner", 0L, true, poolStat);
        } catch (Throwable ignored) {}

        StringBuilder msg = new StringBuilder();
        msg.append("已写入《").append(book).append("》分配表 ").append(bound).append(" 位角色");
        if (usingVoicePool) msg.append("（按声音池分配）");
        if (pickedByRole.size() < clean.size()) {
            msg.append("（").append(clean.size() - pickedByRole.size()).append(" 位没找到合适音色，已跳过）");
        }
        if (keptBindings > 0) msg.append("；保留已有绑定 ").append(keptBindings).append(" 位");
        if (cleared > 0) msg.append("；覆盖旧绑定 ").append(cleared).append(" 条");
        if (reused > 0) msg.append("；音色不够，").append(reused).append(" 位角色复用了同一音色");
        msg.append("；").append(poolStat);
        if (dropped > 0) msg.append("；跳过 ").append(dropped).append(" 个不可用名字");
        if (alsoGlobal) {
            msg.append("；另写全局角色管理 ").append(globalAdded).append(" 条（共 ").append(globalTotal).append(" 条）");
            if (globalTotal > 30) {
                msg.append("，条数偏多，建议只保留通用模板");
            }
        } else {
            msg.append("；全局角色管理未改动");
        }
        // 导入后即时体检：撞音、别名打架、缺性别/年龄，一次性说清楚
        boolean hasClash = false;
        try {
            BookHealthChecker.Report rep = BookHealthChecker.check(book, clean);
            msg.append("。体检：").append(rep.summary());
            hasClash = rep.voiceClashes > 0;
            if (hasClash) msg.append("（可一键换掉撞音）");
        } catch (Throwable ignored) {
        }
        // 有问题且拿得到界面，直接弹体检卡（带"一键换掉撞音"）
        try {
            if (ctx instanceof android.app.Activity && !((android.app.Activity) ctx).isFinishing()) {
                BookHealthChecker.Report rep2 = BookHealthChecker.check(book, clean);
                if (!rep2.healthy() || !rep2.details.isEmpty()) {
                    BookHealthChecker.showDialog((android.app.Activity) ctx, book, clean);
                }
            }
        } catch (Throwable ignored) {
        }
        if (errors.length() > 0) msg.append("；").append(errors);
        return new ApplyResult(bound, globalAdded, dropped, msg.toString());
    }

    /** 写入 {@code 《书名》+人名 -> 音色} 分配表，并同步角色内存缓存，首次朗读即生效。 */
    static int writeBookVoicePairs(String book,
                                           Map<String, RoleTemplateHelper.SpeakerInfo> pickedByRole) {
        String prefix = AudioPostProcessCallback.formatBookGroupPrefix(book);
        if (prefix.isEmpty() || pickedByRole.isEmpty()) return 0;
        int n = 0;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            java.lang.reflect.Constructor<?> ctor = vpCls.getConstructor(String.class, String.class);
            java.lang.reflect.Method add = vpCls.getMethod("add", vpCls);
            java.lang.reflect.Method save = null;
            try {
                save = vpCls.getMethod("save");
            } catch (Throwable ignored) {
            }
            for (Map.Entry<String, RoleTemplateHelper.SpeakerInfo> e : pickedByRole.entrySet()) {
                String personKey = prefix + "+" + e.getKey();
                Object vp = ctor.newInstance(personKey, e.getValue().id);
                add.invoke(null, vp);
                HostBridge.putRoleMemoryCache(personKey, e.getValue().id);
                n++;
            }
            if (save != null) {
                try {
                    save.invoke(null);
                } catch (Throwable ignored) {
                }
            }
            DialogueContextTracker.invalidateVoicePairCache();
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 写全局「角色管理」（O6.d.k）+ roles.yaml，只在用户明确勾选时调用。 */
    private static int writeGlobalRules(Context ctx, List<RoleCandidate> roles,
                                        Map<String, RoleTemplateHelper.SpeakerInfo> pickedByRole,
                                        StringBuilder errors) {
        int addedHost = 0;
        try {
            Class<?> o6d = Class.forName("O6.d");
            Class<?> rrCls = Class.forName("org.nobody.multitts.tts.role.RoleRule");
            java.lang.reflect.Field kField = o6d.getField("k");
            java.lang.reflect.Method compileMethod = o6d.getMethod("c", rrCls);
            java.lang.reflect.Method saveMethod = o6d.getMethod("k");
            java.lang.reflect.Constructor<?> ctor = rrCls.getConstructor();
            java.lang.reflect.Field fActivate = rrCls.getField("activate");
            java.lang.reflect.Field fGroup = rrCls.getField("group");
            java.lang.reflect.Field fIsAbstract = rrCls.getField("isAbstract");
            java.lang.reflect.Field fMatchAfter = rrCls.getField("matchAfter");
            java.lang.reflect.Field fMatchBefore = rrCls.getField("matchBefore");
            java.lang.reflect.Field fMode = rrCls.getField("mode");
            java.lang.reflect.Field fName = rrCls.getField("name");
            java.lang.reflect.Field fRegex = rrCls.getField("regex");
            java.lang.reflect.Field fSpeakerId = rrCls.getField("speakerId");
            java.lang.reflect.Field fSpeakerName = rrCls.getField("speakerName");

            synchronized (o6d) {
                Object listObj = kField.get(null);
                @SuppressWarnings("unchecked")
                List<Object> roleList = (listObj instanceof List) ? (List<Object>) listObj : new ArrayList<>();
                if (!(listObj instanceof List)) kField.set(null, roleList);

                Set<String> existingNames = new LinkedHashSet<>();
                String targetGroup = "离线语音";
                for (Object item : roleList) {
                    if (item == null) continue;
                    try {
                        Object g = fGroup.get(item);
                        if (g instanceof String && !((String) g).trim().isEmpty()) targetGroup = ((String) g).trim();
                        Object n = fName.get(item);
                        if (n instanceof String) existingNames.add(((String) n).trim());
                    } catch (Throwable ignored) {
                    }
                }

                for (RoleCandidate rc : roles) {
                    if (rc == null || TextUtils.isEmpty(rc.name) || existingNames.contains(rc.name)) continue;
                    RoleTemplateHelper.SpeakerInfo picked = pickedByRole.get(rc.name);
                    if (picked == null) continue;
                    String regex = rc.buildRegex();
                    if (!RoleNameSanitizer.isCompilableRegex(regex)) continue;
                    Object rr = ctor.newInstance();
                    fActivate.setBoolean(rr, true);
                    fGroup.set(rr, targetGroup);
                    fIsAbstract.setBoolean(rr, true);
                    fMatchAfter.setBoolean(rr, true);
                    fMatchBefore.setBoolean(rr, true);
                    fMode.setInt(rr, 2);
                    fName.set(rr, rc.name);
                    fRegex.set(rr, regex);
                    fSpeakerId.set(rr, picked.id);
                    fSpeakerName.set(rr, !picked.name.isEmpty() ? picked.name : picked.id);
                    compileMethod.invoke(null, rr);
                    roleList.add(rr);
                    existingNames.add(rc.name);
                    addedHost++;
                }
                if (addedHost > 0) saveMethod.invoke(null);
            }
        } catch (Throwable t) {
            if (errors.length() > 0) errors.append("；");
            errors.append("全局角色管理写入失败：").append(describe(t));
        }
        return addedHost;
    }

    private static String describe(Throwable t) {
        if (t == null) return "未知错误";
        Throwable c = (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null)
                ? t.getCause() : t;
        String m = c.getMessage();
        return c.getClass().getSimpleName() + (TextUtils.isEmpty(m) ? "" : (": " + m));
    }

    private static int rolePriority(String tier) {
        if ("male_lead".equals(tier) || "female_lead".equals(tier)) return 0;
        if ("major".equals(tier)) return 1;
        return 2;
    }

    static BackgroundRoleAnalyzer.PoolVoice toPoolVoice(RoleTemplateHelper.SpeakerInfo sp) {
        BackgroundRoleAnalyzer.PoolVoice pv = new BackgroundRoleAnalyzer.PoolVoice();
        pv.id = sp.id;
        pv.name = sp.name != null ? sp.name : "";
        pv.group = sp.group != null ? sp.group : "";
        pv.gender = sp.gender != null ? sp.gender : "unknown";
        pv.ageGroup = sp.ageGroup != null ? sp.ageGroup : "通用";
        pv.tags = sp.tags != null ? sp.tags : "";
        pv.isOnline = sp.isOnline;
        pv.isNarration = sp.isNarration;
        pv.quality = sp.quality;
        pv.confidence = sp.confidence;
        pv.scenes = sp.scenes != null ? sp.scenes : "";
        pv.rateCps = sp.rateCps;
        pv.hnr = sp.hnr;
        pv.jitter = sp.jitter;
        pv.shimmer = sp.shimmer;
        pv.locale = sp.locale != null ? sp.locale : "";
        pv.expressiveness = sp.expressiveness;
        CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.lookupCached(sp.id, sp.name);
        if (ce != null && ce.f0Med > 0f) pv.f0Med = ce.f0Med;
        return pv;
    }

    /**
     * fix91：声音池自身分组匹配（如「女性主角」→「女性主角」、「男性中年」→「男性中年」），
     * 与词典 groups 字段并列生效，让「打标后拉分组」真正参与角色分配。
     */
    /** fix92：ID 精确匹配失败时按规范化显示名兜底，防止宿主侧与声音池侧 ID 格式差异导致音色被静默丢弃。 */
    static RoleTemplateHelper.SpeakerInfo resolveSpeakerForPoolVoice(
            Map<String, RoleTemplateHelper.SpeakerInfo> speakerById,
            Map<String, RoleTemplateHelper.SpeakerInfo> speakerByName,
            BackgroundRoleAnalyzer.PoolVoice pv) {
        if (pv == null) return null;
        if (speakerById != null && !TextUtils.isEmpty(pv.id) && speakerById.containsKey(pv.id)) {
            return speakerById.get(pv.id);
        }
        if (speakerByName != null && !TextUtils.isEmpty(pv.name)) {
            String key = pv.name.trim().toLowerCase(Locale.ROOT);
            RoleTemplateHelper.SpeakerInfo byName = speakerByName.get(key);
            if (byName != null) return byName;
        }
        return null;
    }

    /** fix93：仅保留显示名唯一的条目供兜底反查，重名一律剔除，避免 putIfAbsent 随机命中第一个。 */
    static Map<String, RoleTemplateHelper.SpeakerInfo> buildUniqueSpeakerByNameMap(
            List<RoleTemplateHelper.SpeakerInfo> speakers) {
        return buildUniqueSpeakerByNameMap(speakers, new java.util.HashSet<>());
    }

    static Map<String, RoleTemplateHelper.SpeakerInfo> buildUniqueSpeakerByNameMap(
            List<RoleTemplateHelper.SpeakerInfo> speakers, java.util.Set<String> ambiguousOut) {
        Map<String, RoleTemplateHelper.SpeakerInfo> unique = new HashMap<>();
        java.util.Set<String> ambiguous = ambiguousOut != null ? ambiguousOut : new java.util.HashSet<>();
        if (speakers == null) return unique;
        for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
            if (sp == null || TextUtils.isEmpty(sp.name)) continue;
            String key = sp.name.trim().toLowerCase(Locale.ROOT);
            if (ambiguous.contains(key)) continue;
            if (unique.containsKey(key)) {
                unique.remove(key);
                ambiguous.add(key);
            } else {
                unique.put(key, sp);
            }
        }
        return unique;
    }

    static String formatDroppedSummary(int total, List<String> missing, List<String> ambiguous) {
        if (total <= 0) return "";
        List<String> parts = new ArrayList<>();
        if (missing != null && !missing.isEmpty()) parts.add("缺失:" + TextUtils.join(",", missing));
        if (ambiguous != null && !ambiguous.isEmpty()) parts.add("重名:" + TextUtils.join(",", ambiguous));
        return " 丢弃=" + total + (parts.isEmpty() ? "" : "(" + TextUtils.join("; ", parts) + ")");
    }

    /** fix93：改为与 STANDARD_VOICE_GROUPS 对齐的精确归一表，杜绝「少妇/少爷/中老年」子串误判及「男主/女主」不对称。 */
    static String inferAgeFromGroup(String group) {
        if (group == null) return "";
        String norm = CustomVoiceDictStore.normalizeSingleGroup(group);
        if (norm.isEmpty()) return "";
        switch (norm) {
            case "儿童":
            case "男童":
            case "女童":
                return "child";
            case "男性少年":
            case "女性少年":
                return "teen";
            case "男性青年":
            case "女性青年":
            case "男性主角":
            case "女性主角":
                return "young";
            case "男性中年":
            case "女性中年":
                return "middle";
            case "男性老年":
            case "女性老年":
                return "elder";
            default:
                return "";
        }
    }

    /**
     * fix91/fix93：声音池自身分组匹配，两侧统一过 normalizeSingleGroup() 归一，
     * 兼容「女主 ↔ 女性主角」「男主 ↔ 男性主角」等别名。
     */
    static boolean matchesPoolGroup(String pvGroup, String wantGroup) {
        if (pvGroup == null || wantGroup == null) return false;
        String pg = CustomVoiceDictStore.normalizeSingleGroup(pvGroup);
        String wg = CustomVoiceDictStore.normalizeSingleGroup(wantGroup);
        if (pg.isEmpty() || wg.isEmpty()) return false;
        return pg.equalsIgnoreCase(wg);
    }

    static RoleTemplateHelper.SpeakerInfo pickSpeakerForRoleUnified(
            List<RoleTemplateHelper.SpeakerInfo> speakers,
            Map<String, RoleTemplateHelper.SpeakerInfo> speakerById,
            List<BackgroundRoleAnalyzer.PoolVoice> poolVoices,
            RoleCandidate rc,
            Map<String, Integer> usageCount) {
        return pickSpeakerForRoleUnified(speakers, speakerById, poolVoices, rc, usageCount, 0);
    }

    static RoleTemplateHelper.SpeakerInfo pickSpeakerForRoleUnified(
            List<RoleTemplateHelper.SpeakerInfo> speakers,
            Map<String, RoleTemplateHelper.SpeakerInfo> speakerById,
            List<BackgroundRoleAnalyzer.PoolVoice> poolVoices,
            RoleCandidate rc,
            Map<String, Integer> usageCount,
            int strategy) {
        if (!TextUtils.isEmpty(rc.voiceId)) {
            for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
                if (rc.voiceId.equalsIgnoreCase(sp.id) || rc.voiceId.equalsIgnoreCase(sp.name)) {
                    return sp;
                }
            }
        }
        boolean isLead = "male_lead".equals(rc.roleTier) || "female_lead".equals(rc.roleTier);
        String wantGroup = rc.effectiveGroup();
        String effAge = !TextUtils.isEmpty(rc.ageGroup) ? rc.ageGroup : inferAgeFromGroup(wantGroup);
        if (!TextUtils.isEmpty(wantGroup)) {
            List<BackgroundRoleAnalyzer.PoolVoice> groupedUnused = new ArrayList<>();
            for (BackgroundRoleAnalyzer.PoolVoice pv : poolVoices) {
                if (pv == null) continue;
                boolean poolGrpMatch = matchesPoolGroup(pv.group, wantGroup);
                CustomVoiceDictStore.Entry ce = poolGrpMatch ? null : CustomVoiceDictStore.lookupCached(pv.id, pv.name);
                boolean dictGrpMatch = ce != null && ce.hasGroup(wantGroup);
                if ((poolGrpMatch || dictGrpMatch)
                        && (usageCount == null || usageCount.getOrDefault(pv.id, 0) == 0)) {
                    groupedUnused.add(pv);
                }
            }
            // fix74：只优先使用词典分组中「尚未占用」的音色；一旦小分组用完，
            // 立即放开到完整声音池（避免少数带 groups 字段的用户词条饿死其余 200+ 个音色）。
            if (!groupedUnused.isEmpty()) {
                BackgroundRoleAnalyzer.PoolVoice pv = BackgroundRoleAnalyzer.pickBalancedVoice(
                        groupedUnused, rc.gender, effAge, usageCount, strategy, isLead, rc.tags);
                if (pv != null && speakerById.containsKey(pv.id)) return speakerById.get(pv.id);
            }
        }
        // 统一走 BackgroundRoleAnalyzer.pickBalancedVoice()（含声音池主配角槽 / 分龄槽 / 离线在线策略 / minCnt 分桶 / familyUse / F0 半音去重 / 声学评分）
        BackgroundRoleAnalyzer.PoolVoice pv = BackgroundRoleAnalyzer.pickBalancedVoice(
                poolVoices, rc.gender, effAge, usageCount, strategy, isLead, rc.tags);
        if (pv != null && speakerById.containsKey(pv.id)) return speakerById.get(pv.id);
        // 极少数性别/年龄无候选时回退原模板评分兜底
        return RoleTemplateHelper.pickSpeakerForCategory(speakers, rc.gender, effAge, null, rc.tags);
    }

    public static void runScanWithDialog(final Activity act, final Uri uri) {
        if (act == null || act.isFinishing() || uri == null) return;
        final ProgressDialog pd = new ProgressDialog(act);
        pd.setTitle("正在扫描全本人物");
        pd.setMessage("流式读取中…");
        pd.setCancelable(false);
        try { pd.show(); } catch (Throwable ignored) {}

        SynthesisLimiter.runBackground(() -> {
            final ScanResult res = scanBookUri(act, uri, (charsRead, chapters, candCount) -> {
                act.runOnUiThread(() -> {
                    try {
                        if (pd.isShowing()) {
                            pd.setMessage("已扫描 " + (charsRead / 10000) + " 万字"
                                    + (chapters > 1 ? (" · " + chapters + " 章") : "")
                                    + "\n发现候选人物 " + candCount + " 个");
                        }
                    } catch (Throwable ignored) {}
                });
            });
            act.runOnUiThread(() -> {
                try { if (pd.isShowing()) pd.dismiss(); } catch (Throwable ignored) {}
                showScanResultDialog(act, res);
            });
        });
    }

    public static void showScanResultDialog(final Activity act, final ScanResult res) {
        if (act == null || act.isFinishing()) return;
        if (res.roles.isEmpty()) {
            finishOnCancel(act, CloudThemeHelper.alert(act, "全本人物分析",
                    res.message + "\n未识别到高频对话人物，请确认文件为中文小说 TXT/EPUB。", act::finish));
            return;
        }
        StringBuilder preview = new StringBuilder();
        preview.append(res.message).append("\n\n");
        int show = Math.min(res.roles.size(), 25);
        for (int i = 0; i < show; i++) {
            RoleCandidate rc = res.roles.get(i);
            preview.append(i + 1).append(". ").append(rc.name)
                    .append(rc.pov ? "（视角）" : "")
                    .append(" · ").append(rc.effectiveGroup().isEmpty() ? "未分组" : rc.effectiveGroup())
                    .append("（对白 ").append(rc.dialogueHits)
                    .append(" / 提及 ").append(rc.mentions)
                    .append(rc.confidence > 0d ? (" · 归属率 " + Math.round(rc.confidence * 100) + "%") : "")
                    .append("）\n");
        }
        if (res.roles.size() > show) {
            preview.append("… 其余 ").append(res.roles.size() - show).append(" 位已包含在导出/写入列表中");
        }
        final String yaml = serializeBookRolesYaml(res.bookName, res.roles);
        act.getSharedPreferences(PREF_BOOK_ROLES_STORE, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST_YAML, yaml).apply();

        final String resultPreview = preview.toString();
        finishOnCancel(act, CloudThemeHelper.showMessage(act, "全本人物分析结果", resultPreview,
                new CloudThemeHelper.MsgAction("写入本书分配表 (" + res.roles.size() + ")", true, () -> {
                    SynthesisLimiter.runBackground(() -> {
                        final ApplyResult ar = applyRolesToHost(act, res.roles, res.bookName, false);
                        act.runOnUiThread(() -> {
                            AudioPostProcessCallback.setActiveBookName(act, res.bookName);
                            finishOnCancel(act, CloudThemeHelper.showMessage(act, "写入完成", ar.message,
                                    new CloudThemeHelper.MsgAction("完成", true, act::finish),
                                    new CloudThemeHelper.MsgAction("也写全局角色管理", false,
                                            () -> CloudThemeHelper.confirm(act, "确定写全局？",
                                                    "全局规则对所有书生效，同名角色会跨书互相覆盖。一般只把「通用模板」写全局。",
                                                    "写入", () -> SynthesisLimiter.runBackground(() -> {
                                                        final ApplyResult ar2 = applyRolesToHost(act, res.roles, res.bookName, true);
                                                        act.runOnUiThread(() -> {
                                                            Toast.makeText(act, ar2.message, Toast.LENGTH_LONG).show();
                                                            act.finish();
                                                        });
                                                    }), "不用了", act::finish))));
                        });
                    });
                }),
                new CloudThemeHelper.MsgAction("复制 book_roles.yaml", false, () -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("book_roles.yaml", yaml));
                        }
                        Toast.makeText(act, "已复制 book_roles.yaml（可交给 AI/qubxdeal 精校后再导入）", Toast.LENGTH_LONG).show();
                    } catch (Throwable ignored) {}
                    act.finish();
                }),
                new CloudThemeHelper.MsgAction("取消", false, act::finish)));
    }

    private static String readBookRolesTextFromUri(Context ctx, Uri uri) throws Exception {
        String name = queryDisplayName(ctx, uri).toLowerCase(Locale.ROOT);
        byte[] head = new byte[4];
        int headLen = 0;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return "";
            headLen = is.read(head);
        }
        boolean isZip = name.endsWith(".zip")
                || (headLen >= 4 && head[0] == 'P' && head[1] == 'K' && head[2] == 3 && head[3] == 4);
        if (!isZip) {
            try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
                if (is == null) return "";
                return new String(readStreamCapped(is, MAX_BOOK_ROLES_BYTES), StandardCharsets.UTF_8);
            }
        }
        String best = "";
        int bestScore = -1;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return "";
            ZipInputStream zis = new ZipInputStream(new BufferedInputStream(is));
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    String en = entry.getName().toLowerCase(Locale.ROOT);
                    int score = -1;
                    if (en.endsWith(".yaml") || en.endsWith(".yml") || en.endsWith(".json")) {
                        if (en.contains("book_role")) score = 100;
                        else if (en.contains("role")) score = 80;
                        else if (en.contains("char")) score = 60;
                        else score = 10;
                    }
                    if (score > bestScore) {
                        byte[] data = readStreamCapped(zis, MAX_ZIP_ENTRY_BYTES);
                        best = new String(data, StandardCharsets.UTF_8);
                        bestScore = score;
                    }
                }
                zis.closeEntry();
            }
        }
        return best;
    }

    private static Charset detectTxtCharset(Context ctx, Uri uri) {
        byte[] buf = new byte[65536];
        int n = 0;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is != null) {
                n = is.read(buf);
            }
        } catch (Throwable ignored) {}
        if (n >= 3 && (buf[0] & 0xFF) == 0xEF && (buf[1] & 0xFF) == 0xBB && (buf[2] & 0xFF) == 0xBF) {
            return StandardCharsets.UTF_8;
        }
        if (n > 0 && looksLikeUtf8(buf, n)) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName("GB18030");
        } catch (Throwable ignored) {
            return StandardCharsets.UTF_8;
        }
    }

    private static boolean looksLikeUtf8(byte[] buf, int len) {
        int i = 0;
        int multibyte = 0;
        while (i < len) {
            int b = buf[i] & 0xFF;
            if (b < 0x80) {
                i++;
            } else if ((b & 0xE0) == 0xC0) {
                if (i + 1 >= len) break;
                if ((buf[i + 1] & 0xC0) != 0x80) return false;
                multibyte++;
                i += 2;
            } else if ((b & 0xF0) == 0xE0) {
                if (i + 2 >= len) break;
                if ((buf[i + 1] & 0xC0) != 0x80 || (buf[i + 2] & 0xC0) != 0x80) return false;
                multibyte++;
                i += 3;
            } else if ((b & 0xF8) == 0xF0) {
                if (i + 3 >= len) break;
                if ((buf[i + 1] & 0xC0) != 0x80 || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) return false;
                multibyte++;
                i += 4;
            } else {
                return false;
            }
        }
        return multibyte >= 0;
    }

    private static String stripHtmlToLines(String html) {
        String s = PAT_SCRIPT_STYLE.matcher(html).replaceAll(" ");
        s = s.replaceAll("(?i)<\\s*(?:br|/p|/div|/h[1-6]|/li)\\s*/?>", "\n");
        s = PAT_HTML_TAG.matcher(s).replaceAll("");
        s = s.replace("&nbsp;", " ")
                .replace("&quot;", "\"")
                .replace("&ldquo;", "“")
                .replace("&rdquo;", "”")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
        return s;
    }

    private static byte[] readStreamCapped(InputStream is, int maxBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = is.read(buf)) >= 0) {
            total += n;
            if (total > maxBytes) throw new IllegalStateException("文件过大（超过 " + (maxBytes / 1024 / 1024) + " MB）");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String queryDisplayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (!TextUtils.isEmpty(n)) return n;
            }
        } catch (Throwable ignored) {}
        String lp = uri.getLastPathSegment();
        return lp == null ? "" : lp;
    }

    /**
     * 从文件名推书名：去掉"（校对版）""【完本】""_作者：xxx"这类下载站习惯后缀，
     * 否则分配表里会存成《初唐大地主（精校版）TXT下载》，换书时就对不上了。
     */
    private static String cleanBookTitle(String raw) {
        String t = raw == null ? "" : raw.trim();
        try {
            t = t.replaceAll("[（(【\\[].{0,14}?(?:校对|精校|完本|全本|完结|精排|无删减|未删节|下载|txt|TXT)[）)】\\]]", "");
            t = t.replaceAll("(?i)[-_ ]?(?:作者|by)[:：].*$", "");
            t = t.replaceAll("[（(【\\[][^）)】\\]]{0,8}[）)】\\]]$", "");
        } catch (Throwable ignored) {
        }
        t = t.trim();
        return t.isEmpty() ? (raw == null ? "" : raw) : t;
    }

    private static String stripExt(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String readTextFile(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f)) {
            return new String(readStreamCapped(fis, MAX_BOOK_ROLES_BYTES), StandardCharsets.UTF_8);
        }
    }

    private static void writeTextFile(File f, String text) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String strField(Object obj, String name) {
        try {
            Object v = obj.getClass().getField(name).get(obj);
            return v instanceof String ? ((String) v).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String firstJsonStr(JSONObject o, String... keys) {
        for (String k : keys) {
            if (o.has(k) && !o.isNull(k)) {
                String v = o.optString(k, "").trim();
                if (!v.isEmpty()) return v;
            }
        }
        return "";
    }

    private static String readJsonListOrString(JSONObject o, String... keys) {
        for (String k : keys) {
            if (!o.has(k) || o.isNull(k)) continue;
            JSONArray a = o.optJSONArray(k);
            if (a != null) {
                List<String> items = new ArrayList<>();
                for (int i = 0; i < a.length(); i++) {
                    String s = a.optString(i, "").trim();
                    if (!s.isEmpty()) items.add(s);
                }
                if (!items.isEmpty()) return TextUtils.join(",", items);
            } else {
                String s = o.optString(k, "").trim();
                if (!s.isEmpty()) return s;
            }
        }
        return "";
    }

    private static String firstMapStr(Map<String, String> m, String... keys) {
        for (String k : keys) {
            String v = m.get(k);
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    /** fix81：判断「- xxx: yyy」里的 xxx 是否是角色字段名（是则视为新角色块，否则视为列表项）。 */
    private static final Set<String> ROLE_FIELD_KEYS = new HashSet<>(Arrays.asList(
            "id", "name", "role", "character", "gender", "sex", "age", "age_group", "agegroup",
            "group", "camp", "role_type", "roletype", "type", "relationships", "description", "desc",
            "aliases", "alias", "tags", "voice", "voice_id", "voiceid", "pov", "mentions"));

    private static boolean isRoleFieldKeyPrefix(String rest) {
        int idx = rest.indexOf(':');
        if (idx <= 0) return false;
        String k = rest.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty() || k.indexOf(' ') >= 0 || k.indexOf('/') >= 0 || k.length() > 20) return false;
        return ROLE_FIELD_KEYS.contains(k);
    }

    private static void putKv(Map<String, String> map, String line) {
        int idx = line.indexOf(':');
        if (idx <= 0) return;
        String k = line.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        String v = unquote(line.substring(idx + 1).trim());
        map.put(k, v);
    }

    private static int findCommentHash(String s) {
        boolean inS = false, inD = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !inD) inS = !inS;
            else if (c == '"' && !inS) inD = !inD;
            else if (c == '#' && !inS && !inD) {
                if (i == 0 || Character.isWhitespace(s.charAt(i - 1))) return i;
            }
        }
        return -1;
    }

    private static String unquote(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.length() >= 2 && ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'")))) {
            return t.substring(1, t.length() - 1).trim();
        }
        return t;
    }

    private static String normalizeGender(String g) {
        String s = g == null ? "" : g.trim().toLowerCase(Locale.ROOT);
        if (s.equals("male") || s.equals("m") || s.contains("男")) return "male";
        if (s.equals("female") || s.equals("f") || s.contains("女")) return "female";
        return "";
    }

    private static String normalizeAge(String a) {
        String s = a == null ? "" : a.trim().toLowerCase(Locale.ROOT);
        if (s.equals("child") || s.contains("童") || s.contains("娃") || s.contains("幼")) return "child";
        if (s.equals("teen") || s.contains("少") || s.contains("萝莉")) return "teen";
        if (s.equals("young") || s.contains("青")) return "young";
        if (s.equals("middle") || s.contains("中")) return "middle";
        if (s.equals("elder") || s.contains("老")) return "elder";
        return "";
    }

    /**
     * fix68：把外部人物表的 role_type（主角/核心配角/反派配角…）映射成内部 tier。
     * 之前解析只认 role_tier/tier/type，漏掉了 role_type，导致所有角色都默认 major。
     */
    private static String mapRoleTier(String raw, String gender) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return "major";
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.equals("male_lead") || lower.equals("female_lead") || lower.equals("major") || lower.equals("minor")) {
            return lower;
        }
        if (s.contains("主角")) {
            if ("male".equals(gender)) return "male_lead";
            if ("female".equals(gender)) return "female_lead";
            return "major";
        }
        if (s.contains("核心") || s.contains("主要") || s.contains("重要")) return "major";
        if (s.contains("配角") || s.contains("反派") || s.contains("龙套") || s.contains("次要") || s.contains("群众")) return "minor";
        return "major";
    }

    /**
     * fix68：age 字段缺失时，用与全本预扫一致的关键词集合，从 name + description 推断年龄段。
     * 推断不出的返回空串，由分配逻辑按「未知年龄」在全池里打散，而不是强写 young。
     */
    private static String inferAgeGroup(String name, String description) {
        String text = (name == null ? "" : name) + " " + (description == null ? "" : description);
        int elder = cueHits(text, ELDER_CUES);
        int middle = cueHits(text, MIDDLE_CUES);
        int teen = cueHits(text, TEEN_CUES);
        int child = cueHits(text, CHILD_CUES);
        for (String c : DEATH_AGE_CUES) {
            if (text.contains(c)) elder += 2;
        }
        // 「老X」名字前缀（老村长/老管家/老将军）通常偏年长
        if (name != null && name.startsWith("老") && name.length() <= 4) elder += 2;
        // fix80：亲属称谓（夫人/母亲/父亲/老爹/娘亲/亲娘）只在角色「自身名字」出现时才判中年，
        // 避免描述里提到别人（如“与某夫人为表亲”“XX之母”）误把年轻角色判成中年。
        if (name != null && (name.contains("夫人") || name.contains("母亲") || name.contains("父亲")
                || name.contains("老爹") || name.contains("娘亲") || name.contains("亲娘"))) {
            middle += 2;
        }
        if (elder >= 2 && elder >= middle && elder >= teen && elder >= child) return "elder";
        if (middle >= 2 && middle >= teen && middle >= child) return "middle";
        if (child >= 2) return "child";
        if (teen >= 2) return "teen";
        return "";
    }

    private static int cueHits(String text, Set<String> cues) {
        int n = 0;
        for (String c : cues) {
            if (text.contains(c)) n += 2;
        }
        return n;
    }
}
