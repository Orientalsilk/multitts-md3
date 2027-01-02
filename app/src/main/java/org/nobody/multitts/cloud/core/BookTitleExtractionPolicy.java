package org.nobody.multitts.cloud.core;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 阅读器通知 / MediaMetadata 书名提取与清洗策略（纯 Java，无 Android 依赖）。
 * 从 ReaderBookDetector 抽离：括号书名优先、显式朗读前缀次之、Moon+ Reader 字段顺序特判，
 * 再经状态词/章节名/括号元信息清洗与 BookNameCodec 统一归一。
 */
public final class BookTitleExtractionPolicy {

    private static final Set<String> GENERIC_APP_OR_STATUS_WORDS = new HashSet<>(Arrays.asList(
            "开源阅读", "阅读", "Legado", "legado", "微信读书", "番茄小说", "番茄畅听",
            "起点读书", "QQ阅读", "掌阅", "iReader", "静读天下", "多看阅读", "书旗小说",
            "七猫免费小说", "MultiTTS", "正在朗读", "正在播放", "语音朗读", "语音播放",
            "朗读中", "播放中", "朗读暂停", "暂停朗读", "暂停播放", "朗读已暂停", "已暂停",
            "暂停中", "暂停", "正在听书", "听书中", "继续朗读", "准备朗读", "AI朗读", "自动朗读",
            "朗读服务", "TTS", "未知书籍"
    ));

    private static final Pattern BRACKET_BOOK = Pattern.compile("《([^》]{1,40})》");
    private static final Pattern LEADING_STATUS = Pattern.compile(
            "^(?:正在朗读|正在播放|语音朗读|语音播放|朗读暂停|暂停朗读|暂停播放|朗读已暂停|已暂停|暂停中|继续朗读|准备朗读|正在听书|听书中|听书|朗读中|播放中|AI朗读|自动朗读|暂停)[：:\\s\\-·|]*");
    private static final Pattern TRAILING_STATUS = Pattern.compile(
            "\\s*(?:[（(\\[【](?:已暂停|暂停中|朗读暂停|暂停|正在朗读|播放中)[）)\\]】]|[-|·—_/]\\s*(?:已暂停|暂停中|朗读暂停|暂停|正在朗读|播放中))\\s*$");
    private static final Pattern CHAPTER_SEGMENT = Pattern.compile("^第\\s*[零一二三四五六七八九十百千万两0-9]+\\s*[章回节卷集部篇话].*$");
    private static final Pattern TRAILING_CHAPTER = Pattern.compile("\\s*(?:[-|·—_/]|\\s+)第\\s*[零一二三四五六七八九十百千万两0-9]+\\s*[章回节卷集部篇话].*$");
    private static final Pattern TRAILING_PAREN_META = Pattern.compile("\\s*[(\\[（【](?:\\d+/\\d+|连载中|完结|第.*?章)[)\\]）】]\\s*$");

    private BookTitleExtractionPolicy() {
    }

    public static boolean hasBracketBook(String s) {
        return s != null && BRACKET_BOOK.matcher(s).find();
    }

    /** 从各通知/媒体字段中提取干净书名；moonReader 为 true 时按 Moon+ Reader 字段优先级处理。 */
    public static String extractCleanBookTitle(boolean moonReader, String title, String text,
                                               String subText, String album) {
        String[] fields = new String[]{safeStr(title), safeStr(text), safeStr(subText), safeStr(album)};
        for (String f : fields) {
            if (f.isEmpty()) continue;
            Matcher m = BRACKET_BOOK.matcher(f);
            if (m.find()) {
                String c = sanitizeCandidate(m.group(1));
                if (!c.isEmpty()) return c;
            }
        }
        for (String f : fields) {
            if (f.isEmpty()) continue;
            if (LEADING_STATUS.matcher(f).find()) {
                String c = sanitizeCandidate(f);
                if (!c.isEmpty()) return c;
            }
        }

        String cleanAlbum = sanitizeCandidate(safeStr(album));
        String cleanSub = sanitizeCandidate(safeStr(subText));
        String cleanTitle = sanitizeCandidate(safeStr(title));
        String cleanText = sanitizeCandidate(safeStr(text));

        if (moonReader) {
            if (!cleanText.isEmpty()) return cleanText;
            if (!cleanTitle.isEmpty()) return cleanTitle;
            if (!cleanSub.isEmpty()) return cleanSub;
            return cleanAlbum;
        }

        if (!cleanAlbum.isEmpty()) return cleanAlbum;
        if (!cleanTitle.isEmpty()) return cleanTitle;
        if (!cleanText.isEmpty()) return cleanText;
        return cleanSub;
    }

    public static String sanitizeCandidate(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        s = LEADING_STATUS.matcher(s).replaceFirst("").trim();
        s = TRAILING_STATUS.matcher(s).replaceFirst("").trim();
        s = TRAILING_PAREN_META.matcher(s).replaceFirst("").trim();

        String[] parts = s.split("\\s*(?:\\s-\\s|\\s\\|\\s|\\s·\\s|—)\\s*");
        if (parts.length >= 2) {
            for (String part : parts) {
                String p = LEADING_STATUS.matcher(part.trim()).replaceFirst("").trim();
                p = TRAILING_STATUS.matcher(p).replaceFirst("").trim();
                if (p.isEmpty() || GENERIC_APP_OR_STATUS_WORDS.contains(p)) continue;
                if (CHAPTER_SEGMENT.matcher(p).matches()) continue;
                s = p;
                break;
            }
        }

        s = LEADING_STATUS.matcher(s).replaceFirst("").trim();
        s = TRAILING_STATUS.matcher(s).replaceFirst("").trim();
        s = TRAILING_CHAPTER.matcher(s).replaceFirst("").trim();
        s = TRAILING_PAREN_META.matcher(s).replaceFirst("").trim();
        s = BookNameCodec.cleanBookName(s);
        if (s.length() < 2 || s.length() > 36) return "";
        if (GENERIC_APP_OR_STATUS_WORDS.contains(s)) return "";
        if (CHAPTER_SEGMENT.matcher(s).matches()) return "";
        if (s.matches("^[0-9\\s\\p{Punct}]+$")) return "";
        return s;
    }

    private static String safeStr(String s) {
        return s != null ? s.trim() : "";
    }
}
