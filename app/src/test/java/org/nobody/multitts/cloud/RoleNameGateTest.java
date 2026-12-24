package org.nobody.multitts.cloud;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * fix102：库外/不成词的角色名不得进入配音路径。
 * 真机证据：程咬金被配成「少年女聆小璃」、车夫被配成「青年女苏苏老师」、程咬金骂名「王八羔子」被配成「女青年-凯瑟琳」。
 */
public class RoleNameGateTest {

    @Before
    public void setUp() {
        DialogueContextTracker.setRoleLibraryForTest(Arrays.asList(
                "秦寿", "贾蓉", "钱羽馨", "钱灵", "程咬金", "魏玉", "唐友翁", "《初唐大地主》+黑牛"));
    }

    @After
    public void tearDown() {
        DialogueContextTracker.setRoleLibraryForTest(null);
    }

    @Test
    public void libraryRolesPass() {
        assertEquals("秦寿", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("秦寿"));
        assertEquals("钱羽馨", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("钱羽馨"));
        // 带书名前缀的键剥成纯名后也要放行
        assertEquals("黑牛", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("《初唐大地主》+黑牛"));
    }

    @Test
    public void garbageExtractionIsRejected() {
        // 「程妖精单手」= 程咬金 + 动作残片，库外且不是称谓 → 弃权（不再绑 少年女聆小璃）
        assertNull(DialogueContextTracker.resolveTrustedRoleForVoiceForTest("程妖精单手"));
        // 骂名，不是人 → 弃权
        assertNull(DialogueContextTracker.resolveTrustedRoleForVoiceForTest("王八羔子"));
        // 普通库外名字（未导入人物表）→ 宁可不配也不乱配
        assertNull(DialogueContextTracker.resolveTrustedRoleForVoiceForTest("清阳"));
    }

    @Test
    public void longGarbageSalvagesTrustedPrefix() {
        // 库名 + 动作尾巴 → 截回库名（程咬金拿回自己的音色）
        assertEquals("程咬金", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("程咬金单手"));
        // 过场称谓 + 状态残片 → 截回「车夫」，不再是「车夫眼看慌」
        assertEquals("车夫", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("车夫眼看慌"));
    }

    @Test
    public void trustedAnonymousAndSurnameTitlesPass() {
        assertEquals("车夫", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("车夫"));
        assertEquals("掌柜", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("掌柜"));
        assertEquals("王大娘", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("王大娘"));
        assertEquals("爹爹", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("爹爹"));
    }

    @Test
    public void commonRoleTitlesPassButDescriptionsStillRejected() {
        // fix135：真机日志「老道」被库外角色一刀切弃权，导致整段对白落回通用星河
        assertEquals("老道", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("老道"));
        assertEquals("小道姑", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("小道姑"));
        assertEquals("年轻村民", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("年轻村民"));
        // 情绪/状态描述词不能混进角色
        assertNull(DialogueContextTracker.resolveTrustedRoleForVoiceForTest("心惊胆颤"));
    }

    @Test
    public void withoutRoleLibraryBehaviorIsUnchanged() {
        DialogueContextTracker.setRoleLibraryForTest(null);
        // 没有导入角色表的书保持旧行为，不因为闸门把对白全弃权
        assertEquals("程妖精单手", DialogueContextTracker.resolveTrustedRoleForVoiceForTest("程妖精单手"));
    }
}
