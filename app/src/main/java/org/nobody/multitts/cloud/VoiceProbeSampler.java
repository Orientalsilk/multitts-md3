package org.nobody.multitts.cloud;

import android.content.Context;
import android.text.TextUtils;

import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 音色试听采样器：给「自动打标」提供真实音频，代替纯名称猜测。
 *
 * <p>只处理 cloud 系引擎（cloud:&lt;engineCode&gt; 或 url 为 http 的自建引擎）：
 * 宿主 {@code K6.d.c()} 取引擎表，{@code Q6.c.z(code)} 取该引擎下的 Speaker，
 * 再交给 {@link CloudAiTtsEngine} 合成一句 1 秒左右的短句，解码成 PCM16LE 供
 * 声学分析 / Gemini 听音使用。</p>
 *
 * <p>零侵入：不新增宿主 hook，不改宿主表；拿不到 Engine/Speaker 时静默返回 null，
 * 调用方会自动退回关键词打标。</p>
 */
public final class VoiceProbeSampler {

    /** 试听短句：够 3 个浊音帧、够 Gemini 判断音质，又不浪费配额。 */
    public static final String PROBE_TEXT = "你好，我是这个音色。";

    /** 最多取前 1.5 秒，避免长句把分析拖慢。 */
    public static final int MAX_PROBE_MS = 1500;

    public static final class Sample {
        public final byte[] pcm;
        public final int sampleRate;

        Sample(byte[] pcm, int sampleRate) {
            this.pcm = pcm;
            this.sampleRate = sampleRate;
        }
    }

    private VoiceProbeSampler() {}

    public static volatile String lastError = "";

    /** fix42：`cloud:<引擎 code>` 是**引擎级**声音池条目，采样/取 speaker 前必须剥掉前缀。 */
    public static String stripCloudPrefix(String voiceId) {
        if (voiceId == null) {
            return null;
        }
        if (voiceId.startsWith("cloud:")) {
            return voiceId.substring("cloud:".length());
        }
        return voiceId;
    }

    public static boolean isProbeableCloudVoice(String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return false;
        try {
            Engine engine = findEngine(voiceId);
            return engine != null && CloudAiTtsEngine.shouldUseCloudEngine(engine);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 采样失败（非 cloud 引擎 / 引擎不可用 / 合成报错）一律返回 null，并记录原因到 lastError。 */
    public static Sample probe(Context ctx, String voiceId) {
        return probe(ctx, voiceId, PROBE_TEXT, MAX_PROBE_MS);
    }

    /**
     * fix108：角色配音中心试听。支持传入角色样句，并按 maxProbeMs 截取前段 PCM；
     * 空文本/超长文本自动回落，不改变自动打标既有行为。
     */
    public static Sample probe(Context ctx, String voiceId, String text, int maxProbeMs) {
        lastError = "";
        String say = TextUtils.isEmpty(text) ? PROBE_TEXT : text.trim();
        if (say.length() > 60) say = say.substring(0, 60);
        int probeMs = maxProbeMs <= 0 ? MAX_PROBE_MS : Math.min(4000, maxProbeMs);
        if (ctx == null || TextUtils.isEmpty(voiceId)) {
            lastError = "empty_id";
            return null;
        }
        Context appCtx = ctx.getApplicationContext();
        try {
            Engine engine = findEngine(voiceId);
            if (engine == null) {
                lastError = "engine_null";
                return null;
            }
            Speaker speaker = findSpeaker(engine, voiceId);
            if (!CloudAiTtsEngine.shouldUseCloudEngine(engine)) {
                // fix43：非云端但属于"内置直连"的引擎（讯飞配音/火山翻译/Edge/MS/小米/字节/BD）
                // 本来就有 Java 客户端能直接吐 PCM16 —— 以前一律当 non_cloud 跳过，
                // 271 条待确认音色就是这么永远打不上标签的。
                if (speaker == null) {
                    lastError = "speaker_null";
                    return null;
                }
                if (!DirectTtsPipeline.canProbeDirect(engine, speaker)) {
                    lastError = "non_cloud";
                    return null;
                }
                byte[] directPcm = DirectTtsPipeline.probePcmBlocking(appCtx, engine, speaker,
                        say, 8000);
                if (directPcm == null) {
                    lastError = "direct:" + DirectTtsPipeline.probeError;
                    return null;
                }
                if (directPcm.length < 2048) {
                    lastError = "direct_short:" + directPcm.length;
                    return null;
                }
                int sr = DirectTtsPipeline.lastProbeSampleRate >= 8000 ? DirectTtsPipeline.lastProbeSampleRate : 24000;
                int maxB = Math.min(directPcm.length, (sr * 2 * probeMs) / 1000);
                if (maxB > 0 && maxB < directPcm.length) {
                    byte[] cut = new byte[maxB];
                    System.arraycopy(directPcm, 0, cut, 0, maxB);
                    directPcm = cut;
                }
                return new Sample(directPcm, sr);
            }

            if (speaker == null) {
                // fix42：这条路径原来不回填 lastError，打标汇总里只显示"采样失败 N"，
                // 完全看不出是"根本没这个 speaker"。现在明确标出来。
                lastError = "speaker_null";
                return null;
            }
            CloudAiTtsEngine tts = new CloudAiTtsEngine(appCtx, engine, speaker);
            byte[] raw;
            try {
                raw = tts.synthesizeProbePcm(1.0f, 1.0f, say);
            } finally {
                try { tts.release(); } catch (Throwable ignored) {}
            }
            if (raw == null || raw.length == 0) {
                lastError = "synth_empty";
                return null;
            }
            int[] rate = new int[1];
            byte[] pcm;
            // 与正常播放路径（CloudAiTtsEngine.deliverAudioChunkToSink）一致：
            // 先按 WAV 头直接提取 PCM16 单声道，解不开再走压缩音频解码器。
            // 否则 44B RIFF 头 + PCM16 会被 decodeCompressedAudioToPcm 误判成 bad_audio，导致进不了 Gemini。
            CloudAiTtsEngine.WavData wavData = CloudAiTtsEngine.tryParseWavToPcm16Mono(raw);
            if (wavData != null && wavData.pcm != null && wavData.pcm.length > 0) {
                pcm = wavData.pcm;
                rate[0] = wavData.sampleRate;
            } else {
                pcm = CloudAiTtsEngine.decodeCompressedAudioToPcm(appCtx, raw, rate);
            }
            if (pcm == null || pcm.length < 4096) {
                // fix43：pcm_short 原来完全看不出问题在哪 —— 到底是"音频太短"还是"云端返回的根本不是音频"。
                // 这里把原始字节长度和前 16 字节的可打印头带上，一眼能看出是不是 JSON 报错体。
                lastError = "bad_audio(" + raw.length + "B)";
                try {
                    TtsDiagnostics.record("打标", "采样", speaker.name, engine.name, 0L, false,
                            "云端响应 " + raw.length + "B head=" + headOf(raw));
                } catch (Throwable ignored) {
                }
                return null;
            }
            int sr = rate[0] > 0 ? rate[0] : 24000;
            int maxBytes = Math.min(pcm.length, (sr * 2 * probeMs) / 1000);
            if (maxBytes > 0 && maxBytes < pcm.length) {
                byte[] cut = new byte[maxBytes];
                System.arraycopy(pcm, 0, cut, 0, maxBytes);
                pcm = cut;
            }
            return new Sample(pcm, sr);
        } catch (Throwable t) {
            lastError = "ex:" + t.getClass().getSimpleName();
            return null;
        }
    }

    /**
     * 定位 voiceId 所属引擎：优先按 cloud:&lt;code&gt; 直取，否则遍历引擎表找包含该 Speaker 的引擎。
     */
    /** fix45：打标核对要用「引擎 + 唯一 id」，这里把解析入口暴露出去。 */
    public static Engine engineOf(String voiceId) {
        try {
            return findEngine(voiceId);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** fix119：按 voiceId 反查宿主真实引擎显示名，供声音池/元数据列表显示（不再一律叫“云端”）。 */
    public static String engineNameOfVoice(String voiceId) {
        if (TextUtils.isEmpty(voiceId)) return "";
        try {
            Engine e = findEngine(voiceId.trim());
            if (e != null && !TextUtils.isEmpty(e.name)) return e.name.trim();
            List<Object> engines = hostEngines();
            for (Object o : engines) {
                if (!(o instanceof Engine)) continue;
                Engine en = (Engine) o;
                if (TextUtils.isEmpty(en.name)) continue;
                if (voiceId.equalsIgnoreCase(en.name)) return en.name.trim();
                if (en.code != null && !en.code.isEmpty()
                        && (voiceId.equals(en.code) || voiceId.startsWith(en.code + "_"))) {
                    return en.name.trim();
                }
            }
        } catch (Throwable ignored) {}
        // fix120：宿主 K6.d 暂不可用时用自有 EngineCatalog 兜底，保证云端音色仍能显示真实引擎名。
        try {
            org.nobody.multitts.cloud.core.CoreKernel ck =
                    org.nobody.multitts.cloud.core.CoreKernel.get();
            if (ck != null) {
                String vid = voiceId.trim();
                org.nobody.multitts.cloud.core.EngineCatalog.SpeakerRec sp = ck.catalog().findSpeaker(vid);
                if (sp != null && sp.engineCode != null && !sp.engineCode.isEmpty()) {
                    org.nobody.multitts.cloud.core.EngineCatalog.EngineRec er = ck.catalog().findEngine(sp.engineCode);
                    if (er != null && !TextUtils.isEmpty(er.name)) return er.name.trim();
                }
                String code = vid;
                if (code.startsWith("cloud:")) code = code.substring("cloud:".length());
                if (code.startsWith("cloud_")) {
                    int second = code.indexOf('_', "cloud_".length());
                    if (second > "cloud_".length()) code = code.substring(0, second);
                    org.nobody.multitts.cloud.core.EngineCatalog.EngineRec er = ck.catalog().findEngine(code);
                    if (er != null && !TextUtils.isEmpty(er.name)) return er.name.trim();
                }
                org.nobody.multitts.cloud.core.EngineCatalog.EngineRec byName = ck.catalog().findEngine(vid);
                if (byName != null && !TextUtils.isEmpty(byName.name)) return byName.name.trim();
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /** fix45：同上，拿某引擎下的 speaker（内部已做 cloud: 前缀与 `_序号` 容错）。 */
    public static Speaker speakerOf(Engine engine, String voiceId) {
        try {
            return findSpeaker(engine, voiceId);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Engine findEngine(String voiceId) {
        List<Object> engines = hostEngines();
        if (engines.isEmpty()) return null;
        String hint = voiceId.startsWith("cloud:") ? voiceId.substring("cloud:".length()) : null;
        if (!TextUtils.isEmpty(hint)) {
            for (Object o : engines) {
                if (o instanceof Engine && hint.equals(((Engine) o).code)) return (Engine) o;
            }
            return null;
        }
        // fix119：cloud_<8位id>_<voice>_1 这类池子 id 直接靠 engine.code 前缀归属，
        // 不再要求先遍历 Q6.c 全表才能识别云端引擎。
        for (Object o : engines) {
            if (!(o instanceof Engine)) continue;
            Engine e = (Engine) o;
            if (e.code != null && !e.code.isEmpty()
                    && (voiceId.equals(e.code) || voiceId.startsWith(e.code + "_")
                        || voiceId.startsWith(e.code + ":"))) {
                return e;
            }
        }
        for (Object o : engines) {
            if (!(o instanceof Engine)) continue;
            Engine e = (Engine) o;
            if (findSpeaker(e, voiceId) != null) return e;
        }
        return null;
    }

    // fix35：引擎列表和每个引擎的 speaker 全表都做 5 秒缓存。
    // 打标前要把 555 个音色逐个判"能不能采到样"，原来每次都要 Class.forName + 反射 + 反序列化整张表，
    // 555 次就是 555 张表 —— O(n²) 的反射重活，这才是"点一下打标就卡死"的元凶。
    private static final long CACHE_TTL_MS = 5000L;
    /** fix37：取表失败只挡 1 秒，且不写进正常缓存 —— 否则一次偶发失败会让整批音色被误判成"非云端"。 */
    private static final long NULL_RETRY_MS = 1000L;
    private static volatile List<Object> sEngines;
    private static volatile long sEnginesAt;
    private static final java.util.HashMap<String, Object[]> sSpeakers = new java.util.HashMap<>();
    private static final java.util.HashMap<String, Long> sSpeakerNullAt = new java.util.HashMap<>();

    /** fix119：新增/删除云端引擎或 Speaker 后立即失效探针 5 秒缓存，避免刚加的引擎显示不可用。 */
    public static void invalidateCache() {
        sEngines = null;
        sEnginesAt = 0L;
        synchronized (sSpeakers) {
            sSpeakers.clear();
            sSpeakerNullAt.clear();
        }
    }

    private static List<?> speakersOf(String code) {
        long now = System.currentTimeMillis();
        synchronized (sSpeakers) {
            Object[] hit = sSpeakers.get(code);
            if (hit != null && now - (Long) hit[0] < CACHE_TTL_MS) {
                return (List<?>) hit[1];
            }
            Long badAt = sSpeakerNullAt.get(code);
            if (badAt != null && now - badAt < NULL_RETRY_MS) {
                return null;
            }
        }
        List<?> list = null;
        for (int attempt = 0; attempt < 3 && list == null; attempt++) {
            try {
                Class<?> qc = Class.forName("Q6.c");
                Method m = qc.getMethod("z", String.class);
                Object res = m.invoke(null, code);
                if (res instanceof List) list = (List<?>) res;
            } catch (Throwable ignored) {
            }
        }
        synchronized (sSpeakers) {
            if (list != null) {
                sSpeakers.put(code, new Object[]{System.currentTimeMillis(), list});
                sSpeakerNullAt.remove(code);
            } else {
                sSpeakerNullAt.put(code, System.currentTimeMillis());
            }
        }
        return list;
    }

    /** 一个引擎的 speaker 表 → id/code 集合，供 O(1) 命中判定。 */
    private static Set<String> speakerIdsOf(String code) {
        Set<String> out = new HashSet<>();
        List<?> table = speakersOf(code);
        if (table == null) {
            return out;
        }
        for (Object item : table) {
            if (!(item instanceof Speaker)) {
                continue;
            }
            Speaker sp = (Speaker) item;
            if (!TextUtils.isEmpty(sp.id)) {
                out.add(sp.id);
                String s = CustomVoiceDictStore.stripIndexSuffix(sp.id);
                if (!s.equals(sp.id)) out.add(s);
            }
            if (!TextUtils.isEmpty(sp.code)) {
                out.add(sp.code);
                String s = CustomVoiceDictStore.stripIndexSuffix(sp.code);
                if (!s.equals(sp.code)) out.add(s);
            }
        }
        return out;
    }

    /** 原始响应头，去掉不可打印字符，最多 16 个。 */
    static String headOf(byte[] raw) {
        if (raw == null || raw.length == 0) return "-";
        StringBuilder sb = new StringBuilder(16);
        int n = Math.min(16, raw.length);
        for (int i = 0; i < n; i++) {
            int c = raw[i] & 0xFF;
            sb.append(c >= 32 && c < 127 ? (char) c : '.');
        }
        return sb.toString();
    }

    private static Speaker findSpeaker(Engine engine, String voiceId) {
        if (engine == null || TextUtils.isEmpty(engine.code)) return null;
        try {
            List<?> res = speakersOf(engine.code);
            if (res == null) return null;
            // fix42：`cloud:<引擎 code>` 这种**引擎级**池条目原来永远匹配不到 speaker
            // （voiceId 带着 "cloud:" 前缀，跟 sp.id / sp.code 逐字比较必然不等），
            // probe() 于是静默返回 null，打标就表现成"每条都采样失败、更新 0 个、下一轮还是同一批"。
            String bare = stripCloudPrefix(voiceId);
            Speaker first = null;
            for (Object item : res) {
                if (!(item instanceof Speaker)) continue;
                Speaker sp = (Speaker) item;
                if (first == null) first = sp;
                if (voiceId.equals(sp.id) || HostTtsPreview.matchesVoiceId(sp.id, voiceId)) return sp;
                if (voiceId.equals(sp.code) || HostTtsPreview.matchesVoiceId(sp.code, voiceId)) return sp;
                if (voiceId.equalsIgnoreCase(sp.name)) return sp;
                if (sp.code != null && sp.code.endsWith("_" + voiceId)) return sp;
                if (sp.id != null && sp.id.endsWith("_" + voiceId)) return sp;
                if (bare != null && (bare.equals(sp.id) || bare.equals(sp.code))) return sp;
                if (bare != null && HostTtsPreview.matchesVoiceId(sp.id, bare)) return sp;
                if (bare != null && HostTtsPreview.matchesVoiceId(sp.code, bare)) return sp;
            }
            // 引擎级条目：池子本来就让它"自动选音"，这里用该引擎第一条 speaker 作代表去取样。
            if (voiceId != null && voiceId.startsWith("cloud:")
                    && engine.code.equals(bare)) {
                return first;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * fix36：一次把所有候选音色的"可采样性"算完 —— 每个引擎的 speaker 表只查一次库。
     * <p>原实现是逐个音色调 isProbeableCloudVoice()，每次都要 Q6.c.z(code) 走 Room 查一整张 555 条的表；
     * 实测主线程日志：2.7s 卡在 SQLiteConnection.setLocaleFromConfiguration、17.7s 卡在 CursorWindow.nativeCreate，
     * 就是这 555 次整表查询叠出来的。判定语义与 isProbeableCloudVoice 完全一致（首个命中的引擎说了算）。</p>
     */
    /** 最近一次 probeableCloudIds() 被排除音色的具体原因汇总，供诊断页和 toast 显示。 */
    public static volatile String lastSkipSummary = "";

    /**
     * 找出当前宿主数据库里真实存在的音色 ID（供清理旧版残留幽灵缓存）。
     * 宿主引擎表为空时返回 null，调用方必须放弃清理，防止误删全部元数据。
     */
    public static Set<String> findExistingIds(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return new HashSet<>();
        List<Object> engines = hostEngines();
        if (engines.isEmpty()) return null;
        Set<String> live = new HashSet<>();
        java.util.HashMap<String, Set<String>> sets = new java.util.HashMap<>();
        for (String vid : ids) {
            if (TextUtils.isEmpty(vid)) continue;
            String hint = vid.startsWith("cloud:") ? vid.substring("cloud:".length()) : null;
            for (Object o : engines) {
                if (!(o instanceof Engine)) continue;
                Engine e = (Engine) o;
                boolean hit;
                if (!TextUtils.isEmpty(hint)) {
                    hit = hint.equals(e.code);
                } else {
                    String code = e.code;
                    if (TextUtils.isEmpty(code)) continue;
                    Set<String> spk = sets.get(code);
                    if (spk == null) {
                        spk = speakerIdsOf(code);
                        sets.put(code, spk);
                    }
                    String stripped = CustomVoiceDictStore.stripIndexSuffix(vid);
                    hit = spk.contains(vid) || (!stripped.equals(vid) && spk.contains(stripped));
                }
                if (hit) {
                    live.add(vid);
                    break;
                }
            }
        }
        return live;
    }

    public static Set<String> probeableCloudIds(Collection<String> ids) {
        Set<String> out = new HashSet<>();
        lastSkipSummary = "";
        if (ids == null || ids.isEmpty()) {
            return out;
        }
        List<Object> engines = hostEngines();
        if (engines.isEmpty()) {
            lastSkipSummary = "hostEngines=0";
            return out;
        }
        int noHit = 0, typeZero = 0, spNull = 0, notDirect = 0;
        StringBuilder samples = new StringBuilder();
        java.util.HashMap<String, Integer> engSkip = new java.util.HashMap<>();
        // fix37：表按引擎懒取（每个引擎最多查一次库），成员判定走 HashSet（O(1)）。
        // 仍然严格按引擎顺序找"第一个命中的引擎"，命中即定论 —— 不改变 v36 的语义。
        java.util.HashMap<String, Set<String>> sets = new java.util.HashMap<>();
        for (String vid : ids) {
            if (TextUtils.isEmpty(vid)) {
                continue;
            }
            boolean matchedAny = false;
            String hint = vid.startsWith("cloud:") ? vid.substring("cloud:".length()) : null;
            for (Object o : engines) {
                if (!(o instanceof Engine)) {
                    continue;
                }
                Engine e = (Engine) o;
                boolean hit;
                if (!TextUtils.isEmpty(hint)) {
                    hit = hint.equals(e.code);
                } else {
                    String code = e.code;
                    if (TextUtils.isEmpty(code)) {
                        continue;
                    }
                    Set<String> spk = sets.get(code);
                    if (spk == null) {
                        spk = speakerIdsOf(code);
                        sets.put(code, spk);
                    }
                    String stripped = CustomVoiceDictStore.stripIndexSuffix(vid);
                    hit = spk.contains(vid) || (!stripped.equals(vid) && spk.contains(stripped));
                }
                if (hit) {
                    matchedAny = true;
                    try {
                        if (CloudAiTtsEngine.shouldUseCloudEngine(e)) {
                            out.add(vid);
                        } else {
                            Speaker sp = findSpeaker(e, vid);
                            if (sp == null) {
                                spNull++;
                            } else if (DirectTtsPipeline.canProbeDirect(e, sp)) {
                                out.add(vid);
                            } else if (sp.type == 0) {
                                typeZero++;
                                String ek = e.code != null ? e.code : "?";
                                Integer c = engSkip.get(ek + ":t0");
                                engSkip.put(ek + ":t0", c == null ? 1 : c + 1);
                            } else {
                                notDirect++;
                                String ek = e.code != null ? e.code : "?";
                                Integer c = engSkip.get(ek);
                                engSkip.put(ek, c == null ? 1 : c + 1);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    break;
                }
            }
            if (!matchedAny) {
                noHit++;
                if (samples.length() < 90) {
                    if (samples.length() > 0) samples.append(", ");
                    samples.append(vid);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        if (noHit > 0) sb.append("无引擎命中×").append(noHit);
        if (typeZero > 0) {
            if (sb.length() > 0) sb.append(", ");
            sb.append("type0×").append(typeZero);
        }
        if (notDirect > 0) {
            if (sb.length() > 0) sb.append(", ");
            sb.append("无直连客户端×").append(notDirect);
        }
        if (spNull > 0) {
            if (sb.length() > 0) sb.append(", ");
            sb.append("spNull×").append(spNull);
        }
        if (!engSkip.isEmpty()) {
            sb.append(" ").append(engSkip.toString());
        }
        lastSkipSummary = sb.toString();
        if (!TextUtils.isEmpty(lastSkipSummary)) {
            StringBuilder engInfo = new StringBuilder();
            if (noHit > 0) {
                for (Object o : engines) {
                    if (!(o instanceof Engine)) continue;
                    Engine e = (Engine) o;
                    String ec = e.code != null ? e.code : "";
                    if (!"xfpeiyin".equals(ec) && !"huoshan".equals(ec) && !ec.contains("volc")) continue;
                    List<?> tbl = speakersOf(ec);
                    int sz = tbl == null ? -1 : tbl.size();
                    String ex = "";
                    if (tbl != null && !tbl.isEmpty() && tbl.get(0) instanceof Speaker) {
                        Speaker sp0 = (Speaker) tbl.get(0);
                        ex = "例:id=" + sp0.id + ",code=" + sp0.code + ",grp=" + sp0.group + ",t=" + sp0.type;
                    }
                    if (engInfo.length() > 0) engInfo.append("; ");
                    engInfo.append(ec).append("=").append(sz).append(ex.isEmpty() ? "" : "(" + ex + ")");
                }
            }
            try {
                TtsDiagnostics.record("打标", "跳过原因", "-", "VoiceProbeSampler", 0L, true,
                        lastSkipSummary
                                + (samples.length() > 0 ? " · 样本[" + samples + "]" : "")
                                + (engInfo.length() > 0 ? " · 查表[" + engInfo + "]" : ""));
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static boolean containsSpeaker(List<?> table, String voiceId) {
        if (table == null) {
            return false;
        }
        for (Object item : table) {
            if (!(item instanceof Speaker)) {
                continue;
            }
            Speaker sp = (Speaker) item;
            if (voiceId.equals(sp.id) || voiceId.equals(sp.code)) {
                return true;
            }
        }
        return false;
    }

    private static List<Object> hostEngines() {
        long now = System.currentTimeMillis();
        List<Object> cached = sEngines;
        if (cached != null && now - sEnginesAt < CACHE_TTL_MS) {
            return cached;
        }
        List<Object> out = new ArrayList<>();
        try {
            Class<?> helper = Class.forName("K6.d");
            Object res = helper.getMethod("c").invoke(null);
            if (res instanceof List) {
                for (Object o : (List<?>) res) {
                    if (o != null) out.add(o);
                }
            }
        } catch (Throwable ignored) {}
        sEngines = out;
        sEnginesAt = System.currentTimeMillis();
        return out;
    }
}
