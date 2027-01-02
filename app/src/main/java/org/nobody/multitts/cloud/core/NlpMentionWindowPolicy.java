package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 宿主 NLP 人名提及的窗口切分与结果清洗策略（纯 Java，无 Android/反射依赖）。
 *
 * 规则保持不变：
 * - 长文按标点切段，单段超过 30 字以 15 字步长滑窗，避免超过 Ner 模型固定输入长度；
 * - 结果 trim、去空、过滤单字和 lang: 语种标签、按出现顺序去重，最多保留 32 个。
 */
public final class NlpMentionWindowPolicy {

    public static final int NER_MAX_CHARS = 30;
    public static final int NER_WINDOW_STEP = 15;
    public static final int MAX_NAMES = 32;

    private NlpMentionWindowPolicy() {
    }

    public static List<String> splitForNer(String text) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) return Collections.emptyList();
        List<String> chunks = new ArrayList<>();
        String[] parts = clean.split("[，。！？；：、,.!?;:\\r\\n]+");
        for (String raw : parts) {
            String part = raw == null ? "" : raw.trim();
            if (part.length() < 2) continue;
            if (part.length() <= NER_MAX_CHARS) {
                chunks.add(part);
                continue;
            }
            for (int start = 0; start < part.length(); start += NER_WINDOW_STEP) {
                int end = Math.min(part.length(), start + NER_MAX_CHARS);
                if (end - start < 2) break;
                chunks.add(part.substring(start, end));
                if (end == part.length()) break;
            }
        }
        return chunks;
    }

    public static boolean isLanguageTag(String roleTag) {
        return roleTag != null && roleTag.trim().toLowerCase(Locale.ROOT).startsWith("lang:");
    }

    /** 按原始语义清洗并追加到 out，已有元素计入去重上限。 */
    public static void appendSanitized(List<String> out, List<?> raw) {
        if (out == null || raw == null || raw.isEmpty()) return;
        Set<String> seen = new LinkedHashSet<>(out);
        for (Object item : raw) {
            if (!(item instanceof String)) continue;
            String n = ((String) item).trim();
            if (n.length() < 2 || isLanguageTag(n)) continue;
            if (seen.add(n)) out.add(n);
            if (out.size() >= MAX_NAMES) return;
        }
    }
}
