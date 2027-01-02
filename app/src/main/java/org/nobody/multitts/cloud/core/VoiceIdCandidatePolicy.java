package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 音色 id 的平台前缀识别与归一化候选生成（纯 Java）。
 */
public final class VoiceIdCandidatePolicy {

    private VoiceIdCandidatePolicy() {
    }

    private static boolean isEmpty(String s) {
        return s == null || s.isEmpty();
    }

    private static void addUnique(List<String> list, String v) {
        if (!isEmpty(v) && !list.contains(v)) list.add(v);
    }

    public static String platformOf(String rawId, String[][] prefixPlatform) {
        if (isEmpty(rawId) || prefixPlatform == null) return "";
        String s = rawId.toLowerCase(Locale.ROOT);
        for (String[] pp : prefixPlatform) {
            if (pp != null && pp.length >= 2 && pp[0] != null && s.startsWith(pp[0])) return pp[1];
        }
        return "";
    }

    /** 生成各种归一化写法：原样、去序号、去前缀、冒号后半段、下划线转横线。 */
    public static List<String> candidates(String rawId, String[][] prefixPlatform) {
        List<String> out = new ArrayList<>(4);
        if (rawId == null) return out;
        String[][] pp = prefixPlatform == null ? new String[0][] : prefixPlatform;
        String s = rawId.trim().toLowerCase(Locale.ROOT);
        addUnique(out, s);
        int colon = s.lastIndexOf(':');
        if (colon >= 0) s = s.substring(colon + 1);
        addUnique(out, s);
        String noSeq = s.replaceAll("_\\d+$", "");
        addUnique(out, noSeq);
        String noPrefix = noSeq;
        for (String[] p : pp) {
            if (p != null && p.length >= 1 && p[0] != null && noPrefix.startsWith(p[0])) {
                noPrefix = noPrefix.substring(p[0].length());
                break;
            }
        }
        // 先剥平台前缀再剥序号：海豚配音的代号本身就是数字（haitun_2），
        // 若先做 _\d+$ 会把代号吃掉
        String pre = s;
        for (String[] p : pp) {
            if (p != null && p.length >= 1 && p[0] != null && pre.startsWith(p[0])) {
                pre = pre.substring(p[0].length());
                break;
            }
        }
        addUnique(out, pre);
        addUnique(out, pre.replace('_', '-'));
        addUnique(out, pre.replace('-', '_'));
        addUnique(out, noPrefix);
        addUnique(out, noPrefix.replace('_', '-'));
        addUnique(out, noPrefix.replace('-', '_'));
        // Edge / Azure 长代号：zh-CN-YunzheNeural -> 去 Neural -> 去 zh-CN- -> yunzhe
        String noNeural = noPrefix.replaceAll("-?neural$", "");
        addUnique(out, noNeural);
        addUnique(out, noNeural.replace('_', '-'));
        String noLocale = noNeural.replaceAll("^[a-z]{2,3}(-[a-z0-9]{2,8})+-", "");
        addUnique(out, noLocale);
        addUnique(out, noLocale.replace('-', '_'));
        return out;
    }
}
