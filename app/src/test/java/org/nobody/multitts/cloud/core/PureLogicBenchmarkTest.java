package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.Test;
import org.nobody.multitts.cloud.core.VoiceDictEntryParsePolicy.ParsedFields;

/**
 * 纯逻辑微基准：固定输入、固定轮次，记录 ns/op 作为优化前后对照。
 * 不做跨机器绝对性能承诺，只用于比较同一台机器同一构建配置下的前后差异。
 * 每次迭代依赖迭代序号 k 选取输入，避免 JIT 把循环不变量整体提升掉。
 */
public class PureLogicBenchmarkTest {

    private static final String[] VOICE_IDS = new String[64];
    private static final String[] NAMES = new String[64];
    private static final String[] TEXTS = new String[64];
    private static final List<ParsedFields> FIELDS = new ArrayList<>();

    static {
        Random r = new Random(42L);
        String[] prefixes = {"bdetts", "bdotts", "mstrans", "xiaomi", "xinghe", "edgetts",
                "volc_translate", "cloud_gemini", "cloud_dashscope", "cloud_fishaudio"};
        String cjk = "林黛玉贾宝玉李素李世民晓晓云夏魔玲珑";
        for (int i = 0; i < 64; i++) {
            VOICE_IDS[i] = prefixes[i % prefixes.length] + "_zh-CN-Voice_" + (i + 1);
            NAMES[i] = "平台 · " + "音色" + i;
            StringBuilder sb = new StringBuilder("prefix ");
            for (int j = 0; j < 8; j++) sb.append((char) ('a' + r.nextInt(26)));
            sb.append(" token=").append("abcdef0123456789").append(" suffix ");
            for (int j = 0; j < 12; j++) sb.append(cjk.charAt(r.nextInt(cjk.length())));
            TEXTS[i] = sb.toString();
            FIELDS.add(new ParsedFields("id" + i, "bdetts", "百度", "code", "音色" + i,
                    i % 2 == 0 ? "male" : "female", "young", "沉稳", "base", "男性青年",
                    0.8f, true, "hint", 80f, "旁白", 4.5f, 210f, 180f, 240f, 5f,
                    18f, 0.2f, 0.3f, 12f, 24000, "zh-CN", "vcge", 60f));
        }
    }

    private interface Task {
        long run(int iterations);
    }

    private static double nsPerOp(Task task, int iterations) {
        task.run(Math.max(1_000, iterations / 10));
        long[] samples = new long[5];
        for (int round = 0; round < samples.length; round++) {
            long start = System.nanoTime();
            long checksum = task.run(iterations);
            long elapsed = System.nanoTime() - start;
            if (checksum == Long.MIN_VALUE) throw new AssertionError();
            samples[round] = elapsed;
        }
        Arrays.sort(samples);
        return samples[samples.length / 2] / (double) iterations;
    }

    @Test
    public void printBaselineMicroBenchmarks() {
        final int n = 400_000;
        double naming = nsPerOp(iterations -> {
            long sum = 0;
            for (int k = 0; k < iterations; k++) {
                int i = k & 63;
                String id = VOICE_IDS[i];
                sum += VoicePlatformNaming.resolveEngineCode(id).length();
                sum += VoicePlatformNaming.platformLabel(id, id).length();
            }
            return sum;
        }, n);

        double sanitize = nsPerOp(iterations -> {
            long sum = 0;
            for (int k = 0; k < iterations; k++) {
                int i = k & 63;
                String clean = RoleNameSanitizer.sanitize("林黛玉" + i + "[]*" + (i % 7));
                sum += RoleNameSanitizer.buildSafeRegex(clean, java.util.Collections.singletonList("宝" + i)).length();
            }
            return sum;
        }, n);

        double redact = nsPerOp(iterations -> {
            long sum = 0;
            for (int k = 0; k < iterations; k++) {
                sum += SecretRedactionPolicy.redactFreeText(TEXTS[k & 63]).length();
            }
            return sum;
        }, n / 2);

        double sensitive = nsPerOp(iterations -> {
            long sum = 0;
            for (int k = 0; k < iterations; k++) {
                sum += SecretRedactionPolicy.isSensitiveKey("pref_key_" + (k & 63) + "_token") ? 1 : 0;
            }
            return sum;
        }, n);

        double compare = nsPerOp(iterations -> {
            long sum = 0;
            for (int k = 0; k < iterations; k++) {
                int i = k & 63;
                sum += VoiceDictEntryComparePolicy.sameMeta(FIELDS.get(i), FIELDS.get((i + 1) & 63)) ? 1 : 0;
            }
            return sum;
        }, n / 2);

        double probe = nsPerOp(iterations -> {
            long sum = 0;
            for (int k = 0; k < iterations; k++) {
                sum += ProbeSamplingPolicy.normalizeProbeText(TEXTS[k & 63]).length();
            }
            return sum;
        }, n);

        System.out.printf(java.util.Locale.ROOT,
                "BENCH pure_logic ns/op naming=%.2f sanitize=%.2f redact=%.2f sensitive=%.2f compare=%.2f probe=%.2f%n",
                naming, sanitize, redact, sensitive, compare, probe);
        assertTrue(naming > 0);
    }
}
