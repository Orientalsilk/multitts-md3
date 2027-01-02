package org.nobody.multitts.cloud.core;

import java.util.regex.Pattern;

/**
 * 书名与会话角色键的纯领域编解码规则。
 *
 * <p>覆盖宿主的「书名」清洗、按书分组前缀（《书名》+人名）的生成/拆解与角色名去前缀，
 * 不依赖 Android、宿主反射或持久化。AudioPostProcessCallback 与 DialogueContextTracker
 * 统一委托这里，避免同一契约在多处漂移。</p>
 */
public final class BookNameCodec {

    private static final Pattern BOOK_STATUS_PREFIX = Pattern.compile(
            "^(?:正在朗读|正在播放|语音朗读|语音播放|朗读暂停|暂停朗读|暂停播放|朗读已暂停|已暂停|暂停中|继续朗读|准备朗读|正在听书|听书中|朗读中|播放中|AI朗读|自动朗读)[：:\\s\\-·|]+");
    private static final Pattern BOOK_WHITESPACE = Pattern.compile(
            "[\\s\\u00A0\\u3000]+");
    private static final Pattern BOOK_PREFIX_PATTERN = Pattern.compile(
            "^[《【\\[][^》】\\]]{0,60}[》】\\]]\\s*[+＋]\\s*");
    private static final int MAX_BOOK_NAME_LENGTH = 120;

    private BookNameCodec() {
    }

    /** 清洗用户/宿主传入的书名：去书名号与加号、归一空白、剥播放状态前缀、截断并过滤占位名。 */
    public static String cleanBookName(String raw) {
        if (raw == null) return "";
        String s = raw.replace("《", "").replace("》", "").replace("+", "");
        s = BOOK_WHITESPACE.matcher(s).replaceAll(" ").trim();
        s = BOOK_STATUS_PREFIX.matcher(s).replaceFirst("").trim();
        if (s.length() > MAX_BOOK_NAME_LENGTH) {
            int end = MAX_BOOK_NAME_LENGTH;
            if (Character.isHighSurrogate(s.charAt(end - 1))) end--;
            s = s.substring(0, end).trim();
        }
        if ("通用".equals(s) || "不限".equals(s) || "未分组".equals(s)) return "";
        return s;
    }

    /** 生成按书分组的角色键前缀：空书名返回空串，否则为《清洗后的书名》。 */
    public static String formatBookGroupPrefix(String bookName) {
        String clean = cleanBookName(bookName);
        return clean.isEmpty() ? "" : ("《" + clean + "》");
    }

    /** 从 {@code 《书名》+人名} 的角色键中提取清洗后的书名；不符合该形状返回空串。 */
    public static String extractBookNameFromPersonKey(String personKey) {
        if (personKey == null) return "";
        int plus = personKey.indexOf('+');
        if (plus <= 0) return "";
        String prefix = personKey.substring(0, plus).trim();
        if (prefix.startsWith("《") && prefix.endsWith("》") && prefix.length() >= 3) {
            return cleanBookName(prefix);
        }
        return "";
    }

    /** 从 {@code 《书名》+人名} 里取出人名；无前缀时原样返回去空白文本，null/空串返回空串。 */
    public static String stripBookPrefix(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.isEmpty()) return "";
        t = BOOK_PREFIX_PATTERN.matcher(t).replaceFirst("");
        int p = Math.max(t.lastIndexOf('+'), t.lastIndexOf('＋'));
        if (p > 0 && p < t.length() - 1) {
            String tail = t.substring(p + 1).trim();
            if (!tail.isEmpty()) t = tail;
        }
        return t.trim();
    }
}
