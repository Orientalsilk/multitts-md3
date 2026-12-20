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

    // 对话前说话人锚点：例如 "秦寿冷笑道：“..." / "贾蓉叹气：“..." / "中年妇女轻声说：“..."
    private static final Pattern PAT_SPEAKER_BEFORE_QUOTE = Pattern.compile(
            "([\\u4e00-\\u9fa5]{2,4})"
                    + "(?:微|轻|低|冷|淡|苦|沉|怒|急|忙|缓|顿|忽|便|又|却|也|还|只|已|正|连忙|忽然|忍不住|轻轻|淡淡|冷冷|低声|轻声|冷声|沉声|厉声|柔声|高声|大声|小声)?"
                    + "(?:道|说|问|答|笑|叹|喊|骂|叫|喝|吼|哼|哭|呜|咽|嘀咕|喃喃|开口|接话|插嘴|惊呼|怒道|笑道|叹道|喝道|冷哼|摇头|点头|皱眉)"
                    + "[着了过]?[，,：:]{0,2}[“\"「『]"
    );

    // 对话后说话人锚点：例如 “...”秦寿道。 / “...”贾蓉轻声说道。
    private static final Pattern PAT_SPEAKER_AFTER_QUOTE = Pattern.compile(
            "[”\"」』]\\s*([\\u4e00-\\u9fa5]{2,4})"
                    + "(?:微|轻|低|冷|淡|苦|沉|怒|急|忙|连忙|忽然|轻轻|淡淡|冷冷|低声|轻声|冷声|沉声|厉声|柔声)?"
                    + "(?:道|说|问|答|笑|叹|喊|骂|叫|喝|吼|哼|开口|嘀咕|喃喃|冷哼|摇头|点头|皱眉)"
    );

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
        Collections.addAll(MIDDLE_CUES, "中年", "妇人", "妇女", "大娘", "大婶", "大叔", "大伯", "掌柜", "夫人", "母亲", "父亲", "爹", "娘", "亲娘");
        Collections.addAll(ELDER_CUES, "老者", "老人", "老头", "老妇", "老太太", "老汉", "爷爷", "奶奶", "婆婆", "老爷子", "太上", "年迈", "苍老", "白发");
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
            LinkedHashSet<String> terms = new LinkedHashSet<>();
            if (!TextUtils.isEmpty(name)) terms.add(Pattern.quote(name.trim()));
            for (String a : aliases) {
                String s = a == null ? "" : a.trim();
                if (s.length() >= 1 && !s.equals(name)) {
                    terms.add(Pattern.quote(s));
                }
            }
            if (terms.isEmpty()) return "";
            if (terms.size() == 1) return terms.iterator().next();
            return "(?:" + TextUtils.join("|", terms) + ")";
        }

        public String effectiveGroup() {
            String norm = CustomVoiceDictStore.normalizeSingleGroup(group);
            if (!norm.isEmpty()) return norm;
            if ("male_lead".equals(roleTier)) return "男性主角";
            if ("female_lead".equals(roleTier)) return "女性主角";
            if ("child".equals(ageGroup)) return "儿童";
            if ("female".equals(gender)) {
                if ("teen".equals(ageGroup)) return "女性少年";
                if ("middle".equals(ageGroup)) return "女性中年";
                if ("elder".equals(ageGroup)) return "女性老年";
                return "女性青年";
            }
            if ("male".equals(gender)) {
                if ("teen".equals(ageGroup)) return "男性少年";
                if ("middle".equals(ageGroup)) return "男性中年";
                if ("elder".equals(ageGroup)) return "男性老年";
                return "男性青年";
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
        final String title = stripExt(fileName);
        final DialogueAttributor da = new DialogueAttributor(title);

        // 第一遍：人名频次 / 第一人称比例 / “我叫X”
        int[] first = pumpTxt(ctx, uri, cs, da::survey, cb);
        if (first[0] == 0) {
            return new ScanResult(title, 0, 0, 0, Collections.emptyList(), "文件为空或无法读取");
        }
        da.beginAttribute();
        // 第二遍：逐句归属
        pumpTxt(ctx, uri, cs, da::attribute, cb);

        DialogueAttributor.Report rep = da.report();
        List<RoleCandidate> roles = finalizeCandidates(rep);
        String msg = "扫描完成：" + (first[0] / 10000) + " 万字，提取 " + roles.size() + " 位主要人物"
                + "；对白 " + rep.dialogueTotal + " 句，归属 " + rep.attributed + " 句（"
                + Math.round(rep.attributionRate() * 100) + "%）"
                + (rep.firstPerson ? "；第一人称" + (rep.povName.isEmpty() ? "（未识别视角角色名）" : "：" + rep.povName) : "");
        return new ScanResult(title, first[0], first[1], 1, roles, msg);
    }

    private static ScanResult scanEpub(Context ctx, Uri uri, String fileName, ProgressCallback cb) throws Exception {
        final String title = stripExt(fileName);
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
            rc.name = st.name;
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
                rc.name = firstJsonStr(o, "name", "role", "character");
                if (TextUtils.isEmpty(rc.name)) continue;
                rc.roleTier = firstJsonStr(o, "role_tier", "tier", "type");
                if (rc.roleTier.isEmpty()) rc.roleTier = "major";
                rc.gender = normalizeGender(firstJsonStr(o, "gender", "sex"));
                rc.ageGroup = normalizeAge(firstJsonStr(o, "age", "age_group", "ageGroup"));
                rc.group = CustomVoiceDictStore.normalizeSingleGroup(firstJsonStr(o, "group", "bucket", "role_group"));
                rc.voiceId = firstJsonStr(o, "voice", "voice_id", "speakerId", "speaker_id");
                rc.tags = VoiceTimbreAnalyzer.normalizeTagList(readJsonListOrString(o, "tags", "traits"));
                String aliasStr = readJsonListOrString(o, "aliases", "alias", "nicknames");
                if (!aliasStr.isEmpty()) {
                    for (String a : aliasStr.split("[,，、;；\\s]+")) {
                        String s = a.trim();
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
                boolean blockItem = listKey != null && indent > 0 && rest.indexOf(':') < 0;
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
            rc.name = name;
            rc.roleTier = firstMapStr(m, "role_tier", "tier", "type");
            if (rc.roleTier.isEmpty()) rc.roleTier = "major";
            rc.gender = normalizeGender(firstMapStr(m, "gender", "sex"));
            rc.ageGroup = normalizeAge(firstMapStr(m, "age", "age_group", "agegroup"));
            rc.group = CustomVoiceDictStore.normalizeSingleGroup(firstMapStr(m, "group", "bucket", "role_group"));
            rc.voiceId = firstMapStr(m, "voice", "voice_id", "speakerid", "speaker_id");
            String rawTags = firstMapStr(m, "tags", "traits", "style");
            if (rawTags.startsWith("[") && rawTags.endsWith("]")) rawTags = rawTags.substring(1, rawTags.length() - 1);
            rc.tags = VoiceTimbreAnalyzer.normalizeTagList(rawTags);
            String rawAliases = firstMapStr(m, "aliases", "alias", "nicknames");
            if (rawAliases.startsWith("[") && rawAliases.endsWith("]")) rawAliases = rawAliases.substring(1, rawAliases.length() - 1);
            if (!rawAliases.isEmpty()) {
                for (String a : rawAliases.split("[,，、;；]+")) {
                    String s = unquote(a.trim());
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
        if (ctx == null || uri == null) return new ApplyResult(0, 0, 0, "参数无效");
        try {
            String text = readBookRolesTextFromUri(ctx, uri);
            if (TextUtils.isEmpty(text)) return new ApplyResult(0, 0, 0, "未在文件中找到人物表（支持 .yaml / .json / .zip）");
            List<RoleCandidate> roles = parseBookRolesText(text);
            if (roles.isEmpty()) return new ApplyResult(0, 0, 0, "人物表解析结果为空");
            ctx.getSharedPreferences(PREF_BOOK_ROLES_STORE, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LAST_YAML, serializeBookRolesYaml("", roles)).apply();
            return applyRolesToHost(ctx, roles);
        } catch (Throwable t) {
            return new ApplyResult(0, 0, 0, "导入失败：" + t.getMessage());
        }
    }

    public static ApplyResult applyRolesToHost(Context ctx, List<RoleCandidate> roles) {
        if (ctx == null || roles == null || roles.isEmpty()) {
            return new ApplyResult(0, 0, 0, "没有可写入的角色");
        }
        List<RoleTemplateHelper.SpeakerInfo> speakers = RoleTemplateHelper.loadAllSpeakers(ctx);
        if (speakers.isEmpty()) {
            return new ApplyResult(0, 0, roles.size(), "未检测到本地可用音色，请先导入或启用语音引擎");
        }

        int addedHost = 0;
        int addedYaml = 0;
        int skipped = 0;
        Set<String> usedIds = new LinkedHashSet<>();
        // 关键：第 1 步挑好的音色要留给第 2 步复用，不能重新挑（会挑到第二个人）
        Map<String, RoleTemplateHelper.SpeakerInfo> pickedByRole = new LinkedHashMap<>();
        StringBuilder errors = new StringBuilder();

        // 1. 写入宿主 O6.d.k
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
                        if (g instanceof String && !((String) g).trim().isEmpty()) {
                            targetGroup = ((String) g).trim();
                        }
                        Object n = fName.get(item);
                        if (n instanceof String) existingNames.add(((String) n).trim());
                        Object sid = fSpeakerId.get(item);
                        if (sid instanceof String && !((String) sid).isEmpty()) usedIds.add((String) sid);
                    } catch (Throwable ignored) {}
                }

                for (RoleCandidate rc : roles) {
                    if (rc == null || TextUtils.isEmpty(rc.name)) continue;
                    if (existingNames.contains(rc.name.trim())) {
                        skipped++;
                        continue;
                    }
                    RoleTemplateHelper.SpeakerInfo picked = pickSpeakerForRole(speakers, rc, usedIds);
                    if (picked == null) {
                        skipped++;
                        continue;
                    }
                    usedIds.add(picked.id);
                    String regex = rc.buildRegex();
                    if (regex.isEmpty()) continue;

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
                    existingNames.add(rc.name.trim());
                    pickedByRole.put(rc.name.trim(), picked);
                    addedHost++;
                }
                if (addedHost > 0) saveMethod.invoke(null);
            }
        } catch (Throwable t) {
            errors.append("宿主角色库写入失败：").append(describe(t));
        }

        // 2. 同步补全 filesDir/roles.yaml（复用第 1 步的结果，保证两边同一音色）
        try {
            File rolesFile = new File(ctx.getFilesDir(), "roles.yaml");
            String existing = rolesFile.exists() ? readTextFile(rolesFile) : "";
            Set<String> existingNames = new LinkedHashSet<>();
            for (String line : existing.split("\\r?\\n")) {
                String t = line.trim();
                if (t.startsWith("name:")) {
                    existingNames.add(unquote(t.substring(5).trim()));
                }
            }
            StringBuilder appendBuf = new StringBuilder();
            for (RoleCandidate rc : roles) {
                if (rc == null || TextUtils.isEmpty(rc.name)) continue;
                if (existingNames.contains(rc.name.trim())) continue;
                RoleTemplateHelper.SpeakerInfo picked = pickedByRole.get(rc.name.trim());
                if (picked == null) continue;
                String regex = rc.buildRegex();
                if (regex.isEmpty()) continue;
                String spkDisplay = !picked.name.isEmpty() ? picked.name : picked.id;
                appendBuf.append("- activate: true\n")
                        .append("  group: 离线语音\n")
                        .append("  isAbstract: true\n")
                        .append("  matchAfter: true\n")
                        .append("  matchBefore: true\n")
                        .append("  message: null\n")
                        .append("  mode: 2\n")
                        .append("  name: ").append(rc.name).append("\n")
                        .append("  regex: ").append(regex).append("\n")
                        .append("  speakerId: ").append(picked.id).append("\n")
                        .append("  speakerName: ").append(spkDisplay).append("\n");
                addedYaml++;
            }
            if (addedYaml > 0) {
                String out;
                if (existing.trim().isEmpty()) {
                    out = "!!org.nobody.multitts.tts.role.RoleConfig\nroles:\n" + appendBuf;
                } else {
                    String base = existing.endsWith("\n") ? existing : (existing + "\n");
                    if (!base.contains("roles:")) base += "roles:\n";
                    out = base + appendBuf;
                }
                writeTextFile(rolesFile, out);
            }
        } catch (Throwable t) {
            if (errors.length() > 0) errors.append("；");
            errors.append("roles.yaml 写入失败：").append(describe(t));
        }

        String msg = "已写入宿主角色库 " + addedHost + " 个"
                + (addedYaml > 0 ? ("，roles.yaml " + addedYaml + " 个") : "")
                + (skipped > 0 ? ("（跳过已存在/无匹配音色 " + skipped + " 个）") : "");
        if (errors.length() > 0) {
            msg += "；" + errors;
        } else if (addedHost == 0 && addedYaml == 0 && skipped == 0) {
            msg += "；没有可写入的角色";
        }
        return new ApplyResult(addedHost, addedYaml, skipped, msg);
    }

    private static String describe(Throwable t) {
        if (t == null) return "未知错误";
        Throwable c = (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null)
                ? t.getCause() : t;
        String m = c.getMessage();
        return c.getClass().getSimpleName() + (TextUtils.isEmpty(m) ? "" : (": " + m));
    }

    private static RoleTemplateHelper.SpeakerInfo pickSpeakerForRole(
            List<RoleTemplateHelper.SpeakerInfo> speakers, RoleCandidate rc, Set<String> usedIds) {
        if (!TextUtils.isEmpty(rc.voiceId)) {
            for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
                if (rc.voiceId.equalsIgnoreCase(sp.id) || rc.voiceId.equalsIgnoreCase(sp.name)) {
                    return sp;
                }
            }
        }
        String wantGroup = rc.effectiveGroup();
        if (!TextUtils.isEmpty(wantGroup)) {
            for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
                if (usedIds.contains(sp.id)) continue;
                CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.lookupCached(sp.id, sp.name);
                if (ce != null && ce.hasGroup(wantGroup)) {
                    return sp;
                }
            }
        }
        return RoleTemplateHelper.pickSpeakerForCategory(
                speakers, rc.gender, TextUtils.isEmpty(rc.ageGroup) ? "young" : rc.ageGroup, usedIds, rc.tags);
    }

    private static List<RoleTemplateHelper.SpeakerInfo> loadSpeakersForMatch(Context ctx) {
        List<RoleTemplateHelper.SpeakerInfo> out = new ArrayList<>();
        try {
            Class<?> engineCls = Class.forName("org.nobody.multitts.tts.Engine");
            Class<?> o6d = Class.forName("O6.d");
            Object enginesObj = o6d.getField("b").get(null);
            if (!(enginesObj instanceof List)) return out;
            for (Object e : (List<?>) enginesObj) {
                if (e == null) continue;
                try {
                    Object speakersObj = engineCls.getField("speakers").get(e);
                    if (!(speakersObj instanceof List)) continue;
                    for (Object spObj : (List<?>) speakersObj) {
                        if (spObj == null) continue;
                        RoleTemplateHelper.SpeakerInfo info = new RoleTemplateHelper.SpeakerInfo();
                        info.id = strField(spObj, "id");
                        info.name = strField(spObj, "name");
                        info.group = strField(spObj, "group");
                        info.gender = strField(spObj, "gender");
                        if (TextUtils.isEmpty(info.id)) continue;
                        VoiceMetaStore.Meta meta = VoiceMetaStore.getOrRecord(ctx, info.id, info.name, info.gender, "", "");
                        if (meta != null) {
                            if (!TextUtils.isEmpty(meta.gender)) info.gender = meta.gender;
                            if (!TextUtils.isEmpty(meta.ageGroup)) info.ageGroup = meta.ageGroup;
                            if (!TextUtils.isEmpty(meta.tags)) info.tags = meta.tags;
                        }
                        out.add(info);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return out;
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
            new AlertDialog.Builder(act)
                    .setTitle("全本人物分析")
                    .setMessage(res.message + "\n未识别到高频对话人物，请确认文件为中文小说 TXT/EPUB。")
                    .setPositiveButton("确定", (d, w) -> act.finish())
                    .setOnCancelListener(d -> act.finish())
                    .show();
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

        new AlertDialog.Builder(act)
                .setTitle("全本人物分析结果")
                .setMessage(preview.toString())
                .setPositiveButton("写入角色库 (" + res.roles.size() + ")", (d, w) -> {
                    SynthesisLimiter.runBackground(() -> {
                        ApplyResult ar = applyRolesToHost(act, res.roles);
                        act.runOnUiThread(() -> {
                            Toast.makeText(act, ar.message, Toast.LENGTH_LONG).show();
                            act.finish();
                        });
                    });
                })
                .setNeutralButton("复制 book_roles.yaml", (d, w) -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("book_roles.yaml", yaml));
                        }
                        Toast.makeText(act, "已复制 book_roles.yaml（可交给 AI/qubxdeal 精校后再导入）", Toast.LENGTH_LONG).show();
                    } catch (Throwable ignored) {}
                    act.finish();
                })
                .setNegativeButton("取消", (d, w) -> act.finish())
                .setOnCancelListener(d -> act.finish())
                .show();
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
}
