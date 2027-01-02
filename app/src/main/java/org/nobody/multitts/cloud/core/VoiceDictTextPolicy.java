package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * 声音词典文本匹配的纯策略（从 CustomVoiceDictStore 抽离）：
 * 尾部序号剥离、中文连续片段提取、尾部名称截取、名称归一和唯一 code 模糊匹配。
 */
public final class VoiceDictTextPolicy {

    private VoiceDictTextPolicy() {
    }

    /** 去掉 `_1` / `_2` 这类尾部序号（只在最后一段是纯数字时剥）。 */
    public static String stripIndexSuffix(String s) {
        if (s == null || s.isEmpty()) return s;
        int i = s.lastIndexOf('_');
        if (i <= 0 || i == s.length() - 1) return s;
        String tail = s.substring(i + 1);
        for (int k = 0; k < tail.length(); k++) {
            if (!Character.isDigit(tail.charAt(k))) return s;
        }
        return s.substring(0, i);
    }

    /** 抽出 2~6 个连续汉字，用于按音色中文名兜底匹配。 */
    public static List<String> chineseRuns(String s) {
        List<String> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                cur.append(c);
            } else {
                if (cur.length() >= 2 && cur.length() <= 6) out.add(cur.toString());
                cur.setLength(0);
            }
        }
        if (cur.length() >= 2 && cur.length() <= 6) out.add(cur.toString());
        return out;
    }

    /** 取字符串尾部 N 个字符（音色名通常在显示名末尾）。 */
    public static String tailName(String s, int n) {
        if (s == null || s.isEmpty() || n <= 0) return "";
        return s.length() <= n ? s : s.substring(s.length() - n);
    }

    /** 词典 name 归一：去括号备注与空白。 */
    public static String normalizeName(String name) {
        if (name == null || name.isEmpty()) return "";
        String s = name.replaceAll("[（(].*?[)）]", "").replaceAll("[\\s·・]+", "");
        return s.trim();
    }

    /**
     * code 尾部/包含唯一匹配：词典 `lingguanshan` 与池子 `guanshan` 视为同一条。
     * 只在唯一命中时返回该 key，多个都像就不猜。
     */
    public static String fuzzyUniqueKey(Collection<String> keys, String code) {
        if (keys == null || code == null || code.isEmpty() || code.length() < 3) return null;
        String c = code.toLowerCase(Locale.ROOT);
        String only = null;
        int hits = 0;
        for (String k : keys) {
            if (k == null) continue;
            String kl = k.toLowerCase(Locale.ROOT);
            if (kl.length() < 3 || kl.equals(c)) continue;
            if (!kl.endsWith(c) && !c.endsWith(kl)) continue;
            only = k;
            hits++;
            if (hits > 1) return null;
        }
        return hits == 1 ? only : null;
    }
}
