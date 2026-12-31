package org.nobody.multitts.cloud;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通过系统媒体通知 / MediaSession 自动识别当前阅读器正在朗读的小说书名：
 * 1. 严格排除音乐、视频、社交等非阅读器应用，绝不误切；
 * 2. 优先匹配主流阅读器包名；未知包名仅在明确属于媒体/持续朗读通知且含书名/章节特征时采纳；
 * 3. 清洗“正在朗读”“第xx章”及应用名噪音，宁可不切、绝不乱切。
 */
public final class ReaderBookDetector {

    private static final long SYNC_THROTTLE_MS = 1500L;
    private static final long REBIND_THROTTLE_MS = 15_000L;
    /** 协议书名与通知书名可能来自合成线程/通知线程，字段快照必须互斥发布。 */
    private static final Object BOOK_STATE_LOCK = new Object();
    private static volatile long sLastSyncMs = 0L;
    private static volatile long sLastRebindMs = 0L;
    private static volatile long sLastProtocolBookAt = 0L;
    private static final long PROTOCOL_AUTHORITY_MS = 30_000L;
    private static volatile String sLastMediaPlayingPkg = "";
    private static volatile long sLastMediaPlayingMs = 0L;
    private static volatile String sLastDetectedBook = "";
    private static volatile String sLastDetectedPackage = "";
    private static volatile String sLastSyncDetail = "";

    private static final Set<String> KNOWN_READER_PACKAGES = new HashSet<>(Arrays.asList(
            "io.legado.app",
            "io.legado.app.release",
            "io.legado.app.beta",
            "com.gedoor.monkeybook",
            "xyz.fycz.myreader",
            "com.tencent.weread",
            "com.dragon.read",
            "com.xs.fm",
            "com.qidian.QDReader",
            "com.qq.reader",
            "com.chaozh.iReaderFree",
            "com.chaozh.iReader",
            "com.flyersoft.moonreader",
            "com.flyersoft.moonreaderp",
            "com.duokan.reader",
            "com.shuqi.controller",
            "com.kmxs.reader",
            "org.geometerplus.zlibrary.ui.android",
            "com.foobnix.pro.pdf.reader"
    ));

    private static final Set<String> EXCLUDED_PACKAGES = new HashSet<>(Arrays.asList(
            "org.nobody.multitts",
            "com.tencent.qqmusic",
            "com.netease.cloudmusic",
            "com.kugou.android",
            "cn.kuwo.player",
            "com.ximalaya.ting.android",
            "com.spotify.music",
            "com.apple.android.music",
            "com.google.android.apps.youtube.music",
            "com.ss.android.ugc.aweme",
            "com.smile.gifmaker",
            "tv.danmaku.bili",
            "com.tencent.qqlive",
            "com.qiyi.video",
            "com.youku.phone",
            "com.google.android.youtube",
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.android.systemui",
            "android"
    ));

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
    private static final Pattern HAS_CHAPTER_HINT = Pattern.compile("第\\s*[零一二三四五六七八九十百千万两0-9]+\\s*[章回节卷集]");

    private ReaderBookDetector() {}

    public static String getLastDetectedBook() {
        return sLastDetectedBook;
    }

    public static String getLastDetectedPackage() {
        return sLastDetectedPackage;
    }

    public static String getLastSyncDetail() {
        return sLastSyncDetail;
    }

    /** 从属协议是否在近期上报过书名；此期间协议书名优先于通知监听，避免被旧通知覆盖。 */
    public static boolean hasRecentProtocolSync(long windowMs) {
        long window = windowMs > 0 ? windowMs : PROTOCOL_AUTHORITY_MS;
        return sLastProtocolBookAt > 0L && System.currentTimeMillis() - sLastProtocolBookAt < window;
    }

    /**
     * Legado 通过从属合成协议上报当前书名。
     * 协议书名是主控端真实播报上下文，优先级高于通知/MediaSession 监听；不依赖通知使用权。
     */
    public static void applyProtocolBook(Context ctx, String rawBook) {
        if (ctx == null) return;
        String book = AudioPostProcessCallback.cleanBookName(rawBook);
        if (book.isEmpty()) return;
        synchronized (BOOK_STATE_LOCK) {
            sLastDetectedBook = book;
            sLastDetectedPackage = "legado-slave-protocol";
            sLastSyncDetail = "已识别(从属协议) → 《" + book + "》";
            // 发布屏障：所有快照字段写完后最后写时间戳，通知线程一旦看到协议生效就必然看到新书名。
            sLastProtocolBookAt = System.currentTimeMillis();
            String current = AudioPostProcessCallback.getActiveBookName(ctx);
            if (!book.equals(current)) {
                AudioPostProcessCallback.setActiveBookName(ctx, book);
            }
        }
    }

    public static boolean isExcludedPackage(String pkg) {
        if (pkg == null || pkg.trim().isEmpty()) return true;
        String p = pkg.trim();
        if (EXCLUDED_PACKAGES.contains(p)) return true;
        return p.startsWith("com.android.") || p.startsWith("com.miui.player")
                || p.startsWith("com.oppo.music") || p.startsWith("com.huawei.music");
    }

    public static boolean isKnownReaderPackage(String pkg) {
        if (pkg == null) return false;
        String p = pkg.trim();
        if (KNOWN_READER_PACKAGES.contains(p)) return true;
        String low = p.toLowerCase(java.util.Locale.US);
        if (low.contains("legado") || low.contains("weread") || low.contains("moonreader")
                || low.contains("qidian") || low.contains("ireader")
                || low.contains("shuqi") || low.contains("duokan") || low.contains("fanqie")
                || low.contains("readera") || low.contains("alreader")) {
            return true;
        }
        for (String seg : low.split("\\.")) {
            if ("reader".equals(seg) || "readers".equals(seg) || "novel".equals(seg)
                    || "novels".equals(seg) || "book".equals(seg) || "books".equals(seg)
                    || "ebook".equals(seg) || "ebooks".equals(seg)) {
                return true;
            }
        }
        return false;
    }

    static boolean isMoonReaderPackage(String pkg) {
        if (pkg == null) return false;
        String low = pkg.trim().toLowerCase();
        return "com.flyersoft.moonreader".equals(low)
                || "com.flyersoft.moonreaderp".equals(low)
                || low.contains("moonreader");
    }

    public static boolean isNotificationListenerEnabled(Context ctx) {
        if (ctx == null) return false;
        try {
            String flat = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
            if (flat == null || flat.isEmpty()) return false;
            String cn = new ComponentName(ctx, ReaderBookNotificationService.class).flattenToString();
            String shortCn = new ComponentName(ctx.getPackageName(), ReaderBookNotificationService.class.getName()).flattenToString();
            return flat.contains(cn) || flat.contains(shortCn) || flat.contains(ReaderBookNotificationService.class.getName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isNotificationListenerConnected() {
        return ReaderBookNotificationService.getInstance() != null;
    }

    public static void maybeRequestRebind(Context ctx, boolean force) {
        if (ctx == null || Build.VERSION.SDK_INT < 24) return;
        if (isNotificationListenerConnected()) return;
        if (!isNotificationListenerEnabled(ctx)) return;
        long now = System.currentTimeMillis();
        if (!force && now - sLastRebindMs < REBIND_THROTTLE_MS) return;
        sLastRebindMs = now;
        try {
            NotificationListenerService.requestRebind(
                    new ComponentName(ctx, ReaderBookNotificationService.class));
        } catch (Throwable ignored) {}
    }

    public static boolean openNotificationListenerSettings(Context ctx) {
        if (ctx == null) return false;
        try {
            Intent intent = new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void forceSyncActiveBookFromReader(Context ctx) {
        sLastSyncMs = 0L;
        maybeRequestRebind(ctx, true);
        maybeSyncActiveBookFromReader(ctx);
    }

    public static void maybeSyncActiveBookFromReader(Context ctx) {
        if (ctx == null) return;
        if (!AudioPostProcessCallback.isGroupByBookEnabled(ctx)
                || !AudioPostProcessCallback.isAutoFollowReaderBookEnabled(ctx)) {
            return;
        }
        if (hasRecentProtocolSync(PROTOCOL_AUTHORITY_MS)) return;
        long now = System.currentTimeMillis();
        if (now - sLastSyncMs < SYNC_THROTTLE_MS) return;
        sLastSyncMs = now;
        if (!isNotificationListenerEnabled(ctx)) return;
        maybeRequestRebind(ctx, false);

        String foundBook = "";
        String foundPkg = "";
        String foundRawDetail = "";

        // 1. 优先主动查询 MediaSessionManager（MIUI 媒体卡片原地刷新书名时最准确，优先选正在播放的会话）
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                MediaSessionManager msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
                if (msm != null) {
                    ComponentName cn = new ComponentName(ctx, ReaderBookNotificationService.class);
                    List<MediaController> controllers = msm.getActiveSessions(cn);
                    if (controllers != null) {
                        String fallbackBook = "";
                        String fallbackPkg = "";
                        for (MediaController mc : controllers) {
                            if (mc == null) continue;
                            String pkg = mc.getPackageName();
                            if (isExcludedPackage(pkg)) continue;
                            MediaMetadata meta = mc.getMetadata();
                            if (meta == null) continue;
                            String dispTitle = safeStr(meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
                            String title = safeStr(meta.getString(MediaMetadata.METADATA_KEY_TITLE));
                            if (title.isEmpty()) title = dispTitle;
                            String album = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ALBUM));
                            String artist = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ARTIST));
                            boolean knownReader = isKnownReaderPackage(pkg);
                            if (!knownReader) {
                                String combined = title + " " + album;
                                if (!BRACKET_BOOK.matcher(combined).find() && !HAS_CHAPTER_HINT.matcher(combined).find()) {
                                    continue;
                                }
                            }
                            String book = extractCleanBookTitle(pkg, title, artist, dispTitle, album);
                            if (book.isEmpty()) continue;

                            PlaybackState ps = mc.getPlaybackState();
                            boolean isPlaying = ps != null && (ps.getState() == PlaybackState.STATE_PLAYING
                                    || ps.getState() == PlaybackState.STATE_BUFFERING);
                            String rawMeta = "t=" + title + "|a=" + artist + "|al=" + album + "|d=" + dispTitle;
                            if (isPlaying) {
                                foundBook = book;
                                foundPkg = pkg;
                                foundRawDetail = rawMeta;
                                sLastMediaPlayingPkg = pkg;
                                sLastMediaPlayingMs = now;
                                break;
                            }
                            if (fallbackBook.isEmpty() || knownReader) {
                                fallbackBook = book;
                                fallbackPkg = pkg;
                                foundRawDetail = rawMeta;
                            }
                        }
                        if (foundBook.isEmpty() && !fallbackBook.isEmpty()) {
                            foundBook = fallbackBook;
                            foundPkg = fallbackPkg;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 2. 兜底扫描 NotificationListenerService 活跃通知栏
        if (foundBook.isEmpty()) {
            try {
                ReaderBookNotificationService svc = ReaderBookNotificationService.getInstance();
                if (svc != null) {
                    StatusBarNotification[] active = svc.getActiveNotifications();
                    if (active != null) {
                        for (StatusBarNotification sbn : active) {
                            if (sbn == null || sbn.getNotification() == null) continue;
                            String pkg = sbn.getPackageName();
                            if (isExcludedPackage(pkg)) continue;
                            Notification n = sbn.getNotification();
                            Bundle ex = n.extras;
                            if (ex == null) continue;
                            CharSequence cTitle = ex.getCharSequence(Notification.EXTRA_TITLE);
                            CharSequence cText = ex.getCharSequence(Notification.EXTRA_TEXT);
                            CharSequence cSub = Build.VERSION.SDK_INT >= 16 ? ex.getCharSequence(Notification.EXTRA_SUB_TEXT) : null;
                            String title = cTitle != null ? cTitle.toString() : "";
                            String text = cText != null ? cText.toString() : "";
                            CharSequence cBig = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
                        String sub = cSub != null ? cSub.toString() : "";
                        if (sub.isEmpty() && cBig != null) sub = cBig.toString();

                            boolean knownReader = isKnownReaderPackage(pkg);
                            boolean transportLike = Notification.CATEGORY_TRANSPORT.equals(n.category)
                                    || (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
                            if (!knownReader) {
                                if (!transportLike) continue;
                                String combined = title + " " + text + " " + sub;
                                if (!BRACKET_BOOK.matcher(combined).find() && !HAS_CHAPTER_HINT.matcher(combined).find()) {
                                    continue;
                                }
                            }
                            String book = extractCleanBookTitle(pkg, title, text, sub, "");
                            if (!book.isEmpty()) {
                                foundBook = book;
                                foundPkg = pkg;
                                if (knownReader) break;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        if (!foundBook.isEmpty()) {
            sLastSyncDetail = "已识别 " + foundPkg + " → 《" + foundBook + "》"
                    + (foundRawDetail.isEmpty() ? "" : (" [" + foundRawDetail + "]"));
            applyDetectedBook(ctx, foundBook, foundPkg);
        } else {
            ReaderBookNotificationService svcCheck = ReaderBookNotificationService.getInstance();
            sLastSyncDetail = svcCheck == null
                    ? "监听服务暂未连接（请在系统通知使用权中重新开关一次 MultiTTS，并设省电为无限制）"
                    : "已连接监听服务，暂未检测到阅读器正在朗读的媒体/通知";
        }
    }

    static void onNotificationEvent(Context ctx, StatusBarNotification sbn) {
        if (ctx == null || sbn == null || sbn.getNotification() == null) return;
        if (!AudioPostProcessCallback.isGroupByBookEnabled(ctx)
                || !AudioPostProcessCallback.isAutoFollowReaderBookEnabled(ctx)) {
            return;
        }
        String pkg = sbn.getPackageName();
        if (isExcludedPackage(pkg)) return;
        Notification n = sbn.getNotification();
        Bundle ex = n.extras;
        if (ex == null) return;
        CharSequence cTitle = ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence cText = ex.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence cSub = Build.VERSION.SDK_INT >= 16 ? ex.getCharSequence(Notification.EXTRA_SUB_TEXT) : null;
        String title = cTitle != null ? cTitle.toString() : "";
        String text = cText != null ? cText.toString() : "";
        CharSequence cBig = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
                        String sub = cSub != null ? cSub.toString() : "";
                        if (sub.isEmpty() && cBig != null) sub = cBig.toString();
        boolean knownReader = isKnownReaderPackage(pkg);
        if (!knownReader) {
            boolean transportLike = Notification.CATEGORY_TRANSPORT.equals(n.category)
                    || (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
            String combined = title + " " + text + " " + sub;
            if (!transportLike || (!BRACKET_BOOK.matcher(combined).find() && !HAS_CHAPTER_HINT.matcher(combined).find())) {
                return;
            }
        }
        String book = extractCleanBookTitle(pkg, title, text, sub, "");
        if (!book.isEmpty()) {
            long now = System.currentTimeMillis();
            // 若另一阅读器正在通过 MediaSession 播放，忽略后台其它阅读器的通知刷新，避免串书。
            if (!sLastMediaPlayingPkg.isEmpty()
                    && !sLastMediaPlayingPkg.equals(pkg)
                    && now - sLastMediaPlayingMs < 30_000L) {
                return;
            }
            sLastSyncDetail = "已识别(通知) " + pkg + " → 《" + book + "》";
            applyDetectedBook(ctx, book, pkg);
        }
    }

    private static void applyDetectedBook(Context ctx, String cleanBook, String pkg) {
        synchronized (BOOK_STATE_LOCK) {
            // 从属协议刚刚上报的书名是主控端真实播报上下文，通知慢一拍或来自旧书时不能覆盖它。
            if (hasRecentProtocolSync(PROTOCOL_AUTHORITY_MS)
                    && !cleanBook.equals(sLastDetectedBook)) {
                return;
            }
            sLastDetectedBook = cleanBook;
            sLastDetectedPackage = pkg != null ? pkg : "";
            String current = AudioPostProcessCallback.getActiveBookName(ctx);
            if (!cleanBook.equals(current)) {
                AudioPostProcessCallback.setActiveBookName(ctx, cleanBook);
            }
        }
    }

    /**
     * 从阅读器通知/MediaMetadata 各字段中提取干净的小说书名；提取不到安全书名则返回 ""。
     */
    public static String extractCleanBookTitle(String pkg, String title, String text, String subText, String album) {
        if (isExcludedPackage(pkg)) return "";
        String[] fields = new String[]{safeStr(title), safeStr(text), safeStr(subText), safeStr(album)};
        for (String f : fields) {
            if (f.isEmpty()) continue;
            Matcher m = BRACKET_BOOK.matcher(f);
            if (m.find()) {
                String c = sanitizeCandidate(m.group(1));
                if (!c.isEmpty()) return c;
            }
        }
        // 优先提取带「正在朗读: 书名」等显式朗读前缀的字段（如 Moon+ Reader 真机把书名写在 artist 里）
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

        if (isMoonReaderPackage(pkg)) {
            // Moon+ Reader 真机：title=章节名、artist(text)=「正在朗读: 书名」、album=作者。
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

    static String sanitizeCandidate(String raw) {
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
        s = AudioPostProcessCallback.cleanBookName(s);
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
