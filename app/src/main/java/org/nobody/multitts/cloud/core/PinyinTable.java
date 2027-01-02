package org.nobody.multitts.cloud.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * fix150：通用汉字读音表（不绑定任何一本书、任何角色）。
 *
 * <p>数据来自通用拼音字典（如宿主已内置的 {@code data/dictionary/pinyin/pinyin.txt}）：
 * 每行 {@code 字=pin1,pin2}，只保留单字条目，并把声调去掉做保守匹配。
 *
 * <p>核心规则：两个字只有在<b>读音有交集</b>且<b>至少一方是多音字</b>时才视为可替换。
 * 这样“长/掌（zhang）”可以互通，而“秦/禽（qin）”这类两个都不是多音字的普通同音字不会互通，
 * 避免把“禽兽”误认成“秦寿”。
 */
public final class PinyinTable {

    public static final PinyinTable EMPTY = new PinyinTable(Collections.<Character, Set<String>>emptyMap());

    private final Map<Character, Set<String>> readings;

    private PinyinTable(Map<Character, Set<String>> readings) {
        this.readings = readings;
    }

    /** 测试/离线用：从若干 {@code 字=pin1,pin2} 行构建。 */
    public static PinyinTable fromLines(Iterable<String> lines) {
        Map<Character, Set<String>> map = new HashMap<>();
        if (lines != null) {
            for (String line : lines) {
                parseLine(line, map);
            }
        }
        return new PinyinTable(map);
    }

    /** 从通用拼音字典输入流构建；格式错误或 IO 失败时返回空表，不抛给调用方。 */
    public static PinyinTable parse(InputStream in) {
        if (in == null) return EMPTY;
        Map<Character, Set<String>> map = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                parseLine(line, map);
            }
        } catch (IOException ignored) {
            return EMPTY;
        }
        return new PinyinTable(map);
    }

    public boolean isEmpty() {
        return readings.isEmpty();
    }

    /** 是否是多音字：去声调后仍有不止一种读音。 */
    public boolean isPolyphonic(char c) {
        Set<String> r = readings.get(c);
        return r != null && r.size() > 1;
    }

    /**
     * 单字是否可等同等价：相同字直接通过；不同字要求至少一方是多音字且读音有交集。
     * 两个普通同音字（都不是多音字）不算等价。
     */
    public boolean charEquivalent(char a, char b) {
        if (a == b) return true;
        Set<String> ra = readings.get(a);
        Set<String> rb = readings.get(b);
        if (ra == null || rb == null || ra.isEmpty() || rb.isEmpty()) return false;
        if (!isPolyphonic(a) && !isPolyphonic(b)) return false;
        for (String p : ra) {
            if (rb.contains(p)) return true;
        }
        return false;
    }

    /**
     * 等长字符串比较：逐字相同，或该位满足 {@link #charEquivalent(char, char)}。
     * 长度不同或存在任一位不满足则返回 false；完全相同不在这里作为“变体命中”。
     */
    public boolean variantEquivalent(String left, String right) {
        if (left == null || right == null) return false;
        if (left.length() != right.length() || left.isEmpty()) return false;
        boolean differs = false;
        for (int i = 0; i < left.length(); i++) {
            char a = left.charAt(i);
            char b = right.charAt(i);
            if (a == b) continue;
            if (!charEquivalent(a, b)) return false;
            differs = true;
        }
        return differs;
    }

    private static void parseLine(String line, Map<Character, Set<String>> map) {
        if (line == null) return;
        String s = line.trim();
        if (s.isEmpty() || s.charAt(0) == '#') return;
        int eq = s.indexOf('=');
        if (eq != 1) return; // 只保留单字条目；多字词条由分词/其他层负责
        char c = s.charAt(0);
        String[] parts = s.substring(eq + 1).split(",");
        Set<String> set = map.get(c);
        if (set == null) {
            set = new LinkedHashSet<>();
            map.put(c, set);
        }
        for (String part : parts) {
            String p = normalizePinyin(part);
            if (!p.isEmpty()) set.add(p);
        }
    }

    private static String normalizePinyin(String raw) {
        if (raw == null) return "";
        String p = raw.trim().toLowerCase(Locale.ROOT);
        if (p.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(p.length());
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c >= '0' && c <= '9') continue;
            if (c == 'ü' || c == 'v') { sb.append('v'); continue; }
            if (c == 'u' && i + 1 < p.length() && p.charAt(i + 1) == ':') {
                sb.append('v');
                i++;
                continue;
            }
            if (c >= 'a' && c <= 'z') sb.append(c);
        }
        return sb.toString();
    }

    /** 仅供调试/测试查看某字读音。 */
    public List<String> readingsOf(char c) {
        Set<String> r = readings.get(c);
        return r == null ? Collections.<String>emptyList() : new ArrayList<>(r);
    }
}
