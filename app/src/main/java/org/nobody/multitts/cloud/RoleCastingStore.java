package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * fix108：角色配音工作台的数据层。
 * 以宿主「VoicePair 本书角色绑定」为真源，补齐音色池的名称/分组/可用性，
 * 提供撞音检查、未绑定/失效检测、别名与最近台词摘要，以及一键补全缺失音色。
 */
public final class RoleCastingStore {

    public static final int STATUS_OK = 0;
    public static final int STATUS_MISSING = 1;
    public static final int STATUS_INVALID = 2;
    public static final int STATUS_CLASH = 3;

    public static final class RoleRow {
        public String name = "";
        public String voiceId = "";
        public String resolvedVoiceId = "";
        public String voiceName = "";
        /** fix111：引擎/平台名单独展示，避免有的音色名带「火山翻译•」前缀、有的不带。 */
        public String engineLabel = "";
        public String group = "";
        public String gender = "";      // male / female / ""
        public String ageLabel = "";
        public String tags = "";
        public boolean available = false;
        public boolean missing = false;
        public boolean clash = false;
        /** fix134：非核心角色共享音色（有界复用，不再当撞音故障）。 */
        public boolean shared = false;
        /** fix134：人物表等级 male_lead / female_lead / major / minor（兼容 protagonist/supporting）。 */
        public String roleTier = "";
        public int evidence = 0;
        public String aliases = "";
        public String recentLine = "";
        public String genderGuess = "unknown";
        /** fix126：来自人物表/上次分析的主角标记，自动补音色时只有主角才优先拿主角槽。 */
        public boolean isProtagonist = false;
        public int status = STATUS_OK;
        public String statusLabel = "已绑定";
    }

    public static final class VoiceOption {
        public String id = "";
        public String name = "";
        public String engineLabel = "";
        public String group = "";
        public String gender = "";      // male / female / ""
        public String ageGroup = "";
        public String tags = "";
        public boolean isOnline = false;
        public boolean isNarration = false;
        public String searchText = "";

        public String subtitle() {
            StringBuilder sb = new StringBuilder();
            if (!TextUtils.isEmpty(engineLabel)) sb.append(engineLabel);
            if (!TextUtils.isEmpty(group)) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(group);
            }
            if (!TextUtils.isEmpty(gender)) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("female".equals(gender) ? "女声" : ("male".equals(gender) ? "男声" : gender));
            }
            if (!TextUtils.isEmpty(ageGroup)) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(ageGroup);
            }
            if (isOnline) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("在线");
            }
            return sb.toString();
        }
    }

    public static final class AutoBindResult {
        public int changed = 0;
        public int unresolved = 0;
    }

    private static final Set<String> sAliasSynced = Collections.synchronizedSet(new LinkedHashSet<String>());

    private RoleCastingStore() {}

    /**
     * fix111：宿主声音池里在线音色常把引擎名拼在显示名前面（「火山翻译•男童-云亦」「讯飞配音•老年孙憨厚」），
     * 离线音色又没有；这里统一剥掉前缀，引擎名改由 engineLabel 单独展示。
     */
    public static String cleanVoiceDisplayName(String rawName) {
        if (rawName == null) return "";
        String raw = rawName.trim();
        int sep = raw.indexOf('•');
        if (sep > 0 && sep < raw.length() - 1) {
            String prefix = raw.substring(0, sep).trim();
            if (!prefix.isEmpty() && prefix.length() <= 32) {
                raw = raw.substring(sep + 1).trim();
            }
        }
        return raw;
    }

    /** 从原始显示名（含「引擎•」）或音色 id 推断引擎名，取不到返回空串。 */
    public static String engineLabelFor(String voiceId, String rawName) {
        if (rawName != null) {
            String raw = rawName.trim();
            int sep = raw.indexOf('•');
            if (sep > 0 && sep < raw.length() - 1) {
                String prefix = raw.substring(0, sep).trim();
                if (!prefix.isEmpty() && prefix.length() <= 32) return prefix;
            }
        }
        String id = voiceId == null ? "" : voiceId.trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty()) return "";
        if (id.startsWith("xfpeiyin")) return "讯飞配音";
        if (id.startsWith("huoshan") || id.contains("volc")) return "火山翻译";
        if (id.startsWith("edgetts")) return "Edge";
        if (id.startsWith("bdotts")) return "BDoTTS";
        if (id.startsWith("bdetts")) return "字节离线";
        if (id.startsWith("microsoft") || id.startsWith("msctts")) return "微软离线";
        if (id.startsWith("xiaomi") || id.startsWith("xinghe")) return "小米";
        if (id.startsWith("bytedance")) return "字节在线";
        if (id.startsWith("http_aispeech")) return "爱吆语音";
        if (id.startsWith("sougou")) return "搜狗";
        if (id.startsWith("vivo")) return "vivo";
        if (id.startsWith("ggtrans")) return "Google";
        if (id.startsWith("baidu")) return "百度";
        // fix119：cloud_/自定义云端音色反查宿主真实引擎名（如“智谱 GLM-TTS”“Fish Audio”），
        // 查不到才退回宽泛的“云端”；其它未知 id 也先反查一次，避免显示“未知引擎”。
        String realEngine = "";
        try {
            realEngine = VoiceProbeSampler.engineNameOfVoice(voiceId);
        } catch (Throwable ignored) {}
        if (!realEngine.isEmpty()) return realEngine;
        if (id.startsWith("cloud_")) return "云端";
        return "";
    }

    public static String resolveSpeakerId(List<RoleTemplateHelper.SpeakerInfo> speakers, String voice) {
        if (speakers == null || voice == null) return "";
        String v = voice.trim();
        if (v.isEmpty()) return "";
        for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
            if (sp == null || sp.id == null) continue;
            if (sp.id.equals(v)) return sp.id;
        }
        String lower = v.toLowerCase(Locale.US);
        for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
            if (sp == null || sp.id == null || sp.name == null) continue;
            if (sp.name.trim().toLowerCase(Locale.US).equals(lower)
                    || (sp.name + " · " + sp.group).trim().equalsIgnoreCase(v)) return sp.id;
        }
        return "";
    }

    public static RoleTemplateHelper.SpeakerInfo findSpeaker(List<RoleTemplateHelper.SpeakerInfo> speakers, String voice) {
        String id = resolveSpeakerId(speakers, voice);
        if (id.isEmpty() || speakers == null) return null;
        for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
            if (sp != null && id.equals(sp.id)) return sp;
        }
        return null;
    }

    public static List<String> listBooks(Context ctx) {
        LinkedHashSet<String> books = new LinkedHashSet<>();
        if (ctx == null) return new ArrayList<>();
        String active = AudioPostProcessCallback.getActiveBookName(ctx);
        if (!active.isEmpty()) books.add(active);
        try {
            List<String> others = new ArrayList<>();
            for (String b : HostBridge.listBooks()) {
                if (!b.isEmpty() && !active.equals(b)) others.add(b);
            }
            Collections.sort(others);
            books.addAll(others);
        } catch (Throwable ignored) {}
        return new ArrayList<>(books);
    }

    public static String pickDefaultBook(Context ctx, String selected) {
        String s = AudioPostProcessCallback.cleanBookName(selected);
        if (!s.isEmpty()) return s;
        List<String> books = listBooks(ctx);
        return books.isEmpty() ? "" : books.get(0);
    }

    public static List<VoiceOption> listVoiceOptions(Context ctx) {
        List<VoiceOption> out = new ArrayList<>();
        if (ctx == null) return out;
        List<RoleTemplateHelper.SpeakerInfo> speakers = RoleTemplateHelper.loadAllSpeakers(ctx);
        if (speakers == null) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
            if (sp == null || sp.id == null || sp.id.isEmpty() || sp.isNarration) continue;
            if (!seen.add(sp.id)) continue;
            VoiceOption o = new VoiceOption();
            o.id = sp.id;
            String rawName = TextUtils.isEmpty(sp.name) ? sp.id : sp.name;
            o.engineLabel = engineLabelFor(sp.id, rawName);
            o.name = TextUtils.isEmpty(rawName) ? sp.id : cleanVoiceDisplayName(rawName);
            if (TextUtils.isEmpty(o.name)) o.name = sp.id;
            o.group = sp.group == null ? "" : sp.group;
            o.tags = sp.tags == null ? "" : sp.tags;
            o.isOnline = sp.isOnline;
            o.isNarration = sp.isNarration;
            VoiceAgeGender.Info vg = VoiceAgeGender.resolve(sp.name, sp.id, sp.group, sp.gender);
            o.gender = vg.hasGender() ? vg.gender : (sp.gender == null ? "" : sp.gender);
            o.ageGroup = sp.ageGroup == null ? "" : sp.ageGroup;
            o.searchText = (o.id + " " + o.name + " " + o.engineLabel + " " + o.group + " " + o.gender + " " + o.ageGroup + " " + o.tags)
                    .toLowerCase(Locale.ROOT);
            out.add(o);
        }
        Collections.sort(out, (a, b) -> {
            int c = a.group.compareToIgnoreCase(b.group);
            if (c != 0) return c;
            return a.name.compareToIgnoreCase(b.name);
        });
        return out;
    }

    public static List<RoleRow> listRoleRows(Context ctx, String book) {
        List<RoleRow> rows = new ArrayList<>();
        if (ctx == null) return rows;
        String cleanBook = AudioPostProcessCallback.cleanBookName(book);
        if (cleanBook.isEmpty()) return rows;
        Map<String, String> bindings = BookHealthChecker.loadBookBindings(cleanBook);
        List<RoleTemplateHelper.SpeakerInfo> speakers = RoleTemplateHelper.loadAllSpeakers(ctx);
        List<DialogueContextTracker.RecentSegment> recent = DialogueContextTracker.getRecentSegments();
        // fix126：旧版导入人物表没登记别名，这里补一次，主角别名不再各配一个临时随机声
        if (sAliasSynced.add(cleanBook)) {
            try { BookRoleScanner.syncSavedAliasesToTracker(ctx, cleanBook); } catch (Throwable ignored) {}
        }
        Map<String, BookRoleScanner.RoleMeta> roleMetas = BookRoleScanner.loadRoleMeta(ctx, cleanBook);

        for (Map.Entry<String, String> e : bindings.entrySet()) {
            RoleRow row = new RoleRow();
            row.name = e.getKey() == null ? "" : e.getKey().trim();
            String rawVoice = e.getValue() == null ? "" : e.getValue().trim();
            row.voiceId = rawVoice;
            row.missing = rawVoice.isEmpty();
            RoleTemplateHelper.SpeakerInfo sp = findSpeaker(speakers, rawVoice);
            row.available = sp != null;
            if (sp != null) {
                String sid = sp.id;
                row.voiceId = rawVoice;
                row.resolvedVoiceId = sid;
                String rawSpName = TextUtils.isEmpty(sp.name) ? sp.id : sp.name;
                row.engineLabel = engineLabelFor(sp.id, rawSpName);
                row.voiceName = cleanVoiceDisplayName(rawSpName);
                if (TextUtils.isEmpty(row.voiceName)) row.voiceName = sp.id;
                row.group = sp.group == null ? "" : sp.group;
                row.tags = sp.tags == null ? "" : sp.tags;
                VoiceAgeGender.Info vg = VoiceAgeGender.resolve(sp.name, sp.id, sp.group, sp.gender);
                row.gender = vg.hasGender() ? vg.gender : (sp.gender == null ? "" : sp.gender);
                switch (vg.age) {
                    case VoiceAgeGender.AGE_CHILD: row.ageLabel = "童声"; break;
                    case VoiceAgeGender.AGE_TEEN: row.ageLabel = "少年"; break;
                    case VoiceAgeGender.AGE_YOUNG: row.ageLabel = "青年"; break;
                    case VoiceAgeGender.AGE_MIDDLE: row.ageLabel = "中年"; break;
                    case VoiceAgeGender.AGE_ELDER: row.ageLabel = "老年"; break;
                    default: row.ageLabel = sp.ageGroup == null ? "" : sp.ageGroup;
                }
            } else {
                row.engineLabel = engineLabelFor(rawVoice, rawVoice);
                row.voiceName = cleanVoiceDisplayName(rawVoice);
            }
            List<String> aliases = DialogueContextTracker.getAliasesForRole(ctx, cleanBook, row.name);
            if (!aliases.isEmpty()) row.aliases = TextUtils.join("、", aliases);
            row.recentLine = findRecentLine(recent, cleanBook, row.name);
            row.genderGuess = BackgroundRoleAnalyzer.inferRoleGenderFromContext(
                    (row.recentLine == null ? "" : row.recentLine) + " " + (row.aliases == null ? "" : row.aliases), row.name);
            BookRoleScanner.RoleMeta rm = BookRoleScanner.findRoleMeta(roleMetas, row.name, null);
            if (rm != null) {
                if (!TextUtils.isEmpty(rm.gender)) row.genderGuess = rm.gender;
                row.isProtagonist = rm.isProtagonist();
                row.roleTier = TextUtils.isEmpty(rm.roleTier) ? (rm.importance == null ? "" : rm.importance) : rm.roleTier;
                row.evidence = rm.evidence;
            }
            if (!row.isProtagonist) {
                String probe = row.name == null ? "" : row.name;
                row.isProtagonist = probe.contains("主角") || probe.contains("男主") || probe.contains("女主");
            }
            if (row.isProtagonist) row.roleTier = "protagonist";
            rows.add(row);
        }
        // fix134：分级判定撞音。核心角色（男女主/高戏份主要角色）共用音色才算撞音；
        // 非核心角色之间共享同一音色是正常策略，标“共享”，不再报故障。
        Map<String, Integer> voiceRoleCount = new HashMap<>();
        for (RoleRow row : rows) {
            String key = voiceKey(row);
            if (!key.isEmpty()) voiceRoleCount.put(key, voiceRoleCount.getOrDefault(key, 0) + 1);
        }
        for (RoleRow row : rows) {
            String key = voiceKey(row);
            boolean dup = !key.isEmpty() && voiceRoleCount.getOrDefault(key, 0) > 1;
            boolean core = VoiceCastingPolicy.isCore(row);
            if (dup && core) {
                row.clash = true;
                row.shared = false;
            } else if (dup) {
                row.clash = false;
                row.shared = true;
            }
            if (row.missing) {
                row.status = STATUS_MISSING;
                row.statusLabel = "未绑定";
            } else if (!row.available) {
                row.status = STATUS_INVALID;
                row.statusLabel = "音色失效";
            } else if (row.clash) {
                row.status = STATUS_CLASH;
                row.statusLabel = "撞音";
            } else {
                row.status = STATUS_OK;
                row.statusLabel = row.shared ? "共享" : "已绑定";
            }
        }
        Collections.sort(rows, (a, b) -> {
            int sa = statusPriority(a.status), sb = statusPriority(b.status);
            if (sa != sb) return Integer.compare(sa, sb);
            return a.name.compareToIgnoreCase(b.name);
        });
        return rows;
    }

    private static String voiceKey(RoleRow row) {
        if (row == null) return "";
        String key = row.available && !TextUtils.isEmpty(row.resolvedVoiceId)
                ? row.resolvedVoiceId : row.voiceId;
        return key == null ? "" : key.trim();
    }

    private static int statusPriority(int status) {
        if (status == STATUS_MISSING) return 0;
        if (status == STATUS_INVALID) return 1;
        if (status == STATUS_CLASH) return 2;
        return 3;
    }

    private static String findRecentLine(List<DialogueContextTracker.RecentSegment> recent, String book, String role) {
        if (recent == null || recent.isEmpty()) return "";
        for (DialogueContextTracker.RecentSegment seg : recent) {
            if (seg == null) continue;
            if (!cleanEq(seg.book, book)) continue;
            if (!role.equals(DialogueContextTracker.stripBookPrefix(seg.role))) continue;
            String t = seg.text == null ? "" : seg.text.replace('\n', ' ').trim();
            if (t.length() > 42) t = t.substring(0, 42) + "…";
            return t;
        }
        return "";
    }

    private static boolean cleanEq(String a, String b) {
        String x = AudioPostProcessCallback.cleanBookName(a);
        String y = AudioPostProcessCallback.cleanBookName(b);
        return x.equals(y);
    }

    public static boolean bindRoleVoice(String book, String role, String oldVoice, String newVoice) {
        if (TextUtils.isEmpty(role) || TextUtils.isEmpty(newVoice)) return false;
        return BookHealthChecker.setBookVoice(book, role, oldVoice, newVoice);
    }

    public static boolean clearRoleVoice(String book, String role, String voice) {
        if (TextUtils.isEmpty(role) || TextUtils.isEmpty(voice)) return false;
        String prefix = AudioPostProcessCallback.formatBookGroupPrefix(book);
        if (prefix.isEmpty()) return false;
        boolean ok = HostBridge.deleteVoicePairNoVerify(prefix + "+" + role, voice);
        HostBridge.invalidateRoleMemoryCache();
        return ok;
    }

    /**
     * fix110：从用户当前勾选的声音池补音色；已有有效音色（含撞音）绝不动。
     * 不再直接从全部引擎音色里挑——必须受声音池约束，并复用 pickBalancedVoice 的主角槽/年龄/性别/防撞逻辑。
     */
    public static AutoBindResult autoBindMissing(Context ctx, String book) {
        AutoBindResult res = new AutoBindResult();
        if (ctx == null) return res;
        String cleanBook = AudioPostProcessCallback.cleanBookName(book);
        if (cleanBook.isEmpty()) return res;
        List<RoleRow> rows = listRoleRows(ctx, cleanBook);
        List<RoleTemplateHelper.SpeakerInfo> speakers = RoleTemplateHelper.loadAllSpeakers(ctx);
        if (speakers == null || speakers.isEmpty()) return res;
        List<BackgroundRoleAnalyzer.PoolVoice> pool = BackgroundRoleAnalyzer.loadPoolVoices(ctx);
        if (pool == null || pool.isEmpty()) return res;
        Set<String> used = new LinkedHashSet<>();
        Map<String, Integer> usage = new LinkedHashMap<>();
        // fix126：主角槽只能给真正的主角；旧逻辑按“未绑定+名字排序”谁在前谁拿主槽，
        // 导致配角抢走男主声、真正主角每次补全拿到不同普通男声（听感上主角音色乱跳/偶发女声）。
        Set<String> leadSlotUsedByGender = new LinkedHashSet<>();
        Set<String> protagonistDoneByGender = new LinkedHashSet<>();
        // fix134：核心角色音色受保护；非核心角色补全时优先复用非核心已占用的音色池
        Set<String> coreVoices = new LinkedHashSet<>();
        Set<String> nonCoreVoices = new LinkedHashSet<>();
        for (RoleRow row : rows) {
            if (!row.missing && row.available) {
                String sid = resolveSpeakerId(speakers, row.voiceId);
                if (!sid.isEmpty()) {
                    used.add(sid);
                    usage.put(sid, usage.getOrDefault(sid, 0) + 1);
                    if (VoiceCastingPolicy.isCore(row)) coreVoices.add(sid);
                    else nonCoreVoices.add(sid);
                    BackgroundRoleAnalyzer.PoolVoice pv = findPoolVoice(pool, sid);
                    if (pv != null && pv.isProtagonist) {
                        String g = pv.gender == null ? "" : pv.gender.toLowerCase(Locale.US);
                        if ("male".equals(g) || "female".equals(g)) {
                            leadSlotUsedByGender.add(g);
                            if (row.isProtagonist) protagonistDoneByGender.add(g);
                        }
                    }
                    if (row.isProtagonist) {
                        String g = row.genderGuess == null ? "" : row.genderGuess.toLowerCase(Locale.US);
                        if ("male".equals(g) || "female".equals(g)) protagonistDoneByGender.add(g);
                    }
                }
            }
        }
        List<RoleRow> pending = orderForAutoBind(rows);
        int strategy = BackgroundRoleAnalyzer.getVoicePoolStrategy(ctx);
        for (RoleRow row : pending) {
            String sample = (row.recentLine == null ? "" : row.recentLine) + " " + (row.aliases == null ? "" : row.aliases);
            String gender = "unknown".equals(row.genderGuess) ? "" : row.genderGuess;
            String age = BackgroundRoleAnalyzer.inferRoleAgeFromContext(sample, row.name);
            boolean preferProtagonist = row.isProtagonist && !gender.isEmpty()
                    && !leadSlotUsedByGender.contains(gender)
                    && !protagonistDoneByGender.contains(gender);
            String traits = VoiceTimbreAnalyzer.extractRoleTraits(row.name + " " + age);
            boolean allowShared = VoiceCastingPolicy.isExtra(row);
            String pickedId = pickVoiceIdFromPool(pool, strategy, gender, age, usage, used,
                    preferProtagonist, traits, allowShared, coreVoices, nonCoreVoices);
            if (pickedId.isEmpty()) {
                res.unresolved++;
                continue;
            }
            if (bindRoleVoice(cleanBook, row.name, row.missing ? null : row.voiceId, pickedId)) {
                res.changed++;
            } else {
                res.unresolved++;
            }
            if (row.isProtagonist) coreVoices.add(pickedId);
            else if (allowShared) nonCoreVoices.add(pickedId);
            if (row.isProtagonist && !gender.isEmpty()) protagonistDoneByGender.add(gender);
            BackgroundRoleAnalyzer.PoolVoice pickedPv = findPoolVoice(pool, pickedId);
            if (pickedPv != null && pickedPv.isProtagonist) {
                String g = pickedPv.gender == null ? "" : pickedPv.gender.toLowerCase(Locale.US);
                if ("male".equals(g) || "female".equals(g)) leadSlotUsedByGender.add(g);
            }
        }
        HostBridge.invalidateRoleMemoryCache();
        return res;
    }

    /** fix126：待补全角色里主角永远排最前，其余保持原有缺失优先/稳定顺序。 */
    static List<RoleRow> orderForAutoBind(List<RoleRow> rows) {
        List<RoleRow> pending = new ArrayList<>();
        if (rows != null) {
            for (RoleRow row : rows) {
                if (row != null && (row.missing || !row.available)) pending.add(row);
            }
        }
        Collections.sort(pending, (a, b) -> {
            int ra = autoBindRank(a);
            int rb = autoBindRank(b);
            if (ra != rb) return Integer.compare(ra, rb);
            return 0;
        });
        return pending;
    }

    private static int autoBindRank(RoleRow row) {
        if (row == null) return 3;
        if (row.isProtagonist) return 0;
        if ("minor".equalsIgnoreCase(row.roleTier)) return 2;
        return 1;
    }

    private static BackgroundRoleAnalyzer.PoolVoice findPoolVoice(List<BackgroundRoleAnalyzer.PoolVoice> pool, String id) {
        if (pool == null || id == null || id.isEmpty()) return null;
        for (BackgroundRoleAnalyzer.PoolVoice pv : pool) {
            if (pv != null && id.equals(pv.id)) return pv;
        }
        return null;
    }

    static void markLeadGenderIfProtagonist(List<BackgroundRoleAnalyzer.PoolVoice> pool, String voiceId,
                                            Set<String> leadGenderDone) {
        if (pool == null || voiceId == null || voiceId.isEmpty() || leadGenderDone == null) return;
        for (BackgroundRoleAnalyzer.PoolVoice pv : pool) {
            if (pv == null || !voiceId.equals(pv.id)) continue;
            if (pv.isProtagonist) {
                String g = pv.gender == null ? "" : pv.gender.toLowerCase(Locale.US);
                if ("male".equals(g) || "female".equals(g)) leadGenderDone.add(g);
            }
            return;
        }
    }

    /**
     * fix110：供 AnchorCastRunner 与「自动补全缺失音色」共用的选音色入口。
     * 只从传入的声音池 pool 中挑选，优先未使用音色；同一性别首个缺少主角角色优先主槽；
     * 实在无候选时才回退到已用音色，绝不绕回全量引擎音色表。
     */
    static String pickVoiceIdFromPool(List<BackgroundRoleAnalyzer.PoolVoice> pool, int strategy,
                                      String gender, String ageBucket, Map<String, Integer> usage,
                                      Set<String> used, boolean preferProtagonist, String roleTraits) {
        return pickVoiceIdFromPool(pool, strategy, gender, ageBucket, usage, used,
                preferProtagonist, roleTraits, false, null, null);
    }

    /**
     * fix134：支持“龙套共享池”。allowShared=true 时先在同性别/年龄的非核心已用音色里复用
     * （核心音色受 protectedVoices 保护，主角槽不共享）；混合策略下优先离线音色。
     * 共享候选缺失时再走原有“未使用音色优先”逻辑。
     */
    static String pickVoiceIdFromPool(List<BackgroundRoleAnalyzer.PoolVoice> pool, int strategy,
                                      String gender, String ageBucket, Map<String, Integer> usage,
                                      Set<String> used, boolean preferProtagonist, String roleTraits,
                                      boolean allowShared, Set<String> protectedVoices,
                                      Set<String> reusableVoices) {
        if (pool == null || pool.isEmpty()) return "";
        if (usage == null) usage = new LinkedHashMap<>();
        String g = ("male".equalsIgnoreCase(gender) || "female".equalsIgnoreCase(gender)) ? gender.toLowerCase(Locale.US) : "";
        String age = ageBucket == null ? "" : ageBucket;
        if (allowShared) {
            List<BackgroundRoleAnalyzer.PoolVoice> shared = new ArrayList<>();
            List<BackgroundRoleAnalyzer.PoolVoice> sharedOffline = new ArrayList<>();
            for (BackgroundRoleAnalyzer.PoolVoice pv : pool) {
                if (pv == null || pv.id == null || pv.id.isEmpty() || pv.isProtagonist) continue;
                if (protectedVoices != null && protectedVoices.contains(pv.id)) continue;
                boolean alreadyUsed = usage.getOrDefault(pv.id, 0) > 0
                        || (reusableVoices != null && reusableVoices.contains(pv.id));
                if (!alreadyUsed) continue;
                shared.add(pv);
                if (!pv.isOnline) sharedOffline.add(pv);
            }
            List<BackgroundRoleAnalyzer.PoolVoice> sharedChoice =
                    (strategy == 0 && !sharedOffline.isEmpty()) ? sharedOffline : shared;
            BackgroundRoleAnalyzer.PoolVoice pickedShared = null;
            if (!sharedChoice.isEmpty()) {
                pickedShared = BackgroundRoleAnalyzer.pickBalancedVoice(sharedChoice, g, age, usage, strategy, false, roleTraits);
                if (pickedShared == null && !age.isEmpty()) {
                    pickedShared = BackgroundRoleAnalyzer.pickBalancedVoice(sharedChoice, g, "", usage, strategy, false, roleTraits);
                }
            }
            if (pickedShared != null && pickedShared.id != null && !pickedShared.id.isEmpty()) {
                usage.put(pickedShared.id, usage.getOrDefault(pickedShared.id, 0) + 1);
                if (used != null) used.add(pickedShared.id);
                return pickedShared.id;
            }
        }
        List<BackgroundRoleAnalyzer.PoolVoice> available = new ArrayList<>();
        for (BackgroundRoleAnalyzer.PoolVoice pv : pool) {
            if (pv == null || pv.id == null || pv.id.isEmpty()) continue;
            if (used != null && used.contains(pv.id)) continue;
            available.add(pv);
        }
        BackgroundRoleAnalyzer.PoolVoice picked = null;
        boolean prefer = preferProtagonist && !g.isEmpty();
        if (!available.isEmpty()) {
            picked = BackgroundRoleAnalyzer.pickBalancedVoice(available, g, age, usage, strategy, prefer, roleTraits);
            if (picked == null && !age.isEmpty()) {
                picked = BackgroundRoleAnalyzer.pickBalancedVoice(available, g, "", usage, strategy, prefer, roleTraits);
            }
        }
        if (picked == null) {
            // 池子里的同性别音色都已用完或没有年龄匹配：允许复用已用音色，但仍只在声音池内兜底
            picked = BackgroundRoleAnalyzer.pickBalancedVoice(pool, g, age, usage, strategy, false, roleTraits);
            if (picked == null && !age.isEmpty()) {
                picked = BackgroundRoleAnalyzer.pickBalancedVoice(pool, g, "", usage, strategy, false, roleTraits);
            }
        }
        if (picked == null || picked.id == null || picked.id.isEmpty()) return "";
        usage.put(picked.id, usage.getOrDefault(picked.id, 0) + 1);
        if (used != null) used.add(picked.id);
        return picked.id;
    }

    private static RoleTemplateHelper.SpeakerInfo pickFallback(List<RoleTemplateHelper.SpeakerInfo> speakers,
                                                               String gender, Set<String> used) {
        RoleTemplateHelper.SpeakerInfo any = null;
        for (RoleTemplateHelper.SpeakerInfo sp : speakers) {
            if (sp == null || sp.id == null || sp.id.isEmpty() || sp.isNarration) continue;
            if (used != null && used.contains(sp.id)) continue;
            if (any == null) any = sp;
            String g = sp.gender == null ? "" : sp.gender.toLowerCase(Locale.US);
            if (!gender.isEmpty() && g.equals(gender)) return sp;
        }
        return any;
    }

    public static String guessGender(String name, String sample) {
        try {
            return BackgroundRoleAnalyzer.inferRoleGenderFromContext(sample == null ? "" : sample, name);
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    public static String guessAgeBucket(String name, String sample) {
        try {
            return BackgroundRoleAnalyzer.normalizeAgeBucket(
                    BackgroundRoleAnalyzer.inferRoleAgeFromContext(sample == null ? "" : sample, name));
        } catch (Throwable ignored) {
            return "young";
        }
    }

    public static int countStatus(List<RoleRow> rows, int status) {
        int n = 0;
        if (rows == null) return 0;
        for (RoleRow r : rows) if (r != null && r.status == status) n++;
        return n;
    }

    public static String buildSummary(List<RoleRow> rows) {
        int missing = countStatus(rows, STATUS_MISSING);
        int invalid = countStatus(rows, STATUS_INVALID);
        int clash = countStatus(rows, STATUS_CLASH);
        int ok = countStatus(rows, STATUS_OK);
        int shared = 0;
        if (rows != null) {
            for (RoleRow r : rows) if (r != null && r.shared) shared++;
        }
        return "共 " + (rows == null ? 0 : rows.size()) + " 个角色 · 已绑定 " + ok
                + " · 未绑定 " + missing + " · 失效 " + invalid + " · 撞音 " + clash
                + " · 龙套共享 " + shared;
    }
}
