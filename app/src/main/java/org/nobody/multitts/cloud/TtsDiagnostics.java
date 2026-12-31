package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.Dialog;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 实时 TTS 合成与角色分配诊断日志（内存环形缓冲，零磁盘开销）：
 * 方便排查外部阅读器（如 Legado）传入的原文、命中角色、实际音色、降级兜底与合成耗时。
 */
public final class TtsDiagnostics {

    private static final int MAX_ENTRIES = 50;
    private static final ArrayDeque<Entry> ENTRIES = new ArrayDeque<>(MAX_ENTRIES);
    private static final java.util.concurrent.atomic.AtomicLong EXPLICIT_E_PRESERVED = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong HOST_EXPLICIT_RULE = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong HOST_EXPLICIT_NER = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong HOST_EXPLICIT_LANG = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong CANCEL_IGNORED_FAILS = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong FALLBACK_OFFLINE = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong CACHE_HITS = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong CACHE_MISSES = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong AUDIO_FORMAT_CONVERSIONS = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong AUDIO_FORMAT_REJECTED = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong AUDIO_PCM_CLIP_EVENTS = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong WATCHDOG_TRIGGERED = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong DIALOGUE_TOTAL = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong DIALOGUE_FALLBACK_GENERIC = new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile String LAST_AUDIO_FORMAT_NOTE = "";
    private static final java.util.concurrent.atomic.AtomicLong RUNTIME_WARNINGS = new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile String LAST_RUNTIME_WARNING = "";
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong> ROLE_HIT_SOURCES =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** fix108：角色中心「听串纠错」摘要——最近归属总体与主要命中来源。 */
    public static String buildRoleHitSummary() {
        long total = DIALOGUE_TOTAL.get();
        long fallback = DIALOGUE_FALLBACK_GENERIC.get();
        long sourced = 0L;
        for (java.util.concurrent.atomic.AtomicLong v : ROLE_HIT_SOURCES.values()) {
            if (v != null) sourced += v.get();
        }
        return "对话归属 " + total + " 句 · 命中具体角色 " + Math.max(0L, sourced)
                + " 次 · 通用对话兜底 " + fallback + " 句";
    }

    /** fix108：命中来源 Top N，给角色中心做透明摘要。 */
    public static List<String> topRoleHitSources(int limit) {
        List<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong>> list = new ArrayList<>();
        for (java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong> e : ROLE_HIT_SOURCES.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue().get() > 0) list.add(e);
        }
        java.util.Collections.sort(list, (a, b) -> Long.compare(b.getValue().get(), a.getValue().get()));
        List<String> out = new ArrayList<>();
        int n = Math.min(limit, list.size());
        for (int i = 0; i < n; i++) {
            out.add(list.get(i).getKey() + " " + list.get(i).getValue().get());
        }
        return out;
    }

    public static void recordRoleHitSource(String source) {
        if (source == null || source.isEmpty()) return;
        java.util.concurrent.atomic.AtomicLong c = ROLE_HIT_SOURCES.get(source);
        if (c == null) {
            c = new java.util.concurrent.atomic.AtomicLong(0L);
            java.util.concurrent.atomic.AtomicLong prev = ROLE_HIT_SOURCES.putIfAbsent(source, c);
            if (prev != null) c = prev;
        }
        c.incrementAndGet();
    }

    public static void incExplicitEPreserved() { EXPLICIT_E_PRESERVED.incrementAndGet(); }

    /** fix147：统计宿主写入 f/e 的来源，不改变归属决策，只给下一轮提供证据。 */
    public static void recordHostExplicitSource(HostSpeakerSource.Source source) {
        if (source == HostSpeakerSource.Source.HOST_RULE) {
            HOST_EXPLICIT_RULE.incrementAndGet();
        } else if (source == HostSpeakerSource.Source.HOST_NER) {
            HOST_EXPLICIT_NER.incrementAndGet();
        } else if (source == HostSpeakerSource.Source.LANGUAGE_TAG) {
            HOST_EXPLICIT_LANG.incrementAndGet();
        }
    }

    public static long getHostExplicitRule() { return HOST_EXPLICIT_RULE.get(); }
    public static long getHostExplicitNer() { return HOST_EXPLICIT_NER.get(); }
    public static long getHostExplicitLang() { return HOST_EXPLICIT_LANG.get(); }
    public static void incCancelIgnoredFail() { CANCEL_IGNORED_FAILS.incrementAndGet(); }
    public static void incFallbackOffline() { FALLBACK_OFFLINE.incrementAndGet(); }
    public static void incCacheHit() { CACHE_HITS.incrementAndGet(); }
    public static void incCacheMiss() { CACHE_MISSES.incrementAndGet(); }
    public static void incWatchdogTriggered() { WATCHDOG_TRIGGERED.incrementAndGet(); }
    public static long getWatchdogTriggered() { return WATCHDOG_TRIGGERED.get(); }
    public static long getCacheHits() { return CACHE_HITS.get(); }
    public static long getCacheMisses() { return CACHE_MISSES.get(); }
    public static void recordRuntimeWarning(String tag, String detail) {
        RUNTIME_WARNINGS.incrementAndGet();
        LAST_RUNTIME_WARNING = (tag != null ? tag : "CloudTts") + ": " + (detail != null ? detail : "");
    }
    public static long getRuntimeWarningCount() { return RUNTIME_WARNINGS.get(); }
    public static String getLastRuntimeWarning() { return LAST_RUNTIME_WARNING; }

    public static void recordAudioFormatConversion(int sampleRate, int audioFormat, int channelCount, String source) {
        AUDIO_FORMAT_CONVERSIONS.incrementAndGet();
        LAST_AUDIO_FORMAT_NOTE = "转换(" + (source != null ? source : "PCM") + "): "
                + CloudAudioDecoder.describePcmEncoding(audioFormat)
                + " " + sampleRate + "Hz ch=" + channelCount + " -> PCM_16BIT ch=1";
    }

    public static void recordAudioFormatIssue(String kind, int sampleRate, int audioFormat, int channelCount, String detail) {
        AUDIO_FORMAT_REJECTED.incrementAndGet();
        LAST_AUDIO_FORMAT_NOTE = (kind != null ? kind : "REJECTED") + ": "
                + CloudAudioDecoder.describePcmEncoding(audioFormat)
                + " " + sampleRate + "Hz ch=" + channelCount
                + (detail != null && !detail.isEmpty() ? " (" + detail + ")" : "");
    }

    public static void recordPcmClipAnomaly(int peakAbs, long clippedSamples, int sampleRate) {
        AUDIO_PCM_CLIP_EVENTS.incrementAndGet();
        LAST_AUDIO_FORMAT_NOTE = "削波异常: peak=" + peakAbs
                + " clipped=" + clippedSamples + " @" + sampleRate + "Hz";
    }

    public static final class Entry {
        public final long timeMs;
        public final String mode;
        public final String textPreview;
        public final String roleAndSpeaker;
        public final String enginePath;
        public final long latencyMs;
        public final boolean ok;
        public final String note;
        public final long firstPcmMs;
        public final long pcmBytes;
        public final boolean keySwitched;
        public final long prefetchWaitMs;
        public final String failPhase;
        public final String endReason;
        /** fix161：链路类型（离线直通 / 在线JS / 云端 / 内置直连），用于分开统计首块与总耗时。 */
        public final String transport;

        Entry(long timeMs, String mode, String textPreview, String roleAndSpeaker,
              String enginePath, long latencyMs, boolean ok, String note,
              long firstPcmMs, long pcmBytes, boolean keySwitched, long prefetchWaitMs,
              String failPhase, String endReason) {
            this(timeMs, mode, textPreview, roleAndSpeaker, enginePath, latencyMs, ok, note,
                    firstPcmMs, pcmBytes, keySwitched, prefetchWaitMs, failPhase, endReason, "");
        }

        Entry(long timeMs, String mode, String textPreview, String roleAndSpeaker,
              String enginePath, long latencyMs, boolean ok, String note,
              long firstPcmMs, long pcmBytes, boolean keySwitched, long prefetchWaitMs,
              String failPhase, String endReason, String transport) {
            this.timeMs = timeMs;
            this.mode = mode;
            this.textPreview = textPreview;
            this.roleAndSpeaker = roleAndSpeaker;
            this.enginePath = enginePath;
            this.latencyMs = latencyMs;
            this.ok = ok;
            this.note = note;
            this.firstPcmMs = firstPcmMs;
            this.pcmBytes = pcmBytes;
            this.keySwitched = keySwitched;
            this.prefetchWaitMs = prefetchWaitMs;
            this.failPhase = failPhase;
            this.endReason = endReason;
            this.transport = transport == null ? "" : transport;
        }
    }

    private TtsDiagnostics() {}

    public static void record(String mode, String text, String roleAndSpeaker,
                              String enginePath, long latencyMs, boolean ok, String note) {
        recordDetailed(mode, text, roleAndSpeaker, enginePath, latencyMs, ok, note,
                -1L, -1L, false, -1L, ok ? "NONE" : "BEFORE_FIRST_PCM", ok ? "OK" : "ERROR");
    }

    public static void recordDetailed(String mode, String text, String roleAndSpeaker,
                                      String enginePath, long latencyMs, boolean ok, String note,
                                      long firstPcmMs, long pcmBytes, boolean keySwitched,
                                      long prefetchWaitMs, String failPhase, String endReason) {
        recordDetailed(mode, text, roleAndSpeaker, enginePath, latencyMs, ok, note,
                firstPcmMs, pcmBytes, keySwitched, prefetchWaitMs, failPhase, endReason, "");
    }

    public static void recordDetailed(String mode, String text, String roleAndSpeaker,
                                      String enginePath, long latencyMs, boolean ok, String note,
                                      long firstPcmMs, long pcmBytes, boolean keySwitched,
                                      long prefetchWaitMs, String failPhase, String endReason,
                                      String transport) {
        // fix120：顶栏引擎过滤/引擎名校验不是 TTS 合成，不能混进“各引擎耗时分布/最近合成记录”。
        if (mode != null && mode.contains("顶栏引擎")) return;
        String preview = text == null ? "" : text.replace('\n', ' ').replace('\r', ' ').trim();
        if (preview.length() > 38) {
            preview = preview.substring(0, 38) + "…";
        }
        Entry e = new Entry(
                System.currentTimeMillis(),
                (mode == null || mode.isEmpty()) ? "单音色" : mode,
                preview,
                (roleAndSpeaker == null || roleAndSpeaker.isEmpty()) ? "-" : roleAndSpeaker,
                (enginePath == null || enginePath.isEmpty()) ? "-" : enginePath,
                Math.max(0L, latencyMs),
                ok,
                note != null ? note : "",
                firstPcmMs,
                pcmBytes,
                keySwitched,
                prefetchWaitMs,
                (failPhase == null || failPhase.isEmpty()) ? (ok ? "NONE" : "BEFORE_FIRST_PCM") : failPhase,
                (endReason == null || endReason.isEmpty()) ? (ok ? "OK" : "ERROR") : endReason,
                transport
        );
        if (e.mode.contains("多角色") && e.roleAndSpeaker != null && !"-".equals(e.roleAndSpeaker)) {
            // fix101：只有"没解析出角色名"的对话才算通用回退。
            // 旧口径把「对话(魏玉) → 男中年-莫远」这种已经点出角色的也计成回退，
            // 真机日志因此显示「通用对话回退 90% (18/20)」，实际裸「对话 → …」只有 10 条。
            String rs = e.roleAndSpeaker;
            // fix155：无角色归属的通用对话兜底统一标为「通用对话/通用对话轮换」，不反查成角色名。
            boolean bareDialogue = "对话".equals(rs) || rs.startsWith("对话 →") || rs.startsWith("对话→")
                    || rs.startsWith("对话 ") || rs.startsWith("通用对话");
            boolean namedDialogue = rs.startsWith("对话(") && rs.indexOf(')') > 2;
            if (bareDialogue) {
                DIALOGUE_TOTAL.incrementAndGet();
                DIALOGUE_FALLBACK_GENERIC.incrementAndGet();
            } else if (namedDialogue || !rs.startsWith("旁白")) {
                DIALOGUE_TOTAL.incrementAndGet();
            }
        }
        synchronized (ENTRIES) {
            if (ENTRIES.size() >= MAX_ENTRIES) {
                ENTRIES.removeFirst();
            }
            ENTRIES.addLast(e);
        }
    }

    /** fix101：测试用口径探针。 */
    static long dialogueTotalForTest() {
        return DIALOGUE_TOTAL.get();
    }

    static long dialogueFallbackForTest() {
        return DIALOGUE_FALLBACK_GENERIC.get();
    }

    public static void clear() {
        synchronized (ENTRIES) {
            ENTRIES.clear();
        }
        EXPLICIT_E_PRESERVED.set(0L);
        HOST_EXPLICIT_RULE.set(0L);
        HOST_EXPLICIT_NER.set(0L);
        HOST_EXPLICIT_LANG.set(0L);
        CANCEL_IGNORED_FAILS.set(0L);
        FALLBACK_OFFLINE.set(0L);
        CACHE_HITS.set(0L);
        CACHE_MISSES.set(0L);
        AUDIO_FORMAT_CONVERSIONS.set(0L);
        AUDIO_FORMAT_REJECTED.set(0L);
        AUDIO_PCM_CLIP_EVENTS.set(0L);
        WATCHDOG_TRIGGERED.set(0L);
        DIALOGUE_TOTAL.set(0L);
        DIALOGUE_FALLBACK_GENERIC.set(0L);
        LAST_AUDIO_FORMAT_NOTE = "";
        ROLE_HIT_SOURCES.clear();
    }

    public static int size() {
        synchronized (ENTRIES) {
            return ENTRIES.size();
        }
    }

    public static String buildReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("【引擎健康与熔断】\n");
        sb.append(EngineHealthMonitor.buildSummaryReport()).append("\n\n");
        sb.append("【跨句对话记忆状态】\n");
        sb.append(DialogueContextTracker.getTrackerSummary()).append("\n");
        String recent = DialogueContextTracker.getRecentDecisions();
        if (!recent.isEmpty()) {
            sb.append("• 最近 20 句归属（谁说的、依据什么）:\n").append(recent).append("\n");
        }
        String roleHealth = HostRoleDoctor.getLastReport();
        if (roleHealth != null && !roleHealth.isEmpty()) {
            sb.append("• ").append(roleHealth).append("\n");
        }
        sb.append("• ").append(SlidingWindowSpeakerCache.getStatsSummary()).append("\n");
        if (!ROLE_HIT_SOURCES.isEmpty()) {
            sb.append("• 命中来源分布: ");
            boolean first = true;
            for (java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong> e : ROLE_HIT_SOURCES.entrySet()) {
                if (!first) sb.append(" · ");
                sb.append(e.getKey()).append("=").append(e.getValue().get());
                first = false;
            }
            sb.append("\n");
        }
        sb.append("\n");
        long hits = CACHE_HITS.get();
        long misses = CACHE_MISSES.get();
        long totalCache = hits + misses;
        String hitRate = totalCache > 0 ? String.format(Locale.US, "%.0f%% (%d/%d)", (hits * 100.0) / totalCache, hits, totalCache) : "0/0";
        sb.append("【宿主状态】\n").append("• ").append(HostBridge.verifyHostContract()).append("\n")
                .append("• ").append(VoicePoolConsistencyChecker.getLastSummary()).append("\n\n");
        long dlgTotal = DIALOGUE_TOTAL.get();
        long dlgFallback = DIALOGUE_FALLBACK_GENERIC.get();
        String dlgFallbackRate = dlgTotal > 0
                ? String.format(Locale.US, "%.0f%% (%d/%d)", (dlgFallback * 100.0) / dlgTotal, dlgFallback, dlgTotal)
                : "0/0";
        sb.append("【关键指标】\n")
                .append("• 缓存命中: ").append(hitRate)
                .append(" · 保留宿主显式音色: ").append(EXPLICIT_E_PRESERVED.get())
                .append(" · 取消隔离未计熔断: ").append(CANCEL_IGNORED_FAILS.get())
                .append(" · 离线兜底: ").append(FALLBACK_OFFLINE.get())
                .append("\n• 通用对话回退: ").append(dlgFallbackRate)
                .append(" · 看门狗放行: ").append(WATCHDOG_TRIGGERED.get())
                .append(" · 音频格式转换: ").append(AUDIO_FORMAT_CONVERSIONS.get())
                .append(" · 格式拒绝: ").append(AUDIO_FORMAT_REJECTED.get())
                .append(" · 削波异常: ").append(AUDIO_PCM_CLIP_EVENTS.get());
        long hostRule = HOST_EXPLICIT_RULE.get();
        long hostNer = HOST_EXPLICIT_NER.get();
        long hostLang = HOST_EXPLICIT_LANG.get();
        if (hostRule + hostNer + hostLang > 0) {
            sb.append("\n• 宿主显式来源: 规则 ").append(hostRule)
                    .append(" · NER/回填 ").append(hostNer)
                    .append(" · 语种标签 ").append(hostLang);
        }
        String lastAudio = LAST_AUDIO_FORMAT_NOTE;
        if (lastAudio != null && !lastAudio.isEmpty()) {
            sb.append("\n• 最近音频诊断: ").append(lastAudio);
        }
        sb.append("\n\n");

        List<Entry> copy;
        synchronized (ENTRIES) {
            copy = new ArrayList<>(ENTRIES);
        }
        String perfSummary = buildEnginePerfSummary(copy);
        if (!perfSummary.isEmpty()) {
            sb.append("【各引擎耗时分布（近 ").append(copy.size()).append(" 条）】\n")
                    .append(perfSummary).append("\n\n");
        }
        sb.append("【最近合成记录（共 ").append(copy.size()).append(" 条，最新在前）】\n");
        if (copy.isEmpty()) {
            sb.append("暂无记录，开始在阅读器中听书或点击试听后将自动采集。");
            return sb.toString();
        }
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        for (int i = copy.size() - 1; i >= 0; i--) {
            Entry e = copy.get(i);
            sb.append("[").append(sdf.format(new Date(e.timeMs))).append("] ")
                    .append(e.ok ? "OK" : "ERR").append(" · ")
                    .append(e.latencyMs).append("ms · ")
                    .append(e.mode).append("\n")
                    .append("  角色/音色: ").append(e.roleAndSpeaker)
                    .append(" | 引擎: ").append(e.enginePath).append("\n")
                    .append("  原文: ").append(e.textPreview);
            String metricsLine = formatMetrics(e);
            if (!metricsLine.isEmpty()) {
                sb.append("\n  指标: ").append(metricsLine);
            }
            if (e.note != null && !e.note.isEmpty()) {
                sb.append("\n  备注: ").append(e.note);
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    static String buildEnginePerfSummary(List<Entry> entries) {
        if (entries == null || entries.isEmpty()) return "";
        List<EnginePerfReport.Sample> samples = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            if (e == null) continue;
            samples.add(new EnginePerfReport.Sample(e.enginePath, e.transport, e.latencyMs,
                    e.firstPcmMs, e.ok, e.failPhase));
        }
        return EnginePerfReport.format(samples);
    }

    private static String formatMetrics(Entry e) {
        StringBuilder msb = new StringBuilder();
        if (e.firstPcmMs >= 0L) {
            msb.append("首块PCM ").append(e.firstPcmMs).append("ms");
        }
        if (e.pcmBytes >= 0L) {
            if (msb.length() > 0) msb.append(" · ");
            msb.append("输出 ").append(e.pcmBytes).append("B");
        }
        if (e.prefetchWaitMs >= 0L) {
            if (msb.length() > 0) msb.append(" · ");
            msb.append("预取等待 ").append(e.prefetchWaitMs).append("ms");
        }
        if (e.keySwitched) {
            if (msb.length() > 0) msb.append(" · ");
            msb.append("切换Key:是");
        }
        if (!e.ok && e.failPhase != null && !"NONE".equals(e.failPhase)) {
            if (msb.length() > 0) msb.append(" · ");
            msb.append("失败阶段:").append("AFTER_FIRST_PCM".equals(e.failPhase) ? "首块PCM后" : "首块PCM前");
        }
        if (e.endReason != null && !e.endReason.isEmpty() && (!e.ok || !"OK".equals(e.endReason))) {
            if (msb.length() > 0) msb.append(" · ");
            msb.append("结束:").append(e.endReason);
        }
        return msb.toString();
    }

    private static String buildRecentEntriesText() {
        List<Entry> copy;
        synchronized (ENTRIES) {
            copy = new ArrayList<>(ENTRIES);
        }
        if (copy.isEmpty()) {
            return "暂无记录，开始在阅读器中听书或点击试听后将自动采集。";
        }
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        for (int i = copy.size() - 1; i >= 0; i--) {
            Entry e = copy.get(i);
            sb.append("[").append(sdf.format(new Date(e.timeMs))).append("] ")
                    .append(e.ok ? "OK" : "ERR").append(" · ")
                    .append(e.latencyMs).append("ms · ")
                    .append(e.mode).append("\n")
                    .append("  角色/音色: ").append(e.roleAndSpeaker)
                    .append(" | 引擎: ").append(e.enginePath).append("\n")
                    .append("  原文: ").append(e.textPreview);
            String metricsLine = formatMetrics(e);
            if (!metricsLine.isEmpty()) {
                sb.append("\n  指标: ").append(metricsLine);
            }
            if (e.note != null && !e.note.isEmpty()) {
                sb.append("\n  备注: ").append(e.note);
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    public static void showDialog(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;

        Button btnRefresh = CloudThemeHelper.createPillButton(activity, "刷新", false);
        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "实时合成诊断与日志", btnRefresh);

        ScrollView outerScroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        outerScroll.addView(body);
        outer.addView(outerScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 卡片 1：运行概览（引擎健康、在听书目与缓存、异常监测）
        LinearLayout metaCard = CloudThemeHelper.createCard(activity);
        metaCard.addView(CloudThemeHelper.createSectionTitle(activity, "运行概览"));
        final TextView tvMeta = new TextView(activity);
        tvMeta.setTextSize(12.5f);
        tvMeta.setLineSpacing(CloudThemeHelper.dp(activity, 2), 1.0f);
        tvMeta.setTextColor(CloudThemeHelper.textPrimary(activity));
        tvMeta.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        metaCard.addView(tvMeta);
        body.addView(metaCard);

        // 卡片 2：最近 50 条合成流水
        LinearLayout logCard = CloudThemeHelper.createCard(activity);
        final TextView tvLogTitle = CloudThemeHelper.createSectionTitle(activity, "最近合成流水");
        logCard.addView(tvLogTitle);

        ScrollView scroll = new ScrollView(activity);
        final TextView tvLog = new TextView(activity);
        tvLog.setTextSize(11.5f);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setTextColor(CloudThemeHelper.textPrimary(activity));
        tvLog.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(tvLog);
        // 内层 ScrollView 套在 outerScroll 中会被父容器拦截纵向手势，导致只能看到顶部几条；
        // 触摸日志区域时先禁用父级拦截，滑到边界后再交还外层，保证日志和整页都能滚动。
        scroll.setOnTouchListener(new View.OnTouchListener() {
            private float downY;
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (v.getParent() != null) {
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downY = event.getY();
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                            break;
                        case MotionEvent.ACTION_MOVE:
                            float dy = event.getY() - downY;
                            if ((dy > 0 && !v.canScrollVertically(-1))
                                    || (dy < 0 && !v.canScrollVertically(1))) {
                                v.getParent().requestDisallowInterceptTouchEvent(false);
                            }
                            break;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            v.getParent().requestDisallowInterceptTouchEvent(false);
                            break;
                    }
                }
                return false;
            }
        });
        int maxH = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.38f);
        logCard.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));
        body.addView(logCard);

        // 卡片 3：听错了当场改（同书同句以后按纠正结果走）
        LinearLayout fixCard = CloudThemeHelper.createCard(activity);
        fixCard.addView(CloudThemeHelper.createSectionTitle(activity, "听串了？点一句改过来"));
        TextView tvFixTip = new TextView(activity);
        tvFixTip.setTextSize(12f);
        tvFixTip.setTextColor(CloudThemeHelper.textSecondary(activity));
        tvFixTip.setText("下面是刚念过的句子。哪句明显不是这个人，点一下选正确角色；同一本书里开头相同的句子以后直接按这个走。");
        fixCard.addView(tvFixTip);
        Button btnFix = CloudThemeHelper.createPillButton(activity, "纠正最近一句", true);
        btnFix.setOnClickListener(v -> openCorrectionFlow(activity, null));
        LinearLayout.LayoutParams fixLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fixLp.topMargin = CloudThemeHelper.dp(activity, 8);
        fixCard.addView(btnFix, fixLp);
        body.addView(fixCard);

        final Runnable refreshUi = () -> {
            long hits = CACHE_HITS.get();
            long misses = CACHE_MISSES.get();
            long totalCache = hits + misses;
            String hitStr = totalCache > 0
                    ? String.format(Locale.US, "%.0f%% (%d/%d)", (hits * 100.0) / totalCache, hits, totalCache)
                    : "0/0";
            String activeBook = AudioPostProcessCallback.getActiveBookName(activity);
            String bookLabel = activeBook.isEmpty() ? "通用模式" : ("《" + activeBook + "》");
            String overview = EngineHealthMonitor.buildSummaryReport()
                    + "\n• 当前书目：" + bookLabel + " · 缓存命中 " + hitStr
                    + "\n• 异常监测：离线降级 " + FALLBACK_OFFLINE.get()
                    + " · 削波 " + AUDIO_PCM_CLIP_EVENTS.get()
                    + " · 格式拒收 " + AUDIO_FORMAT_REJECTED.get()
                    + "\n\n" + DialogueContextTracker.getTrackerSummary();
            tvMeta.setText(overview);
            tvLogTitle.setText("最近合成流水（共 " + size() + " 条，最新在前）");
            tvLog.setText(buildRecentEntriesText());
        };
        refreshUi.run();

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        int gap = CloudThemeHelper.dp(activity, 5);
        int padH = CloudThemeHelper.dp(activity, 6);
        int padV = CloudThemeHelper.dp(activity, 9);

        Button btnResetFuse = CloudThemeHelper.createPillButton(activity, "重置熔断", false);
        btnResetFuse.setTextSize(12f);
        btnResetFuse.setSingleLine(true);
        btnResetFuse.setPadding(padH, padV, padH, padV);
        LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rfLp.rightMargin = gap;
        btnRow.addView(btnResetFuse, rfLp);

        Button btnReset = CloudThemeHelper.createPillButton(activity, "重置日志", false);
        btnReset.setTextSize(12f);
        btnReset.setSingleLine(true);
        btnReset.setPadding(padH, padV, padH, padV);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rLp.rightMargin = gap;
        btnRow.addView(btnReset, rLp);

        Button btnClose = CloudThemeHelper.createPillButton(activity, "关闭", false);
        btnClose.setTextSize(12f);
        btnClose.setSingleLine(true);
        btnClose.setPadding(padH, padV, padH, padV);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f);
        cLp.rightMargin = gap;
        btnRow.addView(btnClose, cLp);

        Button btnCopy = CloudThemeHelper.createPillButton(activity, "复制报告", true);
        btnCopy.setTextSize(12f);
        btnCopy.setSingleLine(true);
        btnCopy.setPadding(padH, padV, padH, padV);
        btnRow.addView(btnCopy, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));
        outer.addView(btnRow);

        String healthSummary = EngineHealthMonitor.buildSummaryReport();
        if (healthSummary != null && (healthSummary.contains("最近错误") || healthSummary.contains("异常") || healthSummary.contains("熔断"))) {
            final CloudErrorActionHelper.Advice advice = CloudErrorActionHelper.classify(healthSummary);
            LinearLayout advRow = new LinearLayout(activity);
            advRow.setOrientation(LinearLayout.HORIZONTAL);
            advRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams advLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            advLp.topMargin = gap;
            advRow.setLayoutParams(advLp);

            TextView tvAdv = new TextView(activity);
            tvAdv.setText("建议：" + advice.summary);
            tvAdv.setTextSize(11.5f);
            tvAdv.setTextColor(0xFFD97706);
            advRow.addView(tvAdv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button btnAdv = CloudThemeHelper.createPillButton(activity, advice.actionLabel, false);
            btnAdv.setTextSize(11f);
            btnAdv.setSingleLine(true);
            btnAdv.setOnClickListener(v -> {
                if (CloudErrorActionHelper.ACTION_EDIT_KEY.equals(advice.actionId)
                        || CloudErrorActionHelper.ACTION_LOWER_CONCURRENCY.equals(advice.actionId)) {
                    try {
                        activity.startActivity(new android.content.Intent(activity,
                                org.nobody.multitts.cloud.ui.CloudEngineActivity.class));
                    } catch (Throwable ignored) {}
                } else if (CloudErrorActionHelper.ACTION_COMPLETE_POOL.equals(advice.actionId)) {
                    SynthesisLimiter.runBackground(() -> {
                        RoleTemplateHelper.TemplateResult tr = RoleTemplateHelper.completeTemplates(activity);
                        CloudThemeHelper.safeRunOnUi(activity, () ->
                                Toast.makeText(activity, tr.message, Toast.LENGTH_LONG).show());
                    });
                } else {
                    Toast.makeText(activity, advice.summary, Toast.LENGTH_LONG).show();
                }
            });
            advRow.addView(btnAdv);
            outer.addView(advRow);
        }

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        btnRefresh.setOnClickListener(v -> {
            refreshUi.run();
            Toast.makeText(activity, "已刷新最新状态", Toast.LENGTH_SHORT).show();
        });
        btnResetFuse.setOnClickListener(v -> {
            EngineHealthMonitor.resetAll();
            refreshUi.run();
            Toast.makeText(activity, "已重置所有引擎熔断状态", Toast.LENGTH_SHORT).show();
        });
        btnReset.setOnClickListener(v -> {
            DialogueContextTracker.reset();
            clear();
            refreshUi.run();
            Toast.makeText(activity, "已重置跨句对话记忆并清空日志", Toast.LENGTH_SHORT).show();
        });
        btnCopy.setOnClickListener(v -> {
            try {
                ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("MultiTTS_Diagnostics", buildReport()));
                    Toast.makeText(activity, "已复制最新诊断报告到剪贴板", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception ignored) {}
        });
        btnClose.setOnClickListener(v -> CloudThemeHelper.safeDismissDialog(dialog));
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    // ===== 听错纠正：最近 20 句 → 选正确角色 → 写入纠正表 =====
    /** 侧边栏 / 声音池直入口：直接打开「最近 20 句听串纠错」列表。 */
    public static void showCorrectionDialog(final Activity activity) {
        openCorrectionFlow(activity, null);
    }

    /** fix108：角色中心内嵌纠错入口，保存后回调刷新列表。 */
    public static void startRoleCorrection(final Activity activity,
                                           final DialogueContextTracker.RecentSegment seg,
                                           final Runnable onSaved) {
        if (activity == null || activity.isFinishing() || seg == null) return;
        pickCorrectRole(activity, seg, onSaved);
    }

    private static void openCorrectionFlow(final Activity activity, final Runnable onSaved) {
        if (activity == null || activity.isFinishing()) return;
        final List<DialogueContextTracker.RecentSegment> segs = DialogueContextTracker.getRecentSegments();
        if (segs.isEmpty()) {
            Toast.makeText(activity, "还没有归属记录，先听几句再来", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[segs.size()];
        final String bookForRoles = segs.get(0).book;
        java.util.List<String> knownRoles = null;
        try {
            knownRoles = HostBridge.listBookRoles(bookForRoles);
        } catch (Throwable ignored) {}
        for (int i = 0; i < segs.size(); i++) {
            DialogueContextTracker.RecentSegment seg = segs.get(i);
            String label = seg.label();
            // 宿主偶尔把「指点迷津」「常言有」这种成语/短句塞进角色位。它们不在角色表里，
            // 标出来，别让人以为 App 真把这四个字当成了人物。
            String pureRole = DialogueContextTracker.stripBookPrefix(seg.role);
            if (knownRoles != null && !knownRoles.isEmpty() && !pureRole.isEmpty()
                    && !"旁白".equals(pureRole) && !"未归属".equals(pureRole)
                    && !pureRole.startsWith("第一人称") && !knownRoles.contains(pureRole)) {
                label = label + "（角色表里没有这个名）";
            }
            labels[i] = label;
        }
        String book = segs.get(0).book;
        String title = (book == null || book.isEmpty())
                ? ("哪一句听错了？（最近 " + segs.size() + " 句）")
                : ("哪一句听错了？·《" + book + "》最近 " + segs.size() + " 句");
        CloudThemeHelper.showActionList(activity, title,
                "点一句 → 再选它真正是谁说的", null, CloudThemeHelper.itemsOf(labels),
                which -> pickCorrectRole(activity, segs.get(which), onSaved));
    }

    private static void pickCorrectRole(final Activity activity,
                                        final DialogueContextTracker.RecentSegment seg,
                                        final Runnable onSaved) {
        final List<String> roles = HostBridge.listBookRoles(seg.book);
        final List<String> options = new ArrayList<>(roles);
        options.add("其他角色（手动输入）");
        // 用单选而不是动作列表：把"当前是谁"用 ✓ 标出来，
        // 纠正完再打开就能看到勾已经挪到新角色上，不用靠记。
        int checked = -1;
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).equals(seg.role)) {
                checked = i;
                break;
            }
        }
        final String subtitle = seg.role.isEmpty()
                ? "保存后同一本书的后续同类句子会跟着纠正"
                : ("当前是「" + seg.role + "」· 保存后同一本书的后续同类句子会跟着纠正");
        CloudThemeHelper.showSingleChoice(activity,
                "这句其实是" + (seg.role.isEmpty() ? "谁" : "（不是 " + seg.role + "）") + "说的？",
                subtitle, options.toArray(new String[0]), checked,
                which -> {
                    if (which == options.size() - 1) {
                        promptManualRole(activity, seg, onSaved);
                    } else {
                        saveCorrection(activity, seg, options.get(which), onSaved);
                    }
                });
    }

    private static void promptManualRole(final Activity activity,
                                         final DialogueContextTracker.RecentSegment seg,
                                         final Runnable onSaved) {
        CloudThemeHelper.showInput(activity, "手动填角色名", null, "角色名，如：陆长河", "", 1, "确定", text -> {
            String name = text == null ? "" : text.trim();
            if (name.isEmpty()) {
                Toast.makeText(activity, "角色名不能为空", Toast.LENGTH_SHORT).show();
                return;
            }
            saveCorrection(activity, seg, name, onSaved);
        }, null);
    }

    /** 本书分配表里这个角色绑的音色（只用于列表回显，取不到就返回 null，不影响纠正结果）。 */
    private static String resolveRoleVoice(Activity activity, String book, String role) {
        try {
            java.util.Map<String, String> bindings = BookHealthChecker.loadBookBindings(book);
            if (bindings == null) return null;
            return bindings.get(role);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void saveCorrection(Activity activity, DialogueContextTracker.RecentSegment seg,
                                       String role, Runnable onSaved) {
        int r = RoleCorrectionStore.put(activity, seg.book, seg.text, seg.prevText, role);
        if (r == RoleCorrectionStore.SAVED) {
            // 回显即时刷新：纠正表已经写了，但"最近 20 句"读的是内存环形缓冲，不刷就还显示旧角色
            DialogueContextTracker.updateRecentSegmentRole(seg, role);
            String roleVoice = resolveRoleVoice(activity, seg.book, role);
            if (roleVoice != null && !roleVoice.isEmpty()) {
                DialogueContextTracker.updateRecentSegmentVoice(seg, roleVoice);
            }
            boolean shortLine = RoleCorrectionStore.isShortLine(seg.text);
            Toast.makeText(activity,
                    shortLine ? ("已记住：" + role + "（短句，只按上一句的上下文生效）")
                              : ("已记住：" + role + "（同书同句以后按这个走）"),
                    Toast.LENGTH_LONG).show();
            if (onSaved != null) onSaved.run();
        } else if (r == RoleCorrectionStore.TOO_SHORT_NO_CONTEXT) {
            Toast.makeText(activity, "这句太短又没有上文可对照，记了会误伤全书，先不记", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(activity, "没记住，句子为空或角色无效", Toast.LENGTH_SHORT).show();
        }
    }
}
