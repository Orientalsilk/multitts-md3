package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/** fix147：宿主内置 Ner/Ngr 桥接层的纯 JVM 回归。 */
public class HostNlpBridgeTest {

    @After
    public void tearDown() {
        HostNlpBridge.setEngineForTest(null);
    }

    @Test
    public void testRecognizeNamesSanitizesAndDeduplicates() {
        HostNlpBridge.setEngineForTest(new HostNlpBridge.Engine() {
            @Override
            public List<String> recognizeNames(String text) {
                return Arrays.asList(" 李承乾 ", "李承乾", "", "乾", "lang:zh", null, "长孙冲");
            }

            @Override
            public Integer predictGenderLabel(String name) {
                return null;
            }
        });
        List<String> names = HostNlpBridge.recognizeNames("李承乾看着长孙冲说道。");
        assertEquals(Arrays.asList("李承乾", "长孙冲"), names);
    }

    @Test
    public void testLongTextIsChunkedWithinNerLimit() {
        final List<String> chunks = new ArrayList<>();
        HostNlpBridge.setEngineForTest(new HostNlpBridge.Engine() {
            @Override
            public List<String> recognizeNames(String text) {
                chunks.add(text);
                return Collections.emptyList();
            }

            @Override
            public Integer predictGenderLabel(String name) {
                return null;
            }
        });
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 70; i++) sb.append('甲');
        HostNlpBridge.recognizeNames(sb.toString());
        assertTrue("长文本应切块调用 Ner", chunks.size() > 1);
        for (String chunk : chunks) {
            assertTrue("单块不能超过 Ner 30 字输入", chunk.length() <= 30);
        }
    }

    @Test
    public void testEngineFailureDegradesToEmpty() {
        HostNlpBridge.setEngineForTest(new HostNlpBridge.Engine() {
            @Override
            public List<String> recognizeNames(String text) {
                throw new RuntimeException("native missing");
            }

            @Override
            public Integer predictGenderLabel(String name) {
                throw new IllegalStateException("model missing");
            }
        });
        assertTrue(HostNlpBridge.recognizeNames("李承乾看着长孙冲说道。").isEmpty());
        assertNull(HostNlpBridge.predictGenderLabel("李承乾"));
    }

    @Test
    public void testPredictGenderPassThroughAndBlankGuard() {
        HostNlpBridge.setEngineForTest(new HostNlpBridge.Engine() {
            @Override
            public List<String> recognizeNames(String text) {
                return Collections.emptyList();
            }

            @Override
            public Integer predictGenderLabel(String name) {
                return "李承乾".equals(name) ? 1 : 0;
            }
        });
        assertEquals(Integer.valueOf(1), HostNlpBridge.predictGenderLabel(" 李承乾 "));
        assertEquals(Integer.valueOf(0), HostNlpBridge.predictGenderLabel("房遗玉"));
        assertNull(HostNlpBridge.predictGenderLabel("   "));
    }

    @Test
    public void testLanguageTagRecognition() {
        assertTrue(HostNlpBridge.isLanguageTag("lang:zh"));
        assertTrue(HostNlpBridge.isLanguageTag(" LANG:en "));
        assertFalse(HostNlpBridge.isLanguageTag("李承乾"));
        assertFalse(HostNlpBridge.isLanguageTag(null));
    }
}