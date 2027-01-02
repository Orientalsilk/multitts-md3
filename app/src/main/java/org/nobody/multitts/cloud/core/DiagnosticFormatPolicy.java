package org.nobody.multitts.cloud.core;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 实时合成诊断记录的纯格式化策略：指标行与最近记录文本。
 */
public final class DiagnosticFormatPolicy {

    private DiagnosticFormatPolicy() {
    }

    public static class Record {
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
        public final String transport;

        public Record(long timeMs, String mode, String textPreview, String roleAndSpeaker,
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

    public static String formatMetrics(Record e) {
        if (e == null) return "";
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

    public static String formatRoleHitSummary(long total, long fallback, long sourced) {
        return "对话归属 " + total + " 句 · 命中具体角色 " + Math.max(0L, sourced)
                + " 次 · 通用对话兜底 " + fallback + " 句";
    }

    public static java.util.List<String> buildTopRoleHitSources(java.util.Map<String, ? extends Number> counts, int limit) {
        java.util.List<java.util.Map.Entry<String, ? extends Number>> list = new java.util.ArrayList<>();
        if (counts != null) {
            for (java.util.Map.Entry<String, ? extends Number> e : counts.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue().longValue() > 0) {
                    list.add(e);
                }
            }
        }
        java.util.Collections.sort(list, (a, b) -> Long.compare(b.getValue().longValue(), a.getValue().longValue()));
        java.util.List<String> out = new java.util.ArrayList<>();
        int n = Math.min(Math.max(0, limit), list.size());
        for (int i = 0; i < n; i++) {
            out.add(list.get(i).getKey() + " " + list.get(i).getValue().longValue());
        }
        return out;
    }

    public static String buildRecentEntriesText(List<? extends Record> entries) {
        if (entries == null || entries.isEmpty()) {
            return "暂无记录，开始在阅读器中听书或点击试听后将自动采集。";
        }
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        for (int i = entries.size() - 1; i >= 0; i--) {
            Record e = entries.get(i);
            if (e == null) continue;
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
}
