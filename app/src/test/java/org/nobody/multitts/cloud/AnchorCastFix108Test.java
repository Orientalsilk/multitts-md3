package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.AnchorCastEngine;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** fix108：AI 锚点整窗归属、规则先行、别名记忆、失败重试与断点续跑。 */
public class AnchorCastFix108Test {

    private static final class FakeClient implements AnchorCastEngine.LlmClient {
        final AtomicInteger calls = new AtomicInteger(0);
        final List<String> prompts = new ArrayList<>();
        final String failOnceOnContaining;
        boolean failed = false;

        FakeClient(String failOnceOnContaining) {
            this.failOnceOnContaining = failOnceOnContaining;
        }

        @Override public String complete(String systemPrompt, String userPrompt) {
            calls.incrementAndGet();
            prompts.add(userPrompt);
            if (failOnceOnContaining != null && !failed && userPrompt.contains(failOnceOnContaining)) {
                failed = true;
                throw new RuntimeException("模拟网络失败");
            }
            int i = firstPending(userPrompt);
            if (i < 0) return "{\"assignments\":[]}";
            return "```json\n{\"assignments\":[{\"i\":" + i + ",\"name\":\"测试角色\"}],"
                    + "\"memory\":{\"aliases\":{\"小测\":\"测试角色\"},\"notes\":[\"测试角色是主角\"]}}\n```";
        }

        private static int firstPending(String prompt) {
            int at = prompt.indexOf("【本窗只需判断这些锚点】");
            if (at < 0) return -1;
            String tail = prompt.substring(at + "【本窗只需判断这些锚点】".length());
            int nl = tail.indexOf('\n');
            if (nl >= 0) tail = tail.substring(0, nl);
            tail = tail.trim();
            if (tail.isEmpty()) return -1;
            int comma = tail.indexOf(',');
            if (comma >= 0) tail = tail.substring(0, comma);
            try { return Integer.parseInt(tail.trim()); } catch (Throwable t) { return -1; }
        }
    }

    @Test
    public void windowsInsertStableAnchorsAndKeepOrder() {
        String text = "钱羽馨说道：“我不去。”\n秦寿冷笑：“随你。”\n“真的？”";
        List<AnchorCastEngine.Window> ws = AnchorCastEngine.buildWindows(text);
        assertEquals(1, ws.size());
        AnchorCastEngine.Window w = ws.get(0);
        assertEquals(3, w.anchors.size());
        assertEquals(1, w.anchors.get(0).id);
        assertEquals("我不去。", w.anchors.get(0).quote);
        assertTrue(w.excerpt.contains("“⟦1⟧我不去。”"));
        assertTrue(w.excerpt.contains("“⟦2⟧随你。”"));
        assertTrue(w.excerpt.contains("“⟦3⟧真的？”"));
    }

    @Test
    public void ruleFirstResolvesExplicitSpeakerButNotAddressee() {
        AnchorCastEngine.Job job = new AnchorCastEngine.Job();
        job.book = "测试书";
        String text = "钱羽馨说道：“我不去。”\n对钱羽馨说道：“我送你。”";
        List<AnchorCastEngine.Window> ws = AnchorCastEngine.buildWindows(text);
        List<Integer> pending = AnchorCastEngine.prepareRules(job, ws.get(0), Arrays.asList("钱羽馨", "秦寿"));
        assertEquals(Collections.singletonList(2), pending);
        assertEquals("钱羽馨", job.anchorRoles.get(1));
        assertNull("受话人不能被规则认成说话人", job.anchorRoles.get(2));
    }

    @Test
    public void ruleHandlesPostposedSpeakerAndEmphasisQuotes() {
        AnchorCastEngine.Job job = new AnchorCastEngine.Job();
        String text = "“我不去。”钱羽馨说道。\n这所谓的“公平”二字，没人当真。";
        List<AnchorCastEngine.Window> ws = AnchorCastEngine.buildWindows(text);
        List<Integer> pending = AnchorCastEngine.prepareRules(job, ws.get(0), Collections.singletonList("钱羽馨"));
        assertTrue("明确后置说话人与强调引用都不需要 AI", pending.isEmpty());
        assertEquals("钱羽馨", job.anchorRoles.get(1));
        assertEquals("旁白", job.anchorRoles.get(2));
    }

    @Test
    public void parseRejectsOutOfWindowAndPlaceholderNames() {
        AnchorCastEngine.Job job = new AnchorCastEngine.Job();
        String text = "“我不去。”\n“随你。”";
        AnchorCastEngine.Window w = AnchorCastEngine.buildWindows(text).get(0);
        String resp = "{\"assignments\":["
                + "{\"i\":1,\"name\":\"小羽\"},"
                + "{\"i\":99,\"name\":\"越界角色\"},"
                + "{\"i\":2,\"name\":\"我\"}],"
                + "\"memory\":{\"aliases\":{\"小羽\":\"钱羽馨\"}}}";
        int n = AnchorCastEngine.parseAndApply(job, w, Arrays.asList(1, 2), resp);
        assertEquals(1, n);
        assertEquals("钱羽馨", job.anchorRoles.get(1));
        assertFalse(job.anchorRoles.containsKey(2));
        assertFalse(job.anchorRoles.containsKey(99));
        assertEquals("钱羽馨", job.aliases.get("小羽"));
    }

    @Test
    public void aliasMemoryDoesNotCycleAndRejectsPlaceholders() {
        AnchorCastEngine.Job job = new AnchorCastEngine.Job();
        AnchorCastEngine.mergeAlias(job, "小羽", "钱羽馨");
        AnchorCastEngine.mergeAlias(job, "钱羽馨", "小羽");
        AnchorCastEngine.mergeAlias(job, "我", "主角");
        AnchorCastEngine.mergeAlias(job, "旁白", "某人");
        assertEquals("钱羽馨", job.aliases.get("小羽"));
        assertFalse(job.aliases.containsKey("钱羽馨"));
        assertFalse(job.aliases.containsKey("我"));
        assertEquals(1, job.aliases.size());
    }

    @Test
    public void failedWindowIsRetriedAloneAfterOtherWindowsComplete() {
        String pad = repeat('啊', 12000);
        String text = "“第一句。”\n" + pad + "\n“第二句。”";
        List<AnchorCastEngine.Window> windows = AnchorCastEngine.buildWindows(text);
        assertEquals("长文本应切成两窗", 2, windows.size());
        AnchorCastEngine.Job job = new AnchorCastEngine.Job();
        job.book = "测试书";
        job.fingerprint = AnchorCastEngine.fingerprint(text);
        job.aliases.putAll(Collections.emptyMap());
        FakeClient first = new FakeClient("⟦1⟧");
        AnchorCastEngine.run(job, text, windows, first, null, null, false, Collections.emptyList());
        assertTrue(job.completedWindows.contains(1));
        assertTrue(job.failedWindows.contains(0));
        assertEquals(1, job.failedWindows.size());

        FakeClient retry = new FakeClient(null);
        AnchorCastEngine.run(job, text, windows, retry, null, null, true, Collections.emptyList());
        assertEquals("只重试失败窗，不再请求已完成窗", 1, retry.calls.get());
        assertTrue(job.failedWindows.isEmpty());
        assertTrue(job.completedWindows.contains(0));
        assertTrue(job.completedWindows.contains(1));
        assertTrue(job.isComplete());
    }

    @Test
    public void resumeSkipsCompletedWindowsWithoutRepeatingPrompts() {
        String pad = repeat('啊', 12000);
        String text = "“甲说。”\n" + pad + "\n“乙说。”";
        List<AnchorCastEngine.Window> windows = AnchorCastEngine.buildWindows(text);
        AnchorCastEngine.Job job = new AnchorCastEngine.Job();
        job.book = "测试书";
        job.fingerprint = AnchorCastEngine.fingerprint(text);
        // 预置第一窗已完成，模拟上次退出前状态
        job.completedWindows.add(0);
        job.anchorRoles.put(1, "甲");
        FakeClient c = new FakeClient(null);
        AnchorCastEngine.run(job, text, windows, c, null, null, false, Collections.emptyList());
        assertEquals(1, c.calls.get());
        assertEquals("甲", job.anchorRoles.get(1));
        assertTrue(job.anchorRoles.containsKey(2));
        assertTrue(job.isComplete());
    }

    @Test
    public void jobJsonRoundTripKeepsProgressAliasesAndStats() throws Exception {
        AnchorCastEngine.Job job = new AnchorCastEngine.Job();
        job.book = "书";
        job.totalWindows = 3;
        job.completedWindows.add(0);
        job.failedWindows.add(2);
        job.errors.put(2, "超时");
        job.anchorRoles.put(1, "钱羽馨");
        job.aliases.put("小羽", "钱羽馨");
        job.notes.add("稳定信息");
        job.roleCounts.put("钱羽馨", 2);
        AnchorCastEngine.Job back = AnchorCastEngine.Job.fromJson(new JSONObject(job.toJson().toString()));
        assertEquals("书", back.book);
        assertEquals(3, back.totalWindows);
        assertTrue(back.completedWindows.contains(0));
        assertTrue(back.failedWindows.contains(2));
        assertEquals("超时", back.errors.get(2));
        assertEquals("钱羽馨", back.anchorRoles.get(1));
        assertEquals("钱羽馨", back.aliases.get("小羽"));
        assertEquals(Integer.valueOf(2), back.roleCounts.get("钱羽馨"));
    }

    @Test
    public void userPromptCarriesAnchorsContextAndRoleCatalog() {
        AnchorCastEngine.Job job = new AnchorCastEngine.Job();
        job.book = "测试书";
        job.aliases.put("小羽", "钱羽馨");
        String text = "前文交代。钱羽馨说道：“走。”\n“等等。”";
        AnchorCastEngine.Window w = AnchorCastEngine.buildWindows(text).get(0);
        List<Integer> pending = AnchorCastEngine.prepareRules(job, w, Collections.singletonList("钱羽馨"));
        String prompt = AnchorCastEngine.userPrompt(job, w, pending, Arrays.asList("钱羽馨", "秦寿"));
        assertTrue(prompt.contains("【已有角色】钱羽馨、秦寿"));
        assertTrue(prompt.contains("小羽→钱羽馨"));
        assertTrue(prompt.contains("⟦1⟧"));
        assertTrue(prompt.contains("【本窗只需判断这些锚点】2"));
        assertNotNull(w.contextAfter);
    }

    @Test
    public void colonSpeakerIsResolvedByRule() {
        AnchorCastEngine.Job job = new AnchorCastEngine.Job();
        String text = "钱羽馨：“我不去。”钱羽馨：“真的？”";
        AnchorCastEngine.Window w = AnchorCastEngine.buildWindows(text).get(0);
        List<Integer> pending = AnchorCastEngine.prepareRules(job, w, Collections.singletonList("钱羽馨"));
        assertTrue(pending.isEmpty());
        assertEquals("钱羽馨", job.anchorRoles.get(1));
        assertEquals("钱羽馨", job.anchorRoles.get(2));
    }

    @Test
    public void windowSplitsAtAnchorCapWithoutLosingIds() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 130; i++) sb.append("“第").append(i).append("句。”");
        List<AnchorCastEngine.Window> ws = AnchorCastEngine.buildWindows(sb.toString());
        assertEquals(2, ws.size());
        assertEquals(AnchorCastEngine.MAX_ANCHORS_PER_WINDOW, ws.get(0).anchors.size());
        assertEquals(10, ws.get(1).anchors.size());
        assertEquals(130, ws.get(1).anchors.get(9).id);
        assertTrue(ws.get(0).excerpt.contains("⟦120⟧"));
        assertFalse(ws.get(0).excerpt.contains("⟦121⟧"));
    }

    @Test
    public void canonicalNameStripsBookPrefixAndFollowsAliasChain() {
        java.util.Map<String, String> aliases = new java.util.LinkedHashMap<>();
        aliases.put("小羽", "钱羽馨");
        aliases.put("羽儿", "小羽");
        assertEquals("钱羽馨", AnchorCastEngine.canonicalName("《测试书》+羽儿", aliases));
        assertEquals("", AnchorCastEngine.canonicalName("未知", aliases));
    }

    @Test
    public void noQuotesMeansNoWindows() {
        assertTrue(AnchorCastEngine.buildWindows("这一段只有旁白，没有任何引号台词。").isEmpty());
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(c);
        return sb.toString();
    }
}
