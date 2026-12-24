package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** fix142：跨调用最近段落上下文 + 呼语扩展 + AI 落地闸门 + 自报名字。 */
public class Fix142RecentContextAndVocativeTest {

    @Before
    public void setUp() {
        DialogueContextTracker.reset();
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList(
                "李世民", "秦寿", "李丽质", "掌孙皇后", "房遗玉", "韦贵妃"));
    }

    @After
    public void tearDown() {
        DialogueContextTracker.setRoleLibraryForTest(null);
        DialogueContextTracker.reset();
    }

    @Test
    public void surnameTitleVocativeAnywhereRejectsCalledPerson() {
        assertTrue(DialogueContextTracker.isSelfAddressedVocative(
                "“嗯哼~秦爱卿，烟花朕看了，马马虎虎还行，还有乎？”", "秦寿"));
        assertFalse(DialogueContextTracker.isSelfAddressedVocative(
                "“嗯哼~秦爱卿，烟花朕看了，马马虎虎还行，还有乎？”", "李世民"));
        // 原有行为不能回退
        assertFalse(DialogueContextTracker.isSelfAddressedVocative("“我薛高今天认栽。”", "薛高"));
    }

    @Test
    public void precedingNarrationSubjectGuards() {
        // 启禀/皇上开头：不能把上句旁白主语当说话人
        assertNull(DialogueContextTracker.inferPrecedingNarrationSubject(
                "秦寿不吭不卑回答掌孙皇后问题，直听得李世民与掌孙皇后咋舌连连。",
                "“启禀皇后，微臣不晓得火烧竹如何…”"));
        assertNull(DialogueContextTracker.inferPrecedingNarrationSubject(
                "李世民手指轻敲着龙椅，收到掌孙皇后不言而喻的目光后，一口气断定要烟花装备军队。",
                "“皇上，挥泪跳楼价两贯钱！”"));
        // 条件假设句不是施事主语
        assertNull(DialogueContextTracker.inferPrecedingNarrationSubject(
                "要是李世民他索要烟花玩的不当，炸了皇宫自己担待不起责任，那起爆上百米高的烟火。",
                "“120丈高度！”"));
        // 旁白里“询问”后接的是答句，不是提问者说的
        assertNull(DialogueContextTracker.inferPrecedingNarrationSubject(
                "李世民心动了，颤抖着嘴角小心翼翼询问秦寿烟花价值。", "“三贯钱左右一个，十人制作需要两日…”"));
        // 正常的动作+台词结构保持
        assertEquals("秦寿", DialogueContextTracker.inferPrecedingNarrationSubject(
                "秦寿大气一挥，败家十足的话直让唐友翁一阵无语。", "“烧足两个时辰，等冷却明天拿成品过来！”"));
    }

    @Test
    public void selfGivenNameRole() {
        assertEquals("李丽质", DialogueContextTracker.inferSelfGivenNameRole(
                "“启禀父皇母后，丽质见过寿…秦将军烟花，比石末还要大…”"));
        assertEquals("", DialogueContextTracker.inferSelfGivenNameRole("“今天天气不错。”"));
    }

    @Test
    public void aiSpeakerMustBeGroundedInRecentContext() {
        DialogueContextTracker.rememberRecentParagraphForTest(
                "秦寿不吭不卑回答掌孙皇后问题，直听得李世民与掌孙皇后咋舌连连。");
        assertTrue(DialogueContextTracker.isAiSpeakerGrounded("秦寿", "", "“启禀皇后…”", ""));
        assertTrue(DialogueContextTracker.isAiSpeakerGrounded("李世民", "", "“启禀皇后…”", ""));
        // 本章场景从未出现过的远景角色（旧版 AI 孤立一句瞎猜出来的）必须拒掉
        assertFalse(DialogueContextTracker.isAiSpeakerGrounded("房遗玉", "", "“启禀皇后…”", ""));
        assertFalse(DialogueContextTracker.isAiSpeakerGrounded("韦贵妃", "", "“启禀皇后…”", ""));
    }
}