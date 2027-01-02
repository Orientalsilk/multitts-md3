package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HostRulePolicyTest {

    @Test
    public void rejectsRulesWithoutNameAndRegex() {
        assertNull(HostRulePolicy.create(null, null, null, false, true));
        assertNull(HostRulePolicy.create("", "voice", "", false, true));
        assertNull(HostRulePolicy.create(" ", "voice", " ", true, false));
    }

    @Test
    public void fillsDefaultVoiceAndKeepsFlags() {
        RoleRuleStore.Rule rule = HostRulePolicy.create("李世民", null, "李世民", true, false);
        assertNotNull(rule);
        assertEquals("李世民", rule.name);
        assertEquals("HOST_MANUAL", rule.speakerId);
        assertEquals("李世民", rule.regex);
        assertTrue(rule.isAbstract);
        assertFalse(rule.enabled);
    }

    @Test
    public void keepsExplicitFieldsUnchanged() {
        RoleRuleStore.Rule rule = HostRulePolicy.create("李素", "bdetts_1", "(?=.)", false, true);
        assertNotNull(rule);
        assertEquals("李素", rule.name);
        assertEquals("bdetts_1", rule.speakerId);
        assertEquals("(?=.)", rule.regex);
        assertFalse(rule.isAbstract);
        assertTrue(rule.enabled);
    }

    @Test
    public void recognizesRegexLikeFieldCandidates() {
        assertTrue(HostRulePolicy.looksLikeRegex(" 张三|李四|王五 ", "", ""));
        assertTrue(HostRulePolicy.looksLikeRegex("(?:李世民|李渊)", "voice", "李世民"));
        assertTrue(HostRulePolicy.looksLikeRegex("[张王李赵]某", "voice", "name"));
        assertFalse(HostRulePolicy.looksLikeRegex(null, "voice", "name"));
        assertFalse(HostRulePolicy.looksLikeRegex("短|串", "voice", "name"));
        assertFalse(HostRulePolicy.looksLikeRegex("李世民|李渊", "voice", "李世民|李渊"));
        assertFalse(HostRulePolicy.looksLikeRegex("voice", "voice", "name"));
        assertFalse(HostRulePolicy.looksLikeRegex("普通描述文字", "voice", "name"));
    }
}
