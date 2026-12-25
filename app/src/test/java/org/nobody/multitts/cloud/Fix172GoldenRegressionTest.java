package org.nobody.multitts.cloud;

import org.junit.Test;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** fix172：真机日志踩过的典型句固化为离线回归，防后续改 A 坏 B。 */
public class Fix172GoldenRegressionTest {

    private static void setRoles(String... roles) throws Exception {
        Field f = DialogueContextTracker.class.getDeclaredField("sSortedRoleNames");
        f.setAccessible(true);
        f.set(null, (List<String>) new java.util.ArrayList<>(Arrays.asList(roles)));
    }

    private static void setPair(String voiceA, String roleA, String voiceB, String roleB) throws Exception {
        setStatic("sSpeakerA", voiceA);
        setStatic("sSpeakerRoleA", roleA);
        setStatic("sSpeakerB", voiceB);
        setStatic("sSpeakerRoleB", roleB);
        setStatic("sLastPairSpeaker", voiceA);
    }

    private static void setStatic(String name, Object value) throws Exception {
        Field f = DialogueContextTracker.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, value);
    }

    private static Object getStatic(String name) throws Exception {
        Field f = DialogueContextTracker.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    private static void resetPair() throws Exception {
        setStatic("sSpeakerA", null);
        setStatic("sSpeakerRoleA", null);
        setStatic("sSpeakerB", null);
        setStatic("sSpeakerRoleB", null);
        setStatic("sLastPairSpeaker", null);
    }

    private static void invokeResetForNewScene(String narration) throws Exception {
        Method m = DialogueContextTracker.class.getDeclaredMethod("maybeResetStalePairForNewScene", String.class);
        m.setAccessible(true);
        m.invoke(null, narration);
    }

    @Test
    public void givenNameNicknameVocativeIsRecognized() {
        assertTrue(DialogueContextTracker.isGivenNameVocative("“泰儿，事情是否属实？”", "李泰"));
        assertTrue(DialogueContextTracker.isGivenNameVocative("“泰儿何出此言？速速请起！”", "李泰"));
        assertTrue(DialogueContextTracker.isGivenNameVocative("“寿儿，此言荡真？”", "秦寿"));
        assertFalse(DialogueContextTracker.isGivenNameVocative("“父皇，泰儿句句属实！”", "李泰"));
        assertFalse(DialogueContextTracker.isGivenNameVocative("“泰儿，事情是否属实？”", "李世民"));
    }

    @Test
    public void thirdPersonNicknameResolvesSpeakerNotAddressee() throws Exception {
        try {
            setRoles("李泰", "李世民", "李承乾", "秦寿", "秦叔宝", "贾蓉");
            assertEquals("李泰", DialogueContextTracker.resolveSelfNicknameRole("“父皇，泰儿句句属实，如若父皇不信…”"));
            assertEquals("李泰", DialogueContextTracker.resolveSelfNicknameRole("“有，父皇，泰儿今儿去长乐…”"));
            assertEquals("李泰", DialogueContextTracker.resolveSelfNicknameRole("“父皇，长乐秦寿联合太子哥欺负泰儿…”"));
            assertEquals("李泰", DialogueContextTracker.resolveSelfNicknameRole("“父皇，泰儿所有句句属实，太子哥与秦寿前日…”"));
            // 句首独立出现是呼语，不能当自指
            assertEquals("", DialogueContextTracker.resolveSelfNicknameRole("“泰儿，事情是否属实？”"));
            assertEquals("", DialogueContextTracker.resolveSelfNicknameRole("“泰儿何出此言？速速请起！”"));
        } finally {
            setRoles();
        }
    }

    @Test
    public void childKinshipSelfOnlyUsesExplicitSpeechSubject() throws Exception {
        try {
            setRoles("李泰", "李世民", "李承乾", "秦寿", "秦叔宝", "贾蓉");
            String vague = "秦叔宝不敢置信地用手轻轻抚摸弩弓，连同贾蓉等女一头雾水看向秦寿，…";
            // fix173：仅被提及/被看向的角色不能直接当成说话人；没有明确言语主语时弃权。
            assertEquals("", DialogueContextTracker.resolveChildKinshipSelfRole(
                    "“爹爹，千真万确，还请爹爹替孩儿保守秘密！”", vague, ""));
            String explicit = "秦寿连忙躬身道：“爹爹，千真万确！”";
            assertEquals("秦寿", DialogueContextTracker.resolveChildKinshipSelfRole(
                    "“爹爹，千真万确，还请爹爹替孩儿保守秘密！”", explicit, ""));
            // 前后旁白给出互相冲突的明确主语时弃权。
            String other = "李泰笑道：“孩儿告退。”";
            assertEquals("", DialogueContextTracker.resolveChildKinshipSelfRole(
                    "“爹爹，千真万确，还请爹爹替孩儿保守秘密！”", explicit, other));
            assertEquals("", DialogueContextTracker.resolveChildKinshipSelfRole(
                    "“长，魏王在外求见！”", explicit, ""));
        } finally {
            setRoles();
        }
    }

    @Test
    public void newSceneNarrationResetsStalePairEvenWhenOldMemberMentionedAsTopic() throws Exception {
        try {
            setRoles("秦寿", "李泰", "李世民", "李承乾", "韦贵妃", "莫侍卫", "阎立德");
            setPair("v_qshou", "秦寿", "v_litai", "李泰");
            invokeResetForNewScene("相比起李泰发飙的大发脾气，掖庭宫里的韦贵妃更是寝食难安，莫侍卫带回来的消息…");
            assertEquals(null, getStatic("sSpeakerA"));
            assertEquals(null, getStatic("sSpeakerB"));

            setPair("v_qshou", "秦寿", "v_lishimin", "李世民");
            invokeResetForNewScene("阎立德知道秦寿醉翁之意不在酒，他能留下来与自己聊那么多，够给面子了。");
            assertEquals(null, getStatic("sSpeakerA"));
            assertEquals(null, getStatic("sSpeakerB"));

            setPair("v_qshou", "秦寿", "v_litai", "李泰");
            invokeResetForNewScene("秦寿看着李泰冷冷一笑，心中早有了计较，却不动声色。");
            assertEquals("秦寿", getStatic("sSpeakerRoleA"));
            assertEquals("李泰", getStatic("sSpeakerRoleB"));
        } finally {
            resetPair();
            setRoles();
        }
    }
}
