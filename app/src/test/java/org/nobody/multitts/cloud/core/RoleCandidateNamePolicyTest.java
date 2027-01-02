package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class RoleCandidateNamePolicyTest {

    @Test
    public void stripsVerbAndParticleAffixes() {
        assertEquals("秦寿", RoleCandidateNamePolicy.cleanCandidateName("听到秦寿"));
        assertEquals("张三", RoleCandidateNamePolicy.cleanCandidateName(" 张三却 "));
        assertEquals("李世民", RoleCandidateNamePolicy.cleanCandidateName("李世民"));
    }

    @Test
    public void rejectsStopWordsBadLengthAndParticles() {
        assertNull(RoleCandidateNamePolicy.cleanCandidateName(null));
        assertNull(RoleCandidateNamePolicy.cleanCandidateName("众人"));
        assertNull(RoleCandidateNamePolicy.cleanCandidateName("他"));
        assertNull(RoleCandidateNamePolicy.cleanCandidateName("慕容复国大将军"));
        assertNull(RoleCandidateNamePolicy.cleanCandidateName("张三的"));
        assertNull(RoleCandidateNamePolicy.cleanCandidateName("李四不着"));
    }
}
