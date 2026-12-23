package org.nobody.multitts.cloud;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * fix86：验证带《书名》+前缀双 key 不会把唯一音色误判为重复，
 * 反查角色名按纯名去重且优先当前活跃角色，滑窗候选自动剥离书名前缀。
 */
public class VoiceRoleDedupTest {

    @Test
    public void bookPrefixedAndPureKeyCountAsSingleUniqueRole() {
        Map<String, String> map = new HashMap<>();
        map.put("《初唐大地主 精校版》+秦寿", "xiaoai_xinghe");
        map.put("秦寿", "xiaoai_xinghe");
        assertTrue(DialogueContextTracker.voiceRoleIsUniqueInMap(map, "xiaoai_xinghe"));
        assertEquals("秦寿", DialogueContextTracker.roleNameForVoiceFromMap(map, "xiaoai_xinghe", null));
    }

    @Test
    public void distinctRolesSharingVoiceAreNotUniqueAndPreferActiveRole() {
        Map<String, String> map = new HashMap<>();
        map.put("《初唐大地主 精校版》+魏玉", "shared_voice");
        map.put("魏玉", "shared_voice");
        map.put("《初唐大地主 精校版》+秦寿", "shared_voice");
        map.put("秦寿", "shared_voice");
        assertFalse(DialogueContextTracker.voiceRoleIsUniqueInMap(map, "shared_voice"));
        assertEquals("秦寿", DialogueContextTracker.roleNameForVoiceFromMap(map, "shared_voice", "秦寿"));
        assertEquals("秦寿", DialogueContextTracker.roleNameForVoiceFromMap(map, "shared_voice", "《初唐大地主 精校版》+秦寿"));
        // fix115：共用音色没有命中当前角色时，不能固定拿 TreeSet 第一个（魏玉）来贴标签
        assertEquals("", DialogueContextTracker.roleNameForVoiceFromMap(map, "shared_voice", null));
        assertEquals("", DialogueContextTracker.roleNameForVoiceFromMap(map, "shared_voice", ""));
        assertEquals("", DialogueContextTracker.roleNameForVoiceFromMap(map, "shared_voice", "其他角色"));
    }

    @Test
    public void unappearedRoleSharingVoiceIsNotGuessedWithoutContext() {
        Map<String, String> map = new HashMap<>();
        map.put("秦寿", "shared_voice");
        map.put("魏玉", "shared_voice");
        assertEquals("", DialogueContextTracker.roleNameForVoiceFromMap(map, "shared_voice", null));
        assertEquals("秦寿", DialogueContextTracker.roleNameForVoiceFromMap(map, "shared_voice", "秦寿"));
    }

    @Test
    public void scopePresentRolesStripsBookPrefix() {
        Set<String> known = new LinkedHashSet<>(Arrays.asList(
                "《初唐大地主 精校版》+秦寿",
                "《初唐大地主 精校版》+贾蓉",
                "《初唐大地主 精校版》+魏玉"
        ));
        Set<String> present = SlidingWindowSpeakerCache.scopePresentRoles(
                known,
                "秦寿看着娘亲贾蓉，眼里一酸。",
                Collections.emptyList()
        );
        assertTrue(present.contains("秦寿"));
        assertTrue(present.contains("贾蓉"));
        assertFalse(present.contains("魏玉"));
        assertFalse(present.contains("《初唐大地主 精校版》+秦寿"));
    }

    @Test
    public void stripBookPrefixAndRolePrefixStayUnified() {
        String[] samples = {
                "《初唐大地主 精校版》+秦寿",
                "【初唐大地主】＋秦寿",
                "《初唐大地主》 + 秦寿",
                "初唐大地主+秦寿",
                "秦寿",
                "",
                null
        };
        for (String s : samples) {
            assertEquals(
                    DialogueContextTracker.stripBookPrefix(s),
                    DialogueContextTracker.stripBookRolePrefix(s)
            );
        }
        assertEquals("秦寿", AudioPostProcessCallback.stripBookPrefix("《初唐大地主》 + 秦寿"));
        assertEquals("秦寿", AudioPostProcessCallback.stripBookPrefix("【初唐大地主】＋秦寿"));
        assertEquals("秦寿", AudioPostProcessCallback.stripBookPrefix("秦寿"));
    }
}
