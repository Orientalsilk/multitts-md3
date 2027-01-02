package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class EngineNameAuthorityPolicyTest {

    @Test
    public void parsesEngineSectionUntilTopLevelOrSpeakerBoundary() {
        String yaml = "other: x\r\n"
                + "engines:\r\n"
                + "  - code: xiaomi\r\n"
                + "    name: 小米语音\r\n"
                + "  - code: cloud_mimo\r\n"
                + "    name: '小米 MiMo'\r\n"
                + "  - code: bad\r\n"
                + "    name: null\r\n"
                + "  - code: empty\r\n"
                + "  - code: last\r\n"
                + "    name: 最后一项\r\n"
                + "speakers:\r\n";
        LinkedHashMap<String, String> out = EngineNameAuthorityPolicy.parseEngineSection(yaml);
        assertEquals(3, out.size());
        assertEquals("小米语音", out.get("xiaomi"));
        assertEquals("小米 MiMo", out.get("cloud_mimo"));
        assertFalse(out.containsKey("bad"));
        assertFalse(out.containsKey("empty"));
        assertEquals("最后一项", out.get("last"));

        String speakerBreak = "engines:\n  - code: a\n    name: A\n  - !<tts.speaker.Speaker>\n    x: y\n";
        assertEquals(1, EngineNameAuthorityPolicy.parseEngineSection(speakerBreak).size());
    }

    @Test
    public void plansRepairsAndBuildsDiagnosticSummaries() {
        LinkedHashMap<String, String> db = new LinkedHashMap<>();
        db.put("a", "旧A");
        db.put("b", "相同");
        db.put("ghost", "幽灵");
        LinkedHashMap<String, String> yaml = new LinkedHashMap<>();
        yaml.put("a", "新A");
        yaml.put("b", "相同");
        yaml.put("missing", "缺失");

        List<String[]> repairs = EngineNameAuthorityPolicy.planRepairs(db, yaml);
        assertEquals(1, repairs.size());
        assertEquals("a", repairs.get(0)[0]);
        assertEquals("旧A", repairs.get(0)[1]);
        assertEquals("新A", repairs.get(0)[2]);
        assertTrue(EngineNameAuthorityPolicy.planRepairs(null, yaml).isEmpty());

        String report = EngineNameAuthorityPolicy.diffReport(db, yaml);
        assertTrue(report.contains("引擎表 3 行"));
        assertTrue(report.contains("幽灵行 1"));
        assertTrue(report.contains("ghost=幽灵"));
        assertTrue(report.contains("未导入 1"));
        assertTrue(report.contains("改名冲突 1"));
        assertEquals("引擎表·yaml 对比：数据不全", EngineNameAuthorityPolicy.diffReport(null, yaml));

        assertEquals("数据库里没读到 engine 表", EngineNameAuthorityPolicy.dbSummary(null));
        assertTrue(EngineNameAuthorityPolicy.dbSummary(db).contains("3 行"));
        assertEquals("files/ 下没扫到任何带 engines 段的 yaml",
                EngineNameAuthorityPolicy.scanSummary(null));
        Map<String, Map<String, String>> scan = new LinkedHashMap<>();
        scan.put("engines.yaml", yaml);
        assertTrue(EngineNameAuthorityPolicy.scanSummary(scan).contains("engines.yaml: 3 个"));
    }

    @Test
    public void limitsLongDiagnosticListsWithEllipsis() {
        LinkedHashMap<String, String> db = new LinkedHashMap<>();
        for (int i = 0; i < 45; i++) db.put("k" + i, "v" + i);
        String summary = EngineNameAuthorityPolicy.dbSummary(db);
        assertTrue(summary.contains("…"));
        List<String> list = new ArrayList<>();
        for (int i = 0; i < 10; i++) list.add("x" + i);
        assertTrue(EngineNameAuthorityPolicy.scanSummary(
                java.util.Collections.singletonMap("f.yaml", db)).contains("…"));
    }
}
