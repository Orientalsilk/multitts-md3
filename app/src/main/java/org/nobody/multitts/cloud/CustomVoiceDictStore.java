package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;
import org.nobody.multitts.cloud.core.BuiltinVoiceDictSource;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 用户自定义音色词典（YAML 格式，零外部依赖）。
 * 优先级：人工单条校对 (VoiceMetaStore manual) > 本自定义词典 (按完整 id > engine+code > platform+code) > 内置 VoiceNameDict > 自动分析。
 * 持久化到 filesDir/custom_voice_dict.yaml，升级 APK 不丢失，支持一键清空。
 */
public final class CustomVoiceDictStore {

    private static final String FILE_NAME = "custom_voice_dict.yaml";
    /** fix50：软件自带的 seed v15（1310 条）落成文件，和 config.yaml / engines.yaml 同层，用户可直接编辑。 */
    private static final String SEED_FILE = "custom_voice_dict_seed.yaml";
    /** 种子数据版本（内置表变了就 +1，会重写种子文件）。fix56：v13 合并 vcge 声学分析。 */
    private static final String SEED_VERSION = "26";

    /**
     * fix47：词典必须落在**用户能看到**的目录。
     *
     * <p>原来写的是 {@code getFilesDir()}（内部私有 /data/user/0/.../files），
     * 用资源管理器 / MTP 根本看不到 —— 用户在 Android/data/.../files 里当然找不到，
     * 而宿主的 config.yaml / engines.yaml 恰恰都在 externalFilesDir。
     * 现在统一切到 externalFilesDir（拿不到才退回内部目录），读的时候两处都认。</p>
     */
    static java.io.File dictDir(Context ctx) {
        if (ctx == null) return null;
        // fix50：宿主的 config.yaml / engines.yaml / voice_pool.yaml 全在 files/voice/，
        // 词典也放同一层（用户截图确认过目录），不再散落在 files 根。
        java.io.File v = VoiceYaml.dir(ctx);
        if (v != null && v.isDirectory()) return v;
        java.io.File inner = null;
        try {
            inner = ctx.getApplicationContext().getFilesDir();
        } catch (Throwable ignored) {
        }
        return pickDir(v, inner);
    }

    /** 纯函数：外部可见目录可用就用它，否则退回内部目录（便于单测）。 */
    static java.io.File pickDir(java.io.File ext, java.io.File inner) {
        if (ext != null && ext.isDirectory()) return ext;
        return inner;
    }

    /** 词典文件（写入目标）：{@code files/voice/custom_voice_dict.yaml}。 */
    public static java.io.File dictFile(Context ctx) {
        java.io.File dir = dictDir(ctx);
        return dir == null ? null : new java.io.File(dir, FILE_NAME);
    }

    /** fix50：种子文件：{@code files/voice/custom_voice_dict_seed.yaml}。 */
    public static java.io.File seedFile(Context ctx) {
        java.io.File dir = dictDir(ctx);
        return dir == null ? null : new java.io.File(dir, SEED_FILE);
    }

    /** 读取候选：voice 内正式文件 → files 根旧文件 → 内部私有旧文件。 */
    private static java.util.List<java.io.File> readCandidates(Context ctx) {
        return VoiceYaml.candidates(ctx, FILE_NAME);
    }

    /**
     * fix50：种子文件首次落地（assets 里的 seed v14 1310 条 → 可见的 yaml）。
     * 之后运行期以文件为准，用户在文件里改的东西直接生效；文件被删/被清空就再从 dex 重建。
     */
    private static void ensureSeedFile(Context ctx) {
        try {
            java.io.File f = seedFile(ctx);
            if (f == null) return;
            boolean need = !f.isFile() || f.length() < 64 || !SEED_VERSION.equals(readSeedVersion(f));
            if (!need) return;
            String y = BuiltinVoiceDictSource.yaml();
            if (TextUtils.isEmpty(y)) return;
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            fos.write(("# seed_version: " + SEED_VERSION + "\n"
                    + "# 内置音色词典（含 vcge 声学分析，可手工修改，改动立即生效；删除本文件会按内置表重建）。\n"
                    + y).getBytes(StandardCharsets.UTF_8));
            fos.close();
            // fix60：种子升级时自动清理旧缓存（保留人工校对），并立即失效声音池快照
            BuiltinVoiceDictSource.invalidate();
            // fix69：这里正持着 CustomVoiceDictStore 锁，不能再同步去拿 VoiceMetaStore 锁，
            // 否则与 syncCustomDict 的「VM 锁 → CDV.ensureLoaded」形成 AB-BA 死锁；改后台触发。
            final String purgedVer = SEED_VERSION;
            final android.content.Context appCtx = ctx.getApplicationContext();
            try {
                SynthesisLimiter.submitBackground(() ->
                        VoiceMetaStore.purgeNonManualForSeedUpgrade(appCtx, purgedVer));
            } catch (Throwable ignored) {
            }
            BackgroundRoleAnalyzer.invalidatePoolSnapshot();
        } catch (Throwable ignored) {
        }
    }

    private static String readSeedVersion(java.io.File f) {
        try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            int n = 0;
            while ((line = br.readLine()) != null && n++ < 3) {
                line = line.trim();
                int i = line.indexOf("seed_version:");
                if (i >= 0) return line.substring(i + "seed_version:".length()).trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 读整个文件（UTF-8）。 */
    private static String readText(java.io.File f) {
        if (f == null || !f.isFile() || f.length() <= 0) return "";
        try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) >= 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    /** 文件指纹，用于「改了才重解析」。 */
    private static String stamp(java.io.File f) {
        if (f == null || !f.isFile()) return "-";
        return f.length() + "@" + f.lastModified();
    }

    private static volatile String seedStamp = "-";
    private static volatile String userStamp = "-";


    public static final class Entry
            extends org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.ParsedFields {

        Entry(String id, String engine, String platform, String code, String name,
              String gender, String ageGroup, String tags, String baseGroup,
              float confidence, boolean reviewed, String hint) {
            this(id, engine, platform, code, name, gender, ageGroup, tags, baseGroup, "", confidence, reviewed, hint);
        }

        Entry(String id, String engine, String platform, String code, String name,
              String gender, String ageGroup, String tags, String baseGroup, String groups,
              float confidence, boolean reviewed, String hint) {
            this(id, engine, platform, code, name, gender, ageGroup, tags, baseGroup, groups,
                    confidence, reviewed, hint, -1f, "", -1f, -1f, -1f, -1f, -1f,
                    -1f, -1f, -1f, -1f, 0, "", "");
        }

        Entry(String id, String engine, String platform, String code, String name,
              String gender, String ageGroup, String tags, String baseGroup, String groups,
              float confidence, boolean reviewed, String hint,
              float quality, String scenes, float rateCps, float f0Med, float f0P10, float f0P90,
              float f0RangeSt, float hnr, float jitter, float shimmer, float f0Sd,
              int sampleRate, String locale, String dataSource) {
            this(id, engine, platform, code, name, gender, ageGroup, tags, baseGroup, groups,
                    confidence, reviewed, hint, quality, scenes, rateCps, f0Med, f0P10, f0P90,
                    f0RangeSt, hnr, jitter, shimmer, f0Sd, sampleRate, locale, dataSource, -1f);
        }

        Entry(String id, String engine, String platform, String code, String name,
              String gender, String ageGroup, String tags, String baseGroup, String groups,
              float confidence, boolean reviewed, String hint,
              float quality, String scenes, float rateCps, float f0Med, float f0P10, float f0P90,
              float f0RangeSt, float hnr, float jitter, float shimmer, float f0Sd,
              int sampleRate, String locale, String dataSource, float expressiveness) {
            super(safe(id), safe(engine), safe(platform), safe(code), safe(name), safe(gender),
                    safe(ageGroup), safe(tags), safe(baseGroup), safe(groups), confidence, reviewed,
                    safe(hint), quality, normalizeScenes(scenes), rateCps, f0Med, f0P10, f0P90,
                    f0RangeSt, hnr, jitter, shimmer, f0Sd, sampleRate, safe(locale),
                    safe(dataSource), expressiveness);
        }

        /** fix121：词典 groups 若和明确 gender/age 冲突（如男性中年硬标男性老年），不能覆盖元数据去抢角色；儿童组兼容男童/女童。 */
        private boolean groupAllowedByMeta(String group) {
            return CustomVoiceDictStore.groupAllowedByMeta(group, gender, ageGroup);
        }

        public boolean hasGroup(String target) {
            return org.nobody.multitts.cloud.core.VoiceDictMatchPolicy
                    .matchesGroup(groups, target, gender, ageGroup);
        }

        /** fix56：推荐场景匹配（精确 token，不区分大小写）。 */
        public boolean hasScene(String target) {
            return org.nobody.multitts.cloud.core.VoiceDictMatchPolicy
                    .matchesScene(scenes, target);
        }

        /** fix56：是否带 vcge 声学数据。 */
        public boolean hasAcoustic() {
            return org.nobody.multitts.cloud.core.VoiceDictMatchPolicy
                    .hasAcoustic(quality, hnr, rateCps, scenes);
        }
    }

    /** fix123：把分组标签的性别/年龄约束抽成纯函数，供词典匹配和自动分组共用。空字段表示不约束。 */
    public static boolean groupAllowedByMeta(String group, String gender, String ageGroup) {
        return org.nobody.multitts.cloud.core.VoiceGroupPolicy.groupAllowedByMeta(group, gender, ageGroup);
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
    private static volatile Map<String, Entry> byNameCn = new HashMap<>();
    /** fix45：只按「唯一 code」索引 —— 引擎显示名叫 MS 还是 微软语音都不影响，对得上 code 就算同一条。 */
    private static volatile Map<String, Entry> byCode = new HashMap<>();
    /** fix69：跨引擎重名 code（如 xiaoxi=水哥/小希、yue=普通话/粤语）——裸 code 匹配会串引擎，必须跳过。 */
    private static volatile Set<String> ambiguousCodes = new HashSet<>();
    private static final Map<String, Entry> autoEntries = new LinkedHashMap<>();
    private static final String AUTO_FILE = "custom_voice_dict_auto.yaml";
    private static volatile int totalCount = 0;

    private CustomVoiceDictStore() {}

    /** fix44：当前生效的词典是否来自包内内置表（用户没导入过）。 */
    private static volatile boolean builtinLayer = false;
    /** fix48：内置层条数 / 用户层条数（内置常驻，用户层只存差异）。 */
    private static volatile int baseCount = 0;
    private static volatile int userCount = 0;
    private static volatile boolean mirrorFileSkipped = false;
    /** fix48：内置层索引缓存（只解析一次），用于"用户层只存差异"的比对。 */
    private static volatile Map<String, Entry> baseIndex = null;


    /** fix48：内置层（dex 内嵌，常驻）条数。 */
    public static int baseEntryCount() {
        return baseCount;
    }

    /** fix48：用户层（external 文件里的差异条目）条数。 */
    public static int userEntryCount() {
        return userCount;
    }


    /**
     * fix50：把 assets 读流入口交给 BuiltinVoiceDictSource（dex 里已不再内嵌 base64）。
     * 重复调用安全；换 Context 时重新注入并清缓存。
     */
    private static void installAssetOpener(Context ctx) {
        final Context app = ctx.getApplicationContext() == null ? ctx : ctx.getApplicationContext();
        BuiltinVoiceDictSource.setOpener(new BuiltinVoiceDictSource.Opener() {
            @Override
            public java.io.InputStream open(String name) throws Exception {
                return app.getAssets().open(name);
            }
        });
    }

    public static synchronized void ensureLoaded(Context ctx) {
        if (ctx == null) return;
        CTX_HOLDER = ctx.getApplicationContext();
        installAssetOpener(ctx);
        if (loaded) return;
        loadFromDisk(ctx);
        loaded = true;   // 只有解析成功才算加载完成，坏文件下次还能重试
    }

    /**
     * fix50：真实加载。
     * <ul>
     *   <li>种子层：{@code files/voice/custom_voice_dict_seed.yaml}（首次从 assets 落地；文件被改就以文件为准，
     *       被删就按内置表重建）；</li>
     *   <li>用户层：{@code files/voice/custom_voice_dict.yaml}（导入 / 手改 / 自动补全），同键覆盖种子层；</li>
     *   <li>两份都读不到才退回 assets 内置表，保证永远有一份可用数据。</li>
     * </ul>
     */
    private static synchronized void loadFromDisk(Context ctx) {
        ensureSeedFile(ctx);
        java.io.File sf = seedFile(ctx);
        java.io.File uf = null;
        for (java.io.File c : readCandidates(ctx)) {
            if (c != null && c.isFile() && c.length() > 0) {
                uf = c;
                break;
            }
        }
        seedStamp = stamp(sf);
        userStamp = stamp(uf);

        List<Entry> base = new ArrayList<>();
        String seedText = readText(sf);
        if (!TextUtils.isEmpty(seedText)) {
            try {
                base = parseYaml(seedText);
            } catch (Throwable ignored) {
            }
        }
        if (base.isEmpty()) {
            // 种子文件缺失/损坏：用 dex 里的内置表兜底（并尝试把文件重建出来，下次就读文件）
            try {
                String y = BuiltinVoiceDictSource.yaml();
                if (!TextUtils.isEmpty(y)) base = parseYaml(y);
            } catch (Throwable ignored) {
            }
            if (!base.isEmpty()) {
                try {
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(sf);
                    fos.write(("# seed_version: " + SEED_VERSION + "\n"
                            + "# 内置音色词典（含 vcge 声学分析，可手工修改，改动立即生效）。\n"
                            + BuiltinVoiceDictSource.yaml()).getBytes(StandardCharsets.UTF_8));
                    fos.close();
                    seedStamp = stamp(sf);
                } catch (Throwable ignored) {
                }
            }
        }
        applyParsed(base);
        builtinLayer = !base.isEmpty();
        baseCount = base.size();
        baseIndex = null;
        totalCount = base.size();

        try {
            // fix50：把真实路径写进诊断，用户在「导出诊断」里就能看到词典到底落在哪
            TtsDiagnostics.record("词典", "加载", "", "", 0L, true,
                    "种子=" + (sf == null ? "无" : sf.getAbsolutePath())
                            + " (" + base.size() + " 条)"
                            + " · 用户=" + (uf == null ? "无" : uf.getAbsolutePath()));
        } catch (Throwable ignored) {
        }
        if (uf != null) {
            List<Entry> user = new ArrayList<>();
            try {
                user = parseYaml(readText(uf));
            } catch (Throwable ignored) {
            }
            if (isBuiltinMirror(user, base)) {
                // 旧版把整份内置表 dump 到这里，和种子层完全重复：不重复解析、不多占一份
                mirrorFileSkipped = true;
                userCount = 0;
            } else if (!user.isEmpty()) {
                Map<String, Entry> baseByKey = new HashMap<>();
                for (Entry be : base) baseByKey.put(keyOf(be), be);
                for (Entry e : user) {
                    // fix56：旧版用户层/差异层不带声学字段，加载时从 seed 层补全，避免升级后把 vcge 字段覆盖没
                    Entry b = baseByKey.get(keyOf(e));
                    if (b != null) e = mergeMissingAcoustic(e, b);
                    indexEntry(e);
                }
                userCount = user.size();
                totalCount = base.size() + user.size();
            }
        }
    }

    /**
     * fix50：实时读取。打开校对页 / 点打标 / 导入前调一次，
     * 只有 mtime 或 size 变了才重新解析；解析失败保留上一份内存数据，不把词典变空。
     */
    public static synchronized void refreshIfChanged(Context ctx) {
        if (ctx == null) return;
        CTX_HOLDER = ctx.getApplicationContext();
        if (!BuiltinVoiceDictSource.hasOpener()) installAssetOpener(ctx);
        java.io.File sf = seedFile(ctx);
        java.io.File uf = null;
        for (java.io.File c : readCandidates(ctx)) {
            if (c != null && c.isFile() && c.length() > 0) {
                uf = c;
                break;
            }
        }
        boolean same = stamp(sf).equals(seedStamp) && stamp(uf).equals(userStamp);
        if (same && loaded) return;
        if (!same) {
            try {
                resetIndexes();
                loadFromDisk(ctx);
                loaded = true;
            } catch (Throwable ignored) {
                loaded = true;   // 保留上一份内存数据，别让词典变空
            }
        } else {
            ensureLoaded(ctx);
        }
    }

    private static void resetIndexes() {
        byId = new HashMap<>();
        byEngineCode = new HashMap<>();
        byPlatformCode = new HashMap<>();
        byCode = new HashMap<>();
        byNameCn = new HashMap<>();
        ambiguousCodes = new HashSet<>();
        totalCount = 0;
        userCount = 0;
        baseCount = 0;
        mirrorFileSkipped = false;
    }

    private static synchronized Map<String, Entry> baseIndex() {
        Map<String, Entry> m = baseIndex;
        if (m != null) return m;
        m = new HashMap<>();
        try {
            String y = readText(seedFile(CTX_HOLDER));
            if (TextUtils.isEmpty(y)) y = BuiltinVoiceDictSource.yaml();
            if (!TextUtils.isEmpty(y)) {
                for (Entry e : parseYaml(y)) m.put(keyOf(e), e);
            }
        } catch (Throwable ignored) {
        }
        baseIndex = m;
        return m;
    }

    /** 最近一次加载用的 Context（baseIndex 只需读种子文件）。 */
    private static volatile Context CTX_HOLDER = null;

    /** fix48：跟内置层完全一致的条目没必要再存一份到 external（省空间也不重复解析）。 */
    private static int dropBuiltinDuplicates(Map<String, Entry> merged) {
        Map<String, Entry> base = baseIndex();
        if (base.isEmpty()) return 0;
        int dropped = 0;
        java.util.Iterator<Map.Entry<String, Entry>> it = merged.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Entry> en = it.next();
            Entry b = base.get(en.getKey());
            Entry u = en.getValue();
            if (b == null || u == null) continue;
            if (org.nobody.multitts.cloud.core.VoiceDictEntryComparePolicy
                    .sameSeedDuplicate(b, u)) {
                it.remove();
                dropped++;
            }
        }
        return dropped;
    }

    /** 这份文件是不是内置表的整份镜像（键值几乎完全一致）。 */
    static boolean isBuiltinMirror(List<Entry> user, List<Entry> base) {
        return org.nobody.multitts.cloud.core.VoiceDictEntryComparePolicy
                .isBuiltinMirror(toParsedList(user), toParsedList(base));
    }

    private static List<org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.ParsedFields>
            toParsedList(List<Entry> entries) {
        List<org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.ParsedFields> out = new ArrayList<>();
        if (entries != null) {
            for (Entry e : entries) {
                if (e != null) out.add(e);
            }
        }
        return out;
    }

    /** 单条写入索引（用户层覆盖内置层用）。 */
    private static void indexEntry(Entry e) {
        if (e == null) return;
        if (!e.id.isEmpty()) byId.put(e.id.toLowerCase(Locale.ROOT), e);
        if (!e.engine.isEmpty() && !e.code.isEmpty()) {
            byEngineCode.put((e.engine + "_" + e.code).toLowerCase(Locale.ROOT), e);
        }
        if (!e.platform.isEmpty() && !e.code.isEmpty()) {
            byPlatformCode.put((e.platform + ":" + e.code).toLowerCase(Locale.ROOT), e);
        }
        if (!e.code.isEmpty()) {
            String c = e.code.toLowerCase(Locale.ROOT);
            Entry prev = byCode.get(c);
            if (prev != null && !TextUtils.equals(prev.engine, e.engine)) {
                Set<String> s = new HashSet<>(ambiguousCodes);
                s.add(c);
                ambiguousCodes = s;
            }
            byCode.put(c, e);
        }
        String cn = normalizeName(e.name);
        if (cn.length() >= 2 && !byNameCn.containsKey(cn)) byNameCn.put(cn, e);
    }

    public static synchronized int getEntryCount(Context ctx) {
        ensureLoaded(ctx);
        return totalCount;
    }

    /**
     * fix45：把「引擎 + 唯一 id」核对出来的一条写进词典（内存立即生效，同时落盘 auto 文件）。
     * 用途：用户词典按引擎覆盖不全（比如一条 xfpeiyin 都没有），
     * 打标时就用引擎真实的 speaker 元数据补齐，保证"引擎对得上、id 对得上"就有词条可查。
     */
    public static synchronized void addAutoEntry(String id, String engine, String code, String name,
                                                String gender, String ageGroup, String groups, String tags) {
        if (TextUtils.isEmpty(id) && TextUtils.isEmpty(code)) return;
        Entry e = new Entry(id, engine, "", code, name, gender, ageGroup, tags, "", groups, 0.5f, false, "");
        String key = id == null ? "" : id.toLowerCase(Locale.ROOT);
        if (!key.isEmpty()) {
            Map<String, Entry> m = new HashMap<>(byId);
            m.put(key, e);
            byId = m;
        }
        if (!e.engine.isEmpty() && !e.code.isEmpty()) {
            Map<String, Entry> m = new HashMap<>(byEngineCode);
            m.put((e.engine + "_" + e.code).toLowerCase(Locale.ROOT), e);
            byEngineCode = m;
        }
        if (!e.code.isEmpty()) {
            Map<String, Entry> m = new HashMap<>(byCode);
            m.put(e.code.toLowerCase(Locale.ROOT), e);
            byCode = m;
        }
        String cn = normalizeName(e.name);
        if (cn.length() >= 2) {
            Map<String, Entry> m = new HashMap<>(byNameCn);
            if (!m.containsKey(cn)) m.put(cn, e);
            byNameCn = m;
        }
        autoEntries.put(key.isEmpty() ? ("code:" + e.code) : key, e);
        totalCount = Math.max(totalCount, byId.size());
    }


    /**
     * fix50：自动补全的条目直接并进用户层 {@code files/voice/custom_voice_dict.yaml}（只补缺、不覆盖），
     * 不再单独占一个 auto 文件 —— 词典就一个用户文件 + 一个种子文件，目录里一眼看得懂。
     */
    public static synchronized void flushAuto(Context ctx) {
        if (ctx == null || autoEntries.isEmpty()) return;
        try {
            Map<String, Entry> seed = baseIndex();
            Map<String, Entry> merged = readUserMap(ctx);
            int added = 0;
            for (Entry e : autoEntries.values()) {
                String k = keyOf(e);
                if (merged.containsKey(k) || seed.containsKey(k)) continue;  // 人工/种子优先
                merged.put(k, e);
                added++;
            }
            if (added > 0) {
                java.io.File f = dictFile(ctx);
                if (f == null) return;
                java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
                fos.write(serialize(new ArrayList<>(merged.values())).getBytes(StandardCharsets.UTF_8));
                fos.close();
                userCount = merged.size();
                userStamp = stamp(f);
            }
            autoEntries.clear();
            // 老版本留下的 auto 文件只是我们自己的中间产物，合并完就删掉，避免目录里两份数据打架
            try {
                java.io.File legacy = new java.io.File(dictDir(ctx), AUTO_FILE);
                if (legacy.isFile()) legacy.delete();
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    public static synchronized Entry lookupCached(String voiceId, String displayName) {
        if (totalCount == 0) return null;
        if (!TextUtils.isEmpty(voiceId)) {
            String key = voiceId.trim().toLowerCase(Locale.ROOT);
            Entry e = byId.get(key);
            if (e != null) return e;
            e = byEngineCode.get(key);
            if (e != null) return e;
            // fix44：宿主池子里的 id 常带序号（xfpeiyin_guanshan_1 / microsoft_Xiaoxiao_2），
            // 词典里是 xfpeiyin_guanshan —— 原来逐字比对必然落空。这里逐级去尾缀再匹配。
            String stem = stripIndexSuffix(key);
            if (!stem.equals(key)) {
                e = byId.get(stem);
                if (e != null) return e;
                e = byEngineCode.get(stem);
                if (e != null) return e;
            }
            int us = stem.indexOf('_');
            if (us > 0) {
                String eng = stem.substring(0, us);
                String code = stripIndexSuffix(stem.substring(us + 1));
                e = byId.get(eng + "_" + code);
                if (e != null) return e;
                e = byEngineCode.get(eng + "_" + code);
                if (e != null) return e;
                // fix45：引擎前缀叫什么都无所谓，只认唯一的 code（MS / 微软语音 / microsoft 都能对上）
                // fix69：跨引擎重名 code（xiaoxi=水哥/小希、yue=普通话/粤语）跳过裸 code 回退，防串引擎
                String codeLower = code.toLowerCase(Locale.ROOT);
                if (!ambiguousCodes.contains(codeLower)) {
                    e = byCode.get(codeLower);
                    if (e != null) return e;
                    // fix49：词典里 code 常带前缀（词典 `lingguanshan` ↔ 池子 `guanshan`），
                    // 尾部互相包含且唯一命中就认 —— 这正是「聆关山 / 关山」被当成不存在的原因。
                    e = codeFuzzyMatch(code);
                    if (e != null) return e;
                }
            }
        }
        if (!TextUtils.isEmpty(displayName)) {
            String dKey = displayName.trim().toLowerCase(Locale.ROOT);
            Entry e = byId.get(dKey);
            if (e != null) return e;
            e = byPlatformCode.get(dKey);
            if (e != null) return e;
            // fix44：显示名里带中文音色名（「[原生字段] 中年男关山」→ 关山），
            // 词典 name 带「(推)」这类备注，两边归一后再比一次。
            for (String cn : chineseRuns(displayName)) {
                Entry hit = byNameCn.get(cn);
                if (hit != null) return hit;
                // 「中年男关山」这种把性别年龄拼在前面的显示名，音色名在末尾：
                // 再用尾部 2~4 个汉字试一遍（关山 / 男关山 / 中年男关山）。
                int max = Math.min(4, cn.length() - 1);
                for (int len = 2; len <= max; len++) {
                    hit = byNameCn.get(cn.substring(cn.length() - len));
                    if (hit != null) return hit;
                }
            }
        }
        return null;
    }

    /**
     * fix49：code 尾部/包含匹配 —— 词典 `lingguanshan` 与池子 `guanshan` 视为同一条。
     * 只在唯一命中时返回，避免 `alice` 这种短代号把整批女性音色全配错。
     */
    static synchronized Entry codeFuzzyMatch(String code) {
        String key = org.nobody.multitts.cloud.core.VoiceDictTextPolicy.fuzzyUniqueKey(byCode.keySet(), code);
        return key == null ? null : byCode.get(key);
    }

    /** 去掉 `_1` / `_2` 这类尾部序号（只在最后一段是纯数字时剥）。 */
    static String stripIndexSuffix(String s) {
        return org.nobody.multitts.cloud.core.VoiceDictTextPolicy.stripIndexSuffix(s);
    }

    /** 抽出 2~6 个连续汉字，用于按音色中文名兜底匹配。 */
    static List<String> chineseRuns(String s) {
        return org.nobody.multitts.cloud.core.VoiceDictTextPolicy.chineseRuns(s);
    }

    /** 取字符串尾部 N 个字符（音色名通常在显示名末尾）。 */
    static String tailName(String s, int n) {
        return org.nobody.multitts.cloud.core.VoiceDictTextPolicy.tailName(s, n);
    }

    /** 词典 name 归一：去括号备注与空白。 */
    static String normalizeName(String name) {
        return org.nobody.multitts.cloud.core.VoiceDictTextPolicy.normalizeName(name);
    }

    public static Entry lookup(Context ctx, String voiceId, String displayName) {
        ensureLoaded(ctx);
        return lookupCached(voiceId, displayName);
    }

    public static String getBaseGroupCached(String voiceId) {
        Entry e = lookupCached(voiceId, null);
        return e != null ? e.baseGroup : "";
    }

    /**
     * fix50：导入预分析（不落盘）。UI 拿到 added / identical / conflicts 三个数后，
     * 只弹「跳过重复项 / 覆盖安装」两个按钮，绝不把几百条冲突列出来（会卡死/崩）。
     */
    public static final class ImportPlan {
        public final List<Entry> incoming;
        public final int added;        // 全新条目
        public final int identical;    // 键和值都一样的（静默去重）
        public final int conflicts;    // 键一样、值不同的（弹窗让用户选）
        public final int invalid;      // 解析不出来的
        public final String sourceName;

        ImportPlan(List<Entry> incoming, int added, int identical, int conflicts, int invalid, String sourceName) {
            this.incoming = incoming;
            this.added = added;
            this.identical = identical;
            this.conflicts = conflicts;
            this.invalid = invalid;
            this.sourceName = sourceName;
        }

        public boolean nothingToDo() {
            return added == 0 && conflicts == 0;
        }
    }

    /** 预分析：只算数，不动文件。 */
    public static synchronized ImportPlan planImport(Context ctx, String rawYaml) {
        return planImport(ctx, rawYaml, null);
    }

    public static synchronized ImportPlan planImport(Context ctx, String rawYaml, String sourceName) {
        if (ctx == null) return new ImportPlan(new ArrayList<>(), 0, 0, 0, 0, sourceName);
        ensureLoaded(ctx);
        List<Entry> incoming = new ArrayList<>();
        int invalid = 0;
        if (TextUtils.isEmpty(rawYaml) || rawYaml.trim().isEmpty()) {
            return new ImportPlan(incoming, 0, 0, 0, 0, sourceName);
        }
        for (Map<String, String> m : parseYamlBlocks(rawYaml)) {
            Entry e = buildEntry(m);
            if (e != null) incoming.add(e);
            else invalid++;
        }
        Map<String, Entry> seed = baseIndex();
        Map<String, Entry> user = readUserMap(ctx);
        int added = 0, identical = 0, conflicts = 0;
        for (Entry e : incoming) {
            String k = keyOf(e);
            Entry old = user.get(k);
            if (old == null) old = seed.get(k);
            if (old == null) {
                added++;
            } else if (sameMeta(old, e)) {
                identical++;
            } else {
                conflicts++;
            }
        }
        return new ImportPlan(incoming, added, identical, conflicts, invalid, sourceName);
    }

    /** 键相同且值也相同（只比会落盘的字段，避免 reviewed/hint 之类抖动被当成冲突）。 */
    private static boolean sameMeta(Entry a, Entry b) {
        if (a == null || b == null) return false;
        return org.nobody.multitts.cloud.core.VoiceDictEntryComparePolicy
                .sameMeta(a, b);
    }

    /** fix56：声学字段是否一致（导入去重/镜像检测用，避免把新增声学数据当重复丢掉）。 */
    static Entry mergeMissingAcoustic(Entry user, Entry base) {
        if (user == null) return base;
        if (base == null) return user;
        return fromParsedFields(org.nobody.multitts.cloud.core.VoiceDictEntryComparePolicy
                .mergeMissingAcoustic(user, base));
    }

    /** fix56：声学字段是否一致（导入去重/镜像检测用，避免把新增声学数据当重复丢掉）。 */
    private static boolean sameAcoustic(Entry a, Entry b) {
        return org.nobody.multitts.cloud.core.VoiceDictEntryComparePolicy
                .sameAcoustic(a, b);
    }

    private static boolean sameFloat(float a, float b) {
        return org.nobody.multitts.cloud.core.VoiceDictYamlScalarPolicy.sameFloat(a, b);
    }


    /** 读当前用户层（files/voice/custom_voice_dict.yaml），键 = keyOf。 */
    private static Map<String, Entry> readUserMap(Context ctx) {
        Map<String, Entry> m = new LinkedHashMap<>();
        java.io.File f = dictFile(ctx);
        if (f == null || !f.isFile()) return m;
        try {
            for (Entry old : parseYaml(readText(f))) m.put(keyOf(old), old);
        } catch (Throwable ignored) {
        }
        return m;
    }

    /**
     * 落盘导入结果。
     *
     * @param overwrite true = 「覆盖安装」：同键用新值；false = 「跳过重复项」：同键保留现值。
     */
    public static synchronized ImportResult applyImport(Context ctx, ImportPlan plan, boolean overwrite) {
        if (ctx == null || plan == null) return new ImportResult(0, 0, "无导入内容");
        if (plan.incoming.isEmpty()) {
            return new ImportResult(0, plan.invalid, "未解析到有效条目（请检查是否包含 id 或 engine+code）");
        }
        try {
            Map<String, Entry> seed = baseIndex();
            Map<String, Entry> merged = readUserMap(ctx);
            int added = 0, updated = 0, skippedDup = 0;
            for (Entry e : plan.incoming) {
                String k = keyOf(e);
                Entry oldUser = merged.get(k);
                Entry oldSeed = oldUser == null ? seed.get(k) : null;
                Entry old = oldUser != null ? oldUser : oldSeed;
                if (old == null) {
                    merged.put(k, e);
                    added++;
                } else if (sameMeta(old, e)) {
                    skippedDup++;                       // 完全一致：静默去重
                } else if (overwrite) {
                    merged.put(k, e);                   // 覆盖：写用户层，种子文件不动
                    updated++;
                } else {
                    skippedDup++;                       // 跳过重复项：保留现值
                }
            }
            int dropped = dropBuiltinDuplicates(merged);
            userCount = merged.size();
            try {
                java.io.File f = dictFile(ctx);
                if (f == null) return new ImportResult(0, plan.invalid, "词典目录不可用");
                java.io.File tmp = new java.io.File(f.getAbsolutePath() + ".tmp");
                java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp);
                fos.write(serialize(new ArrayList<>(merged.values())).getBytes(StandardCharsets.UTF_8));
                fos.flush();
                fos.close();
                if (!tmp.renameTo(f)) {
                    // 某些外置存储 rename 会失败，退回直接覆盖写
                    java.io.FileOutputStream fos2 = new java.io.FileOutputStream(f);
                    fos2.write(serialize(new ArrayList<>(merged.values())).getBytes(StandardCharsets.UTF_8));
                    fos2.close();
                    tmp.delete();
                }
            } catch (Throwable t) {
                return new ImportResult(0, plan.invalid, "保存失败：" + t.getMessage());
            }
            loaded = true;
            userStamp = stamp(dictFile(ctx));
            resetIndexes();
            loadFromDisk(ctx);
            BackgroundRoleAnalyzer.invalidatePoolSnapshot();
            String head = TextUtils.isEmpty(plan.sourceName) ? "" : "[" + plan.sourceName + "] ";
            return new ImportResult(merged.size(), skippedDup,
                    head + (overwrite ? "已覆盖安装" : "已跳过重复项")
                            + "：新增 " + added + " / 覆盖 " + updated + " / 跳过 " + skippedDup
                            + (dropped > 0 ? "（其中 " + dropped + " 条与内置一致，未重复存盘）" : "")
                            + "，当前用户层 " + merged.size() + " 条");
        } catch (Throwable t) {
            return new ImportResult(0, plan.invalid, "导入失败：" + t.getMessage());
        }
    }



    /** 单测用：把 YAML 文本解析成条目列表（生产路径请用 lookup/ensureLoaded）。 */
    static List<Entry> parseYamlForTest(String raw) {
        return parseYaml(raw);
    }

    private static String keyOf(Entry e) {
        if (e == null) return "";
        return org.nobody.multitts.cloud.core.VoiceDictEntryComparePolicy.keyOf(e);
    }

    /** 把内存里的条目写成规范 YAML（导入后落盘用，字段顺序固定、可直接再导入）。 */
    static String serialize(List<Entry> entries) {
        List<org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.ParsedFields> list = new ArrayList<>();
        if (entries != null) {
            for (Entry e : entries) {
                if (e == null) continue;
                list.add(e);
            }
        }
        return org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.Serializer.serialize(list);
    }

    private static String quote(String v) {
        return org.nobody.multitts.cloud.core.VoiceDictYamlScalarPolicy.quote(v);
    }

    public static synchronized void clear(Context ctx) {
        byId = new HashMap<>();
        byEngineCode = new HashMap<>();
        byPlatformCode = new HashMap<>();
        byCode = new HashMap<>();
        byNameCn = new HashMap<>();
        autoEntries.clear();
        totalCount = 0;
        userCount = 0;
        loaded = false;   // 清空用户层后重新加载，内置 seed v14 仍然可用
        if (ctx != null) {
            try {
                File f = dictFile(ctx);
                if (f != null && f.exists()) f.delete();
            } catch (Throwable ignored) {}
        }
        BackgroundRoleAnalyzer.invalidatePoolSnapshot();
        ensureLoaded(ctx);   // 清空后立刻回到内置层，别让词典变空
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
            if (!e.hint.isEmpty()) sb.append("  hint: ").append(quote(e.hint)).append('\n');
            if (e.confidence >= 0f) sb.append("  confidence: ").append(e.confidence).append('\n');
            sb.append("  reviewed: ").append(e.reviewed).append('\n');
            org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.Serializer
                    .appendAcousticYaml(sb, e, "  ");
        }
        return sb.toString();
    }

    /** fix56：声学字段的 YAML 输出（serialize 与 exportMergedYaml 共用）。 */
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
        Map<String, Entry> newByCn = new LinkedHashMap<>();
        Map<String, Entry> newByCode = new LinkedHashMap<>();
        Set<String> newAmbiguous = new HashSet<>();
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
            if (!e.code.isEmpty()) {
                String c = e.code.toLowerCase(Locale.ROOT);
                Entry prev = newByCode.get(c);
                if (prev != null && !TextUtils.equals(prev.engine, e.engine)) {
                    newAmbiguous.add(c);
                }
                if (!newByCode.containsKey(c)) {
                    newByCode.put(c, e);
                }
            }
            String cn = normalizeName(e.name);
            if (cn.length() >= 2 && !newByCn.containsKey(cn)) {
                newByCn.put(cn, e);
            }
        }
        byId = new HashMap<>(newById);
        byEngineCode = new HashMap<>(newByEng);
        byPlatformCode = new HashMap<>(newByPlat);
        byNameCn = new HashMap<>(newByCn);
        byCode = new HashMap<>(newByCode);
        ambiguousCodes = new HashSet<>(newAmbiguous);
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

    static List<Map<String, String>> parseYamlBlocks(String raw) {
        return org.nobody.multitts.cloud.core.VoiceDictYamlScalarPolicy.parseYamlBlocks(raw);
    }

    static Entry buildEntry(Map<String, String> m) {
        org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.ParsedFields f =
                org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.parse(m);
        if (f == null) return null;
        return fromParsedFields(f);
    }

    private static Entry fromParsedFields(
            org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.ParsedFields f) {
        if (f instanceof Entry) return (Entry) f;
        return new Entry(f.id, f.engine, f.platform, f.code, f.name, f.gender, f.ageGroup, f.tags,
                f.baseGroup, f.groups, f.confidence, f.reviewed, f.hint, f.quality, f.scenes,
                f.rateCps, f.f0Med, f.f0P10, f.f0P90, f.f0RangeSt, f.hnr, f.jitter, f.shimmer,
                f.f0Sd, f.sampleRate, f.locale, f.dataSource, f.expressiveness);
    }

    /** fix56：推荐场景归一（去括号、拆分中英文分隔符、去重，内部统一逗号分隔）。 */
    static String normalizeScenes(String raw) {
        return org.nobody.multitts.cloud.core.VoiceDictYamlScalarPolicy.normalizeScenes(raw);
    }

    /** fix56：宽松数字解析，兼容 "10.2 st" / "256.7 Hz" / "16.8dB" 这类带单位文本。 */


    private static String normalizeGender(String g) {
        return org.nobody.multitts.cloud.core.VoiceDictYamlScalarPolicy.normalizeGender(g);
    }

    private static String normalizeAge(String a) {
        return org.nobody.multitts.cloud.core.VoiceDictYamlScalarPolicy.normalizeAge(a);
    }

    private static float parseConfidence(String s) {
        return org.nobody.multitts.cloud.core.VoiceDictYamlScalarPolicy.parseConfidence(s);
    }

    private static boolean parseBool(String s) {
        return org.nobody.multitts.cloud.core.VoiceDictYamlScalarPolicy.parseBool(s);
    }

    private static String stripComment(String line) {
        return org.nobody.multitts.cloud.core.VoiceDictYamlScalarPolicy.stripComment(line);
    }

    private static String unquote(String s) {
        return org.nobody.multitts.cloud.core.VoiceDictYamlScalarPolicy.unquote(s);
    }

    private static String firstNonEmpty(Map<String, String> m, String... keys) {
        return org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.firstNonEmpty(m, keys);
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    /** fix50：从 Uri 读出的 YAML 文本（后台线程调用，不弹窗、不落盘）。 */
    public static final class Picked {
        public final String name;
        public final String yaml;
        public final String error;

        Picked(String name, String yaml, String error) {
            this.name = name;
            this.yaml = yaml;
            this.error = error;
        }
    }

    public static Picked readFromUri(Context ctx, android.net.Uri uri) {
        if (ctx == null || uri == null) return new Picked(null, null, "未选择文件");
        String fileName = queryDisplayName(ctx, uri);
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        try {
            byte[] raw;
            try (java.io.InputStream is = ctx.getContentResolver().openInputStream(uri)) {
                if (is == null) return new Picked(fileName, null, "无法打开所选文件");
                raw = readAllBytes(is, 8 * 1024 * 1024);
            }
            if (raw.length == 0) return new Picked(fileName, null, "所选文件为空");
            boolean isZip = lower.endsWith(".zip")
                    || (raw.length >= 4 && raw[0] == 0x50 && raw[1] == 0x4B);
            if (isZip) {
                String[] found = extractBestYamlFromZip(raw);
                if (found == null) return new Picked(fileName, null, "ZIP 包内未找到 .yaml / .yml 词典文件");
                return new Picked(found[0], found[1], null);
            }
            return new Picked(fileName, new String(raw, StandardCharsets.UTF_8), null);
        } catch (Throwable t) {
            return new Picked(fileName, null, "读取文件失败：" + t.getMessage());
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

    /** fix121：hint 只作听辨建议，不参与任何自动分配；显示前把与 gender 矛盾的句式换掉，避免“女声条目提示青年男声”误导用户。 */
    public static boolean hintConflictsGender(String gender, String hint) {
        if (hint == null || hint.trim().isEmpty()) return false;
        boolean maleHint = hint.contains("男声") || hint.contains("青年男") || hint.contains("成年男")
                || hint.contains("老年男") || hint.contains("男童") || hint.contains("男中音") || hint.contains("男低音");
        boolean femaleHint = hint.contains("女声") || hint.contains("少女") || hint.contains("女童")
                || hint.contains("女中音") || hint.contains("女高音") || hint.contains("御姐");
        String g = gender == null ? "" : gender.trim().toLowerCase(Locale.ROOT);
        if ("female".equals(g)) return maleHint;
        if ("male".equals(g)) return femaleHint;
        return false;
    }

    public static String displayHint(String gender, String ageGroup, String hint) {
        if (hint == null) return "";
        String s = hint.trim();
        if (s.isEmpty()) return "";
        String g = gender == null ? "" : gender.trim().toLowerCase(Locale.ROOT);
        boolean conflict = hintConflictsGender(g, s);
        if ("female".equals(g)) {
            s = s.replaceAll("确认(?:青年|成年|老年|少年)?男声(?:厚度)?", "声线偏低，建议试听确认")
                    .replaceAll("青年男声|成年男声|老年男声|少年男声", "偏低音区")
                    .replace("男声", "偏低音区");
        } else if ("male".equals(g)) {
            s = s.replace("确认偏少女还是成年女声", "确认是少年还是成年男声")
                    .replace("确认是童声还是高音女声", "确认是童声还是少年男声")
                    .replace("偏少女还是成年女声", "少年还是成年男声")
                    .replace("高音女声", "少年男声")
                    .replace("女声", "偏高音区");
        }
        return conflict ? ("提示与性别不一致，建议试听（仅作听辨参考）：" + s) : s;
    }

    public static String normalizeSingleGroup(String raw) {
        return org.nobody.multitts.cloud.core.VoiceGroupPolicy.normalizeSingleGroup(raw);
    }

    public static String normalizeGroups(String raw) {
        return org.nobody.multitts.cloud.core.VoiceGroupPolicy.normalizeGroups(raw);
    }
}
