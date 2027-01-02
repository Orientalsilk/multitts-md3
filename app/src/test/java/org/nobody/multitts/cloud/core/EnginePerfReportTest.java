package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class EnginePerfReportTest {

    @Test
    public void returnsEmptyForNullAndEmptyInput() {
        assertEquals("", EnginePerfReport.format(null));
        assertEquals("", EnginePerfReport.format(new ArrayList<>()));
        assertEquals("", EnginePerfReport.format(Arrays.asList((EnginePerfReport.Sample) null)));
    }

    @Test
    public void groupsByEngineAndTransportAndKeepsFailureSamples() {
        List<EnginePerfReport.Sample> list = Arrays.asList(
                new EnginePerfReport.Sample("", null, -5, 30, true, "OK"),
                new EnginePerfReport.Sample("edge", "ws", 500, 100, true, null),
                new EnginePerfReport.Sample("edge", "ws", 1500, -1, false, "BEFORE_FIRST_PCM"),
                new EnginePerfReport.Sample("edge", "http", 400, 90, false, "AFTER_FIRST_PCM"));
        String out = EnginePerfReport.format(list);
        assertTrue(out.startsWith("• -：1/1 成功 · 均值 0ms"));
        assertTrue(out.contains("• edge[ws]：1/2 成功"));
        assertTrue(out.contains("首块 P50 100ms / P95 100ms(n=1)"));
        assertTrue(out.contains("无首块失败 1"));
        assertTrue(out.contains("• edge[http]：0/1 成功"));
        assertTrue(out.contains("首块 P50 90ms / P95 90ms(n=1)"));
    }

    @Test
    public void computesAverageAndNearestRankPercentile() {
        List<Long> values = Arrays.asList(10L, 20L, 30L, 40L);
        assertEquals(25L, EnginePerfReport.avg(values));
        assertEquals(0L, EnginePerfReport.avg(null));
        assertEquals(10L, EnginePerfReport.percentile(values, 0.0));
        assertEquals(20L, EnginePerfReport.percentile(values, 0.5));
        assertEquals(40L, EnginePerfReport.percentile(values, 0.95));
        assertEquals(40L, EnginePerfReport.percentile(values, 1.0));
        assertEquals(0L, EnginePerfReport.percentile(new ArrayList<>(), 0.95));
    }
}
