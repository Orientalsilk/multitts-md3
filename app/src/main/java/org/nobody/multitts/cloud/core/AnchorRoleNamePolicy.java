package org.nobody.multitts.cloud.core;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 锚点整窗角色归属引擎的纯角色名规范化/占位名判定规则。
 *
 * <p>不依赖 Android、JSON 或 LLM 调用，供 AnchorCastEngine 与单测复用。</p>
 */
public final class AnchorRoleNamePolicy {

    private static final Set<String> PLACEHOLDER_NAMES = new LinkedHashSet<>(Arrays.asList(
            "我", "你", "您", "他", "她", "它", "我们", "你们", "他们", "她们",
            "未知", "不确定", "不知道", "旁白", "叙述者", "叙述", "作者", "读者",
            "某人", "这个人", "那个人", "对方", "说话人", "角色", "人物", "谁",
            "null", "none", "unknown", "narrator", "?", "？", "？？", "……", "…"
    ));
    private static final Pattern BOOK_PREFIX_STRIP = Pattern.compile("^[《【\\[][^》】\\]]{0,60}[》】\\]]\\s*[+＋]\\s*");
    private static final Pattern EDGE_QUOTES = Pattern.compile("^[\"'“”‘’「」]+|[\"'“”‘’「」]+$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private AnchorRoleNamePolicy() {
    }

    /** 角色名规范化：剥书名前缀、取最后一个加号后角色名、去边缘引号与全部空白，并截断到 16 字。 */
    public static String normalizeRoleName(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = BOOK_PREFIX_STRIP.matcher(s).replaceFirst("");
        int p = Math.max(s.lastIndexOf('+'), s.lastIndexOf('＋'));
        if (p > 0 && p < s.length() - 1) {
            String tail = s.substring(p + 1).trim();
            if (!tail.isEmpty()) s = tail;
        }
        s = EDGE_QUOTES.matcher(s).replaceAll("").trim();
        s = WHITESPACE.matcher(s).replaceAll("");
        if (s.length() > 16) s = s.substring(0, 16);
        return s;
    }

    /** 占位/泛指角色名：我你他、旁白、未知、不确定、对话… 等不允许进入角色归属。 */
    public static boolean isPlaceholder(String name) {
        if (name == null) return true;
        String n = name.trim();
        if (n.isEmpty()) return true;
        if (PLACEHOLDER_NAMES.contains(n) || PLACEHOLDER_NAMES.contains(n.toLowerCase(Locale.ROOT))) return true;
        return n.startsWith("对话") || n.startsWith("第一人称") || n.contains("未知") || n.contains("不确定");
    }
}
