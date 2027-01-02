package org.nobody.multitts.cloud.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 角色名清洗与正则安全兜底（纯 Java）。
 *
 * <p>背景（原版宿主行为，改不了）：{@code O6.d.c(RoleRule)} 在 {@code regex} 为空时会把
 * {@code name} 直接当正则编译。角色名里只要混进 {@code * ? + [ ] ( ) { } ^ $ \ |} 之类字符，
 * 就会抛 {@link PatternSyntaxException}；而规则的合并编译是一次性成批做的，一条坏规则会让
 * 整批规则全部失效（表现为整段朗读不切音色、甚至朗读中断）。</p>
 *
 * <p>所以：任何写进「角色管理 / 分配表 / roles.yaml」的人名与别名，必须先过这里。</p>
 */
public class RoleNameSanitizer {

    /** 人名长度上限：中文姓名 2~4 字，少数民族/外国译名放宽到 12。 */
    private static final int MAX_NAME_LEN = 12;
    private static final int MIN_NAME_LEN = 2;

    /** 正则元字符 + 常见排版标点：一律从人名里剔除。 */
    private static final String STRIP_CHARS =
            "\\^$.|?*+()[]{}<>"
                    + "，。！？；：、“”‘’《》〈〉【】（）〔〕［］｛｝·．…—～~,.;:!?\"'`/|_-+=@#$%&";

    /** 明显不是人名的词（避免清洗后仍把"我们""这个"写成角色）。 */
    private static final String[] NOT_NAMES = {
            "我们", "你们", "他们", "她们", "它们", "咱们", "大家", "众人", "自己", "对方",
            "这个", "那个", "这样", "那样", "这里", "那里", "什么", "怎么", "为什么",
            "一个", "两个", "三个", "几个", "有人", "没人", "某人", "此人", "那人", "这人",
            "旁白", "对话", "默认", "角色", "未知", "无名", "名字", "声音"
    };

    private static final String[] APPEARANCE_FRAGMENTS = {
            "精光", "目光", "神色", "脸色", "嘴角", "双目", "眉头", "眼眸",
            "眼神", "瞳孔", "冷笑", "一笑", "叹气", "一愣", "一惊", "面色"
    };

    /** 过滤明显截断的神态/动作短语（如「双目精光乍」），避免污染临时角色池。 */
    private static boolean isAppearanceOrIdiomFragment(String s) {
        if (s == null || s.length() < 3) return false;
        for (String frag : APPEARANCE_FRAGMENTS) {
            if (s.contains(frag)) return true;
        }
        return s.endsWith("乍");
    }

    protected RoleNameSanitizer() {
    }

    /** 清洗单个人名/别名。返回空串表示这个名字不可用，调用方必须跳过。 */
    public static String sanitize(String raw) {
        return normalize(raw, true);
    }

    /** enforceMinLen=false 时保留 1 个字，只用于给用户解释原因。 */
    private static String normalize(String raw, boolean enforceMinLen) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";

        // 1) 去掉括号注释：（女）、(少年)、【主角】这类
        s = stripBracketNotes(s);
        // 2) 去掉正则元字符与标点
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (STRIP_CHARS.indexOf(c) >= 0) continue;
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) continue;
            if (Character.isISOControl(c)) continue;
            sb.append(c);
        }
        s = sb.toString().trim();
        if (s.isEmpty()) return "";

        // 3) 只保留「中文 / 字母 / 数字」，其它（emoji、特殊符号）丢掉
        sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (isCjk(c) || Character.isLetterOrDigit(c)) sb.append(c);
        }
        s = sb.toString();
        if (s.isEmpty()) return "";

        // 4) 长度与黑名单
        if (s.length() > MAX_NAME_LEN) s = s.substring(0, MAX_NAME_LEN);
        if (enforceMinLen) {
            if (s.length() < MIN_NAME_LEN) return "";
            if (isAllDigits(s)) return "";
            if (isBlacklisted(s)) return "";
            if (isAppearanceOrIdiomFragment(s)) return "";
        }

        // 5) 形如"巫山**"清洗后剩"巫山"，可用；形如"**"清洗后为空，已在上一步返回
        return s;
    }

    public static boolean isUsable(String name) {
        return !sanitize(name).isEmpty() && sanitize(name).equals(name == null ? "" : name.trim());
    }

    /**
     * 别名清洗：允许 1 个字（"娘，…""爹，…"这类称呼在古言里很常见），
     * 但要挡掉代词、纯数字与通用词。
     */
    public static String sanitizeAlias(String raw) {
        String s = normalize(raw, false);
        if (s.isEmpty()) return "";
        if (s.length() == 1 && "我你他她它咱俺您谁某这那".indexOf(s.charAt(0)) >= 0) return "";
        if (isAllDigits(s) || isBlacklisted(s)) return "";
        return s;
    }

    /** 批量清洗别名：去重、去自己、剔除不可用项。 */
    public static List<String> sanitizeAliases(String name, List<String> aliases) {
        List<String> out = new ArrayList<>();
        String self = sanitize(name);
        if (aliases == null) return out;
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String a : aliases) {
            String s = sanitizeAlias(a);
            if (s.isEmpty() || s.equals(self) || seen.contains(s)) continue;
            seen.add(s);
            out.add(s);
        }
        return out;
    }

    /**
     * 生成宿主可直接编译的正则：每个词都用 {@link Pattern#quote(String)} 包住。
     * 返回空串表示没有可用的人名。
     */
    public static String buildSafeRegex(String name, List<String> aliases) {
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        String n = sanitize(name);
        if (!n.isEmpty()) terms.add(Pattern.quote(n));
        if (aliases != null) {
            for (String a : aliases) {
                String s = sanitizeAlias(a);
                if (!s.isEmpty() && !s.equals(n)) terms.add(Pattern.quote(s));
            }
        }
        if (terms.isEmpty()) return "";
        if (terms.size() == 1) return terms.iterator().next();
        StringBuilder sb = new StringBuilder("(?:");
        boolean first = true;
        for (String t : terms) {
            if (!first) sb.append('|');
            sb.append(t);
            first = false;
        }
        return sb.append(')').toString();
    }

    public static boolean isCompilableRegex(String regex) {
        if (regex == null || regex.isEmpty()) return false;
        try {
            Pattern.compile(regex);
            return true;
        } catch (PatternSyntaxException e) {
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 修复一条规则的 regex：
     * - 为空 / 不可编译 → 用清洗后的名字 Pattern.quote；
     * - 名字也不可用 → 返回空串（调用方应丢弃该规则）。
     */
    public static String repairRegex(String regex, String name) {
        if (isCompilableRegex(regex)) return regex;
        String safeName = sanitize(name);
        if (safeName.isEmpty()) return "";
        return Pattern.quote(safeName);
    }

    /** 给设置页用的中文说明：这个名字为什么不能用。 */
    public static String explain(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "名字为空";
        String s = normalize(raw, false);
        if (s.isEmpty()) return "清洗后没有可用汉字（去掉了空格、符号和正则特殊字符）";
        if (s.length() < MIN_NAME_LEN) return "名字太短，至少 2 个字";
        if (isAllDigits(s)) return "纯数字不能当角色名";
        if (isBlacklisted(s)) return "这是通用词，不能当角色名";
        return "";
    }

    private static String stripBracketNotes(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        int dropDepth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            // （女）/（主角）/【别名】 这类整段是注释，连内容一起丢掉
            if (isNoteOpen(c)) {
                dropDepth++;
                continue;
            }
            if (isNoteClose(c)) {
                if (dropDepth > 0) dropDepth--;
                continue;
            }
            // [ ] { } 《 》 是排版/正则习惯写法，只去壳、保留里面的字（如 秦[寿] → 秦寿）
            if (isShellOnly(c)) continue;
            if (dropDepth == 0) sb.append(c);
        }
        return sb.toString();
    }

    private static boolean isNoteOpen(char c) {
        return c == '(' || c == '（' || c == '【' || c == '〔';
    }

    private static boolean isNoteClose(char c) {
        return c == ')' || c == '）' || c == '】' || c == '〕';
    }

    private static boolean isShellOnly(char c) {
        return c == '[' || c == ']' || c == '{' || c == '}' || c == '《' || c == '》'
                || c == '〈' || c == '〉' || c == '｛' || c == '｝';
    }

    private static boolean isCjk(char c) {
        return (c >= '\u4e00' && c <= '\u9fff') || (c >= '\u3400' && c <= '\u4dbf');
    }

    private static boolean isAllDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isBlacklisted(String s) {
        for (String bad : NOT_NAMES) {
            if (bad.equals(s)) return true;
        }
        return false;
    }
}
