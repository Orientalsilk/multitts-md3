package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.EnginePerfReport;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** fix161：引擎耗时按首块/总耗时、链路与失败同口径分开统计。 */
public class EnginePerfReportFix161Test {

    private static EnginePerfReport.Sample s(String eng, String tr, long total, long first, boolean ok, String phase) {
        return new EnginePerfReport.Sample(eng, tr, total, first, ok, phase);
    }

    @Test
    public void firstPcmIsSeparatedFromPlaybackTotal() {
        List<EnginePerfReport.Sample> list = Arrays.asList(
                s("MS", "离线直通", 7000L, 75L, true, "NONE"),
                s("MS", "离线直通", 9000L, 95L, true, "NONE"),
                s("MS", "离线直通", 8000L, 110L, true, "NONE"),
                s("MS", "在线JS", 600L, 300L, true, "NONE")
        );
        String out = EnginePerfReport.format(list);
        assertTrue(out.contains("MS[离线直通]：3/3 成功"));
        assertTrue(out.contains("首块 P50 95ms / P95 110ms(n=3)"));
        assertTrue(out.contains("MS[在线JS]：1/1 成功"));
        assertTrue(out.split("\n").length == 2);
    }

    @Test
    public void failuresStayInTotalAndCountAsNoFirstFailure() {
        List<EnginePerfReport.Sample> list = new ArrayList<>();
        list.add(s("BDeTTS", "离线直通", 1200L, 50L, true, "NONE"));
        list.add(s("BDeTTS", "离线直通", 15000L, -1L, false, "BEFORE_FIRST_PCM"));
        list.add(s("BDeTTS", "离线直通", 3000L, 90L, false, "AFTER_FIRST_PCM"));
        String out = EnginePerfReport.format(list);
        assertTrue(out.contains("BDeTTS[离线直通]：1/3 成功"));
        assertTrue(out.contains("无首块失败 1"));
        // 首块样本只统计真正产出过首块的 2 条，不把 -1 当 0ms 拉低
        assertTrue(out.contains("(n=2)"));
    }

    @Test
    public void cacheHitsDoNotPolluteEngineSynthesisLatency() {
        List<EnginePerfReport.Sample> list = Arrays.asList(
                s("MS", "离线直通", 8000L, 80L, true, "NONE"),
                s("MS", "缓存命中", 0L, 0L, true, "NONE")
        );
        String out = EnginePerfReport.format(list);
        assertTrue(out.contains("MS[离线直通]：1/1 成功 · 均值 8000ms"));
        assertTrue(out.contains("MS[缓存命中]：1/1 成功 · 均值 0ms"));
    }

    @Test
    public void diagnosticsReportShowsTransportAndFirstPcm() {
        TtsDiagnostics.clear();
        TtsDiagnostics.recordDetailed("多角色分段", "测试", "旁白 → 云希", "MS", 7000L, true,
                "离线直通", 80L, 1000L, false, -1L, "NONE", "OK", "离线直通");
        TtsDiagnostics.recordDetailed("多角色分段", "测试", "旁白 → 云希", "MS", 9000L, true,
                "离线直通", 100L, 1000L, false, -1L, "NONE", "OK", "离线直通");
        String report = TtsDiagnostics.buildReport();
        assertTrue(report.contains("微软离线[离线直通]：2/2 成功"));
        assertTrue(report.contains("首块 P50 80ms / P95 100ms(n=2)"));
        assertEquals(2, EnginePerfReport.percentile(Arrays.asList(10L, 20L, 30L, 40L), 0.5) >= 20L ? 2 : 0);
    }
}
