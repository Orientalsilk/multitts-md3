package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/**
 * fix145：端到端 singleton 回放基准。
 *
 * 生产链路对白段是按 singletonList 逐段调用 enhanceSegments 的，以前只有辅助函数级单测，
 * 这里把整段素材按真机调用顺序喂进去，直接断言每句最终角色提示和音色。
 */
public class SingletonSceneReplayTest {

    @Before
    public void setUp() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList(
                "李世民", "秦寿", "李丽质", "掌孙皇后"));
        DialogueContextTracker.bindRoleVoiceForTest("李世民", "v-lizhimin");
        DialogueContextTracker.bindRoleVoiceForTest("秦寿", "v-qinshou");
        DialogueContextTracker.bindRoleVoiceForTest("李丽质", "v-lizhi");
    }

    @After
    public void tearDown() {
        DialogueContextTracker.setRoleLibraryForTest(null);
        DialogueContextTracker.reset();
    }

    @Test
    public void fix142SceneReplaysThroughSingletonCalls() throws Exception {
        List<String> lines = loadResource("/replay/fix142_scene.txt");
        int checked = 0;
        for (String line : lines) {
            if (line == null || line.trim().isEmpty() || line.startsWith("#")) continue;
            String[] cols = line.split("\\|", 3);
            if (cols.length < 3) continue;
            boolean dialogue = "dialogue".equalsIgnoreCase(cols[0].trim());
            String expectedRole = cols[1].trim();
            String text = cols[2].trim();
            QuotedDialogueSplitTest.QSeg q = new QuotedDialogueSplitTest.QSeg(text, dialogue, true);
            List<QuotedDialogueSplitTest.QSeg> singleton = new ArrayList<>();
            singleton.add(q);
            DialogueContextTracker.enhanceSegments(null, singleton);
            if (dialogue) {
                checked++;
                assertEquals("角色归属回放不一致：" + text, expectedRole,
                        DialogueContextTracker.getSegmentRoleHint(q));
                assertEquals("音色回放不一致：" + text, expectedVoice(expectedRole), q.e);
            }
        }
        assertEquals("素材至少应包含两句需要断言的对白", 2, checked);
    }

    @Test
    public void elderSelfReferenceStillNotRecalledAsChildInSingletonReplay() {
        DialogueContextTracker.noteKinshipSpeakerHint(
                "“启禀父皇母后，丽质见过…”", "李丽质", "v-lizhi");
        QuotedDialogueSplitTest.QSeg q = new QuotedDialogueSplitTest.QSeg(
                "“父皇，朕自有主张！”", true, true);
        List<QuotedDialogueSplitTest.QSeg> singleton = new ArrayList<>();
        singleton.add(q);
        DialogueContextTracker.enhanceSegments(null, singleton);
        assertNotEquals("李丽质", DialogueContextTracker.getSegmentRoleHint(q));
    }

    private static String expectedVoice(String role) {
        if ("李世民".equals(role)) return "v-lizhimin";
        if ("秦寿".equals(role)) return "v-qinshou";
        if ("李丽质".equals(role)) return "v-lizhi";
        return null;
    }

    private static List<String> loadResource(String path) throws Exception {
        InputStream in = SingletonSceneReplayTest.class.getResourceAsStream(path);
        if (in == null) throw new IllegalStateException("missing replay resource: " + path);
        List<String> out = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) out.add(line);
        }
        return out;
    }
}