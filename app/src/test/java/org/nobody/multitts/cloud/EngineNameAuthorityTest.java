package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * fix39：顶栏引擎名的权威来源。
 *
 * <p>背景：顶栏 chip 的文本来自数据库 engine 表（{@code K6.d.c()} → {@code engineDao().d()}），
 * yaml 只在「重载数据」时 upsert 进表、从不删多余行。所以库里会留着一批 yaml 里根本没有的名字
 * （用户在 VSCode 里全局搜「微软语音」「Edge接口」都搜不到，就是这种情况）。
 * 这里验证纯逻辑部分：yaml engines 段解析、差异报告、改名修正计划。</p>
 */
public class EngineNameAuthorityTest {

    /** 用户 config.yaml 里 engines 段的真实形状（截图逐字）。 */
    private static final String CONFIG_YAML =
            "!!org.nobody.multitts.tts.engine.EngineConfig\n"
                    + "engines:\n"
                    + "- code: sougou\n"
                    + "  name: 搜狗TTS\n"
                    + "  note: null\n"
                    + "- code: msctts\n"
                    + "  name: MscTTS\n"
                    + "  note: null\n"
                    + "- code: microsoft\n"
                    + "  name: MS\n"
                    + "  note: ''\n"
                    + "  type: inner\n"
                    + "- code: bdetts\n"
                    + "  name: BDeTTS\n"
                    + "  note: null\n"
                    + "- code: vcstts\n"
                    + "  name: VcsTTS\n"
                    + "  note: null\n"
                    + "- code: bdotts\n"
                    + "  name: BDoTTS\n"
                    + "  note: null\n"
                    + "- code: msttrans\n"
                    + "  name: 微软翻译\n"
                    + "  note: null\n"
                    + "- code: edgetts\n"
                    + "  name: EdgeTTS\n"
                    + "  note: null\n"
                    + "  type: inner\n"
                    + "- code: weread\n"
                    + "  name: WeRead\n"
                    + "  note: ''\n"
                    + "  type: inner\n"
                    + "- code: xiaomi\n"
                    + "  name: 小米语音\n"
                    + "  note: null\n"
                    + "  type: inner\n"
                    + "- code: bytedance\n"
                    + "  name: 字节跳动\n"
                    + "  note: ''\n"
                    + "  type: inner\n"
                    + "- code: cloud_7fc25b7c\n"
                    + "  name: 火山引擎\n"
                    + "  note: ''\n"
                    + "  type: cloud\n"
                    + "- !!org.nobody.multitts.tts.speaker.Speaker\n"
                    + "  avatar: null\n"
                    + "  code: zh-CN-liaoning-XiaobeiNeural\n"
                    + "  desc: 方言、幽默\n"
                    + "  name: 女青年-方言-晓北\n";

    @Test
    public void parsesEnginesSectionExactly() {
        LinkedHashMap<String, String> m = EngineNameAuthority.parseEngineSection(CONFIG_YAML);
        assertEquals(12, m.size());
        assertEquals("MS", m.get("microsoft"));
        assertEquals("EdgeTTS", m.get("edgetts"));
        assertEquals("BDeTTS", m.get("bdetts"));
        assertEquals("BDoTTS", m.get("bdotts"));
        assertEquals("微软翻译", m.get("msttrans"));
        assertEquals("小米语音", m.get("xiaomi"));
        assertEquals("火山引擎", m.get("cloud_7fc25b7c"));
    }

    @Test
    public void speakerSectionNeverLeaksIntoEngines() {
        LinkedHashMap<String, String> m = EngineNameAuthority.parseEngineSection(CONFIG_YAML);
        // Speaker 的 code 是 zh-CN-liaoning-XiaobeiNeural，不能被当成引擎
        assertNull(m.get("zh-CN-liaoning-XiaobeiNeural"));
        assertFalse(m.containsKey("方言、幽默"));
    }

    @Test
    public void stopsAtNextTopLevelKey() {
        String yaml = "engines:\n"
                + "- code: a\n"
                + "  name: A\n"
                + "roles: []\n"
                + "- code: b\n"
                + "  name: B\n";
        Map<String, String> m = EngineNameAuthority.parseEngineSection(yaml);
        assertEquals(1, m.size());
        assertEquals("A", m.get("a"));
        assertFalse(m.containsKey("b"));
    }

    @Test
    public void nullAndEmptyNamesAreSkipped() {
        String yaml = "engines:\n"
                + "- code: a\n"
                + "  name: null\n"
                + "- code: b\n"
                + "  name: ''\n"
                + "- code: c\n"
                + "  name: C\n";
        Map<String, String> m = EngineNameAuthority.parseEngineSection(yaml);
        assertEquals(1, m.size());
        assertEquals("C", m.get("c"));
    }

    @Test
    public void diffReportFindsGhostsAndRenames() {
        Map<String, String> yaml = EngineNameAuthority.parseEngineSection(CONFIG_YAML);
        LinkedHashMap<String, String> db = new LinkedHashMap<>();
        db.put("microsoft", "微软语音");   // 库里旧名，yaml 里是 MS → 改名冲突
        db.put("edgetts", "Edge接口");     // 同上
        db.put("xiaomi", "小米语音");      // 一致，不该报
        db.put("msttrans", "火山翻译");    // 冲突
        db.put("ghost_code", "幽灵引擎");  // yaml 没有 → 幽灵行

        String report = EngineNameAuthority.diffReport(db, yaml);
        assertTrue(report.contains("引擎表 5 行"));
        assertTrue(report.contains("幽灵行 1"));
        assertTrue(report.contains("ghost_code=幽灵引擎"));
        assertTrue(report.contains("改名冲突 3"));
        assertTrue(report.contains("microsoft:微软语音->MS"));
        assertFalse(report.contains("xiaomi:小米语音"));

        List<String[]> plan = EngineNameAuthority.planRepairs(db, yaml);
        assertEquals(3, plan.size());
        for (String[] p : plan) {
            assertFalse("幽灵行不该被改写", "ghost_code".equals(p[0]));
        }
    }

    @Test
    public void authorityNameFallsBackWhenUnknown() {
        // 单测里没有 filesDir，cachedNames() 为 null，必须原样返回 fallback，不能抛
        assertEquals("MS", EngineNameAuthority.authorityName("microsoft", "MS"));
        assertEquals("whatever", EngineNameAuthority.authorityName("nope", "whatever"));
    }

    @Test
    public void scanSummaryShowsPerFileNames() {
        Map<String, Map<String, String>> scan = new LinkedHashMap<>();
        Map<String, String> bak = new LinkedHashMap<>();
        bak.put("microsoft", "微软语音");
        bak.put("edgetts", "Edge接口");
        scan.put("engines.bak.yaml", bak);
        Map<String, String> live = new LinkedHashMap<>();
        live.put("microsoft", "MS");
        scan.put("config.yaml", live);

        String s = EngineNameAuthority.scanSummary(scan);
        assertTrue(s.contains("engines.bak.yaml: 2 个"));
        assertTrue(s.contains("microsoft=微软语音"));
        assertTrue(s.contains("config.yaml: 1 个"));
    }

    @Test
    public void summariesDegradeGracefully() {
        assertTrue(EngineNameAuthority.scanSummary(null).contains("没扫到"));
        assertTrue(EngineNameAuthority.dbSummary(null).contains("没读到"));
        LinkedHashMap<String, String> db = new LinkedHashMap<>();
        db.put("microsoft", "MS");
        assertTrue(EngineNameAuthority.dbSummary(db).contains("1 行"));
        assertTrue(EngineNameAuthority.dbSummary(db).contains("microsoft=MS"));
    }
}
