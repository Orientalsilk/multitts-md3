package org.nobody.multitts.cloud;

import android.content.Context;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import org.nobody.multitts.cloud.core.CoreKernel;
import org.nobody.multitts.cloud.core.CorePreferences;
import org.nobody.multitts.cloud.core.EngineCatalog;
import org.nobody.multitts.cloud.core.RoleBindingStore;
import org.nobody.multitts.cloud.core.VoicePoolStore;

/**
 * 宿主混淆类反射防腐层（HostBridge）：
 * 统一收口对宿主混淆符号（Z6.o、R6.i、O6.j、Q6.b、Q6.c、K6.d 等）的反射访问与方法缓存，
 * 避免业务与 UI 类中散落大量重复的 Class.forName 调用，并提供运行期契约自检。
 */
public final class HostBridge {

    private static volatile Method cachedZ6oReload;
    private static volatile Method cachedR6iReload;
    private static volatile java.lang.reflect.Field cachedO6jCacheField;
    private static volatile Method cachedGuavaPut;
    private static volatile Method cachedGuavaGetIfPresent;
    private static volatile boolean roleCacheBackfilled = false;
    private static volatile Method cachedQ6bDelete;
    private static volatile Method cachedQ6cReload;
    private static volatile Method cachedQ6cSaveSpeakers;
    private static volatile long lastCoreSyncMs = 0L;
    private static volatile boolean hostPoolAvailable = false;
    private static volatile long lastEngineDeepTryMs = 0L;
    private static volatile long lastYamlEngineLoadMs = 0L;
    private static volatile long lastEngineSyncMs = 0L;
    private static volatile java.util.Map<String, String> lastHostRoleSnapshot = null;
    private static volatile String lastVoicePoolSignature = "";
    private static final long CORE_SYNC_INTERVAL_MS = 800L;
    private static final long ENGINE_SYNC_INTERVAL_MS = 5000L;

    private HostBridge() {
    }

    private static CoreKernel core(Context ctx) {
        try {
            if (ctx != null) return CoreKernel.ensure(ctx);
            return CoreKernel.get();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** fix117：在拿到应用上下文时把自有内核初始化，供无参入口使用。 */
    private static CoreKernel coreFromApp() {
        try {
            return core(resolveHostAppContext());
        } catch (Throwable ignored) {
            return CoreKernel.get();
        }
    }

    /**
     * 刷新宿主全局配置与引擎内存缓存（Z6.o.d() + R6.i.e()）。
     * fix118：宿主文件/DB 仍是输入源（file/voice、VoiceItem、VoicePair、O6.d），
     * 刷新顺序改为「先让宿主重载 → 再把宿主快照同步到 mt_core → 最后递增自有 generation」，
     * 解决 fix117 中宿主清空/改规则后 mt_core 旧数据“复活”的双真源脑裂。
     */
    public static void reloadHostCaches() {
        Context appCtx = resolveHostAppContext();
        try {
            Method m = cachedZ6oReload;
            if (m == null) {
                m = Class.forName("Z6.o").getMethod("d");
                cachedZ6oReload = m;
            }
            m.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            Method m = cachedR6iReload;
            if (m == null) {
                m = Class.forName("R6.i").getMethod("e");
                cachedR6iReload = m;
            }
            m.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        reloadVoicePoolCaches();
        try { VoiceProbeSampler.invalidateCache(); } catch (Throwable ignored) {}
        // fix118：宿主数据已重载完毕，强制把宿主当前表同步进自有内核（包括清空后的空表）。
        try {
            CoreKernel k = core(appCtx);
            if (k != null) {
                syncCoreFromHost(appCtx, true);
                CoreKernel.reloadAll();
            }
        } catch (Throwable ignored) {
        }
        // 顺手做一次角色库体检（10 分钟节流）：把历史坏正则修成安全值，
        // 否则一条名字带 * 的规则会让整批角色规则编译失败、朗读不切音色。
        try {
            if (appCtx != null) HostRoleDoctor.ensureHealthy(appCtx);
        } catch (Throwable ignored) {
        }
    }

    /**
     * fix118：宿主 → mt_core 同步阀。宿主界面/导入/恢复写的是 file/voice + Room + O6，
     * 只要这些表能读到（包括空表），就整表覆盖自有镜像；反射失败则保留自有数据不误清。
     * 非强制调用按 800ms 节流，避免每句话都扫声音池。
     */
    public static void syncCoreFromHost(Context ctx, boolean force) {
        CoreKernel k = core(ctx != null ? ctx : resolveHostAppContext());
        if (k == null) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastCoreSyncMs < CORE_SYNC_INTERVAL_MS) return;
        synchronized (HostBridge.class) {
            now = System.currentTimeMillis();
            if (!force && now - lastCoreSyncMs < CORE_SYNC_INTERVAL_MS) return;
            lastCoreSyncMs = now;
            java.util.List<String[]> hostEngines = syncEnginesFromHost(k, ctx);
            boolean poolSynced = syncVoicePoolFromHost(k, hostEngines);
            boolean rolesSynced = syncRoleBindingsFromHost(k);
            boolean rulesSynced = syncRoleRulesFromHost(k);
            if (!poolSynced) ensureCoreDataFallback(k, ctx);
            if (!rolesSynced && !k.roles().hasAny()) migrateVoicePairsToCore(k);
            if (!rulesSynced && !k.roleRules().hasAny()) migrateRoleRulesToCore(k);
        }
    }

    /** 强制入口：宿主页点“清空/重载/导入恢复”后由我们的桥接代码调用。 */
    public static void resyncCoreFromHost(Context ctx) {
        syncCoreFromHost(ctx, true);
    }

    /** 清空自有角色绑定缓存（宿主清空分配表时调用，防止 hasAny 残留导致旧绑定复活）。 */
    public static void clearCoreRoleBindings() {
        try {
            CoreKernel k = coreFromApp();
            if (k != null) k.roles().replaceAll(null);
        } catch (Throwable ignored) {}
    }

    /** 清空自有声音池镜像。 */
    public static void clearCoreVoicePool() {
        try {
            CoreKernel k = coreFromApp();
            if (k != null) {
                k.voicePool().clear();
                k.catalog().clearSpeakers();
            }
        } catch (Throwable ignored) {}
    }

    /** 清空自有角色规则镜像。 */
    public static void clearCoreRoleRules() {
        try {
            CoreKernel k = coreFromApp();
            if (k != null) k.roleRules().replaceAll(null);
        } catch (Throwable ignored) {}
    }

    /** fix120：常见引擎 code → 兜底显示名，宿主/K6.d 读取失败时也不再让引擎目录空着。 */
    private static String friendlyEngineName(String code) {
        if (code == null) return "";
        String c = code.trim();
        String low = c.toLowerCase(java.util.Locale.ROOT);
        if (low.startsWith("xfpeiyin")) return "讯飞配音";
        if (low.startsWith("volc") || low.contains("huoshan")) return "火山翻译";
        if (low.startsWith("bdotts")) return "字节跳动";
        if (low.startsWith("bdetts")) return "字节离线";
        if (low.startsWith("microsoft") || low.startsWith("msctts")) return "微软离线";
        if (low.startsWith("xiaomi") || low.startsWith("xinghe")) return "小米语音";
        if (low.startsWith("edgetts")) return "Edge";
        if (low.startsWith("bytedance")) return "字节在线";
        if (low.startsWith("baidu")) return "百度";
        if (low.startsWith("sogou")) return "搜狗TTS";
        if (low.startsWith("vivo")) return "vivo";
        if (low.startsWith("ggtrans")) return "Google";
        if (low.startsWith("http_aispeech")) return "爱吆语音";
        if (low.startsWith("cloud_dashscope") || low.startsWith("cloud_alibaba")) return "阿里云百炼";
        if (low.startsWith("cloud_mimo")) return "小米 MiMo";
        if (low.startsWith("cloud_fishaudio") || low.startsWith("cloud_fish")) return "Fish Audio";
        if (low.startsWith("cloud_azure")) return "微软 Azure";
        if (low.startsWith("cloud_polly")) return "Amazon Polly";
        if (low.startsWith("cloud_volcengine")) return "火山引擎";
        if (low.startsWith("cloud_gemini")) return "Google Gemini";
        if (low.startsWith("cloud_openai_compat")) return "OpenAI 兼容";
        if (low.startsWith("cloud_openai")) return "OpenAI";
        if (low.startsWith("cloud_")) return "云端引擎";
        return c;
    }

    /** fix120：读取宿主 K6.d 引擎表；反射/主线程 Room 查询失败时再试后台线程与 K6.d.a 缓存。 */
    private static Object readHostEngineListQuietly() {
        Object direct = null;
        try {
            direct = Class.forName("K6.d").getMethod("c").invoke(null);
        } catch (Throwable ignored) {}
        if (direct instanceof List && !((List<?>) direct).isEmpty()) return direct;
        // 缓存表 K6.d.a（WeakHashMap<code, Engine>）通常已经保存了当前引擎
        try {
            Object cache = Class.forName("K6.d").getField("a").get(null);
            if (cache instanceof java.util.Map) {
                java.util.ArrayList<Object> cached = new java.util.ArrayList<>();
                for (Object v : ((java.util.Map<?, ?>) cache).values()) {
                    if (v != null) cached.add(v);
                }
                if (!cached.isEmpty()) return cached;
            }
        } catch (Throwable ignored) {}
        // Room 在主线程可能拒绝查询：换后台线程再取一次（短超时，不阻塞太久）
        if ((direct == null || (direct instanceof List && ((List<?>) direct).isEmpty()))
                && System.currentTimeMillis() - lastEngineDeepTryMs > 5000L) {
            lastEngineDeepTryMs = System.currentTimeMillis();
            try {
                final Object[] box = new Object[1];
                Thread t = new Thread(() -> {
                    try { box[0] = Class.forName("K6.d").getMethod("c").invoke(null); }
                    catch (Throwable ignored) {}
                }, "mt-engine-sync");
                t.setDaemon(true);
                t.start();
                t.join(600L);
                if (box[0] instanceof List && !((List<?>) box[0]).isEmpty()) return box[0];
            } catch (Throwable ignored) {}
        }
        return direct;
    }

    private static void mergeYamlEngineNames(CoreKernel k, Context ctx) {
        if (k == null) return;
        if (System.currentTimeMillis() - lastYamlEngineLoadMs < 15000L) return;
        lastYamlEngineLoadMs = System.currentTimeMillis();
        try {
            android.content.Context c = ctx != null ? ctx : resolveHostAppContext();
            if (c == null) return;
            java.io.File filesDir = c.getApplicationContext() != null
                    ? c.getApplicationContext().getFilesDir() : c.getFilesDir();
            if (filesDir == null) return;
            java.util.Map<String, String> yaml = EngineNameAuthority.yamlEngineNames(filesDir);
            if (yaml == null || yaml.isEmpty()) return;
            for (java.util.Map.Entry<String, String> en : yaml.entrySet()) {
                if (en.getKey() == null || en.getKey().trim().isEmpty()) continue;
                String name = en.getValue() == null ? "" : en.getValue().trim();
                if (name.isEmpty()) continue;
                EngineCatalog.EngineRec exist = k.catalog().findEngine(en.getKey());
                String existName = exist == null || exist.name == null ? "" : exist.name.trim();
                boolean placeholder = existName.isEmpty()
                        || existName.equalsIgnoreCase("未知引擎")
                        || existName.equalsIgnoreCase("未知")
                        || existName.equalsIgnoreCase("云端")
                        || existName.equalsIgnoreCase(en.getKey().trim());
                if (exist == null || placeholder) {
                    k.catalog().putEngine(new EngineCatalog.EngineRec(en.getKey().trim(), name));
                }
            }
        } catch (Throwable ignored) {}
    }

    /** fix118/120：把宿主 K6.d 引擎表 + YAML 权威名同步进自有目录，绝不允许 engines=0。 */
    private static java.util.List<String[]> syncEnginesFromHost(CoreKernel k, Context ctx) {
        java.util.ArrayList<String[]> out = new java.util.ArrayList<>();
        long now = System.currentTimeMillis();
        if (k != null && !k.catalog().engines().isEmpty() && now - lastEngineSyncMs < ENGINE_SYNC_INTERVAL_MS) {
            for (EngineCatalog.EngineRec e : k.catalog().engines()) {
                if (e != null && e.code != null && !e.code.trim().isEmpty()) {
                    out.add(new String[]{e.code, e.name});
                }
            }
            return out;
        }
        lastEngineSyncMs = now;
        try {
            Object enginesObj = readHostEngineListQuietly();
            if (enginesObj instanceof List) {
                for (Object eng : (List<?>) enginesObj) {
                    if (eng == null) continue;
                    String code = null, name = "", type = "", param = "";
                    try {
                        Object v = eng.getClass().getField("code").get(eng);
                        if (v instanceof String) code = (String) v;
                    } catch (Throwable ignored) {}
                    try {
                        Object v = eng.getClass().getField("name").get(eng);
                        if (v instanceof String) name = (String) v;
                    } catch (Throwable ignored) {}
                    try {
                        Object v = eng.getClass().getField("type").get(eng);
                        if (v instanceof String) type = (String) v;
                    } catch (Throwable ignored) {}
                    try {
                        Object v = eng.getClass().getField("param").get(eng);
                        if (v instanceof String) param = (String) v;
                    } catch (Throwable ignored) {}
                    if (code == null || code.trim().isEmpty()) continue;
                    code = code.trim();
                    if (name == null || name.trim().isEmpty()) name = friendlyEngineName(code);
                    out.add(new String[]{code, name});
                    if (k != null) {
                        EngineCatalog.EngineRec rec = new EngineCatalog.EngineRec(code, name);
                        rec.type = type;
                        k.catalog().putEngine(rec);
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (k != null) {
            mergeYamlEngineNames(k, ctx);
            if (k.catalog().engines().isEmpty()) {
                // 最后兜底：先按本机 YAML 引擎名建目录，仍为空则至少从当前声音池已有 engineCode 建
                try {
                    java.util.Map<String, String> cached = EngineNameAuthority.cachedNames();
                    if (cached != null) {
                        for (java.util.Map.Entry<String, String> en : cached.entrySet()) {
                            if (en.getKey() != null && !en.getKey().trim().isEmpty()) {
                                k.catalog().putEngine(new EngineCatalog.EngineRec(
                                        en.getKey().trim(), en.getValue() == null ? friendlyEngineName(en.getKey()) : en.getValue()));
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            k.catalog().flush();
        }
        return out;
    }

    private static boolean matchesEngineCode(String voiceId, String code) {
        if (voiceId == null || code == null) return false;
        String id = voiceId.trim();
        String c = code.trim();
        if (c.isEmpty()) return false;
        if (id.equals(c) || id.startsWith(c + "_") || id.startsWith(c + ":")) return true;
        if (id.startsWith("cloud:")) {
            String bare = id.substring("cloud:".length());
            return bare.equals(c) || bare.startsWith(c + "_");
        }
        return false;
    }

    private static String extractCloudEngineCode(String voiceId) {
        if (voiceId == null) return "";
        String id = voiceId.trim();
        if (id.startsWith("cloud:")) id = id.substring("cloud:".length());
        if (!id.startsWith("cloud_")) return "";
        int second = id.indexOf('_', "cloud_".length());
        if (second > "cloud_".length()) {
            String code = id.substring(0, second);
            if (code.length() > "cloud_".length()) return code;
        }
        return id;
    }

    private static String resolveEngineCodeFromHost(String voiceId, java.util.List<String[]> engines, CoreKernel k) {
        if (voiceId == null) return "";
        if (engines != null) {
            for (String[] e : engines) {
                if (e != null && matchesEngineCode(voiceId, e[0])) return e[0];
            }
        }
        String cloudCode = extractCloudEngineCode(voiceId);
        if (!cloudCode.isEmpty()) {
            ensureEngineRecord(k, cloudCode, friendlyEngineName(cloudCode));
            return cloudCode;
        }
        // 先按常见音色 id 前缀快速兜底，避免每个离线音色都去扫宿主全部 Speaker 表
        String low = voiceId.trim().toLowerCase(java.util.Locale.ROOT);
        String guess = "";
        if (low.startsWith("xfpeiyin")) guess = "xfpeiyin";
        else if (low.startsWith("volc") || low.contains("huoshan")) guess = "volc_translate";
        else if (low.startsWith("bdotts")) guess = "bdotts";
        else if (low.startsWith("bdetts")) guess = "bdetts";
        else if (low.startsWith("microsoft") || low.startsWith("msctts")) guess = "microsoft";
        else if (low.startsWith("xiaomi") || low.startsWith("xinghe")) guess = "xiaomi";
        else if (low.startsWith("edgetts")) guess = "edgetts";
        else if (low.startsWith("bytedance")) guess = "bytedance";
        else if (low.startsWith("baidu")) guess = "baidu";
        if (!guess.isEmpty()) {
            ensureEngineRecord(k, guess, friendlyEngineName(guess));
            return guess;
        }
        try {
            Object eng = VoiceProbeSampler.engineOf(voiceId);
            if (eng != null) {
                Object code = eng.getClass().getField("code").get(eng);
                Object name = null;
                try { name = eng.getClass().getField("name").get(eng); } catch (Throwable ignored) {}
                if (code instanceof String && !((String) code).trim().isEmpty()) {
                    String c = ((String) code).trim();
                    ensureEngineRecord(k, c, name instanceof String && !((String) name).trim().isEmpty()
                            ? ((String) name).trim() : friendlyEngineName(c));
                    return c;
                }
            }
        } catch (Throwable ignored) {}
        return guess;
    }

    private static void ensureEngineRecord(CoreKernel k, String code, String name) {
        if (k == null || code == null || code.trim().isEmpty()) return;
        String c = code.trim();
        EngineCatalog.EngineRec exist = k.catalog().findEngine(c);
        if (exist == null) {
            k.catalog().putEngine(new EngineCatalog.EngineRec(c,
                    name == null || name.trim().isEmpty() ? friendlyEngineName(c) : name.trim()));
        } else if (exist.name == null || exist.name.trim().isEmpty()) {
            exist.name = name == null || name.trim().isEmpty() ? friendlyEngineName(c) : name.trim();
        }
    }

    private static void ensureEngineRecordsForSpeakers(CoreKernel k) {
        if (k == null) return;
        try {
            for (EngineCatalog.SpeakerRec s : k.catalog().speakers()) {
                if (s == null || s.engineCode == null || s.engineCode.trim().isEmpty()) continue;
                ensureEngineRecord(k, s.engineCode, friendlyEngineName(s.engineCode));
            }
            k.catalog().flush();
        } catch (Throwable ignored) {}
    }

    private static final class HostPoolSnapshot {
        boolean accessible;
        boolean complete;
        java.util.List<VoicePoolStore.Entry> entries = new java.util.ArrayList<>();
    }

    private static java.util.List<?> snapshotList(java.util.List<?> src) throws Exception {
        Throwable last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                return new java.util.ArrayList<Object>(src);
            } catch (Throwable t) {
                last = t;
            }
        }
        if (last instanceof Exception) throw (Exception) last;
        throw new IllegalStateException("host list unstable", last);
    }

    private static java.util.List<java.util.Map.Entry<?, ?>> snapshotEntries(java.util.Map<?, ?> map) throws Exception {
        Throwable last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                java.util.ArrayList<java.util.Map.Entry<?, ?>> out = new java.util.ArrayList<>();
                for (java.util.Map.Entry<?, ?> en : map.entrySet()) {
                    out.add(en);
                }
                return out;
            } catch (Throwable t) {
                last = t;
            }
        }
        if (last instanceof Exception) throw (Exception) last;
        throw new IllegalStateException("host map unstable", last);
    }

    private static HostPoolSnapshot readHostVoicePoolSnapshot() {
        HostPoolSnapshot snap = new HostPoolSnapshot();
        try {
            Class<?> o6j = Class.forName("O6.j");
            for (String fn : new String[]{"g", "f"}) {
                Object mObj;
                try {
                    mObj = o6j.getField(fn).get(null);
                } catch (Throwable ignored) {
                    continue;
                }
                if (!(mObj instanceof java.util.Map)) continue;
                snap.accessible = true;
                java.util.List<java.util.Map.Entry<?, ?>> entries = snapshotEntries((java.util.Map<?, ?>) mObj);
                for (java.util.Map.Entry<?, ?> en : entries) {
                    if (!(en.getValue() instanceof List)) continue;
                    java.util.List<?> items = snapshotList((List<?>) en.getValue());
                    String rawG = en.getKey() == null ? "" : String.valueOf(en.getKey());
                    for (Object item : items) {
                        if (item == null) continue;
                        String id = null, name = "", group = rawG;
                        boolean active = true;
                        try {
                            Object v = item.getClass().getField("value").get(item);
                            if (v instanceof String) id = (String) v;
                        } catch (Throwable ignored) {}
                        try {
                            Object v = item.getClass().getField("name").get(item);
                            if (v instanceof String) name = (String) v;
                        } catch (Throwable ignored) {}
                        try {
                            Object v = item.getClass().getField("group").get(item);
                            if (v instanceof String && !((String) v).isEmpty()) group = (String) v;
                        } catch (Throwable ignored) {}
                        try {
                            Object v = item.getClass().getField("activate").get(item);
                            if (v instanceof Boolean) active = (Boolean) v;
                        } catch (Throwable ignored) {}
                        if (id != null && !id.trim().isEmpty()) {
                            snap.entries.add(new VoicePoolStore.Entry(id.trim(), name, group, active));
                        }
                    }
                }
            }
            snap.complete = true;
        } catch (Throwable ignored) {
            // 宿主 Map/List 正在被另一线程修改时放弃本轮快照，绝不能拿半截列表覆盖内核
            snap.complete = false;
        }
        return snap;
    }

    private static String voicePoolSignature(java.util.List<VoicePoolStore.Entry> list) {
        java.util.ArrayList<String> rows = new java.util.ArrayList<>();
        if (list != null) {
            for (VoicePoolStore.Entry e : list) {
                if (e == null) continue;
                rows.add((e.group == null ? "" : e.group) + "\u0001" + e.id + "\u0001"
                        + (e.name == null ? "" : e.name) + "\u0001" + (e.enabled ? "1" : "0"));
            }
        }
        java.util.Collections.sort(rows);
        StringBuilder sb = new StringBuilder();
        for (String r : rows) sb.append(r).append('\u0002');
        return sb.toString();
    }

    private static boolean syncVoicePoolFromHost(CoreKernel k, java.util.List<String[]> hostEngines) {
        if (k == null) return false;
        HostPoolSnapshot snap = readHostVoicePoolSnapshot();
        if (!snap.complete) {
            // 保留上一次成功的宿主可读状态，临时并发异常不改写旧池
            return false;
        }
        hostPoolAvailable = snap.accessible;
        if (!snap.accessible) return false;
        java.util.ArrayList<VoicePoolStore.Entry> list = new java.util.ArrayList<>(snap.entries);
        String sig = voicePoolSignature(list);
        boolean unchanged = sig.equals(lastVoicePoolSignature)
                && k.voicePool().hasAny() == !list.isEmpty()
                && k.catalog().speakers().size() == list.size();
        if (unchanged) return true;
        k.voicePool().replaceAll(list);
        java.util.ArrayList<EngineCatalog.SpeakerRec> speakers = new java.util.ArrayList<>();
        java.util.Map<String, EngineCatalog.SpeakerRec> oldById = new java.util.LinkedHashMap<>();
        try {
            for (EngineCatalog.SpeakerRec old : k.catalog().speakers()) oldById.put(old.id, old);
        } catch (Throwable ignored) {}
        for (VoicePoolStore.Entry e : list) {
            EngineCatalog.SpeakerRec old = oldById.get(e.id);
            String engineCode = old != null ? old.engineCode : "";
            if (engineCode == null || engineCode.isEmpty()) {
                engineCode = resolveEngineCodeFromHost(e.id, hostEngines, k);
            }
            EngineCatalog.SpeakerRec s = new EngineCatalog.SpeakerRec(e.id, e.name, engineCode, e.group);
            s.enabled = e.enabled;
            if (old != null) {
                s.gender = old.gender;
                s.ageGroup = old.ageGroup;
                s.online = old.online;
                s.sampleRate = old.sampleRate;
                s.type = old.type;
            }
            speakers.add(s);
        }
        k.catalog().replaceAllSpeakersPreserving(speakers);
        ensureEngineRecordsForSpeakers(k);
        lastVoicePoolSignature = sig;
        try { BackgroundRoleAnalyzer.invalidatePoolSnapshot(); } catch (Throwable ignored) {}
        return true;
    }

    private static boolean syncRoleBindingsFromHost(CoreKernel k) {
        if (k == null) return false;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (!(res instanceof List)) return false;
            java.util.LinkedHashMap<String, String> map = new java.util.LinkedHashMap<>();
            for (Object item : (List<?>) res) {
                if (item == null) continue;
                String p = (String) vpCls.getField("person").get(item);
                String v = (String) vpCls.getField("voice").get(item);
                if (p != null && v != null && !p.trim().isEmpty() && !v.trim().isEmpty()) {
                    map.put(p.trim(), v.trim());
                }
            }
            synchronized (HostBridge.class) {
                java.util.Map<String, String> prev = lastHostRoleSnapshot;
                if (prev == null) {
                    // 进程内首次同步：宿主 VoicePair 是持久化源，整表镜像进内核
                    k.roles().replaceAll(map);
                    lastHostRoleSnapshot = new java.util.LinkedHashMap<>(map);
                    return true;
                }
                // 后续同步只做“相对上次宿主快照的差量合并”：
                // 1) 宿主新改/新增的条目 → 应用到内核；
                // 2) 宿主机删掉的条目 → 仅当内核值仍是旧快照值时才删，保护刚写入但宿主持久化滞后的本地绑定。
                boolean changed = false;
                for (java.util.Map.Entry<String, String> e : map.entrySet()) {
                    String key = e.getKey();
                    String newVal = e.getValue();
                    String oldVal = prev.get(key);
                    if (oldVal == null || !oldVal.equals(newVal)) {
                        k.roles().put(key, newVal);
                        changed = true;
                    }
                }
                for (java.util.Map.Entry<String, String> e : prev.entrySet()) {
                    String key = e.getKey();
                    if (map.containsKey(key)) continue;
                    String oldVal = e.getValue();
                    String cur = k.roles().get(key);
                    if (cur == null || cur.equals(oldVal)) {
                        if (k.roles().remove(key) != null) changed = true;
                    }
                }
                if (changed) {
                    try { DialogueContextTracker.invalidateVoicePairCache(); } catch (Throwable ignored) {}
                }
                lastHostRoleSnapshot = new java.util.LinkedHashMap<>(map);
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean syncRoleRulesFromHost(CoreKernel k) {
        if (k == null) return false;
        try {
            Object listObj = Class.forName("O6.d").getField("k").get(null);
            if (!(listObj instanceof List)) return false;
            java.util.ArrayList<org.nobody.multitts.cloud.core.RoleRuleStore.Rule> list = new java.util.ArrayList<>();
            for (Object rc : (List<?>) listObj) {
                if (rc == null) continue;
                String name = readStr(rc, "name", "role", "person", "title", "rule");
                String voice = readStr(rc, "speakerId", "speakerName");
                String regex = readStr(rc, "regex", "pattern");
                boolean active = readBool(rc, "activate", true);
                boolean isAbs = readBool(rc, "isAbstract", false);
                if ((name == null || name.isEmpty()) && (regex == null || regex.isEmpty())) continue;
                if (regex == null || regex.isEmpty()) {
                    for (Field f : rc.getClass().getDeclaredFields()) {
                        if (f.getType() != String.class) continue;
                        try {
                            f.setAccessible(true);
                            String val = (String) f.get(rc);
                            if (val == null) continue;
                            String t = val.trim();
                            if (t.length() > 6 && !t.equals(voice) && !t.equals(name)
                                    && (t.contains("|") || t.contains("(") || t.contains("["))) {
                                regex = t;
                                break;
                            }
                        } catch (Throwable ignored) {}
                    }
                }
                org.nobody.multitts.cloud.core.RoleRuleStore.Rule r =
                        new org.nobody.multitts.cloud.core.RoleRuleStore.Rule(
                                name == null ? "" : name,
                                voice == null || voice.isEmpty() ? "HOST_MANUAL" : voice,
                                regex == null ? "" : regex, isAbs);
                r.enabled = active;
                list.add(r);
            }
            k.roleRules().replaceAll(list);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 重建宿主声音池启用列表（O6.j.c() 从 O6.j.f 重建 O6.j.g），并重置脏标记数组与角色缓存。
     * 注意：绝不能调用 O6.j.j()，因为 O6.j.j() 是“清空数据库表并把内存 O6.j.f 写回数据库”。
     */
    public static void reloadVoicePoolCaches() {
        try {
            Class<?> o6j = Class.forName("O6.j");
            try { o6j.getMethod("c").invoke(null); } catch (Throwable ignored) {}
            try { o6j.getMethod("m").invoke(null); } catch (Throwable ignored) {}
            try {
                Object dirty = o6j.getField("c").get(null);
                if (dirty instanceof boolean[]) {
                    java.util.Arrays.fill((boolean[]) dirty, true);
                }
            } catch (Throwable ignored) {}
            // 绝不调用 O6.j.d.invalidateAll()：会清空内存分配表（并在未修补宿主上触发 O6.h 删库），
            // 仅安全刷新本地 DialogueContextTracker 缓存。
            invalidateRoleMemoryCache();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            CoreKernel k = coreFromApp();
            if (k != null) syncCoreFromHost(resolveHostAppContext(), false);
        } catch (Throwable ignored) {
        }
    }

    /**
     * fix116：自有角色映射的音色可用性校验不再只认宿主 Q6.b 数据库。
     * 宿主 DB 偶发查空/缓存未重载时，只要 O6.j 内存声音池里仍有该音色，就允许继续使用，
     * 避免整本书的自有角色绑定因为宿主查找失败被判定成 dead voice 清掉。
     */
    public static boolean isVoiceAvailable(Context ctx, String voice) {
        if (voice == null || voice.trim().isEmpty()) return false;
        String key = voice.trim();
        // fix117：自有声音池 / Speaker 目录优先，宿主表只在未命中时兜底。
        CoreKernel k = core(ctx);
        if (k != null) {
            syncCoreFromHost(ctx, false);
            ensureCoreDataFallback(k, ctx);
            if (k.voicePool().isAvailable(key)) return true;
            if (k.catalog().hasVoice(key)) return true;
        }
        // 1) 宿主 Speaker 数据库（兼容旧数据，最权威兜底）
        try {
            Object spk = Class.forName("Q6.b").getMethod("b", String.class).invoke(null, key);
            if (spk != null) return true;
        } catch (Throwable ignored) {}
        // 2) 宿主内存声音池 O6.j.f/g（安全快照，避免并发修改时无锁遍历 HashMap）
        try {
            HostPoolSnapshot snap = readHostVoicePoolSnapshot();
            if (snap.complete) {
                for (VoicePoolStore.Entry e : snap.entries) {
                    if (e != null && key.equals(e.id)) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static Object getRoleMemoryCache() {
        try {
            java.lang.reflect.Field f = cachedO6jCacheField;
            if (f == null) {
                f = Class.forName("O6.j").getField("d");
                cachedO6jCacheField = f;
            }
            return f.get(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    /**
     * 同步读取宿主角色记忆缓存（O6.j.d）当前命中值。
     */
    public static String getRoleMemoryCacheIfPresent(Object key) {
        if (key == null) return null;
        CoreKernel k = coreFromApp();
        if (k != null) {
            syncCoreFromHost(resolveHostAppContext(), false);
            String own = k.roles().get(String.valueOf(key));
            if (own != null && !own.isEmpty()) return own;
        }
        Object memCache = getRoleMemoryCache();
        if (memCache == null) return null;
        try {
            Method get = cachedGuavaGetIfPresent;
            if (get == null) {
                get = Class.forName("com.google.common.cache.Cache").getMethod("getIfPresent", Object.class);
                cachedGuavaGetIfPresent = get;
            }
            Object val = get.invoke(memCache, key);
            return val instanceof String ? (String) val : null;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static volatile boolean roleCacheBackfillInProgress = false;

    public static boolean isRoleCacheBackfilled() {
        return roleCacheBackfilled;
    }

    /**
     * 从 VoicePair 表把尚未进入 O6.j.d 的角色映射补回宿主内存缓存（O6.j.d 最大容量由 O6/j.smali 初始化保证 >= 1000）。
     * 采用可重试状态机：仅当全部有效条目成功写入并核对存在后才标记完成；任何异常均保持未完成以便后续重试。
     */
    public static void ensureRoleCacheCapacity(Context ctx, int minCapacity) {
        if (roleCacheBackfilled || roleCacheBackfillInProgress) return;
        Context appCtx = ctx != null ? ctx : resolveHostAppContext();
        Object memCache = getRoleMemoryCache();
        if (memCache == null) return;
        synchronized (HostBridge.class) {
            if (roleCacheBackfilled || roleCacheBackfillInProgress) return;
            roleCacheBackfillInProgress = true;
            try {
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                java.util.Map<String, String> expected = new java.util.LinkedHashMap<>();
                CoreKernel k = core(appCtx);
                boolean fromCore = false;
                if (k != null && k.roles().hasAny()) {
                    // 自有角色表是最近一次写入的结果（含尚未完成宿主落盘/缓存的条目），优先用它回填 O6.j.d
                    for (java.util.Map.Entry<String, String> e : k.roles().snapshot().entrySet()) {
                        if (e.getKey() != null && !e.getKey().isEmpty()
                                && e.getValue() != null && !e.getValue().isEmpty()) {
                            expected.put(e.getKey(), e.getValue());
                        }
                    }
                    fromCore = !expected.isEmpty();
                }
                if (!fromCore) {
                    Object res = vpCls.getMethod("load").invoke(null);
                    if (!(res instanceof List)) return;
                    for (Object item : (List<?>) res) {
                        if (item == null) continue;
                        String p = (String) vpCls.getField("person").get(item);
                        String v = (String) vpCls.getField("voice").get(item);
                        if (p != null && !p.isEmpty() && v != null && !v.isEmpty()) {
                            expected.put(p, v);
                        }
                    }
                }
                if (expected.isEmpty()) return;
                Method put = cachedGuavaPut;
                if (put == null) {
                    put = Class.forName("com.google.common.cache.Cache").getMethod("put", Object.class, Object.class);
                    cachedGuavaPut = put;
                }
                Method getIfPresent = cachedGuavaGetIfPresent;
                if (getIfPresent == null) {
                    getIfPresent = Class.forName("com.google.common.cache.Cache").getMethod("getIfPresent", Object.class);
                    cachedGuavaGetIfPresent = getIfPresent;
                }
                for (java.util.Map.Entry<String, String> e : expected.entrySet()) {
                    String p = e.getKey();
                    String v = e.getValue();
                    Object cur = getIfPresent.invoke(memCache, p);
                    if (cur == null || !v.equals(String.valueOf(cur))) {
                        put.invoke(memCache, p, v);
                    }
                }
                java.util.Map<String, String> actual = new java.util.HashMap<>();
                for (String key : expected.keySet()) {
                    Object cur = getIfPresent.invoke(memCache, key);
                    if (cur != null) {
                        actual.put(key, String.valueOf(cur));
                    }
                }
                if (verifyBackfillValues(expected, actual)) {
                    roleCacheBackfilled = true;
                }
            } catch (Throwable ignored) {
                roleCacheBackfilled = false;
            } finally {
                roleCacheBackfillInProgress = false;
            }
        }
    }

    /** fix81：严格校验回填结果——不仅检查键存在，还必须校验缓存值与 VoicePair 持久化源完全一致。 */
    public static boolean verifyBackfillValues(java.util.Map<String, String> expected,
                                               java.util.Map<String, String> actual) {
        if (expected == null || expected.isEmpty() || actual == null) return false;
        for (java.util.Map.Entry<String, String> e : expected.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || k.isEmpty() || v == null || v.isEmpty()) continue;
            if (!v.equals(actual.get(k))) return false;
        }
        return true;
    }

    /** fix82：将持久化源 dbSnapshot 同步到 memCache（缺失或值不一致均覆盖），并回读校验非空且键值全等。 */
    public static boolean backfillMap(java.util.Map<String, String> dbSnapshot,
                                      java.util.Map<String, String> memCache) {
        if (dbSnapshot == null || dbSnapshot.isEmpty() || memCache == null) return false;
        java.util.Map<String, String> expected = new java.util.LinkedHashMap<>();
        for (java.util.Map.Entry<String, String> e : dbSnapshot.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || k.isEmpty() || v == null || v.isEmpty()) continue;
            expected.put(k, v);
            String cur = memCache.get(k);
            if (cur == null || !v.equals(cur)) {
                memCache.put(k, v);
            }
        }
        return verifyBackfillValues(expected, memCache);
    }

    public static synchronized void putRoleMemoryCache(Object key, Object value) {
        if (key == null || value == null) return;
        String ks = String.valueOf(key);
        String vs = String.valueOf(value);
        CoreKernel k = coreFromApp();
        if (k != null) {
            k.roles().put(ks, vs);
        }
        // 宿主持久化成功后才更新“上次宿主快照”，失败时保留旧快照，
        // 下一轮 syncRoleBindingsFromHost 看到宿主仍是旧值时不会擦掉刚写入的自有绑定。
        boolean hostOk = persistLegacyVoicePair(ks, vs);
        if (hostOk) {
            java.util.Map<String, String> prev = lastHostRoleSnapshot;
            if (prev != null) {
                java.util.LinkedHashMap<String, String> next = new java.util.LinkedHashMap<>(prev);
                next.put(ks, vs);
                lastHostRoleSnapshot = next;
            }
        }
        ensureRoleCacheCapacity(coreFromApp() != null && k != null ? resolveHostAppContext() : null, 500);
        Object memCache = getRoleMemoryCache();
        if (memCache != null) {
            try {
                Method put = cachedGuavaPut;
                if (put == null) {
                    put = Class.forName("com.google.common.cache.Cache").getMethod("put", Object.class, Object.class);
                    cachedGuavaPut = put;
                }
                put.invoke(memCache, key, value);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        DialogueContextTracker.invalidateVoicePairCache();
    }

    /**
     * 安全清空角色缓存：
     * 绝不调用 O6.j.d.invalidateAll()，因为 Guava invalidateAll 会对所有缓存键触发
     * RemovalListener(O6.h) -> VoicePair.delete(key) 清空整张分配表；
     * 仅刷新本地 DialogueContextTracker 缓存。
     */
    public static void invalidateRoleMemoryCache() {
        DialogueContextTracker.invalidateVoicePairCache();
    }

    public static void invalidateRoleMemoryCacheKey(Object key) {
        if (key == null) return;
        CoreKernel k = coreFromApp();
        if (k != null) {
            k.roles().remove(String.valueOf(key));
        }
        Object memCache = getRoleMemoryCache();
        if (memCache != null) {
            try {
                Method inv = Class.forName("com.google.common.cache.Cache").getMethod("invalidate", Object.class);
                inv.invoke(memCache, key);
            } catch (Throwable ignored) {}
        }
        DialogueContextTracker.invalidateVoicePairCache();
    }

    /**
     * 尝试从宿主 VoicePair 表删除指定角色映射，并通过重载确认是否已实际移除。
     */
    public static synchronized boolean deleteVoicePairNoVerify(String personKey, String voiceId) {
        if (personKey == null || personKey.isEmpty()) return false;
        CoreKernel k = coreFromApp();
        boolean ownRemoved = false;
        if (k != null) {
            ownRemoved = k.roles().removeMatching(personKey, voiceId);
        }
        try {
            mirrorDeleteLegacyVoicePair(personKey, voiceId);
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object targetObj = null;
            if (voiceId != null) {
                try {
                    targetObj = vpCls.getConstructor(String.class, String.class).newInstance(personKey, voiceId);
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
            boolean invoked = false;
            String[] objMethods = {"delete", "remove", "del"};
            if (targetObj != null) {
                for (String mn : objMethods) {
                    try {
                        Method m = vpCls.getMethod(mn, vpCls);
                        m.invoke(null, targetObj);
                        invoked = true;
                        break;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
            if (!invoked) {
                for (String mn : objMethods) {
                    try {
                        Method m = vpCls.getMethod(mn, String.class);
                        m.invoke(null, personKey);
                        invoked = true;
                        break;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
            boolean stillExists = false;
            if (invoked) {
                try {
                    Object res = vpCls.getMethod("load").invoke(null);
                    if (res instanceof List) {
                        for (Object item : (List<?>) res) {
                            if (item == null) continue;
                            Object p = vpCls.getField("person").get(item);
                            if (personKey.equals(p)) {
                                stillExists = true;
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (!invoked || stillExists) {
                try {
                    Object res = vpCls.getMethod("load").invoke(null);
                    if (res instanceof List) {
                        java.util.ArrayList<Object> kept = new java.util.ArrayList<>();
                        boolean removedAny = false;
                        for (Object item : (List<?>) res) {
                            if (item == null) continue;
                            Object p = vpCls.getField("person").get(item);
                            if (personKey.equals(p)) {
                                removedAny = true;
                                continue;
                            }
                            kept.add(item);
                        }
                        if (removedAny) {
                            vpCls.getMethod("save", List.class).invoke(null, kept);
                            try {
                                Object dirty = Class.forName("O6.j").getField("c").get(null);
                                if (dirty instanceof boolean[]) {
                                    java.util.Arrays.fill((boolean[]) dirty, true);
                                }
                            } catch (Throwable ignored) {}
                            invoked = true;
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (invoked) {
                invalidateRoleMemoryCacheKey(personKey);
                java.util.Map<String, String> prev = lastHostRoleSnapshot;
                if (prev != null && prev.containsKey(personKey)) {
                    java.util.LinkedHashMap<String, String> next = new java.util.LinkedHashMap<>(prev);
                    next.remove(personKey);
                    lastHostRoleSnapshot = next;
                }
            }
            return ownRemoved || invoked;
        } catch (Throwable ignored) {
            return ownRemoved;
        }
    }

    /** 列出某本书已经绑定的角色名（不含 《书名》+ 前缀），给纠正弹窗做候选。 */
    public static java.util.List<String> listBookRoles(String bookName) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String cleanBook = AudioPostProcessCallback.cleanBookName(bookName);
        if (cleanBook.isEmpty()) return out;
        CoreKernel k = coreFromApp();
        if (k != null) {
            out.addAll(k.roles().listRoleNamesForBook(cleanBook));
            if (!out.isEmpty()) return out;
        }
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof java.util.List) {
                for (Object item : (java.util.List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    if (p == null) continue;
                    if (cleanBook.equals(AudioPostProcessCallback.extractBookNameFromPersonKey(p))) {
                        String name = AudioPostProcessCallback.stripBookPrefix(p);
                        if (name != null && !name.trim().isEmpty() && !out.contains(name.trim())) {
                            out.add(name.trim());
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static int deleteBookVoicePairs(Context ctx, String bookName) {
        String cleanBook = AudioPostProcessCallback.cleanBookName(bookName);
        if (cleanBook.isEmpty()) return 0;
        int removed = 0;
        CoreKernel k = core(ctx);
        if (k != null) {
            removed += k.roles().removeBook(cleanBook);
        }
        int legacyRemoved = 0;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    String v = (String) vpCls.getField("voice").get(item);
                    if (p == null) continue;
                    if (cleanBook.equals(AudioPostProcessCallback.extractBookNameFromPersonKey(p))) {
                        if (deleteVoicePairNoVerify(p, v)) legacyRemoved++;
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (k == null) removed = legacyRemoved;
        DialogueContextTracker.invalidateVoicePairCache();
        return removed;
    }

    /**
     * fix117：自有角色绑定快照，Person/Voice 二元组；有自有角色表时不再反射宿主 VoicePair。
     */
    public static java.util.List<String[]> loadAllVoicePairs() {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        CoreKernel k = coreFromApp();
        if (k != null) {
            syncCoreFromHost(resolveHostAppContext(), false);
            for (java.util.Map.Entry<String, String> e : k.roles().snapshot().entrySet()) {
                out.add(new String[]{e.getKey(), e.getValue()});
            }
            if (!out.isEmpty()) return out;
        }
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    String v = (String) vpCls.getField("voice").get(item);
                    if (p != null && v != null && !p.isEmpty() && !v.isEmpty()) out.add(new String[]{p, v});
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** 列出所有书名（来自自有角色绑定，兼容回退宿主表）。 */
    public static java.util.List<String> listBooks() {
        java.util.List<String> out = new java.util.ArrayList<>();
        CoreKernel k = coreFromApp();
        if (k != null) {
            syncCoreFromHost(resolveHostAppContext(), false);
            out.addAll(k.roles().listBooks());
        }
        if (!out.isEmpty()) return out;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    String p = (String) vpCls.getField("person").get(item);
                    String b = AudioPostProcessCallback.extractBookNameFromPersonKey(p);
                    if (b != null && !b.isEmpty() && !out.contains(b)) out.add(b);
                }
            }
        } catch (Throwable ignored) {}
        java.util.Collections.sort(out);
        return out;
    }

    /**
     * fix117：自有角色规则快照（RoleRuleStore）；首次为空时从宿主 O6.d.k 迁移一次。
     * 返回 name/speakerId/regex/isAbstract 的列表。
     */
    public static java.util.List<org.nobody.multitts.cloud.core.RoleRuleStore.Rule> loadAllRoleRules() {
        java.util.List<org.nobody.multitts.cloud.core.RoleRuleStore.Rule> out =
                new java.util.ArrayList<>();
        CoreKernel k = coreFromApp();
        if (k != null) {
            syncCoreFromHost(resolveHostAppContext(), false);
            out.addAll(k.roleRules().all());
        }
        if (!out.isEmpty()) return out;
        try {
            Object listObj = Class.forName("O6.d").getField("k").get(null);
            if (listObj instanceof List) {
                for (Object rc : (List<?>) listObj) {
                    if (rc == null) continue;
                    boolean active = readBool(rc, "activate", true);
                    boolean isAbs = readBool(rc, "isAbstract", false);
                    String voice = readStr(rc, "speakerId", "speakerName");
                    String name = readStr(rc, "name", "role", "person", "title", "rule");
                    String regex = readStr(rc, "regex", "pattern");
                    if (!active) continue;
                    if ((name == null || name.isEmpty()) && (regex == null || regex.isEmpty())) continue;
                    org.nobody.multitts.cloud.core.RoleRuleStore.Rule r =
                            new org.nobody.multitts.cloud.core.RoleRuleStore.Rule(
                                    name == null ? "" : name,
                                    voice == null || voice.isEmpty() ? "HOST_MANUAL" : voice,
                                    regex == null ? "" : regex, isAbs);
                    r.enabled = active;
                    out.add(r);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void migrateRoleRulesToCore(CoreKernel k) {
        if (k == null || k.roleRules().hasAny()) return;
        try {
            Object listObj = Class.forName("O6.d").getField("k").get(null);
            if (!(listObj instanceof List)) return;
            java.util.ArrayList<org.nobody.multitts.cloud.core.RoleRuleStore.Rule> list = new java.util.ArrayList<>();
            for (Object rc : (List<?>) listObj) {
                if (rc == null) continue;
                String name = readStr(rc, "name", "role", "person", "title", "rule");
                String voice = readStr(rc, "speakerId", "speakerName");
                String regex = readStr(rc, "regex", "pattern");
                boolean active = readBool(rc, "activate", true);
                boolean isAbs = readBool(rc, "isAbstract", false);
                if ((name == null || name.isEmpty()) && (regex == null || regex.isEmpty())) continue;
                if (regex == null || regex.isEmpty()) {
                    // 懒迁移时和 BackgroundRoleAnalyzer 一样：从字符串字段里找可能是正则的值
                    for (Field f : rc.getClass().getDeclaredFields()) {
                        if (f.getType() != String.class) continue;
                        try {
                            f.setAccessible(true);
                            String val = (String) f.get(rc);
                            if (val == null) continue;
                            String t = val.trim();
                            if (t.length() > 6 && !t.equals(voice) && !t.equals(name)
                                    && (t.contains("|") || t.contains("(") || t.contains("["))) {
                                regex = t;
                                break;
                            }
                        } catch (Throwable ignored) {}
                    }
                }
                org.nobody.multitts.cloud.core.RoleRuleStore.Rule r =
                        new org.nobody.multitts.cloud.core.RoleRuleStore.Rule(
                                name == null ? "" : name,
                                voice == null || voice.isEmpty() ? "HOST_MANUAL" : voice,
                                regex == null ? "" : regex, isAbs);
                r.enabled = active;
                list.add(r);
            }
            if (!list.isEmpty()) k.roleRules().replaceAll(list);
        } catch (Throwable ignored) {}
    }

    private static String readStr(Object obj, String... names) {
        for (String fn : names) {
            try {
                Object v = obj.getClass().getField(fn).get(obj);
                if (v instanceof String) {
                    String s = (String) v;
                    if (!s.trim().isEmpty()) return s;
                }
            } catch (Throwable ignored) {}
        }
        return "";
    }

    private static boolean readBool(Object obj, String name, boolean def) {
        try {
            Object v = obj.getClass().getField(name).get(obj);
            if (v instanceof Boolean) return (Boolean) v;
        } catch (Throwable ignored) {}
        return def;
    }

    /**
     * fix118：仅当宿主反射不可用（纯 JVM/测试/宿主类缺失）时，才用 file/voice 的 voice_pool.yaml
     * 与 config.yaml 作为首次种子。正常真机启动以宿主 O6.j 快照为准（syncVoicePoolFromHost）。
     */
    private static void ensureCoreDataFallback(CoreKernel k, Context ctx) {
        if (k == null) return;
        try {
            // fix118：宿主 O6.j 已成功读到过（哪怕读到空池）就不再从 YAML 补种，
            // 否则宿主页清空声音池后旧 voice_pool.yaml 会把缓存重新“复活”。
            if (!hostPoolAvailable && !k.voicePool().hasAny() && ctx != null) {
                java.util.ArrayList<VoicePoolStore.Entry> list = new java.util.ArrayList<>();
                try {
                    for (BackgroundRoleAnalyzer.YamlVoiceItem y : BackgroundRoleAnalyzer.parseVoicePoolYaml(ctx)) {
                        if (y == null || y.id == null || y.id.trim().isEmpty()) continue;
                        list.add(new VoicePoolStore.Entry(y.id.trim(), y.name, y.group, y.activate));
                    }
                } catch (Throwable ignored) {}
                if (!list.isEmpty()) k.voicePool().replaceAll(list);
            }
            if (!hostPoolAvailable && k.catalog().size() == 0 && k.voicePool().size() > 0) {
                java.util.ArrayList<EngineCatalog.SpeakerRec> speakers = new java.util.ArrayList<>();
                for (VoicePoolStore.Entry e : k.voicePool().enabledEntries()) {
                    EngineCatalog.SpeakerRec s = new EngineCatalog.SpeakerRec(e.id, e.name, "", e.group);
                    s.enabled = e.enabled;
                    speakers.add(s);
                }
                k.catalog().replaceAllSpeakers(speakers);
            }
            if (k.catalog().engines().isEmpty() && ctx != null) {
                try {
                    java.io.File filesDir = ctx.getApplicationContext().getFilesDir();
                    java.util.Map<String, String> yamlNames = EngineNameAuthority.yamlEngineNames(filesDir);
                    k.catalog().seedEngineNames(yamlNames);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    /** fix118：自有写入同步落宿主 VoicePair，保证 tt_core 与 file/voice 体系始终同源。 */
    private static boolean persistLegacyVoicePair(String personKey, String voiceId) {
        if (personKey == null || voiceId == null) return false;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    Object p = vpCls.getField("person").get(item);
                    Object v = vpCls.getField("voice").get(item);
                    if (personKey.equals(p) && voiceId.equals(v)) return true;
                }
                java.util.ArrayList<Object> kept = new java.util.ArrayList<>();
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    Object p = vpCls.getField("person").get(item);
                    if (personKey.equals(p)) continue; // 同人只保留最新
                    kept.add(item);
                }
                Object vp = vpCls.getConstructor(String.class, String.class).newInstance(personKey, voiceId);
                kept.add(vp);
                vpCls.getMethod("save", List.class).invoke(null, kept);
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }


    /** 首次运行：把宿主 VoicePair 表迁入自有 role_bindings.json，之后读写都不再依赖宿主表。 */
    private static void migrateVoicePairsToCore(CoreKernel k) {
        if (k == null || k.roles().hasAny()) return;
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (!(res instanceof List)) return;
            java.util.LinkedHashMap<String, String> map = new java.util.LinkedHashMap<>();
            for (Object item : (List<?>) res) {
                if (item == null) continue;
                String p = (String) vpCls.getField("person").get(item);
                String v = (String) vpCls.getField("voice").get(item);
                if (p != null && v != null && !p.trim().isEmpty() && !v.trim().isEmpty()) {
                    map.put(p.trim(), v.trim());
                }
            }
            if (!map.isEmpty()) k.roles().putAll(map);
        } catch (Throwable ignored) {
        }
    }

    /** 删除时同步清理宿主旧 VoicePair，避免宿主 UI 还显示旧绑定；宿主不存在则跳过。 */
    private static void mirrorDeleteLegacyVoicePair(String personKey, String voiceId) {
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object res = vpCls.getMethod("load").invoke(null);
            if (!(res instanceof List)) return;
            java.util.ArrayList<Object> kept = new java.util.ArrayList<>();
            boolean removed = false;
            for (Object item : (List<?>) res) {
                if (item == null) continue;
                String p = (String) vpCls.getField("person").get(item);
                String v = (String) vpCls.getField("voice").get(item);
                if (personKey.equals(p) && (voiceId == null || voiceId.trim().isEmpty() || voiceId.equals(v))) {
                    removed = true;
                    continue;
                }
                kept.add(item);
            }
            if (removed) {
                try { vpCls.getMethod("save", List.class).invoke(null, kept); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    public static boolean deleteVoicePair(String personKey, String voiceId) {
        if (personKey == null || personKey.isEmpty()) return false;
        CoreKernel k = coreFromApp();
        boolean ownRemoved = false;
        if (k != null) {
            ownRemoved = k.roles().removeMatching(personKey, voiceId);
        }
        try {
            Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
            Object targetObj = null;
            if (voiceId != null) {
                try {
                    targetObj = vpCls.getConstructor(String.class, String.class).newInstance(personKey, voiceId);
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
            boolean invoked = false;
            String[] objMethods = {"delete", "remove", "del"};
            if (targetObj != null) {
                for (String mn : objMethods) {
                    try {
                        Method m = vpCls.getMethod(mn, vpCls);
                        m.invoke(null, targetObj);
                        invoked = true;
                        break;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
            if (!invoked) {
                for (String mn : objMethods) {
                    try {
                        Method m = vpCls.getMethod(mn, String.class);
                        m.invoke(null, personKey);
                        invoked = true;
                        break;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
            }
            if (!invoked) return ownRemoved;
            Object res = vpCls.getMethod("load").invoke(null);
            if (res instanceof List) {
                for (Object item : (List<?>) res) {
                    if (item == null) continue;
                    Object p = vpCls.getField("person").get(item);
                    if (personKey.equals(p)) {
                        return ownRemoved;
                    }
                }
                return true;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        return ownRemoved;
    }

    /**
     * 删除宿主角色绑定记录（Q6.b.a(String)）。
     */
    public static void deleteRoleBinding(String key) {
        if (key == null || key.isEmpty()) return;
        CoreKernel k = coreFromApp();
        if (k != null) {
            k.catalog().removeSpeaker(key);
            k.voicePool().remove(key);
        }
        try {
            Method m = cachedQ6bDelete;
            if (m == null) {
                m = Class.forName("Q6.b").getMethod("a", String.class);
                cachedQ6bDelete = m;
            }
            m.invoke(null, key);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    /**
     * 保存引擎音色列表并刷新宿主音色索引（Q6.c.a0 + Q6.c.Z）。
     */
    public static void saveEngineSpeakers(String engineCode, List<?> speakers) {
        if (engineCode == null || speakers == null) return;
        CoreKernel k = coreFromApp();
        if (k != null) {
            java.util.ArrayList<EngineCatalog.SpeakerRec> own = new java.util.ArrayList<>();
            for (Object item : speakers) {
                String[] lv = labelValueOf(item);
                if (lv == null) continue;
                EngineCatalog.SpeakerRec rec = new EngineCatalog.SpeakerRec(lv[1], lv[0], engineCode, "");
                own.add(rec);
            }
            k.catalog().replaceEngineSpeakers(engineCode, own);
        }
        try {
            Method save = cachedQ6cSaveSpeakers;
            if (save == null) {
                save = Class.forName("Q6.c").getMethod("a0", String.class, List.class);
                cachedQ6cSaveSpeakers = save;
            }
            save.invoke(null, engineCode, speakers);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        reloadSpeakerMap();
    }

    /**
     * 刷新宿主音色映射（Q6.c.Z()）。
     */
    public static void reloadSpeakerMap() {
        CoreKernel k = coreFromApp();
        if (k != null) k.catalog().reload();
        try { VoiceProbeSampler.invalidateCache(); } catch (Throwable ignored) {}
        try {
            Method reload = cachedQ6cReload;
            if (reload == null) {
                reload = Class.forName("Q6.c").getMethod("Z");
                cachedQ6cReload = reload;
            }
            reload.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }


    /**
     * fix38：取"这个引擎有几个音色"。
     * <p>`Q6.c.G(code)` 读的是**内存缓存** y()，在重载/同步别名/重建缓存的间隙里会临时返回空；
     * 原来只看 G()，于是那些引擎被当成"空引擎"从顶栏下拉里删掉 —— 这就是你看到的"火山引擎消失、
     * ms 音色变回微软语音、重载数据又好了"。现在 G() 为空就退回库版 `Q6.c.z(code)`：
     * 库里还有行就说明它非空；两条都取不到（null）返回 null，表示"不确定"，调用方一律保留。</p>
     */
    private static java.util.List<?> engineSpeakers(String code, Method viaCache) {
        if (code == null || code.isEmpty()) {
            return null;
        }
        try {
            if (viaCache != null) {
                Object r = viaCache.invoke(null, code);
                if (r instanceof java.util.List && !((java.util.List<?>) r).isEmpty()) {
                    return (java.util.List<?>) r;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> q6c = Class.forName("Q6.c");
            Object r = q6c.getMethod("z", String.class).invoke(null, code);
            if (r instanceof java.util.List) {
                return (java.util.List<?>) r;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 从 PairItem 或 Speaker 里取"显示名 + 值"，取不到返回 null。 */
    private static String[] labelValueOf(Object item) {
        if (item == null) {
            return null;
        }
        String label = null;
        String value = null;
        Class<?> ic = item.getClass();
        for (String fn : new String[]{"name", "label"}) {
            try {
                Object o = ic.getField(fn).get(item);
                if (o instanceof String && !((String) o).isEmpty()) { label = (String) o; break; }
            } catch (Throwable ignored) {}
        }
        for (String fn : new String[]{"value", "code", "id"}) {
            try {
                Object o = ic.getField(fn).get(item);
                if (o instanceof String && !((String) o).isEmpty()) { value = (String) o; break; }
            } catch (Throwable ignored) {}
        }
        if (label == null || value == null) {
            java.util.List<String> strVals = new java.util.ArrayList<>(2);
            for (Field f : ic.getDeclaredFields()) {
                if (f.getType() != String.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object fv = f.get(item);
                    if (fv instanceof String && !((String) fv).isEmpty()) {
                        strVals.add((String) fv);
                    }
                } catch (Throwable ignored) {}
            }
            if (label == null && !strVals.isEmpty()) {
                label = strVals.get(0);
            }
            if (value == null && strVals.size() >= 2) {
                value = strVals.get(1);
            } else if (value == null && strVals.size() == 1) {
                value = strVals.get(0);
            }
        }
        if (label == null || value == null) {
            return null;
        }
        return new String[]{label, value};
    }

    /**
     * 过滤宿主 K6.d.d() 返回的「引擎分组」列表：仅保留用户实际拥有至少 1 个音色的引擎，自动隐藏空引擎。
     */
    /**
     * 读取宿主实时 Speaker 库（K6.d.c + Q6.c.G），返回 speakerId -> "引擎名 · 音色名" 映射，
     * 供声音池与分配表在用户重命名音色后自动同步最新显示名称。
     */
    public static java.util.Map<String, String> buildLiveSpeakerDisplayMap() {
        java.util.LinkedHashMap<String, String> map = new java.util.LinkedHashMap<>();
        CoreKernel k = coreFromApp();
        if (k != null) {
            syncCoreFromHost(resolveHostAppContext(), false);
            java.util.Map<String, String> own = k.catalog().speakerDisplayMap();
            if (!own.isEmpty()) return own;
        }
        try {
            Class<?> k6dCls = Class.forName("K6.d");
            Class<?> q6cCls = Class.forName("Q6.c");
            Object enginesObj = k6dCls.getMethod("c").invoke(null);
            if (!(enginesObj instanceof List)) return map;
            Method getSpeakers = q6cCls.getMethod("G", String.class);
            for (Object eng : (List<?>) enginesObj) {
                if (eng == null) continue;
                String code = null;
                try {
                    Object cObj = eng.getClass().getField("code").get(eng);
                    if (cObj instanceof String) code = (String) cObj;
                } catch (Throwable ignored) {}
                if (code == null || code.isEmpty()) continue;
                java.util.List<?> spkList = engineSpeakers(code, getSpeakers);
                if (spkList == null) continue;
                for (Object item : spkList) {
                    String[] lv = labelValueOf(item);
                    if (lv != null) {
                        map.put(lv[1], lv[0]);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return map;
    }

    public static void syncVoiceItemDisplayNames() {
        try {
            java.util.Map<String, String> liveMap = buildLiveSpeakerDisplayMap();
            if (liveMap.isEmpty()) return;
            CoreKernel k = coreFromApp();
            if (k != null) k.voicePool().syncDisplayNames(liveMap);
            Class<?> ojCls = Class.forName("O6.j");
            for (String fn : new String[]{"g", "f"}) {
                try {
                    Object mObj = ojCls.getField(fn).get(null);
                    if (!(mObj instanceof java.util.Map)) continue;
                    for (Object listObj : ((java.util.Map<?, ?>) mObj).values()) {
                        if (!(listObj instanceof List)) continue;
                        for (Object vi : (List<?>) listObj) {
                            if (vi == null) continue;
                            try {
                                Field valF = vi.getClass().getField("value");
                                Field nameF = vi.getClass().getField("name");
                                Object valObj = valF.get(vi);
                                Object nameObj = nameF.get(vi);
                                if (valObj instanceof String) {
                                    String liveName = liveMap.get(valObj);
                                    String alias = VoiceMetaStore.getAliasIfPresent((String) valObj);
                                    String targetName = (alias != null && !alias.isEmpty()) ? alias : liveName;
                                    if (targetName != null && !targetName.isEmpty() && !targetName.equals(nameObj)) {
                                        nameF.set(vi, targetName);
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    public static java.util.ArrayList<Object> filterAvailableEnginePairItems(java.util.ArrayList<Object> rawItems) {
        if (rawItems == null || rawItems.isEmpty()) return rawItems;
        // fix117：自有 EngineCatalog 可用时直接按自有目录过滤，不再依赖 K6.d/Q6.c 的表。
        CoreKernel kernel = coreFromApp();
        if (kernel != null) syncCoreFromHost(resolveHostAppContext(), false);
        if (kernel != null && kernel.catalog().hasAny()) {
            java.util.Set<String> ownCodes = kernel.catalog().engineCodesWithSpeakers();
            java.util.Set<String> ownNames = kernel.catalog().engineNamesWithSpeakers();
            if (!ownCodes.isEmpty() || !ownNames.isEmpty()) {
                java.util.Map<String, String> authNames = EngineNameAuthority.cachedNames();
                java.util.ArrayList<Object> filtered = new java.util.ArrayList<>(rawItems.size());
                for (Object item : rawItems) {
                    if (item == null) continue;
                    String[] lv = labelValueOf(item);
                    String itemCode = lv != null ? lv[1] : null;
                    String itemLabel = lv != null ? lv[0] : null;
                    if (itemCode != null && authNames != null) {
                        String auth = authNames.get(itemCode);
                        if (auth != null && !auth.isEmpty() && !auth.equals(itemLabel)) {
                            try { item.getClass().getField("name").set(item, auth); itemLabel = auth; } catch (Throwable ignored) {}
                        }
                    }
                    boolean ownHit = (itemCode != null && ownCodes.contains(itemCode))
                            || (itemLabel != null && ownNames.contains(itemLabel));
                    if (ownHit) {
                        filtered.add(item);
                        continue;
                    }
                    // fix119：自有所表只包含「声音池」里的音色；某引擎有 Speaker 但用户没把它加进池，
                    // 不能因此把整个引擎判成不可用。这里回退宿主 Q6.c；查不到(null)按旧口径保留。
                    if (itemCode != null) {
                        java.util.List<?> hostSpk = engineSpeakers(itemCode, null);
                        if (hostSpk == null || !hostSpk.isEmpty()) filtered.add(item);
                    }
                }
                if (!filtered.isEmpty()) return filtered;
            }
        }
        try {
            Class<?> k6dCls = Class.forName("K6.d");
            Class<?> q6cCls = Class.forName("Q6.c");
            Object enginesObj = k6dCls.getMethod("c").invoke(null);
            if (!(enginesObj instanceof List)) return rawItems;
            Method getSpeakers = q6cCls.getMethod("G", String.class);
            java.util.Set<String> availableCodes = new java.util.HashSet<>();
            java.util.Set<String> availableNames = new java.util.HashSet<>();
            for (Object eng : (List<?>) enginesObj) {
                if (eng == null) continue;
                String code = null;
                String name = null;
                try {
                    Object cObj = eng.getClass().getField("code").get(eng);
                    if (cObj instanceof String) code = (String) cObj;
                    Object nObj = eng.getClass().getField("name").get(eng);
                    if (nObj instanceof String) name = (String) nObj;
                } catch (Throwable ignored) {}
                if (code == null || code.isEmpty()) continue;
                java.util.List<?> spkList = engineSpeakers(code, getSpeakers);
                // null = 现在判断不了（缓存正在重建），必须保留，绝不能当成"空引擎"删掉
                if (spkList == null || !spkList.isEmpty()) {
                    availableCodes.add(code);
                    if (name != null && !name.isEmpty()) {
                        availableNames.add(name);
                    }
                }
            }
            if (availableCodes.isEmpty()) return rawItems;

            // fix39：chip 文本原来只来自数据库 engine 表的 name 列（K6.d.c() → engineDao().d()），
            // 而 yaml 只在「重载数据」时 upsert、从不删多余行 —— 库里遗留的名字（如"微软语音"、
            // "Edge接口"，yaml 里根本没有）就会反复出现在顶栏。这里用 yaml 权威名就地覆盖显示，
            // 不写库、不阻塞；写库的修正在 EngineNameAuthority.checkAndRepairAsync() 里做。
            java.util.Map<String, String> authNames = EngineNameAuthority.cachedNames();
            java.util.ArrayList<Object> filtered = new java.util.ArrayList<>(rawItems.size());
            for (Object item : rawItems) {
                if (item == null) continue;
                String itemCode = null;
                String itemLabel = null;
                try {
                    Class<?> ic = item.getClass();
                    for (String mName : new String[]{"getValue", "getSecond", "b"}) {
                        try {
                            Object v = ic.getMethod(mName).invoke(item);
                            if (v instanceof String) { itemCode = (String) v; break; }
                        } catch (NoSuchMethodException ignored) {}
                    }
                    if (itemCode == null) {
                        java.util.List<String> strVals = new java.util.ArrayList<>(2);
                        for (Field f : ic.getDeclaredFields()) {
                            if (f.getType() == String.class) {
                                f.setAccessible(true);
                                Object fv = f.get(item);
                                if (fv instanceof String) strVals.add((String) fv);
                            }
                        }
                        if (strVals.size() >= 2) {
                            itemLabel = strVals.get(0);
                            itemCode = strVals.get(1);
                        } else if (strVals.size() == 1) {
                            itemLabel = strVals.get(0);
                        }
                    }
                } catch (Throwable ignored) {}

                // fix39：库里名字和 yaml 权威名不一致 → 就地改成权威名（只改显示，不写库）
                if (itemCode != null && authNames != null) {
                    String auth = authNames.get(itemCode);
                    if (auth != null && !auth.isEmpty() && !auth.equals(itemLabel)) {
                        try {
                            item.getClass().getField("name").set(item, auth);
                            itemLabel = auth;
                        } catch (Throwable ignored) {
                        }
                    }
                }

                if ((itemCode != null && availableCodes.contains(itemCode))
                        || (itemLabel != null && availableNames.contains(itemLabel))) {
                    filtered.add(item);
                }
            }
            if (!filtered.isEmpty() && filtered.size() < rawItems.size()) {
                java.util.ArrayList<String> dropped = new java.util.ArrayList<>();
                for (Object item : rawItems) {
                    if (item != null && !filtered.contains(item)) {
                        String[] lv = labelValueOf(item);
                        dropped.add(lv == null ? "?" : lv[0]);
                    }
                }
                try {
                    TtsDiagnostics.record("顶栏引擎", "", "过滤", "HostBridge", 0L, true,
                            "保留 " + filtered.size() + "/" + rawItems.size()
                                    + (dropped.isEmpty() ? "" : " · 去掉 " + dropped));
                } catch (Throwable ignored) {
                }
            }
            return filtered.isEmpty() ? rawItems : filtered;
        } catch (Throwable ignored) {
            return rawItems;
        }
    }

    public static boolean isEligibleForHostBookGrouping(String roleGroup, String personName) {
        if (roleGroup == null || personName == null) return false;
        String rg = roleGroup.trim();
        String pn = personName.trim();
        if (rg.isEmpty() || pn.isEmpty()) return false;
        if (rg.startsWith("《")) return false;
        if ("旁白".equals(pn) || "旁白音".equals(pn) || "对话".equals(pn) || "默认".equals(pn)) {
            return false;
        }
        return BackgroundRoleAnalyzer.isValidRoleName(pn);
    }

    private static Context resolveHostAppContext() {
        try {
            Class<?> appCtxCls = Class.forName("org.nobody.multitts.AppContext");
            Object app = appCtxCls.getMethod("a").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {}
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * 宿主原生 O6.j.h(roleGroup, personName, fallback) 的书目分组路由：
     * 若当前启用了按书分组且选定了当前在听小说：
     * 1. 优先命中 `《书名》+人名`，存在则直接返回，不新建通用分组条目；
     * 2. 若当前书目无此角色，借用宿主 `roleGroup+personName` 走原生性别/年龄音色池选音，
     *    然后以 `《书名》+人名` 写入缓存与 VoicePair，并清理临时占位的通用内存键。
     * 返回 null 表示交回宿主 O6.j.h 原生逻辑处理（例如未选书、旁白、或异常回退）。
     */
    public static String resolveHostRoleVoice(String roleGroup, String personName, String fallback) {
        try {
            if (!isEligibleForHostBookGrouping(roleGroup, personName)) {
                return null;
            }
            Context ctx = resolveHostAppContext();
            if (ctx == null || !AudioPostProcessCallback.isGroupByBookEnabled(ctx)) {
                return null;
            }
            ReaderBookDetector.maybeSyncActiveBookFromReader(ctx);
            String activeBook = AudioPostProcessCallback.getActiveBookName(ctx);
            if (activeBook == null || activeBook.isEmpty()) {
                return null;
            }
            String cleanName = personName.trim();
            String bookPrefix = AudioPostProcessCallback.formatBookGroupPrefix(activeBook);
            if (bookPrefix.isEmpty()) {
                return null;
            }
            String bookKey = bookPrefix + "+" + cleanName;

            ensureRoleCacheCapacity(ctx, 500);

            String cachedBookVoice = getRoleMemoryCacheIfPresent(bookKey);
            if (cachedBookVoice != null && !cachedBookVoice.isEmpty()) {
                return cachedBookVoice;
            }

            Object memCache = getRoleMemoryCache();
            if (memCache == null) {
                return null;
            }

            String rawKey = roleGroup.trim() + "+" + cleanName;
            boolean rawWasPresent = getRoleMemoryCacheIfPresent(rawKey) != null;

            Method getUnchecked = Class.forName("com.google.common.cache.LoadingCache")
                    .getMethod("getUnchecked", Object.class);
            Object pickedObj = getUnchecked.invoke(memCache, rawKey);
            String pickedVoice = pickedObj instanceof String ? (String) pickedObj : null;
            if (pickedVoice == null || pickedVoice.isEmpty()) {
                return null;
            }

            putRoleMemoryCache(bookKey, pickedVoice);
            if (!rawWasPresent) {
                invalidateRoleMemoryCacheKey(rawKey);
            }

            try {
                Class<?> o6jCls = Class.forName("O6.j");
                Object flagsObj = o6jCls.getField("c").get(null);
                if (flagsObj instanceof boolean[]) {
                    java.util.Arrays.fill((boolean[]) flagsObj, true);
                }
            } catch (Throwable ignored) {}

            return pickedVoice;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 运行期宿主契约自检，供诊断页快速确认核心宿主类是否完整匹配。
     */
    public static String verifyHostContract() {
        String[] targets = {
                "z6.a", "S6.c", "R6.p", "K6.d", "Q6.b", "Q6.c", "O6.j", "Z6.o", "R6.i",
                "org.nobody.multitts.tts.role.VoicePair"
        };
        int ok = 0;
        StringBuilder missing = new StringBuilder();
        for (String name : targets) {
            try {
                Class.forName(name);
                ok++;
            } catch (ClassNotFoundException e) {
                if (missing.length() > 0) missing.append(", ");
                missing.append(name);
            }
        }
        if (missing.length() == 0) {
            String extra = "";
            try {
                int vpCount = -1;
                Class<?> vpCls = Class.forName("org.nobody.multitts.tts.role.VoicePair");
                Object res = vpCls.getMethod("load").invoke(null);
                if (res instanceof List) vpCount = ((List<?>) res).size();
                int cacheCount = -1;
                Object memCache = getRoleMemoryCache();
                if (memCache != null) {
                    Object mapObj = memCache.getClass().getMethod("asMap").invoke(memCache);
                    if (mapObj instanceof java.util.Map) cacheCount = ((java.util.Map<?, ?>) mapObj).size();
                }
                if (vpCount >= 0 || cacheCount >= 0) {
                    extra = " · 角色库=" + vpCount + " / 缓存=" + cacheCount;
                }
            } catch (Throwable ignored) {}
            return "宿主契约正常 (" + ok + "/" + targets.length + ")" + extra + " · " + CoreKernel.status();
        }
        return "宿主契约缺失 (" + ok + "/" + targets.length + "): " + missing + " · " + CoreKernel.status();
    }
}
