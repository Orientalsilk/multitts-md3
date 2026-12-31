package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 通用角色管理（roles.yaml）与声音池（voice_pool.yaml）一键补全工具：
 * - 仅补全缺失的通用分类，绝不覆盖用户已有的规则、正则或禁用开关。
 * - 自动从当前本地已安装音色库中按性别与年龄段匹配最佳音色，不硬编码特定引擎或个人配置。
 */
public final class RoleTemplateHelper {

    public static final class TemplateResult {
        public int addedRoles;
        public int addedPoolVoices;
        public String message;
        public boolean needsDbChoice = false;
        public int staleDbCount = 0;
    }

    public static final int POOL_MODE_AUTO = 0;
    public static final int POOL_MODE_KEEP_DB = 1;
    public static final int POOL_MODE_REPLACE_EMPTY = 2;

    static final class SpeakerInfo {
        String id;
        String name;
        String group;
        String gender;
        String ageGroup;
        boolean isOnline;
        boolean isNarration;
        String tags;
        // fix56：vcge 声学软评分字段（缺省 -1 / 空串，不影响旧行为）
        float quality = -1f;
        float confidence = -1f;
        String scenes = "";
        float rateCps = -1f;
        float hnr = -1f;
        float jitter = -1f;
        float shimmer = -1f;
        String locale = "";
        float expressiveness = -1f;
    }

    static final class RoleTemplateDef {
        final String displayName;
        final String coreKey;
        final String gender;
        final String ageBucket;
        final String regex;

        RoleTemplateDef(String displayName, String coreKey, String gender, String ageBucket, String regex) {
            this.displayName = displayName;
            this.coreKey = coreKey;
            this.gender = gender;
            this.ageBucket = ageBucket;
            this.regex = regex;
        }
    }

    private static final String OBJ_LOOKBEHIND =
            "(?<!对着|向着|朝着|冲着|看着|盯着|望着|拉着|扶着|陪着|跟着|告诉|提醒|询问)(?<![对把将跟给朝向着冲看见到瞅望问被让叫请令使找喊唤骂瞪盯拉推扶抱拍抓碰摸拦挡追随陪替从与和同答])";
    private static final String PREV_SPEECH_LOOKBEHIND = "(?<!^(__ALLROLE__)[一-龥，。]{0,40})";
    private static final String LEAD_SPEECH_LOOKAHEAD =
            "(?=(?:[，,\\s]*(?:说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|轻声道|低声道|冷声道|沉声道|怒道|说|问|答|喊|叫|叹|道))?[：:，,\\s]*$)";

    static final RoleTemplateDef[] DEFAULT_ROLE_TEMPLATES = new RoleTemplateDef[]{
            new RoleTemplateDef("女性主角", "女性主角", "female", "young",
                    OBJ_LOOKBEHIND + "(?:女主角|女主)" + LEAD_SPEECH_LOOKAHEAD),
            new RoleTemplateDef("男性主角", "男性主角", "male", "young",
                    OBJ_LOOKBEHIND + "(?:男主角|男主)" + LEAD_SPEECH_LOOKAHEAD),
            new RoleTemplateDef("女童", "女童", "female", "child",
                    OBJ_LOOKBEHIND + PREV_SPEECH_LOOKBEHIND + "(?:小女孩|女童|幼女|小女娃|女娃|小丫头|小萝莉|小闺女|小孙女|小妹妹)(?![弟夫家])"),
            new RoleTemplateDef("男童", "男童", "male", "child",
                    OBJ_LOOKBEHIND + PREV_SPEECH_LOOKBEHIND + "(?:小男孩|男童|幼童|小男娃|男娃|小屁孩|小家伙|小朋友|奶娃|顽童|牧童|小孙子)"),
            new RoleTemplateDef("女性少年", "女性少年", "female", "teen",
                    OBJ_LOOKBEHIND + PREV_SPEECH_LOOKBEHIND + "(?:少女|女少年|小姑娘|丫头|丫鬟|丫环|婢女|小师妹|女学生|女生|学妹|闺女|小公主)(?![们])"),
            new RoleTemplateDef("男性少年", "男性少年", "male", "teen",
                    OBJ_LOOKBEHIND + PREV_SPEECH_LOOKBEHIND + "(?:少年|男少年|少爷|小少爷|小公子|小师弟|男学生|男生|学弟|[道药书]童|沙弥|小和尚|小道士|小太监|小厮|书童|小子)(?![们])"),
            new RoleTemplateDef("女性青年", "女性青年", "female", "young",
                    OBJ_LOOKBEHIND + PREV_SPEECH_LOOKBEHIND + "(?:(?:女青年|年轻女子|姑娘|小姐|少奶奶|少夫人|小夫人|闺蜜|新娘|未婚妻|师姐|师妹|仙子|公主|郡主|才人|婕妤|女侠|女修|女官|女警|女医生|女律师|女老师|女秘书|女助理|女老板|女经理|花魁|空姐|护士)|她(?=(?:轻轻|缓缓|淡淡|冷冷|低声|沉声|轻声|大声|微微|笑着|冷笑|苦笑)?(?:说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|说|问|答|喊|叫|叹|道)[：:，,\\s]*$))"),
            new RoleTemplateDef("男性青年", "男性青年", "male", "young",
                    OBJ_LOOKBEHIND + PREV_SPEECH_LOOKBEHIND + "(?:(?:男青年|年轻人|青年男子|公子|世子|太子|王爷|少主|[少大]侠|侠士|剑客|书生|师兄|师弟|新郎|未婚夫|夫君|相公|官人|驸马|进士|状元|举人|修士|男医生|男律师|男老师|男秘书|男助理)|他(?=(?:轻轻|缓缓|淡淡|冷冷|低声|沉声|轻声|大声|微微|笑着|冷笑|苦笑)?(?:说道|问道|笑道|答道|回道|喊道|叫道|喝道|叹道|说|问|答|喊|叫|叹|道)[：:，,\\s]*$))"),
            new RoleTemplateDef("女性中年", "女性中年", "female", "middle",
                    OBJ_LOOKBEHIND + PREV_SPEECH_LOOKBEHIND + "(?:中年女[人子士性]?|中年妇女|大[婶嫂]|嫂子|婶[婶子]|阿姨|师[母娘]|姑母|姑姑|姨妈|姨娘|伯母|舅妈|少妇|熟女|贵妇|美妇|老板娘|妇人|夫人|太太|娘亲|母亲|妈妈|皇后|贵妃|王妃)"),
            new RoleTemplateDef("男性中年", "男性中年", "male", "middle",
                    OBJ_LOOKBEHIND + PREV_SPEECH_LOOKBEHIND + "(?:中年男[人子士性]?|中年大叔|中年汉子|大叔|大伯|叔叔|伯父|舅父|舅舅|姑父|姨夫|糙汉|硬汉|镖头|教头|掌柜|员外|老爷|大人|将军|统领|校尉|副将|队长|老板|经理|道长|法师|大师|师父|师傅|父亲|爹爹|爸爸|皇帝|陛下)"),
            new RoleTemplateDef("女性老年", "女性老年", "female", "elder",
                    OBJ_LOOKBEHIND + PREV_SPEECH_LOOKBEHIND + "(?:(?<!少)奶奶|祖母|外婆|姥姥|(?<!少)婆婆|太后|太夫人|老夫人|老太太|老太婆|老妇人|老妇|老婆婆|老奶奶|老祖宗|老尼|老道姑|阿婆|婆子|嬷嬷|奶娘|岳母|丈母|婆母)"),
            new RoleTemplateDef("男性老年", "男性老年", "male", "elder",
                    OBJ_LOOKBEHIND + PREV_SPEECH_LOOKBEHIND + "(?:老者|老人|老头|老头子|老翁|老汉|老伯|老丈|老先生|老爷爷|爷爷|祖父|外公|姥爷|太爷|太公|老太爷|太上皇|老祖|祖师|师祖|长老|老前辈|老道|老僧|老和尚|住持|禅师|方丈|老管家|老仆|老奴|公公|丈人)")
    };

    /**
     * fix130：12 条角色模板全部保留，但男女主角以「非抽象角色」写入（isAbstract=false、regex 留空），
     * 这样角色管理里看得见、可手动指派，但不会像抽象角色那样自动认人抢台词。
     * 声音池仍保留「男性主角/女性主角」音色槽分组。
     */
    static final RoleTemplateDef[] ABSTRACT_ROLE_TEMPLATES = buildAbstractRoleTemplates();

    private static RoleTemplateDef[] buildAbstractRoleTemplates() {
        return DEFAULT_ROLE_TEMPLATES.clone();
    }

    static boolean isLeadCategoryName(String name) {
        String key = normalizeCategoryKey(name);
        return "男性主角".equals(key) || "女性主角".equals(key);
    }

    /** fix132：内置模板里只有男女主角不勾选「抽象角色」，其余分类照旧是抽象角色。 */
    static boolean templateIsAbstract(String displayName) {
        return !isLeadCategoryName(displayName);
    }

    /** 判断 roles.yaml 里的一个规则块是不是旧版自动补全的男女主角抽象规则。 */
    static boolean isLegacyLeadAbstractRoleBlock(List<String> block) {
        if (block == null || block.isEmpty()) return false;
        boolean isAbstract = false;
        String name = "";
        for (String line : block) {
            if (line == null) continue;
            String t = line.trim();
            if (t.startsWith("isAbstract:")) {
                String v = unquoteYaml(t.substring("isAbstract:".length()).trim());
                isAbstract = "true".equalsIgnoreCase(v) || "1".equals(v);
            } else if (t.startsWith("name:")) {
                name = unquoteYaml(t.substring("name:".length()).trim());
            }
        }
        return isAbstract && isLeadCategoryName(name);
    }

    /**
     * fix130：旧版自动生成的男女主角抽象规则不再删除，而是原地改成非抽象角色 + 清空宽泛正则：
     * 保留用户已经选好的 speakerId，同时避免抽象角色自动抢台词。
     *
     * @return 被修正的规则块数量
     */
    static int normalizeLegacyLeadAbstractRoleBlocks(List<String> lines) {
        if (lines == null || lines.isEmpty()) return 0;
        int normalized = 0;
        int i = 0;
        while (i < lines.size()) {
            String line = lines.get(i);
            String t = line == null ? "" : line.trim();
            boolean blockStart = t.startsWith("- ") || "-".equals(t);
            if (!blockStart) {
                i++;
                continue;
            }
            int end = i + 1;
            while (end < lines.size()) {
                String nt = lines.get(end) == null ? "" : lines.get(end).trim();
                if (nt.startsWith("- ") || "-".equals(nt)) break;
                end++;
            }
            List<String> block = lines.subList(i, end);
            if (isLegacyLeadAbstractRoleBlock(block)) {
                for (int j = i; j < end; j++) {
                    String raw = lines.get(j);
                    String trimmed = raw == null ? "" : raw.trim();
                    int indent = 0;
                    while (raw != null && indent < raw.length()
                            && (raw.charAt(indent) == ' ' || raw.charAt(indent) == '\t')) indent++;
                    String pad = raw != null ? raw.substring(0, indent) : "";
                    if (trimmed.startsWith("isAbstract:")) {
                        lines.set(j, pad + "isAbstract: false");
                    } else if (trimmed.startsWith("regex:")) {
                        lines.set(j, pad + "regex: \"\"");
                    }
                }
                normalized++;
            }
            i = end;
        }
        return normalized;
    }

    /** 兼容旧调用名：行为已改为“原地修正为非抽象”，不再删除主角规则。 */
    @Deprecated
    static int removeLegacyLeadAbstractRoleBlocks(List<String> lines) {
        return normalizeLegacyLeadAbstractRoleBlocks(lines);
    }

    private RoleTemplateHelper() {}

    static String normalizeCategoryKey(String name) {
        if (name == null) return "";
        String s = name.replaceAll("[^\\u4e00-\\u9fa5A-Za-z0-9]", "").trim();
        if ("男主角".equals(s)) return "男性主角";
        if ("女主角".equals(s)) return "女性主角";
        return s;
    }

    /** fix112：按名称找内置抽象分类模板（如 女性少年 / 男性主角）。 */
    static RoleTemplateDef findBuiltinTemplate(String name) {
        if (name == null) return null;
        String key = normalizeCategoryKey(name);
        if (key.isEmpty()) return null;
        for (RoleTemplateDef def : DEFAULT_ROLE_TEMPLATES) {
            if (key.equals(normalizeCategoryKey(def.displayName)) || key.equals(normalizeCategoryKey(def.coreKey))) {
                return def;
            }
        }
        return null;
    }

    static boolean isBuiltinTemplateName(String name) {
        return findBuiltinTemplate(name) != null;
    }

    /**
     * 判断某条规则的正则是不是旧版内置抽象模板写进去的宽泛匹配正则。
     * 只认我们自己的模板模式，不动用户自定义的具体角色规则。
     */
    static boolean isBuiltinTemplateBroadRegex(String name, String regex) {
        RoleTemplateDef def = findBuiltinTemplate(name);
        if (def == null || regex == null || regex.trim().isEmpty()) return false;
        String r = regex.trim();
        if (r.equals(def.regex)) return true;
        // 老版本可能略有差异：带 __ALLROLE__ 占位或 OBJ_LOOKBEHIND 开头的都是模板生成
        return r.contains("__ALLROLE__")
                || r.startsWith("(?<!对着|向着|朝着|冲着|看着|盯着|望着|拉着|扶着|陪着|跟着|告诉|提醒|询问)");
    }

    /**
     * 为「性别 + 年龄段」挑一个音色。硬规则优先于分数：
     * 1) 旁白永不进角色槽；
     * 2) 性别必须同向，性别不明的不参与（宁可留空，也不男女乱配）；
     * 3) 年龄隔档以上直接拒（少年↔老年、童声↔青年…），相邻档才允许回退。
     */
    static SpeakerInfo pickSpeakerForCategory(List<SpeakerInfo> speakers, String gender, String ageBucket, Set<String> preferredExclude) {
        return pickSpeakerForCategory(speakers, gender, ageBucket, preferredExclude, "");
    }

    static SpeakerInfo pickSpeakerForCategory(List<SpeakerInfo> speakers, String gender, String ageBucket,
                                              Set<String> preferredExclude, String roleTraits) {
        if (speakers == null || speakers.isEmpty()) return null;
        SpeakerInfo best = null;
        int bestScore = Integer.MIN_VALUE;
        int roleAge = VoiceAgeGender.fromBucket(ageBucket);
        for (SpeakerInfo sp : speakers) {
            if (sp == null || sp.id == null || sp.id.isEmpty()) continue;
            if (sp.isNarration) continue;

            VoiceAgeGender.Info vg = VoiceAgeGender.resolve(sp.name, sp.id, sp.group, sp.gender);
            String dbGender = ("male".equals(sp.gender) || "female".equals(sp.gender)) ? sp.gender : "";
            String effGender = vg.hasGender() ? vg.gender : dbGender;

            if (effGender.isEmpty()) continue;
            if (("female".equals(gender) || "male".equals(gender)) && !effGender.equals(gender)) continue;

            int spAge = vg.age;
            if (spAge < 0) spAge = VoiceAgeGender.ageFromLabel(sp.ageGroup);
            if (VoiceAgeGender.tooFar(roleAge, spAge)) continue;

            int score = 100;
            // 名称与库里性别打架（手动选错的那批）：降权但仍可用，不静默当成对
            if (!dbGender.isEmpty() && vg.hasGender() && !dbGender.equals(vg.gender)) score -= 60;

            boolean isChild = spAge == VoiceAgeGender.AGE_CHILD;
            if ("child".equals(ageBucket)) {
                if (!isChild) continue;
                score += 180;
            } else if (isChild) {
                continue;
            } else if (spAge == roleAge) {
                score += 160;
            } else if (spAge >= 0) {
                score += 60;
            } else {
                score -= 40;
            }
            if (!sp.isOnline) score += 20;
            if (score < 120) continue;

            int tagBonus = VoiceTimbreAnalyzer.computeTagMatchScore(sp.tags, roleTraits) * 12;
            double acPen = BackgroundRoleAnalyzer.acousticPenaltyFields(sp.quality, sp.confidence,
                    sp.scenes, sp.rateCps, sp.hnr, sp.jitter, sp.shimmer,
                    roleTraits, ageBucket, false)
                    + BackgroundRoleAnalyzer.acousticPenaltyExtras(sp.locale, sp.expressiveness, -1f,
                            roleTraits, ageBucket, null);
            int acousticBonus = (int) Math.round(-acPen * 12.0);
            int rankScore = score + tagBonus + acousticBonus
                    + ((preferredExclude == null || !preferredExclude.contains(sp.id)) ? 15 : 0);
            if (rankScore > bestScore) {
                bestScore = rankScore;
                best = sp;
            }
        }
        return best;
    }

    public static TemplateResult completeTemplates(Context ctx) {
        return completeTemplates(ctx, POOL_MODE_AUTO);
    }

    public static TemplateResult completeTemplates(Context ctx, int poolMode) {
        TemplateResult res = new TemplateResult();
        if (ctx == null) {
            res.message = "上下文无效";
            return res;
        }
        try { HostRoleDoctor.ensureHealthy(ctx); } catch (Throwable ignored) {}
        List<SpeakerInfo> speakers = loadAllSpeakers(ctx);
        if (speakers.isEmpty()) {
            res.message = "未检测到本地可用音色，请先导入或启用语音引擎";
            return res;
        }

        File filesDir = ctx.getFilesDir();
        File poolFile = new File(filesDir, "voice_pool.yaml");
        completeRolesYaml(new File(filesDir, "roles.yaml"), speakers);
        String[] roleErr = new String[1];
        res.addedRoles = syncMissingRolesToHost(speakers, roleErr);

        // 以 UI 实时内存 O6.j.f 为最高优先级真源：用户若已在「声音池」页面逐个删空，
        // 即使 SQLite 仍有未清理残留行，也按空池重新补全并替换写回，避免误报「已经完整，无需补全」。
        int[] memPoolCount = new int[1];
        String[] memPoolErr = new String[1];
        String memPoolYaml = CloudBackupManager.exportLiveVoicePoolYaml(memPoolCount, memPoolErr);
        boolean hasMemPool = TextUtils.isEmpty(memPoolErr[0]);

        int[] hostPoolCount = new int[1];
        String[] hostPoolErr = new String[1];
        String dbPoolYaml = CloudBackupManager.exportVoicePoolFromHostDb(ctx, hostPoolCount, hostPoolErr);
        int dbPoolCount = hostPoolCount[0];

        String livePoolYaml;
        int livePoolCount;
        boolean userConfirmedReplace = (poolMode == POOL_MODE_REPLACE_EMPTY);
        boolean replaceAllDb = shouldReplaceAllVoicePool(hasMemPool, memPoolCount[0], dbPoolCount, userConfirmedReplace);
        if (hasMemPool && memPoolCount[0] == 0 && dbPoolCount > 0 && poolMode == POOL_MODE_AUTO) {
            // 无法仅凭数据区分「冷启动未加载 O6.j.f」和「UI 已删空但 DB 仍有残留」，交由用户弹窗选择
            TtsDiagnostics.recordRuntimeWarning("RoleTemplateHelper", "memPoolEmptyButDbHas=" + dbPoolCount);
            res.needsDbChoice = true;
            res.staleDbCount = dbPoolCount;
            res.message = "检测到界面声音池为空，但本地数据库仍有 " + dbPoolCount + " 条记录，请选择保留旧库或清空重建";
            return res;
        }
        if (replaceAllDb) {
            livePoolYaml = "";
            livePoolCount = 0;
        } else if (hasMemPool && memPoolCount[0] > 0) {
            livePoolYaml = memPoolYaml;
            livePoolCount = memPoolCount[0];
        } else {
            livePoolYaml = dbPoolYaml;
            livePoolCount = dbPoolCount;
        }
        String seedPoolYaml = (livePoolCount > 0 && !TextUtils.isEmpty(livePoolYaml)) ? livePoolYaml : "";

        res.addedPoolVoices = completeVoicePoolYaml(poolFile, seedPoolYaml, speakers, true);

        int syncedPoolDb = 0;
        String[] poolErr = new String[1];
        boolean needMergeCleanup = false;
        if (!TextUtils.isEmpty(livePoolYaml)) {
            Set<String> seenCanonicalGroups = new LinkedHashSet<>();
            for (String ln : livePoolYaml.split("\r?\n")) {
                if (!ln.startsWith(" ") && !ln.startsWith("\t") && ln.trim().endsWith(":")) {
                    String rawG = ln.trim();
                    rawG = unquoteYaml(rawG.substring(0, rawG.length() - 1).trim());
                    String normG = CloudBackupManager.normalizePoolGroupKey(rawG);
                    if (!rawG.equals(normG) || !seenCanonicalGroups.add(normG)) {
                        needMergeCleanup = true;
                        break;
                    }
                }
            }
        }
        if (res.addedPoolVoices > 0 || needMergeCleanup) {
            String syncYaml = (res.addedPoolVoices > 0) ? readTextFile(poolFile) : livePoolYaml;
            if (!TextUtils.isEmpty(syncYaml)) {
                syncedPoolDb = CloudBackupManager.restoreVoicePoolIntoHostDb(ctx, syncYaml, poolErr, replaceAllDb);
            }
            HostBridge.reloadHostCaches();
        } else {
            DialogueContextTracker.invalidateVoicePairCache();
        }

        if (res.addedRoles == 0 && res.addedPoolVoices == 0 && !needMergeCleanup && TextUtils.isEmpty(roleErr[0])) {
            res.message = "角色管理与声音池已经完整，无需补全（已有配置均未改动）";
        } else if (!TextUtils.isEmpty(roleErr[0]) && res.addedRoles == 0 && res.addedPoolVoices == 0) {
            res.message = "同步宿主角色管理失败：" + roleErr[0];
        } else if (poolErr[0] != null && !poolErr[0].isEmpty() && res.addedPoolVoices > 0 && syncedPoolDb <= 0) {
            res.message = "角色管理 +" + res.addedRoles + " 条；声音池已写入 YAML（+" + res.addedPoolVoices + "），但同步宿主声音池失败：" + poolErr[0];
        } else {
            res.message = "一键补全完成：角色管理 +" + res.addedRoles + " 条、声音池 +" + res.addedPoolVoices + " 条（已同步宿主声音池 " + syncedPoolDb + " 条）";
        }
        return res;
    }

    /**
     * 将缺失的通用角色模板直接写入宿主「角色管理」内存表 O6.d.k，
     * 并调用宿主 O6.d.c(RoleRule) 编译正则、O6.d.k() 触发持久化。
     */
    @SuppressWarnings("unchecked")
    static int syncMissingRolesToHost(List<SpeakerInfo> speakers, String[] outErr) {
        if (speakers == null || speakers.isEmpty()) return 0;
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

            int added = 0;
            synchronized (o6d) {
                Object listObj = kField.get(null);
                List<Object> roleList;
                if (listObj instanceof List) {
                    roleList = (List<Object>) listObj;
                } else {
                    roleList = new ArrayList<>();
                    kField.set(null, roleList);
                }

                Set<String> existingKeys = new LinkedHashSet<>();
                Set<String> usedIds = new LinkedHashSet<>();
                boolean repairedExisting = false;
                String targetRoleGroup = "离线语音";
                for (Object item : roleList) {
                    if (item != null) {
                        try {
                            Object gObj = fGroup.get(item);
                            if (gObj instanceof String && !((String) gObj).trim().isEmpty()) {
                                targetRoleGroup = ((String) gObj).trim();
                                break;
                            }
                        } catch (Throwable ignored) {}
                    }
                }
                for (Object item : roleList) {
                    if (item == null) continue;
                    try {
                        Object nm = fName.get(item);
                        String name = "";
                        if (nm instanceof String) {
                            name = (String) nm;
                            String key = normalizeCategoryKey(name);
                            if (!key.isEmpty()) existingKeys.add(key);
                        }
                        // fix132：补全模板时把已存在的男女主角规则也纠正为非抽象，避免旧规则仍勾选「抽象角色」。
                        if (isLeadCategoryName(name)) {
                            boolean abstractFlag = false;
                            try { abstractFlag = fIsAbstract.getBoolean(item); } catch (Throwable ignored) {}
                            if (abstractFlag) {
                                fIsAbstract.setBoolean(item, false);
                                Object oldRegex = fRegex.get(item);
                                if (oldRegex instanceof String
                                        && isBuiltinTemplateBroadRegex(name, (String) oldRegex)) {
                                    fRegex.set(item, "");
                                }
                                try { compileMethod.invoke(null, item); } catch (Throwable ignored) {}
                                repairedExisting = true;
                            }
                        }
                        Object sid = fSpeakerId.get(item);
                        if (sid instanceof String && !((String) sid).isEmpty()) {
                            usedIds.add((String) sid);
                        }
                    } catch (Throwable ignored) {}
                }

                for (RoleTemplateDef def : ABSTRACT_ROLE_TEMPLATES) {
                    if (existingKeys.contains(def.coreKey)
                            || existingKeys.contains(normalizeCategoryKey(def.displayName))) {
                        continue;
                    }
                    SpeakerInfo picked = pickSpeakerForCategory(speakers, def.gender, def.ageBucket, usedIds, VoiceTimbreAnalyzer.extractRoleTraits(def.displayName));
                    if (picked == null) continue;
                    usedIds.add(picked.id);
                    String spkDisplay = (!picked.name.isEmpty() ? picked.name : picked.id);

                    Object rr = ctor.newInstance();
                    fActivate.setBoolean(rr, true);
                    fGroup.set(rr, targetRoleGroup);
                    // fix132：男女主角写入宿主时必须是普通角色；否则「补全模板」后角色管理里仍勾选「抽象角色」。
                    fIsAbstract.setBoolean(rr, templateIsAbstract(def.displayName));
                    fMatchAfter.setBoolean(rr, true);
                    fMatchBefore.setBoolean(rr, true);
                    fMode.setInt(rr, 2);
                    fName.set(rr, def.displayName);
                    // fix112：内置抽象模板只做“分类默认音色槽”，不再把宽泛句正则写进宿主「角色管理」；
                    // 留空后宿主 O6.d.c 会回填角色名本身并编译成字面匹配，不会误伤正文里的“少女/丫头/姑娘”。
                    fRegex.set(rr, "");
                    fSpeakerId.set(rr, picked.id);
                    fSpeakerName.set(rr, spkDisplay);

                    roleList.add(rr);
                    try { compileMethod.invoke(null, rr); } catch (Throwable ignored) {}
                    existingKeys.add(def.coreKey);
                    added++;
                }

                if (added > 0 || repairedExisting) {
                    saveMethod.invoke(null);
                }
            }
            return added;
        } catch (Throwable t) {
            if (outErr != null) {
                String msg = t.getMessage();
                outErr[0] = t.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
            }
            return 0;
        }
    }

    static int completeRolesYaml(File rolesFile, List<SpeakerInfo> speakers) {
        String existingText = readTextFile(rolesFile);
        if (!existingText.isEmpty()) {
            // fix127：补全前先清掉旧版自动写入的男女主角抽象规则，避免继续遗留
            List<String> lines = new ArrayList<>();
            for (String l : existingText.split("\r?\n", -1)) lines.add(l);
            if (normalizeLegacyLeadAbstractRoleBlocks(lines) > 0) {
                StringBuilder cleaned = new StringBuilder();
                for (int i = 0; i < lines.size(); i++) {
                    if (i > 0) cleaned.append('\n');
                    cleaned.append(lines.get(i));
                }
                existingText = cleaned.toString();
                if (!existingText.endsWith("\n")) existingText += "\n";
            }
        }
        Set<String> existingKeys = new LinkedHashSet<>();
        if (!existingText.isEmpty()) {
            for (String line : existingText.split("\\r?\\n")) {
                String t = line.trim();
                if (t.startsWith("name:")) {
                    String val = unquoteYaml(t.substring(5).trim());
                    String key = normalizeCategoryKey(val);
                    if (!key.isEmpty()) existingKeys.add(key);
                }
            }
        }

        Set<String> usedIds = new LinkedHashSet<>();
        if (!existingText.isEmpty()) {
            for (String line : existingText.split("\\r?\\n")) {
                String t = line.trim();
                if (t.startsWith("speakerId:")) {
                    String id = unquoteYaml(t.substring("speakerId:".length()).trim());
                    if (!id.isEmpty()) usedIds.add(id);
                }
            }
        }
        StringBuilder appendBuf = new StringBuilder();
        int added = 0;
        for (RoleTemplateDef def : ABSTRACT_ROLE_TEMPLATES) {
            if (existingKeys.contains(def.coreKey) || existingKeys.contains(normalizeCategoryKey(def.displayName))) {
                continue;
            }
            SpeakerInfo picked = pickSpeakerForCategory(speakers, def.gender, def.ageBucket, usedIds, VoiceTimbreAnalyzer.extractRoleTraits(def.displayName));
            if (picked == null) continue;
            usedIds.add(picked.id);
            String spkDisplay = (!picked.name.isEmpty() ? picked.name : picked.id);
            boolean lead = isLeadCategoryName(def.displayName);
            appendBuf.append("- activate: true\n")
                    .append("  group: 离线语音\n")
                    .append("  isAbstract: ").append(lead ? "false" : "true").append("\n")
                    .append("  matchAfter: true\n")
                    .append("  matchBefore: true\n")
                    .append("  message: null\n")
                    .append("  mode: 2\n")
                    .append("  name: ").append(def.displayName).append("\n")
                    .append("  regex: \"\"\n")
                    .append("  speakerId: ").append(picked.id).append("\n")
                    .append("  speakerName: ").append(spkDisplay).append("\n");
            added++;
        }
        if (added == 0) return 0;

        String out;
        if (existingText.trim().isEmpty()) {
            out = "!!org.nobody.multitts.tts.role.RoleConfig\nroles:\n" + appendBuf;
        } else {
            String base = existingText.endsWith("\n") ? existingText : (existingText + "\n");
            if (!base.contains("roles:")) {
                base += "roles:\n";
            }
            out = base + appendBuf;
        }
        writeTextFile(rolesFile, out);
        return added;
    }

    static int completeVoicePoolYaml(File poolFile, List<SpeakerInfo> speakers) {
        return completeVoicePoolYaml(poolFile, readTextFile(poolFile), speakers);
    }

    static int completeVoicePoolYaml(File poolFile, String existingText, List<SpeakerInfo> speakers) {
        return completeVoicePoolYaml(poolFile, existingText, speakers, false);
    }

    static int completeVoicePoolYaml(File poolFile, String existingText, List<SpeakerInfo> speakers, boolean allowCrossBucketFallback) {
        String seed = existingText == null ? "" : existingText;
        String[] groupOrder = {
                "女性主角", "男性主角", "女童", "男童",
                "女性少年", "男性少年", "女性青年", "男性青年",
                "女性中年", "男性中年", "女性老年", "男性老年", "通用"
        };
        Map<String, List<String[]>> merged = new LinkedHashMap<>();
        for (String g : groupOrder) merged.put(g, new ArrayList<String[]>());
        Set<String> seenPairs = new LinkedHashSet<>();
        Set<String> existingIds = new LinkedHashSet<>();
        Map<String, Integer> activeCounts = new LinkedHashMap<>();

        if (!seed.isEmpty()) {
            String curGroup = "";
            String curName = "";
            String curValue = "";
            boolean curActive = true;
            boolean inItem = false;
            for (String rawLine : seed.split("\\r?\\n")) {
                String t = rawLine.trim();
                if (t.isEmpty() || t.startsWith("#")) continue;
                if (!rawLine.startsWith(" ") && !rawLine.startsWith("\t") && !t.startsWith("-") && t.endsWith(":")) {
                    if (inItem && !curValue.isEmpty()) {
                        String ng = CloudBackupManager.normalizePoolGroupKey(curGroup);
                        String pairKey = ng + "\u0000" + curValue;
                        if (seenPairs.add(pairKey)) {
                            List<String[]> list = merged.get(ng);
                            if (list == null) { list = new ArrayList<>(); merged.put(ng, list); }
                            list.add(new String[]{ng,
                                    VoicePlatformNaming.normalizeVoicePoolName(curValue, curName),
                                    curValue, curActive ? "1" : "0"});
                            existingIds.add(curValue);
                            if (curActive) activeCounts.put(ng, activeCounts.getOrDefault(ng, 0) + 1);
                        }
                    }
                    curGroup = CloudBackupManager.normalizePoolGroupKey(unquoteYaml(t.substring(0, t.length() - 1).trim()));
                    inItem = false; curName = ""; curValue = ""; curActive = true;
                    continue;
                }
                if (t.startsWith("-")) {
                    if (inItem && !curValue.isEmpty()) {
                        String ng = CloudBackupManager.normalizePoolGroupKey(curGroup);
                        String pairKey = ng + "\u0000" + curValue;
                        if (seenPairs.add(pairKey)) {
                            List<String[]> list = merged.get(ng);
                            if (list == null) { list = new ArrayList<>(); merged.put(ng, list); }
                            list.add(new String[]{ng,
                                    VoicePlatformNaming.normalizeVoicePoolName(curValue, curName),
                                    curValue, curActive ? "1" : "0"});
                            existingIds.add(curValue);
                            if (curActive) activeCounts.put(ng, activeCounts.getOrDefault(ng, 0) + 1);
                        }
                    }
                    inItem = true; curName = ""; curValue = ""; curActive = true;
                    t = t.substring(1).trim();
                    if (t.isEmpty()) continue;
                }
                int colon = t.indexOf(':');
                if (inItem && colon > 0) {
                    String k = t.substring(0, colon).trim();
                    String v = unquoteYaml(t.substring(colon + 1).trim());
                    if ("group".equals(k) && !v.isEmpty()) curGroup = CloudBackupManager.normalizePoolGroupKey(v);
                    else if ("name".equals(k)) curName = v;
                    else if ("value".equals(k) || ("id".equals(k) && curValue.isEmpty())) curValue = v;
                    else if ("activate".equals(k)) curActive = !"false".equalsIgnoreCase(v) && !"0".equals(v);
                }
            }
            if (inItem && !curValue.isEmpty()) {
                String ng = CloudBackupManager.normalizePoolGroupKey(curGroup);
                String pairKey = ng + "\u0000" + curValue;
                if (seenPairs.add(pairKey)) {
                    List<String[]> list = merged.get(ng);
                    if (list == null) { list = new ArrayList<>(); merged.put(ng, list); }
                    list.add(new String[]{ng,
                                    VoicePlatformNaming.normalizeVoicePoolName(curValue, curName),
                                    curValue, curActive ? "1" : "0"});
                    existingIds.add(curValue);
                    if (curActive) activeCounts.put(ng, activeCounts.getOrDefault(ng, 0) + 1);
                }
            }
        }

        final int maxPerBucket = 3;
        boolean hasLeadF = activeCounts.getOrDefault("女性主角", 0) > 0;
        boolean hasLeadM = activeCounts.getOrDefault("男性主角", 0) > 0;

        int added = 0;
        for (SpeakerInfo sp : speakers) {
            if (sp == null || sp.id == null || sp.id.isEmpty() || sp.isNarration) continue;
            if (existingIds.contains(sp.id)) continue;

            String targetGroup = mapSpeakerToPoolGroup(sp);
            if ("女性青年".equals(targetGroup) && !hasLeadF) {
                targetGroup = "女性主角";
                hasLeadF = true;
            } else if ("男性青年".equals(targetGroup) && !hasLeadM) {
                targetGroup = "男性主角";
                hasLeadM = true;
            }
            List<String[]> bucket = merged.get(targetGroup);
            if (bucket == null) {
                bucket = new ArrayList<>();
                merged.put(targetGroup, bucket);
            }
            int cap = ("女性主角".equals(targetGroup) || "男性主角".equals(targetGroup)) ? 1 : maxPerBucket;
            int alreadyActive = activeCounts.getOrDefault(targetGroup, 0);
            if (alreadyActive < cap) {
                String disp = !sp.name.isEmpty() ? sp.name : sp.id;
                disp = VoicePlatformNaming.normalizeVoicePoolName(sp.id, disp);
                bucket.add(new String[]{targetGroup, disp, sp.id, "1"});
                existingIds.add(sp.id);
                seenPairs.add(targetGroup + "\u0000" + sp.id);
                activeCounts.put(targetGroup, alreadyActive + 1);
                added++;
            }
        }
        // 空桶兜底：确保 12 个标准声音池分类与角色管理 1:1 对齐（例如无字面“少年”音色时，男性少年仍可用同性别最接近音色补齐 1 条）
        for (RoleTemplateDef def : DEFAULT_ROLE_TEMPLATES) {
            List<String[]> bucket = merged.get(def.coreKey);
            if (bucket == null) {
                bucket = new ArrayList<>();
                merged.put(def.coreKey, bucket);
            }
            if (!bucket.isEmpty()) continue;
            SpeakerInfo fallback = pickSpeakerForCategory(speakers, def.gender, def.ageBucket, existingIds, VoiceTimbreAnalyzer.extractRoleTraits(def.displayName));
            if (fallback == null) continue;
            if (!allowCrossBucketFallback && existingIds.contains(fallback.id)) continue;
            if (!seenPairs.add(def.coreKey + "\u0000" + fallback.id)) continue;
            String disp = !fallback.name.isEmpty() ? fallback.name : fallback.id;
            disp = VoicePlatformNaming.normalizeVoicePoolName(fallback.id, disp);
            bucket.add(new String[]{def.coreKey, disp, fallback.id, "1"});
            existingIds.add(fallback.id);
            activeCounts.put(def.coreKey, activeCounts.getOrDefault(def.coreKey, 0) + 1);
            added++;
        }
        if (added == 0) return 0;

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<String[]>> entry : merged.entrySet()) {
            List<String[]> items = entry.getValue();
            if (items.isEmpty()) continue;
            sb.append(quoteYamlIfNeeded(entry.getKey())).append(":\n");
            for (String[] row : items) {
                sb.append("  - activate: ").append("1".equals(row[3]) ? "true" : "false").append("\n")
                        .append("    group: ").append(quoteYamlIfNeeded(row[0])).append("\n")
                        .append("    name: ").append(quoteYamlIfNeeded(row[1])).append("\n")
                        .append("    value: ").append(quoteYamlIfNeeded(row[2])).append("\n");
            }
        }
        writeTextFile(poolFile, sb.toString());
        return added;
    }

    private static String mapSpeakerToPoolGroup(SpeakerInfo sp) {
        VoiceAgeGender.Info vg = VoiceAgeGender.resolve(sp.name, sp.id, sp.group, sp.gender);
        if (vg.hasAge() && vg.hasGender()) {
            String byName = VoiceAgeGender.bucketToLabel(vg.age, vg.gender);
            if (!byName.isEmpty() && VoiceMetaStore.isStandardAgeBucket(byName)) return byName;
        }
        String age = sp.ageGroup != null ? sp.ageGroup : "通用";
        boolean fem = "female".equals(sp.gender);
        boolean male = "male".equals(sp.gender);
        if ("女童".equals(age)) return "女童";
        if ("男童".equals(age)) return "男童";
        if (age.contains("老年")) return fem ? "女性老年" : (male ? "男性老年" : "通用");
        if (age.contains("中年")) return fem ? "女性中年" : (male ? "男性中年" : "通用");
        if (age.contains("少年")) return fem ? "女性少年" : (male ? "男性少年" : "通用");
        if (fem) return "女性青年";
        if (male) return "男性青年";
        return "通用";
    }

    static List<SpeakerInfo> loadAllSpeakers(Context ctx) {
        List<SpeakerInfo> list = new ArrayList<>();
        if (ctx == null) return list;
        CustomVoiceDictStore.ensureLoaded(ctx);

        // Read Speaker table ONLY as optional metadata enrichment (name/group/gender/type),
        // never as a candidate source, so disabled voices are never re-activated.
        Map<String, String> dbNamesMap = new HashMap<>();
        Map<String, String> dbGroupMap = new HashMap<>();
        Map<String, Integer> dbGenderMap = new HashMap<>();
        Map<String, Boolean> dbOnlineMap = new HashMap<>();
        String[] dbNames = ctx.databaseList();
        if (dbNames != null) {
            for (String dbName : dbNames) {
                if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
                File dbFile = ctx.getDatabasePath(dbName);
                if (dbFile == null || !dbFile.exists()) continue;
                try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY)) {
                    String spkTbl = findSpeakerTable(db);
                    if (spkTbl != null) {
                        try (Cursor cs = db.rawQuery("SELECT `id`, `name`, `group`, `gender`, `type` FROM `" + spkTbl + "`", null)) {
                            while (cs.moveToNext()) {
                                String sid = cs.getString(0);
                                if (sid == null || sid.isEmpty()) continue;
                                String sname = cs.getString(1) != null ? cs.getString(1) : "";
                                String sgrp = cs.getString(2) != null ? cs.getString(2) : "";
                                dbNamesMap.put(sid, sname);
                                dbGroupMap.put(sid, sgrp);
                                dbGenderMap.put(sid, cs.getInt(3));
                                dbOnlineMap.put(sid, cs.getInt(4) != 0);
                            }
                        } catch (Throwable ignored) {}
                        if (!dbNamesMap.isEmpty()) break;
                    }
                } catch (Throwable ignored) {}
            }
        }

        Set<String> seen = new LinkedHashSet<>();
        try {
            Class<?> poolClass = Class.forName("O6.j");
            List<Map<?, ?>> maps = new ArrayList<>();
            for (String fieldName : new String[]{"g", "f"}) {
                try {
                    Object value = poolClass.getField(fieldName).get(null);
                    if (value instanceof Map && !((Map<?, ?>) value).isEmpty()) {
                        maps.add((Map<?, ?>) value);
                    }
                } catch (Throwable ignored) {}
            }
            for (Map<?, ?> map : maps) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    Object values = entry.getValue();
                    if (!(values instanceof List)) continue;
                    String mapGroup = entry.getKey() == null ? "" : String.valueOf(entry.getKey());
                    for (Object item : (List<?>) values) {
                        if (item == null) continue;
                        Class<?> itemClass = item.getClass();
                        final boolean active;
                        try { active = itemClass.getField("activate").getBoolean(item); }
                        catch (Throwable ignored) { continue; }
                        if (!active) continue;
                        String id;
                        try { id = (String) itemClass.getField("value").get(item); }
                        catch (Throwable ignored) { continue; }
                        if (id == null || id.isEmpty() || !seen.add(id)) continue;
                        String name = "";
                        try {
                            String v = (String) itemClass.getField("name").get(item);
                            if (v != null) name = v;
                        } catch (Throwable ignored) {}
                        if (name.isEmpty() && dbNamesMap.containsKey(id)) name = dbNamesMap.get(id);
                        String group = mapGroup;
                        try {
                            String v = (String) itemClass.getField("group").get(item);
                            if (v != null && !v.isEmpty()) group = v;
                        } catch (Throwable ignored) {}
                        if (group.isEmpty() && dbGroupMap.containsKey(id)) group = dbGroupMap.get(id);
                        int dbg = dbGenderMap.containsKey(id) ? dbGenderMap.get(id) : 0;
                        Boolean on = dbOnlineMap.get(id);
                        SpeakerInfo sp = new SpeakerInfo();
                        sp.id = id;
                        sp.name = name;
                        sp.group = group;
                        sp.gender = BackgroundRoleAnalyzer.inferVoiceGender(name.isEmpty() ? id : name, group, dbg);
                        sp.ageGroup = BackgroundRoleAnalyzer.inferAgeGroupLabel((name.isEmpty() ? "" : name + " ") + id, group, sp.gender);
                        VoiceMetaStore.Meta mm = VoiceMetaStore.getManualOverride(ctx, id);
                        if (mm != null) {
                            if (!TextUtils.isEmpty(mm.gender)) sp.gender = mm.gender;
                            String mAgeLbl = VoiceMetaStore.ageGroupKeyToLabel(mm.ageGroup, sp.gender);
                            if (!TextUtils.isEmpty(mAgeLbl)) sp.ageGroup = mAgeLbl;
                        }
                        // 用户自定义词典：人工兜底，优先级高于名称推断/内置库
                        CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.lookupCached(id, name);
                        if (ce != null) {
                            boolean keepGender = mm != null && !TextUtils.isEmpty(mm.gender);
                            boolean keepAge = mm != null && !TextUtils.isEmpty(mm.ageGroup);
                            if (!keepGender && !TextUtils.isEmpty(ce.gender)) sp.gender = ce.gender;
                            if (!keepAge) {
                                String cAgeLbl = VoiceMetaStore.ageGroupKeyToLabel(ce.ageGroup, sp.gender);
                                if (!TextUtils.isEmpty(cAgeLbl)) sp.ageGroup = cAgeLbl;
                            }
                            if (TextUtils.isEmpty(sp.name) && !TextUtils.isEmpty(ce.name)) sp.name = ce.name;
                            sp.quality = ce.quality;
                            sp.confidence = ce.confidence;
                            sp.scenes = ce.scenes;
                            sp.rateCps = ce.rateCps;
                            sp.hnr = ce.hnr;
                            sp.jitter = ce.jitter;
                            sp.shimmer = ce.shimmer;
                            sp.locale = ce.locale;
                            sp.expressiveness = ce.expressiveness;
                        }
                        sp.isOnline = on != null ? on : (id.startsWith("cloud_") || id.startsWith("edgetts_")
                                || id.startsWith("xfpeiyin_") || id.startsWith("bytedance_"));
                        String narSrc = name + " " + group + " " + id;
                        sp.isNarration = narSrc.contains("旁白") || narSrc.contains("解说") || narSrc.contains("叙述");
                        sp.tags = VoiceMetaStore.getCachedTags(ctx, id);
                        if (TextUtils.isEmpty(sp.tags)) {
                            sp.tags = VoiceTimbreAnalyzer.extractKeywordTags(name, group, id);
                        }
                        list.add(sp);
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 当声音池全空，或用户单独删掉了某些标准分组（如「男童」「男性老年」）导致对应桶无候选时，
        // 从 Speaker 表补回缺失分组的候选音色（已有分组不覆盖、不复活手动禁用的音色）。
        if (!dbNamesMap.isEmpty()) {
            boolean fillAll = list.isEmpty();
            Set<String> coveredGroups = new LinkedHashSet<>();
            for (SpeakerInfo existingSp : list) {
                if (existingSp != null && !existingSp.isNarration) {
                    coveredGroups.add(mapSpeakerToPoolGroup(existingSp));
                }
            }
            for (Map.Entry<String, String> e : dbNamesMap.entrySet()) {
                String id = e.getKey();
                if (id == null || id.isEmpty() || seen.contains(id)) continue;
                String name = e.getValue() != null ? e.getValue() : "";
                String group = dbGroupMap.containsKey(id) ? dbGroupMap.get(id) : "";
                int dbg = dbGenderMap.containsKey(id) ? dbGenderMap.get(id) : 0;
                Boolean on = dbOnlineMap.get(id);
                SpeakerInfo sp = new SpeakerInfo();
                sp.id = id;
                sp.name = name;
                sp.group = group;
                sp.gender = BackgroundRoleAnalyzer.inferVoiceGender(name.isEmpty() ? id : name, group, dbg);
                sp.ageGroup = BackgroundRoleAnalyzer.inferAgeGroupLabel((name.isEmpty() ? "" : name + " ") + id, group, sp.gender);
                VoiceMetaStore.Meta mm = VoiceMetaStore.getManualOverride(ctx, id);
                if (mm != null) {
                    if (!TextUtils.isEmpty(mm.gender)) sp.gender = mm.gender;
                    String mAgeLbl = VoiceMetaStore.ageGroupKeyToLabel(mm.ageGroup, sp.gender);
                    if (!TextUtils.isEmpty(mAgeLbl)) sp.ageGroup = mAgeLbl;
                }
                // fix56：兜底 Speaker 分支同样应用自定义词典（之前漏了）
                CustomVoiceDictStore.Entry ce = CustomVoiceDictStore.lookupCached(id, name);
                if (ce != null) {
                    boolean keepGender = mm != null && !TextUtils.isEmpty(mm.gender);
                    boolean keepAge = mm != null && !TextUtils.isEmpty(mm.ageGroup);
                    if (!keepGender && !TextUtils.isEmpty(ce.gender)) sp.gender = ce.gender;
                    if (!keepAge) {
                        String cAgeLbl = VoiceMetaStore.ageGroupKeyToLabel(ce.ageGroup, sp.gender);
                        if (!TextUtils.isEmpty(cAgeLbl)) sp.ageGroup = cAgeLbl;
                    }
                    if (TextUtils.isEmpty(sp.name) && !TextUtils.isEmpty(ce.name)) sp.name = ce.name;
                    sp.quality = ce.quality;
                    sp.confidence = ce.confidence;
                    sp.scenes = ce.scenes;
                    sp.rateCps = ce.rateCps;
                    sp.hnr = ce.hnr;
                    sp.jitter = ce.jitter;
                    sp.shimmer = ce.shimmer;
                    sp.locale = ce.locale;
                    sp.expressiveness = ce.expressiveness;
                }
                sp.isOnline = on != null ? on : (id.startsWith("cloud_") || id.startsWith("edgetts_")
                        || id.startsWith("xfpeiyin_") || id.startsWith("bytedance_"));
                String narSrc = name + " " + group + " " + id;
                sp.isNarration = narSrc.contains("旁白") || narSrc.contains("解说") || narSrc.contains("叙述");
                String bucket = mapSpeakerToPoolGroup(sp);
                if (!fillAll && (sp.isNarration || coveredGroups.contains(bucket))) continue;
                sp.tags = VoiceMetaStore.getCachedTags(ctx, id);
                if (TextUtils.isEmpty(sp.tags)) {
                    sp.tags = VoiceTimbreAnalyzer.extractKeywordTags(name, group, id);
                }
                seen.add(id);
                list.add(sp);
            }
        }
        return list;
    }

    /**
     * 统计三项可清空数据的当前条数：[声音池, 分配表(全部书), 角色管理]。
     */
    public static int[] countClearTargets(Context ctx) {
        int poolCount = 0;
        int pairCount = 0;
        int roleCount = 0;
        try {
            Object fObj = Class.forName("O6.j").getField("f").get(null);
            if (fObj instanceof Map) {
                for (Object v : ((Map<?, ?>) fObj).values()) {
                    if (v instanceof List) poolCount += ((List<?>) v).size();
                }
            }
        } catch (Throwable ignored) {}
        if (poolCount == 0 && ctx != null) {
            int[] cnt = new int[1];
            CloudBackupManager.exportVoicePoolFromHostDb(ctx, cnt, null);
            poolCount = cnt[0];
        }
        try {
            pairCount = HostBridge.loadAllVoicePairs().size();
        } catch (Throwable ignored) {}
        try {
            Object kObj = Class.forName("O6.d").getField("k").get(null);
            if (kObj instanceof List) roleCount = ((List<?>) kObj).size();
        } catch (Throwable ignored) {}
        return new int[]{poolCount, pairCount, roleCount};
    }

    private static String findTableWithCols(SQLiteDatabase db, String... cols) {
        try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
            while (c.moveToNext()) {
                String tbl = c.getString(0);
                if (tbl == null || tbl.startsWith("sqlite_") || tbl.startsWith("android_") || tbl.startsWith("room_")) continue;
                if (hasColumns(db, tbl, cols)) return tbl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * 一键彻底清空声音池（SQLite VoiceItem 表 + 内存 O6.j.f + filesDir/voice_pool.yaml）。
     */
    public static int clearVoicePoolCompletely(Context ctx, String[] outErr) {
        BackgroundRoleAnalyzer.invalidatePoolSnapshot();
        if (ctx == null) return 0;
        int removed = 0;
        try {
            String[] dbNames = ctx.databaseList();
            if (dbNames != null) {
                for (String dbName : dbNames) {
                    if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
                    File dbFile = ctx.getDatabasePath(dbName);
                    if (dbFile == null || !dbFile.exists()) continue;
                    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                            dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                        String tbl = findTableWithCols(db, "id", "group", "name", "value", "activate");
                        if (tbl == null) continue;
                        try (Cursor cc = db.rawQuery("SELECT COUNT(*) FROM `" + tbl + "`", null)) {
                            if (cc.moveToFirst()) {
                                int cnt = cc.getInt(0);
                                if (cnt > removed) removed = cnt;
                            }
                        } catch (Throwable ignored) {}
                        db.execSQL("DELETE FROM `" + tbl + "`");
                        try (Cursor wc = db.rawQuery("PRAGMA wal_checkpoint(PASSIVE)", null)) {
                            if (wc != null) wc.close();
                        } catch (Throwable ignored) {}
                    } catch (Throwable t) {
                        if (outErr != null && TextUtils.isEmpty(outErr[0])) {
                            outErr[0] = t.getClass().getSimpleName() + ": " + t.getMessage();
                        }
                    }
                }
            }
            try {
                Class<?> o6j = Class.forName("O6.j");
                synchronized (o6j) {
                    for (String fieldName : new String[]{"f", "g"}) {
                        try {
                            Object mObj = o6j.getField(fieldName).get(null);
                            if (mObj instanceof Map) {
                                int memCount = 0;
                                for (Object v : ((Map<?, ?>) mObj).values()) {
                                    if (v instanceof List) memCount += ((List<?>) v).size();
                                }
                                if ("f".equals(fieldName) && memCount > removed) removed = memCount;
                                ((Map<?, ?>) mObj).clear();
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable ignored) {}
            try {
                File poolFile = VoiceYaml.path(ctx, "voice_pool.yaml");   // fix50：真实位置 files/voice/
                if (poolFile.exists()) poolFile.delete();
            } catch (Throwable ignored) {}
            HostBridge.clearCoreVoicePool();
            HostBridge.reloadHostCaches();
        } catch (Throwable t) {
            if (outErr != null && TextUtils.isEmpty(outErr[0])) {
                outErr[0] = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }
        return removed;
    }

    /**
     * 一键彻底清空全部书的分配表（VoicePair + SQLite 表 + 内存缓存）。
     */
    public static int clearVoicePairsCompletely(Context ctx, String[] outErr) {
        if (ctx == null) return 0;
        int removed = 0;
        try {
            int ownCount = 0;
            try {
                org.nobody.multitts.cloud.core.CoreKernel own =
                        org.nobody.multitts.cloud.core.CoreKernel.ensure(ctx);
                if (own != null) ownCount = own.roles().size();
            } catch (Throwable ignored) {}
            HostBridge.clearCoreRoleBindings();
            try {
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                Object res = vpCls.getMethod("load").invoke(null);
                if (res instanceof List) {
                    List<?> snapshot = new ArrayList<>((List<?>) res);
                    for (Object item : snapshot) {
                        if (item == null) continue;
                        String p = (String) vpCls.getField("person").get(item);
                        String v = (String) vpCls.getField("voice").get(item);
                        if (p != null && HostBridge.deleteVoicePairNoVerify(p, v)) {
                            removed++;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            String[] dbNames = ctx.databaseList();
            if (dbNames != null) {
                for (String dbName : dbNames) {
                    if (dbName == null || dbName.endsWith("-wal") || dbName.endsWith("-shm") || dbName.endsWith("-journal")) continue;
                    File dbFile = ctx.getDatabasePath(dbName);
                    if (dbFile == null || !dbFile.exists()) continue;
                    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                            dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                        String tbl = findTableWithCols(db, "person", "voice");
                        if (tbl == null) continue;
                        int dbCount = 0;
                        try (Cursor cc = db.rawQuery("SELECT COUNT(*) FROM `" + tbl + "`", null)) {
                            if (cc.moveToFirst()) dbCount = cc.getInt(0);
                        } catch (Throwable ignored) {}
                        if (dbCount > 0) {
                            db.execSQL("DELETE FROM `" + tbl + "`");
                            removed += dbCount;
                        }
                        try (Cursor wc = db.rawQuery("PRAGMA wal_checkpoint(PASSIVE)", null)) {
                            if (wc != null) wc.close();
                        } catch (Throwable ignored) {}
                    } catch (Throwable t) {
                        if (outErr != null && TextUtils.isEmpty(outErr[0])) {
                            outErr[0] = t.getClass().getSimpleName() + ": " + t.getMessage();
                        }
                    }
                }
            }
            if (ownCount > 0 && removed == 0) removed = ownCount;
            HostBridge.clearCoreRoleBindings();
            DialogueContextTracker.invalidateVoicePairCache();
        } catch (Throwable t) {
            if (outErr != null && TextUtils.isEmpty(outErr[0])) {
                outErr[0] = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }
        return removed;
    }

    /**
     * 一键彻底清空宿主「角色管理」（O6.d.k + O6.d.k() 持久化 + filesDir/roles.yaml）。
     */
    public static int clearRoleRulesCompletely(Context ctx, String[] outErr) {
        int removed = 0;
        HostBridge.clearCoreRoleRules();
        try {
            Class<?> o6d = Class.forName("O6.d");
            java.lang.reflect.Field kField = o6d.getField("k");
            java.lang.reflect.Method saveMethod = o6d.getMethod("k");
            synchronized (o6d) {
                Object listObj = kField.get(null);
                if (listObj instanceof List) {
                    removed = ((List<?>) listObj).size();
                    ((List<?>) listObj).clear();
                }
                // 同步清空宿主已编译的正则与映射缓存，防止重启前旧规则仍命中
                for (String listField : new String[]{"a", "b", "c"}) {
                    try {
                        Object o = o6d.getField(listField).get(null);
                        if (o instanceof List) ((List<?>) o).clear();
                    } catch (Throwable ignored) {}
                }
                for (String patField : new String[]{"d", "e"}) {
                    try { o6d.getField(patField).set(null, null); } catch (Throwable ignored) {}
                }
                try {
                    Object hObj = o6d.getField("h").get(null);
                    if (hObj instanceof Map) ((Map<?, ?>) hObj).clear();
                } catch (Throwable ignored) {}
                // 由宿主自身异步持久化空列表（避免手动 delete 与异步写盘竞态）
                saveMethod.invoke(null);
            }
        } catch (Throwable t) {
            if (outErr != null && TextUtils.isEmpty(outErr[0])) {
                outErr[0] = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }
        return removed;
    }


    private static final String CLEAR_SNAPSHOT_DIR = "batch_clear_snapshots";
    private static final String SNAPSHOT_POOL_FILE = "pool_last.yaml";
    private static final String SNAPSHOT_PAIRS_FILE = "pairs_last.json";
    private static final String SNAPSHOT_ROLES_FILE = "roles_last.json";

    private static File getClearSnapshotDir(Context ctx) {
        return new File(ctx.getFilesDir(), CLEAR_SNAPSHOT_DIR);
    }

    public static boolean hasClearSnapshot(Context ctx) {
        if (ctx == null) return false;
        File dir = getClearSnapshotDir(ctx);
        return new File(dir, SNAPSHOT_POOL_FILE).exists()
                || new File(dir, SNAPSHOT_PAIRS_FILE).exists()
                || new File(dir, SNAPSHOT_ROLES_FILE).exists();
    }

    public static String getClearSnapshotSummary(Context ctx) {
        if (ctx == null) return "";
        File dir = getClearSnapshotDir(ctx);
        List<String> parts = new ArrayList<>();
        if (new File(dir, SNAPSHOT_POOL_FILE).exists()) parts.add("声音池");
        if (new File(dir, SNAPSHOT_PAIRS_FILE).exists()) parts.add("分配表");
        if (new File(dir, SNAPSHOT_ROLES_FILE).exists()) parts.add("角色管理");
        return TextUtils.join(" / ", parts);
    }

    private static void writeTextFileUtf8(File file, String content) throws Exception {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(file, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String readTextFileUtf8(File file) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
        }
        return sb.toString();
    }

    /**
     * 清空前静默保存本地快照（targetType: 0=声音池, 1=分配表, 2=角色管理）。
     */
    public static boolean saveClearSnapshotForTarget(Context ctx, int targetType) {
        if (ctx == null) return false;
        File dir = getClearSnapshotDir(ctx);
        try {
            if (targetType == 0) {
                int[] cnt = new int[1];
                String yaml = CloudBackupManager.exportLiveVoicePoolYaml(cnt, null);
                if (TextUtils.isEmpty(yaml) || cnt[0] <= 0) {
                    yaml = CloudBackupManager.exportVoicePoolFromHostDb(ctx, cnt, null);
                }
                if (!TextUtils.isEmpty(yaml) && cnt[0] > 0) {
                    writeTextFileUtf8(new File(dir, SNAPSHOT_POOL_FILE), yaml);
                    return true;
                }
                return false;
            } else if (targetType == 1) {
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                Object res = vpCls.getMethod("load").invoke(null);
                if (!(res instanceof List) || ((List<?>) res).isEmpty()) return false;
                org.json.JSONArray arr = new org.json.JSONArray();
                java.lang.reflect.Field pField = vpCls.getField("person");
                java.lang.reflect.Field vField = vpCls.getField("voice");
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    String p = (String) pField.get(item);
                    String v = (String) vField.get(item);
                    if (TextUtils.isEmpty(p)) continue;
                    org.json.JSONObject obj = new org.json.JSONObject();
                    obj.put("person", p);
                    obj.put("voice", v != null ? v : "");
                    arr.put(obj);
                }
                if (arr.length() == 0) return false;
                writeTextFileUtf8(new File(dir, SNAPSHOT_PAIRS_FILE), arr.toString());
                return true;
            } else if (targetType == 2) {
                Class<?> o6d = Class.forName("O6.d");
                Object listObj = o6d.getField("k").get(null);
                if (!(listObj instanceof List) || ((List<?>) listObj).isEmpty()) return false;
                Class<?> rrCls = Class.forName("org.nobody.multitts.tts.role.RoleRule");
                String[] strFields = {"group", "name", "regex", "speakerId", "speakerName"};
                org.json.JSONArray arr = new org.json.JSONArray();
                for (Object item : new ArrayList<>((List<?>) listObj)) {
                    if (item == null) continue;
                    org.json.JSONObject obj = new org.json.JSONObject();
                    obj.put("activate", rrCls.getField("activate").getBoolean(item));
                    obj.put("isAbstract", rrCls.getField("isAbstract").getBoolean(item));
                    obj.put("matchAfter", rrCls.getField("matchAfter").getBoolean(item));
                    obj.put("matchBefore", rrCls.getField("matchBefore").getBoolean(item));
                    obj.put("mode", rrCls.getField("mode").getInt(item));
                    for (String fn : strFields) {
                        Object val = rrCls.getField(fn).get(item);
                        obj.put(fn, val != null ? String.valueOf(val) : "");
                    }
                    arr.put(obj);
                }
                if (arr.length() == 0) return false;
                writeTextFileUtf8(new File(dir, SNAPSHOT_ROLES_FILE), arr.toString());
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * 一键恢复最近一次清空前自动保存的快照。
     */
    public static String restoreLastClearSnapshots(Context ctx) {
        if (ctx == null) return "未找到上下文";
        File dir = getClearSnapshotDir(ctx);
        List<String> restored = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        File poolSnap = new File(dir, SNAPSHOT_POOL_FILE);
        if (poolSnap.exists()) {
            try {
                String yaml = readTextFileUtf8(poolSnap);
                String[] err = new String[1];
                int n = CloudBackupManager.restoreVoicePoolIntoHostDb(ctx, yaml, err, false);
                if (n > 0) {
                    restored.add("声音池 +" + n + " 条");
                    poolSnap.delete();
                } else if (!TextUtils.isEmpty(err[0])) {
                    errors.add("声音池：" + err[0]);
                }
            } catch (Throwable t) {
                errors.add("声音池：" + t.getMessage());
            }
        }

        File pairsSnap = new File(dir, SNAPSHOT_PAIRS_FILE);
        if (pairsSnap.exists()) {
            try {
                String json = readTextFileUtf8(pairsSnap);
                org.json.JSONArray arr = new org.json.JSONArray(json);
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                java.lang.reflect.Constructor<?> ctor = vpCls.getConstructor(String.class, String.class);
                java.lang.reflect.Method addMethod = vpCls.getMethod("add", vpCls);
                int n = 0;
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject obj = arr.optJSONObject(i);
                    if (obj == null) continue;
                    String p = obj.optString("person", "");
                    String v = obj.optString("voice", "");
                    if (TextUtils.isEmpty(p)) continue;
                    Object vp = ctor.newInstance(p, v);
                    addMethod.invoke(null, vp);
                    n++;
                }
                DialogueContextTracker.invalidateVoicePairCache();
                if (n > 0) {
                    restored.add("分配表 +" + n + " 条");
                    pairsSnap.delete();
                }
            } catch (Throwable t) {
                errors.add("分配表：" + t.getMessage());
            }
        }

        File rolesSnap = new File(dir, SNAPSHOT_ROLES_FILE);
        if (rolesSnap.exists()) {
            try {
                String json = readTextFileUtf8(rolesSnap);
                org.json.JSONArray arr = new org.json.JSONArray(json);
                Class<?> o6d = Class.forName("O6.d");
                Class<?> rrCls = Class.forName("org.nobody.multitts.tts.role.RoleRule");
                java.lang.reflect.Constructor<?> rrCtor = rrCls.getConstructor();
                java.lang.reflect.Field kField = o6d.getField("k");
                java.lang.reflect.Method compileMethod = o6d.getMethod("c", rrCls);
                java.lang.reflect.Method saveMethod = o6d.getMethod("k");
                String[] strFields = {"group", "name", "regex", "speakerId", "speakerName"};
                int n = 0;
                synchronized (o6d) {
                    Object listObj = kField.get(null);
                    if (listObj instanceof List) {
                        @SuppressWarnings("unchecked")
                        List<Object> target = (List<Object>) listObj;
                        Set<String> existingNames = new LinkedHashSet<>();
                        java.lang.reflect.Field nameField = rrCls.getField("name");
                        for (Object cur : target) {
                            if (cur == null) continue;
                            Object nm = nameField.get(cur);
                            if (nm != null) existingNames.add(normalizeCategoryKey(String.valueOf(nm)));
                        }
                        for (int i = 0; i < arr.length(); i++) {
                            org.json.JSONObject obj = arr.optJSONObject(i);
                            if (obj == null) continue;
                            String nm = obj.optString("name", "");
                            if (TextUtils.isEmpty(nm)) continue;
                            String key = normalizeCategoryKey(nm);
                            if (existingNames.contains(key)) continue;
                            Object rr = rrCtor.newInstance();
                            rrCls.getField("activate").setBoolean(rr, obj.optBoolean("activate", true));
                            rrCls.getField("isAbstract").setBoolean(rr, obj.optBoolean("isAbstract", false));
                            rrCls.getField("matchAfter").setBoolean(rr, obj.has("matchAfter") ? Boolean.parseBoolean(String.valueOf(obj.opt("matchAfter"))) : true);
                            rrCls.getField("matchBefore").setBoolean(rr, obj.has("matchBefore") ? Boolean.parseBoolean(String.valueOf(obj.opt("matchBefore"))) : true);
                            rrCls.getField("mode").setInt(rr, obj.optInt("mode", 2));
                            for (String fn : strFields) {
                                rrCls.getField(fn).set(rr, obj.optString(fn, ""));
                            }
                            target.add(rr);
                            try { compileMethod.invoke(null, rr); } catch (Throwable ignored) {}
                            existingNames.add(key);
                            n++;
                        }
                        saveMethod.invoke(null);
                    }
                }
                if (n > 0) {
                    restored.add("角色管理 +" + n + " 条");
                    rolesSnap.delete();
                }
            } catch (Throwable t) {
                errors.add("角色管理：" + t.getMessage());
            }
        }

        if (!restored.isEmpty()) {
            HostBridge.reloadHostCaches();
            String msg = "已恢复：" + TextUtils.join("，", restored);
            if (!errors.isEmpty()) msg += "（部分异常：" + TextUtils.join("；", errors) + "）";
            return msg;
        }
        if (!errors.isEmpty()) {
            return "恢复失败：" + TextUtils.join("；", errors);
        }
        return "没有可恢复的快照";
    }

    private static String findSpeakerTable(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
            while (c.moveToNext()) {
                String tbl = c.getString(0);
                if (hasColumns(db, tbl, "id", "name", "type")) return tbl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean hasColumns(SQLiteDatabase db, String tbl, String... cols) {
        Set<String> set = new LinkedHashSet<>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(`" + tbl + "`)", null)) {
            while (c.moveToNext()) set.add(c.getString(1));
        } catch (Throwable ignored) {
            return false;
        }
        for (String col : cols) {
            if (!set.contains(col)) return false;
        }
        return true;
    }

    /**
     * 仅当内存池与数据库都为空时才启用全量替换模式，防止冷启动未加载内存时误清空已有声音池。
     */
    public static boolean shouldReplaceAllVoicePool(boolean hasMemPool, int memCount, int dbCount) {
        return shouldReplaceAllVoicePool(hasMemPool, memCount, dbCount, false);
    }

    public static boolean shouldReplaceAllVoicePool(boolean hasMemPool, int memCount, int dbCount,
                                                    boolean userConfirmedReplace) {
        if (!hasMemPool || memCount != 0) return false;
        return dbCount == 0 || userConfirmedReplace;
    }

    private static String unquoteYaml(String v) {
        if (v == null) return "";
        if ((v.startsWith("'") && v.endsWith("'")) || (v.startsWith("\"") && v.endsWith("\""))) {
            if (v.length() >= 2) return v.substring(1, v.length() - 1);
        }
        return v;
    }

    private static String quoteYamlIfNeeded(String v) {
        if (v == null) return "''";
        if (v.contains(":") || v.contains("#") || v.contains(" ")) {
            return "'" + v.replace("'", "''") + "'";
        }
        return v;
    }

    private static String readTextFile(File f) {
        if (f == null || !f.isFile() || f.length() <= 0) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Throwable ignored) {}
        return sb.toString();
    }

    private static void writeTextFile(File f, String content) {
        if (f == null || content == null) return;
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(f, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }
}
