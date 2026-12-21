package org.nobody.multitts.cloud;

import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 场景断开回归：v76 用"旁白超过 80 字就清空双人交替对"，中文小说里一段旁白动辄 100 多字，
 * 结果日志长期是「当前双人交替对: [音色A ↔ -]」。这里钉住新判定。
 */
public class DialogueSceneBreakTest {

    private static boolean sceneBreak(String text) throws Exception {
        Method m = DialogueContextTracker.class.getDeclaredMethod("isSceneBreakNarration", String.class);
        m.setAccessible(true);
        return (Boolean) m.invoke(null, text);
    }

    @Test
    public void normalNarrationKeepsAlternation() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) sb.append("屋里很静，灯芯噼啪作响。");
        // 120 字普通旁白：不该断开
        assertFalse(sceneBreak(sb.substring(0, 120)));
        assertFalse(sceneBreak("秦寿把烟按灭，起身走到窗前。"));
    }

    @Test
    public void timeJumpBreaksScene() throws Exception {
        StringBuilder sb = new StringBuilder("三天后，");
        for (int i = 0; i < 40; i++) sb.append("风雪更急了。");
        assertTrue(sceneBreak(sb.toString()));
    }

    @Test
    public void veryLongNarrationBreaksScene() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 60; i++) sb.append("山下的河水一直向东流去。");
        assertTrue(sceneBreak(sb.toString()));
        assertFalse(sceneBreak(""));
        assertFalse(sceneBreak(null));
    }
}
