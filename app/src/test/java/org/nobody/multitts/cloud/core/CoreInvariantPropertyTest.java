package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Pattern;

import org.junit.Test;
import org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.ParsedFields;

/**
 * 属性测试（固定随机种子，可复现）：把已修复的历史 bug 固化成不变量，
 * 用随机样本 + 小定义域枚举寻找反例，而不是只锁单个例子。
 */
public class CoreInvariantPropertyTest {

    private static final long SEED = 20270102L;

    private static String randomToken(Random r, int len) {
        String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) sb.append(alphabet.charAt(r.nextInt(alphabet.length())));
        return sb.toString();
    }

    private static ParsedFields fields(String id, String name, String gender, String age,
                                       String tags, String groups, float confidence, boolean reviewed) {
        return new ParsedFields(id, "bdetts", "百度", "code", name, gender, age, tags,
                "Xiaoxuan", groups, confidence, reviewed, "hint", 80f, "旁白",
                4.5f, 210f, 180f, 240f, 5f, 18f, 0.2f, 0.3f, 12f, 24000,
                "zh-CN", "vcge", 60f);
    }

    @Test
    public void platformNamingAliasesCanonicalizeIdempotently() {
        String[] aliases = {
                "msctts", "MSCTTS", "ms", "mstrans", "ms_translate", "mstranslate", "bingtts",
                "edgetts", "xinghe", "volc", "sougu", "cloud_openai_compat", "cloud_openai"
        };
        for (String alias : aliases) {
            String once = VoicePlatformNaming.canonicalCode(alias);
            String twice = VoicePlatformNaming.canonicalCode(once);
            assertEquals("canonicalCode 必须幂等: " + alias, once, twice);
            assertEquals("显示名必须仅取决于规范键: " + alias,
                    VoicePlatformNaming.platformDisplayName(alias),
                    VoicePlatformNaming.platformDisplayName(once));
            assertEquals("厂商族必须仅取决于规范键: " + alias,
                    VoicePlatformNaming.platformFamilyKey(alias),
                    VoicePlatformNaming.platformFamilyKey(once));
        }
        // 历史 bug：微软系不能相互吞并/误标；openai 与 openaicompat 不能前缀误吃
        assertEquals("microsoft", VoicePlatformNaming.canonicalCode("msctts"));
        assertEquals("microsoft_translate", VoicePlatformNaming.canonicalCode("mstrans"));
        assertEquals("微软离线", VoicePlatformNaming.platformDisplayName("microsoft"));
        assertEquals("微软翻译", VoicePlatformNaming.platformDisplayName("mstrans"));
        assertEquals("Edge", VoicePlatformNaming.platformDisplayName("edgetts"));
        assertEquals("cloud_openaicompat", VoicePlatformNaming.canonicalCode("cloud_openai_compat"));
        assertEquals("OpenAI 兼容", VoicePlatformNaming.platformDisplayName("cloud_openai_compat"));
        assertEquals("OpenAI", VoicePlatformNaming.platformDisplayName("cloud_openai"));
    }

    @Test
    public void platformLabelAndResolveEngineCodeAgreeOnAliases() {
        // 缓存命中路径与冷路径必须返回同一结果（先冷算一个未出现过的 id，再热读）
        String cold = VoicePlatformNaming.resolveEngineCode("bdetts_zh-CN-Voice_99991");
        assertEquals("bdetts", cold);
        for (int i = 0; i < 100; i++) {
            assertEquals(cold, VoicePlatformNaming.resolveEngineCode("bdetts_zh-CN-Voice_99991"));
        }
    }

    @Test
    public void sanitizedRoleNameIsRegexSafeAndIdempotent() {
        Random r = new Random(SEED);
        String cjk = "林黛玉贾宝玉李素李世民";
        String symbols = "[](){}*+?^$|\\.，。！？；：\u0000 ";
        for (int i = 0; i < 500; i++) {
            StringBuilder raw = new StringBuilder();
            int n = 1 + r.nextInt(18);
            for (int j = 0; j < n; j++) {
                int kind = r.nextInt(3);
                if (kind == 0) raw.append(cjk.charAt(r.nextInt(cjk.length())));
                else if (kind == 1) raw.append(symbols.charAt(r.nextInt(symbols.length())));
                else raw.append((char) ('a' + r.nextInt(26)));
            }
            String clean = RoleNameSanitizer.sanitize(raw.toString());
            String again = RoleNameSanitizer.sanitize(clean);
            assertEquals("sanitize 必须幂等: " + raw, clean, again);
            if (!clean.isEmpty()) {
                String regex = RoleNameSanitizer.buildSafeRegex(clean, Collections.emptyList());
                assertTrue("安全正则必须可编译: " + clean, RoleNameSanitizer.isCompilableRegex(regex));
                Pattern.compile(regex);
                assertTrue("清洗后不应残留正则元字符: " + clean,
                        !clean.matches(".*[\\[\\](){}*+?^$|\\\\.].*"));
            }
        }
    }

    @Test
    public void dictCompareIsReflexiveAndConservativeMergeKeepsUserData() {
        Random r = new Random(SEED + 1);
        for (int i = 0; i < 300; i++) {
            ParsedFields p = fields("bdetts_v" + i, "音色" + i,
                    r.nextBoolean() ? "male" : "female",
                    r.nextBoolean() ? "young" : "middle",
                    "沉稳", "男性青年", r.nextFloat(), r.nextBoolean());
            assertTrue(VoiceDictEntryComparePolicy.sameMeta(p, p));
            assertTrue(VoiceDictEntryComparePolicy.sameAcoustic(p, p));
            assertTrue(VoiceDictEntryComparePolicy.sameAcousticCompat(p, p));
            assertEquals(VoiceDictEntryComparePolicy.keyOf(p), VoiceDictEntryComparePolicy.keyOf(p));
            ParsedFields user = fields("bdetts_v" + i, "用户音色" + i, "male", "young",
                    "清亮", "男性青年", 0.9f, true);
            ParsedFields merged = VoiceDictEntryComparePolicy.mergeMissingAcoustic(user, p);
            assertEquals(user.id, merged.id);
            assertEquals(user.name, merged.name);
            assertEquals(user.gender, merged.gender);
            assertEquals(user.ageGroup, merged.ageGroup);
            assertEquals(user.tags, merged.tags);
            assertEquals(user.groups, merged.groups);
            assertEquals(user.confidence, merged.confidence, 0f);
        }
        ParsedFields base = fields("bdetts_seed", "Seed", "female", "young", "温柔", "女性青年", 0.8f, false);
        ParsedFields user = new ParsedFields(base.id, base.engine, base.platform, base.code, "",
                "", "", "", "", "", -1f, false, "", -1f, "", -1f, -1f, -1f, -1f, -1f,
                -1f, -1f, -1f, -1f, 0, "", "", -1f);
        ParsedFields merged = VoiceDictEntryComparePolicy.mergeMissingAcoustic(user, base);
        assertEquals(base.name, merged.name);
        assertEquals(base.gender, merged.gender);
        assertEquals(base.ageGroup, merged.ageGroup);
        assertEquals(base.tags, merged.tags);
        assertEquals(base.groups, merged.groups);
        assertEquals(base.confidence, merged.confidence, 0f);
    }

    @Test
    public void dictSerializeThenParseRoundTripsCoreFields() {
        ParsedFields p = fields("bdetts_xinlu1", "晓萱欢快", "female", "young",
                "轻快,清亮", "女性青年", 0.85f, true);
        String yaml = VoiceDictEntryParsePolicy.Serializer.serialize(Collections.singletonList(p));
        List<Map<String, String>> blocks = VoiceDictYamlScalarPolicy.parseYamlBlocks(yaml);
        assertEquals(1, blocks.size());
        ParsedFields parsed = VoiceDictEntryParsePolicy.parse(blocks.get(0));
        assertTrue(parsed != null);
        assertEquals(p.id, parsed.id);
        assertEquals(p.engine, parsed.engine);
        assertEquals(p.code, parsed.code);
        assertEquals(p.name, parsed.name);
        assertEquals(p.gender, parsed.gender);
        assertEquals(p.ageGroup, parsed.ageGroup);
        assertEquals(p.tags, parsed.tags);
        assertEquals(p.groups, parsed.groups);
        assertEquals(p.confidence, parsed.confidence, 0.0001f);
        assertEquals(p.reviewed, parsed.reviewed);
        assertEquals(p.quality, parsed.quality, 0.0001f);
        assertEquals(p.scenes, parsed.scenes);
        assertEquals(p.sampleRate, parsed.sampleRate);
        assertEquals(p.locale, parsed.locale);
    }

    @Test
    public void healthPolicyInvariantsHoldUnderRandomFailureSequences() {
        Random r = new Random(SEED + 2);
        String[] errors = {"timeout", "HTTP 429 rate limit", "HTTP 502", "Cancelled", "interrupted"};
        for (int round = 0; round < 200; round++) {
            EngineHealthPolicy.Status s = new EngineHealthPolicy.Status();
            long t = 1_000L;
            for (int step = 0; step < 40; step++) {
                t += r.nextInt(2_000);
                boolean preview = r.nextInt(5) == 0;
                String err = errors[r.nextInt(errors.length)];
                if (r.nextBoolean()) {
                    EngineHealthPolicy.recordFailure(s, err, "owner", preview, t);
                } else {
                    EngineHealthPolicy.recordSuccess(s, 1L + r.nextInt(5_000), "owner", false, t);
                }
                assertTrue("冷却剩余秒数非负", EngineHealthPolicy.getRemainingCooldownSeconds(s, t) >= 0L);
                assertTrue("软冷却剩余秒数非负", EngineHealthPolicy.getRemainingSoftCooldownSeconds(s, t) >= 0L);
                long recommended = EngineHealthPolicy.getRecommendedSoftTimeoutMs(s, 20_000L);
                assertTrue("推荐超时应有下界 10s", recommended >= 10_000L);
                assertTrue("推荐超时不应超过配置上限", recommended <= 20_000L);
                if (s.lastLatencyMs > 0 && s.consecutiveFails == 0 && !EngineHealthPolicy.isCircuitOpen(s, t)) {
                    assertTrue(s.lastSuccessAtMs > 0);
                }
            }
        }
        EngineHealthPolicy.Status s = new EngineHealthPolicy.Status();
        EngineHealthPolicy.recordFailure(s, "timeout", null, false, 1_000L);
        int before = s.failCount;
        EngineHealthPolicy.recordFailure(s, "Cancelled by user", null, false, 2_000L);
        assertEquals("良性失败不能累计熔断", before, s.failCount);
        EngineHealthPolicy.recordSuccess(s, 88L, null, false, 3_000L);
        assertEquals(0, s.consecutiveFails);
        assertEquals(0L, s.circuitOpenUntilMs);
        assertTrue(EngineHealthPolicy.tryAcquireRequest(s, "a", 4_000L));
    }

    @Test
    public void secretRedactionHidesGeneratedSecretsWhereverTheyAppear() {
        Random r = new Random(SEED + 3);
        for (int i = 0; i < 300; i++) {
            String secret = randomToken(r, 8 + r.nextInt(24));
            String keyPrefix = (i % 2 == 0) ? "api_key=" : "token: ";
            String input = "prefix " + keyPrefix + secret + " suffix";
            String out = SecretRedactionPolicy.redactFreeText(input);
            assertFalse("脱敏输出不应含原始密钥: " + input,
                    out.toLowerCase().contains(secret.toLowerCase()));
        }
        assertTrue(SecretRedactionPolicy.isSensitiveKey("apiKey"));
        assertTrue(SecretRedactionPolicy.isSensitiveKey("apiKeys"));
        assertTrue(SecretRedactionPolicy.isSensitiveKey("access_tokens"));
        assertFalse(SecretRedactionPolicy.isSensitiveKey("keyword"));
        assertFalse(SecretRedactionPolicy.isSensitiveKey("author"));
    }

    @Test
    public void probeNormalizationAndTrimRespectBounds() {
        Random r = new Random(SEED + 4);
        assertEquals("volc", ProbeSamplingPolicy.stripCloudPrefix("cloud:volc"));
        for (int i = 0; i < 300; i++) {
            int rate = 8_000 + r.nextInt(40_000);
            int ms = 1 + r.nextInt(4_000);
            byte[] pcm = new byte[r.nextInt(50_000)];
            for (int j = 0; j < pcm.length; j++) pcm[j] = (byte) r.nextInt(256);
            byte[] out = ProbeSamplingPolicy.trimProbePcm(pcm, rate, ms);
            int expected = Math.min(pcm.length, (rate * 2 * ms) / 1000);
            assertEquals("PCM 截断长度应等于时长上限或原长", expected, out.length);
            for (int j = 0; j < out.length; j++) assertEquals(pcm[j], out[j]);
            StringBuilder sb = new StringBuilder();
            int len = r.nextInt(200);
            for (int j = 0; j < len; j++) sb.append((char) ('a' + r.nextInt(26)));
            String normalized = ProbeSamplingPolicy.normalizeProbeText(sb.toString());
            assertTrue(normalized.length() <= ProbeSamplingPolicy.MAX_TEXT_LENGTH);
            byte[] raw = new byte[1 + r.nextInt(40)];
            r.nextBytes(raw);
            String head = ProbeSamplingPolicy.headOf(raw);
            assertTrue(head.length() <= ProbeSamplingPolicy.HEAD_BYTES);
            assertTrue(head.chars().allMatch(c -> c >= 32 && c < 127));
        }
        assertEquals(ProbeSamplingPolicy.PROBE_TEXT, ProbeSamplingPolicy.normalizeProbeText(null));
        assertEquals(ProbeSamplingPolicy.MAX_PROBE_MS, ProbeSamplingPolicy.clampProbeMs(0));
        assertEquals(ProbeSamplingPolicy.MAX_ALLOWED_PROBE_MS, ProbeSamplingPolicy.clampProbeMs(99999));
    }
}
