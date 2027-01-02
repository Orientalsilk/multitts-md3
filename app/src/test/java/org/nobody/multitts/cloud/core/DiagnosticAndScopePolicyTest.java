package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class DiagnosticAndScopePolicyTest {

    @Test
    public void formatsMetricsForOkAndFailedRecords() {
        DiagnosticFormatPolicy.Record ok = new DiagnosticFormatPolicy.Record(
                1L, "云端", "a", "r", "Azure", 200L, true, "",
                120L, 2048L, true, 30L, "NONE", "OK", "cloud");
        assertEquals("首块PCM 120ms · 输出 2048B · 预取等待 30ms · 切换Key:是",
                DiagnosticFormatPolicy.formatMetrics(ok));
        DiagnosticFormatPolicy.Record bad = new DiagnosticFormatPolicy.Record(
                2L, "单音色", "b", "r", "BDoTTS", 500L, false, "err",
                -1L, -1L, false, -1L, "AFTER_FIRST_PCM", "TIMEOUT", "");
        assertEquals("失败阶段:首块PCM后 · 结束:TIMEOUT",
                DiagnosticFormatPolicy.formatMetrics(bad));
        assertEquals("", DiagnosticFormatPolicy.formatMetrics(null));
    }

    @Test
    public void buildsRecentEntriesNewestFirstAndHandlesEmpty() {
        assertEquals("暂无记录，开始在阅读器中听书或点击试听后将自动采集。",
                DiagnosticFormatPolicy.buildRecentEntriesText(Collections.emptyList()));
        DiagnosticFormatPolicy.Record r = new DiagnosticFormatPolicy.Record(
                1L, "模式A", "原文A", "角色A", "引擎A", 123L, true, "备注A",
                -1L, -1L, false, -1L, "NONE", "OK", "");
        String text = DiagnosticFormatPolicy.buildRecentEntriesText(Collections.singletonList(r));
        assertTrue(text.contains("OK · 123ms · 模式A"));
        assertTrue(text.contains("角色/音色: 角色A | 引擎: 引擎A"));
        assertTrue(text.contains("备注: 备注A"));
    }

    @Test
    public void roleHitSummaryAndTopSources() {
        assertEquals("对话归属 10 句 · 命中具体角色 4 次 · 通用对话兜底 2 句",
                DiagnosticFormatPolicy.formatRoleHitSummary(10L, 2L, 4L));
        assertEquals("对话归属 0 句 · 命中具体角色 0 次 · 通用对话兜底 0 句",
                DiagnosticFormatPolicy.formatRoleHitSummary(0L, 0L, -3L));
        java.util.Map<String, Long> counts = new java.util.HashMap<>();
        counts.put("旁白主语", 2L);
        counts.put("称呼", 5L);
        counts.put("零", 0L);
        java.util.List<String> top = DiagnosticFormatPolicy.buildTopRoleHitSources(counts, 1);
        assertEquals(Collections.singletonList("称呼 5"), top);
        assertEquals(2, DiagnosticFormatPolicy.buildTopRoleHitSources(counts, 10).size());
    }

    @Test
    public void scopesPresentRolesFromWindowOverlapAndRecentScene() {
        Set<String> known = new HashSet<>(Arrays.asList(
                "《书》+张三", "《书》+李四", "《书》+王五"));
        assertEquals(new HashSet<>(Arrays.asList("张三", "李四")),
                SpeakerAttributionPolicy.scopePresentRoles(known, "张三对李四说", null, null));
        assertEquals(new HashSet<>(Collections.singletonList("王五")),
                SpeakerAttributionPolicy.scopePresentRoles(known, "无人出现",
                        Arrays.asList("王五→旁白: 文本"), null));
        assertEquals(new HashSet<>(Collections.singletonList("李四")),
                SpeakerAttributionPolicy.scopePresentRoles(known, "无人出现", null,
                        Arrays.asList("李四", "不在候选")));
    }
}
