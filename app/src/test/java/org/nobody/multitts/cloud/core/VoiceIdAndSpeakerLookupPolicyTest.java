package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class VoiceIdAndSpeakerLookupPolicyTest {

    private static final String[][] PREFIXES = {
            {"haitun_", "海豚配音"},
            {"edge:", "edge"},
            {"bd_", "字节离线"}
    };

    @Test
    public void resolvesPlatformAndNormalizedCandidates() {
        assertEquals("海豚配音", VoiceIdCandidatePolicy.platformOf("HAITUN_2", PREFIXES));
        assertEquals("", VoiceIdCandidatePolicy.platformOf("unknown", PREFIXES));
        List<String> c = VoiceIdCandidatePolicy.candidates("haitun_2", PREFIXES);
        assertTrue(c.contains("haitun_2"));
        assertTrue(c.contains("2"));
        assertTrue(VoiceIdCandidatePolicy.candidates("edge:zh-CN-YunzheNeural", PREFIXES)
                .contains("yunzhe"));
    }

    private static class Sp implements SpeakerLookupPolicy.SpeakerIdentity {
        final String id; final String name; final String group;
        Sp(String id, String name, String group) { this.id = id; this.name = name; this.group = group; }
        public String speakerId() { return id; }
        public String speakerName() { return name; }
        public String speakerGroup() { return group; }
    }

    @Test
    public void resolvesSpeakerByIdNameOrCombined() {
        List<Sp> speakers = Arrays.asList(new Sp("v1", "张三", "男性青年"), new Sp("v2", "李四", "女性青年"));
        assertEquals("v1", SpeakerLookupPolicy.resolveSpeakerId(speakers, "v1"));
        assertEquals("v2", SpeakerLookupPolicy.resolveSpeakerId(speakers, " 李四 "));
        assertEquals("v1", SpeakerLookupPolicy.resolveSpeakerId(speakers, "张三 · 男性青年"));
        assertEquals("", SpeakerLookupPolicy.resolveSpeakerId(speakers, "不存在"));
        assertEquals("", SpeakerLookupPolicy.resolveSpeakerId(null, "x"));
    }

    @Test
    public void normalizesHostBucketFromUrlAndFragments() {
        assertEquals("api.deepseek.com", CleartextHostPolicy.normalizeHostBucket("HTTPS://API.DEEPSEEK.COM/v1"));
        assertEquals("open.bigmodel.cn",
                CleartextHostPolicy.normalizeHostBucket("not a url https://open.bigmodel.cn/x"));
        assertEquals("", CleartextHostPolicy.normalizeHostBucket("  "));
    }
}
