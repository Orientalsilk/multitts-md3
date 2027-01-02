package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * fix161：按「引擎 + 链路」拆分首块 PCM 与总耗时统计的纯模块。
 *
 * <p>旧诊断只把总耗时混在一起算均值和 P95，离线流式段的首块可能只有 70ms、总耗时却包含整段
 * 播放时间，看起来像"引擎慢 10 秒"。这里把首块与总耗时分开，同时保留失败样本（含无首块失败），
 * 保证离线失败/超时不会被成功样本掩盖。</p>
 */
public class EnginePerfReport {

    public static final class Sample {
        public final String engine;
        public final String transport;
        public final long totalMs;
        public final long firstPcmMs;
        public final boolean ok;
        public final String failPhase;

        public Sample(String engine, String transport, long totalMs, long firstPcmMs,
                      boolean ok, String failPhase) {
            this.engine = engine == null || engine.isEmpty() ? "-" : engine;
            this.transport = transport == null ? "" : transport;
            this.totalMs = Math.max(0L, totalMs);
            this.firstPcmMs = firstPcmMs;
            this.ok = ok;
            this.failPhase = failPhase == null ? "" : failPhase;
        }
    }

    protected EnginePerfReport() {}

    public static String format(List<Sample> samples) {
        if (samples == null || samples.isEmpty()) return "";
        LinkedHashMap<String, List<Sample>> groups = new LinkedHashMap<>();
        for (Sample s : samples) {
            if (s == null) continue;
            String key = s.engine + (s.transport.isEmpty() ? "" : "[" + s.transport + "]");
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
        }
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, List<Sample>> me : groups.entrySet()) {
            List<Sample> list = me.getValue();
            List<Long> totals = new ArrayList<>(list.size());
            List<Long> firsts = new ArrayList<>();
            int okCount = 0;
            int noFirstFail = 0;
            for (Sample s : list) {
                totals.add(s.totalMs);
                if (s.ok) okCount++;
                if (s.firstPcmMs >= 0L) firsts.add(s.firstPcmMs);
                if (!s.ok && (s.firstPcmMs < 0L || "BEFORE_FIRST_PCM".equals(s.failPhase))) noFirstFail++;
            }
            if (out.length() > 0) out.append("\n");
            out.append("• ").append(me.getKey())
                    .append("：").append(okCount).append("/").append(list.size()).append(" 成功")
                    .append(" · 均值 ").append(avg(totals)).append("ms")
                    .append(" · P95 ").append(percentile(totals, 0.95)).append("ms")
                    .append(" · 总P50 ").append(percentile(totals, 0.50)).append("ms");
            if (!firsts.isEmpty()) {
                out.append(" · 首块 P50 ").append(percentile(firsts, 0.50)).append("ms")
                        .append(" / P95 ").append(percentile(firsts, 0.95)).append("ms")
                        .append("(n=").append(firsts.size()).append(")");
            } else {
                out.append(" · 首块 无样本");
            }
            if (noFirstFail > 0) out.append(" · 无首块失败 ").append(noFirstFail);
        }
        return out.toString();
    }

    public static long avg(List<Long> values) {
        if (values == null || values.isEmpty()) return 0L;
        long sum = 0L;
        for (Long v : values) if (v != null) sum += v;
        return sum / values.size();
    }

    public static long percentile(List<Long> values, double p) {
        if (values == null || values.isEmpty()) return 0L;
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int idx = (int) Math.ceil(sorted.size() * p) - 1;
        if (idx < 0) idx = 0;
        if (idx >= sorted.size()) idx = sorted.size() - 1;
        return sorted.get(idx);
    }
}
