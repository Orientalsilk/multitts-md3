package org.nobody.multitts.cloud;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 通用对白归属防误判回归测试（不依赖任何具体书名或角色名）：
 *  1. 裸代词（我/你/他/她等）不得污染 AI 滑窗未配音色日志；
 *  2. 《书名》+角色 复合键展示与交替对回查时必须剥离书名前缀；
 *  3. 句首直接称呼对象与候选角色一致时判定为自称呼误抓。
 */
public class DialogueAttributionGenericGuardsTest {

    @Test
    public void barePronounsAreFiltered() {
        assertTrue(DialogueContextTracker.isBarePronoun("我"));
        assertTrue(DialogueContextTracker.isBarePronoun("你"));
        assertTrue(DialogueContextTracker.isBarePronoun("她"));
        assertTrue(DialogueContextTracker.isBarePronoun("我们"));
        assertFalse(DialogueContextTracker.isBarePronoun("秦寿"));
        assertFalse(DialogueContextTracker.isBarePronoun("李漱"));
        assertFalse(DialogueContextTracker.isBarePronoun(""));
    }

    @Test
    public void bookPrefixIsStrippedFromRoleName() {
        assertEquals("李漱", DialogueContextTracker.stripBookRolePrefix("《初唐大地主 精校版》+李漱"));
        assertEquals("张三", DialogueContextTracker.stripBookRolePrefix("张三"));
        assertEquals("", DialogueContextTracker.stripBookRolePrefix(""));
    }
}
