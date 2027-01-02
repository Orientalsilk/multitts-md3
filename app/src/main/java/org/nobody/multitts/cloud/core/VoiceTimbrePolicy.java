package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 音色声色标签的纯策略层（从 VoiceTimbreAnalyzer 抽离）：
 * - 标准标签集合与清洗、匹配打分；
 * - 名称/分组/ID 关键词推断与角色上下文特质推断；
 * - 本地 PCM16LE 基频/起伏/过零率声学标签分析；
 * - PCM16LE → 标准 44 字节 WAV 封装。
 * 不依赖 Android、网络或词典存储。
 */
public final class VoiceTimbrePolicy {

    public static final String[] STANDARD_TAGS = {
            "低沉", "清亮", "沙哑", "磁性", "温柔",
            "轻快", "沉稳", "威严", "冷冽", "活泼"
    };

    private VoiceTimbrePolicy() {
    }

    public static String normalizeTagList(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        Set<String> out = new LinkedHashSet<>();
        String[] parts = raw.split("[,，、/\\s]+");
        for (String p : parts) {
            String t = p == null ? "" : p.trim();
            if (isStandardTag(t)) out.add(t);
        }
        return joinTags(out, Integer.MAX_VALUE);
    }

    public static boolean isStandardTag(String tag) {
        if (tag == null || tag.isEmpty()) return false;
        for (String s : STANDARD_TAGS) {
            if (s.equals(tag)) return true;
        }
        return false;
    }

    public static int computeTagMatchScore(String voiceTags, String roleTraits) {
        if (voiceTags == null || voiceTags.isEmpty() || roleTraits == null || roleTraits.isEmpty()) return 0;
        Set<String> vSet = new LinkedHashSet<>();
        for (String p : voiceTags.split(",")) {
            String t = p.trim();
            if (!t.isEmpty()) vSet.add(t);
        }
        int hits = 0;
        for (String p : roleTraits.split(",")) {
            String t = p.trim();
            if (!t.isEmpty() && vSet.contains(t)) hits++;
        }
        return hits;
    }

    /** 从名称/分组/ID 的关键词推断标准标签（不查词典，返回推断出的全部去重标签）。 */
    public static List<String> keywordTags(String displayName, String group, String voiceId) {
        String s = ((displayName == null ? "" : displayName) + " "
                + (group == null ? "" : group) + " "
                + (voiceId == null ? "" : voiceId)).toLowerCase(Locale.ROOT);
        Set<String> tags = new LinkedHashSet<>();
        if (containsAny(s, "低沉", "浑厚", "深沉", "厚重", "低音", "大叔", "老成", "雄浑")) tags.add("低沉");
        if (containsAny(s, "清亮", "明亮", "清脆", "清澈", "通透", "清越")) tags.add("清亮");
        if (containsAny(s, "沙哑", "苍老", "哑", "嘶哑", "评书", "沧桑", "烟嗓", "颗粒")) tags.add("沙哑");
        if (containsAny(s, "磁性", "苏音", "醇厚", "质感", "广播", "播音")) tags.add("磁性");
        if (containsAny(s, "温柔", "柔和", "治愈", "甜美", "软萌", "温婉", "知性", "柔声", "温暖")) tags.add("温柔");
        if (containsAny(s, "轻快", "明快", "爽朗", "灵动", "俏皮", "欢快")) tags.add("轻快");
        if (containsAny(s, "沉稳", "稳重", "儒雅", "端庄", "大气", "叙事", "解说", "纪录", "质朴", "中音")) tags.add("沉稳");
        if (containsAny(s, "威严", "霸气", "霸道", "帝王", "庄严", "刚毅", "豪迈", "肃杀")) tags.add("威严");
        if (containsAny(s, "冷冽", "清冷", "高冷", "冰冷", "凌厉", "冷峻", "冷酷", "御姐", "傲娇")) tags.add("冷冽");
        if (containsAny(s, "活泼", "元气", "开朗", "热情", "搞怪", "可爱", "萝莉", "萌", "boy")) tags.add("活泼");
        return new ArrayList<>(tags);
    }

    /** 根据角色名或上下文描述推断期望的声音特质标签（供选音软加分）。 */
    public static String extractRoleTraits(String roleContext) {
        if (roleContext == null || roleContext.isEmpty()) return "";
        String s = roleContext;
        Set<String> tags = new LinkedHashSet<>();
        if (containsAny(s, "皇帝", "陛下", "大王", "将军", "统帅", "元帅", "太后", "掌门", "家主", "威严", "霸气", "喝道", "厉声", "怒吼", "训斥")) {
            tags.add("威严");
            tags.add("沉稳");
        }
        if (containsAny(s, "老臣", "老者", "长老", "先生", "太师", "丞相", "沉思", "肃然", "沉吟")) {
            tags.add("沉稳");
            tags.add("低沉");
        }
        if (containsAny(s, "沙哑", "嘶哑", "苍老", "干咳", "哽咽", "咳血")) {
            tags.add("沙哑");
        }
        if (containsAny(s, "冷笑", "冷声", "冷哼", "淡淡", "面无表情", "冷漠", "刺客", "杀手", "冷峻", "清冷")) {
            tags.add("冷冽");
        }
        if (containsAny(s, "温柔", "轻声", "柔声", "低语", "安抚", "宽慰", "微笑", "体贴", "贤淑", "温婉")) {
            tags.add("温柔");
        }
        if (containsAny(s, "笑道", "欢快", "嬉笑", "俏皮", "蹦跳", "雀跃", "爽朗", "哈哈", "少女")) {
            tags.add("轻快");
            tags.add("活泼");
        }
        if (containsAny(s, "清脆", "清亮", "朗声", "高喊")) {
            tags.add("清亮");
        }
        if (containsAny(s, "低声", "呢喃", "沉声")) {
            tags.add("低沉");
        }
        return limitTags(tags, 3);
    }

    /**
     * 纯本地轻量 PCM16LE 声学特征分析（零网络、零模型依赖）。
     * 通过基频 F0 均值、F0 起伏（标准差）、过零率粗略映射声色标签。
     */
    public static String analyzePcmTags(byte[] pcm16le, int sampleRate) {
        if (pcm16le == null || pcm16le.length < 4096 || sampleRate <= 0) return "";
        int numSamples = pcm16le.length / 2;
        double[] samples = new double[numSamples];
        for (int i = 0; i < numSamples; i++) {
            short v = (short) ((pcm16le[2 * i] & 0xFF) | (pcm16le[2 * i + 1] << 8));
            samples[i] = v / 32768.0;
        }
        int frameLen = Math.max(256, sampleRate / 25);
        int hop = frameLen / 2;
        int minLag = Math.max(10, sampleRate / 420);
        int maxLag = Math.min(frameLen - 2, sampleRate / 65);

        List<Double> f0s = new ArrayList<>();
        double zcrSum = 0.0;
        int voicedFrames = 0;
        for (int start = 0; start + frameLen <= numSamples; start += hop) {
            double energy = 0.0;
            int zc = 0;
            for (int i = 0; i < frameLen; i++) {
                double cur = samples[start + i];
                energy += cur * cur;
                if (i > 0) {
                    double prev = samples[start + i - 1];
                    if ((cur >= 0 && prev < 0) || (cur < 0 && prev >= 0)) zc++;
                }
            }
            double rms = Math.sqrt(energy / frameLen);
            if (rms < 0.025) continue;
            double zcr = zc / (double) frameLen;
            zcrSum += zcr;
            voicedFrames++;

            double bestCorr = 0.0;
            int bestLag = -1;
            for (int lag = minLag; lag <= maxLag; lag++) {
                double sum = 0.0, e1 = 0.0, e2 = 0.0;
                int limit = frameLen - lag;
                for (int i = 0; i < limit; i++) {
                    double a = samples[start + i];
                    double b = samples[start + i + lag];
                    sum += a * b;
                    e1 += a * a;
                    e2 += b * b;
                }
                double denom = Math.sqrt(e1 * e2);
                if (denom > 1e-9) {
                    double corr = sum / denom;
                    if (corr > bestCorr) {
                        bestCorr = corr;
                        bestLag = lag;
                    }
                }
            }
            if (bestLag > 0 && bestCorr > 0.45) {
                f0s.add(sampleRate / (double) bestLag);
            }
        }
        if (voicedFrames < 3) return "";
        double avgZcr = zcrSum / voicedFrames;
        Set<String> tags = new LinkedHashSet<>();

        double meanF = 0.0;
        double stdF = 0.0;
        if (!f0s.isEmpty()) {
            List<Double> clean = new ArrayList<>(f0s);
            Collections.sort(clean);
            double median = clean.get(clean.size() / 2);
            double sumF = 0.0;
            int used = 0;
            for (double f : f0s) {
                if (median > 0 && (f < median * 0.65 || f > median * 1.35)) continue;
                sumF += f;
                used++;
            }
            if (used == 0) { used = f0s.size(); sumF = median * used; }
            meanF = sumF / used;
            double var = 0.0;
            for (double f : f0s) {
                if (median > 0 && (f < median * 0.65 || f > median * 1.35)) continue;
                var += (f - meanF) * (f - meanF);
            }
            stdF = Math.sqrt(var / used);

            if (meanF < 130.0) tags.add("低沉");
            else if (meanF > 225.0) tags.add("清亮");

            List<Double> kept = new ArrayList<>();
            for (double f : f0s) {
                if (median <= 0 || (f >= median * 0.65 && f <= median * 1.35)) kept.add(f);
            }
            Collections.sort(kept);
            int nClean = kept.size();
            double p10 = nClean > 0 ? kept.get(Math.max(0, (int) Math.floor((nClean - 1) * 0.1))) : 0.0;
            double p90 = nClean > 0 ? kept.get(Math.min(nClean - 1, (int) Math.ceil((nClean - 1) * 0.9))) : 0.0;
            double semitones = (p10 > 0 && p90 > p10) ? (12.0 * Math.log(p90 / p10) / Math.log(2.0)) : 0.0;
            if (semitones > 0.0) {
                if (semitones < 5.0) tags.add("沉稳");
                else if (semitones > 11.5) tags.add("活泼");
                else if (semitones > 8.0) tags.add("轻快");
            } else {
                if (stdF < 22.0) tags.add("沉稳");
                else if (stdF > 48.0) tags.add("活泼");
                else if (stdF > 32.0) tags.add("轻快");
            }
        }
        if (avgZcr > 0.14) tags.add("沙哑");
        else if (avgZcr > 0.02 && avgZcr < 0.065 && stdF >= 18.0) tags.add("温柔");

        return limitTags(tags, 3);
    }

    /** 将单声道 PCM16LE 封装为标准 44 字节 WAV。 */
    public static byte[] pcm16ToWav(byte[] pcm, int sampleRate) {
        if (pcm == null || pcm.length == 0 || sampleRate <= 0) return null;
        int dataLen = pcm.length;
        int totalLen = 36 + dataLen;
        int byteRate = sampleRate * 2;
        byte[] header = new byte[44];
        header[0] = 'R'; header[1] = 'I'; header[2] = 'F'; header[3] = 'F';
        writeLeInt(header, 4, totalLen);
        header[8] = 'W'; header[9] = 'A'; header[10] = 'V'; header[11] = 'E';
        header[12] = 'f'; header[13] = 'm'; header[14] = 't'; header[15] = ' ';
        writeLeInt(header, 16, 16);
        header[20] = 1; header[21] = 0;
        header[22] = 1; header[23] = 0;
        writeLeInt(header, 24, sampleRate);
        writeLeInt(header, 28, byteRate);
        header[32] = 2; header[33] = 0;
        header[34] = 16; header[35] = 0;
        header[36] = 'd'; header[37] = 'a'; header[38] = 't'; header[39] = 'a';
        writeLeInt(header, 40, dataLen);

        byte[] out = new byte[44 + dataLen];
        System.arraycopy(header, 0, out, 0, 44);
        System.arraycopy(pcm, 0, out, 44, dataLen);
        return out;
    }

    /** 从音色 ID 提取引擎键，避免把完整 voiceId 误记到诊断日志的「引擎」列。 */
    public static String extractEngineKeyFromVoiceId(String voiceId) {
        if (voiceId == null) return "";
        String s = voiceId.trim();
        if (s.isEmpty()) return "";
        int i = s.indexOf('_');
        if (i <= 0) return s;
        String head = s.substring(0, i);
        if ("cloud".equals(head) || "http".equals(head)) {
            int j = s.indexOf('_', i + 1);
            if (j > i + 1) return s.substring(0, j);
        }
        return head;
    }

    /** 按集合迭代顺序截取最多 max 个标签并以逗号连接。 */
    public static String limitTags(Set<String> tags, int max) {
        return joinTags(tags, max);
    }

    private static String joinTags(Set<String> tags, int max) {
        if (tags == null || max <= 0) return "";
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String t : tags) {
            if (n >= max) break;
            if (n > 0) sb.append(',');
            sb.append(t);
            n++;
        }
        return sb.toString();
    }

    private static boolean containsAny(String text, String... words) {
        if (text == null) return false;
        for (String w : words) {
            if (text.contains(w)) return true;
        }
        return false;
    }

    private static void writeLeInt(byte[] buf, int off, int val) {
        buf[off] = (byte) (val & 0xFF);
        buf[off + 1] = (byte) ((val >> 8) & 0xFF);
        buf[off + 2] = (byte) ((val >> 16) & 0xFF);
        buf[off + 3] = (byte) ((val >> 24) & 0xFF);
    }
}
