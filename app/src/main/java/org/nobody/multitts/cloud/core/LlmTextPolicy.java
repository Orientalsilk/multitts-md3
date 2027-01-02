package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.List;

/**
 * LLM 相关纯文本处理：剥离推理模型思考块、按行拆分多 API Key。
 */
public final class LlmTextPolicy {

    private LlmTextPolicy() {
    }

    /** 剥离 Groq/Qwen3/推理模型可能输出的 {@code <think>...</think>} 思考块，避免破坏 JSON 解析。 */
    public static String stripThinkTags(String raw) {
        if (raw == null) return "";
        String s = raw;
        while (true) {
            int start = s.indexOf("<think>");
            if (start < 0) break;
            int end = s.indexOf("</think>", start + 7);
            if (end < 0) {
                s = s.substring(0, start);
                break;
            }
            s = s.substring(0, start) + s.substring(end + 8);
        }
        return s.trim();
    }

    /** 一行一个 Key，去空白并忽略空行。 */
    public static List<String> splitKeys(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        String[] lines = raw.split("\\r?\\n");
        for (String line : lines) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }
}
