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

import java.util.List;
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

    private static final Pattern HAS_CHAPTER_HINT = Pattern.compile("第\\s*[零一二三四五六七八九十百千万两0-9]+\\s*[章回节卷集]");

    private ReaderBookDetector() {}

    public static String getLastDetectedBook() {
        return sLastDetectedBook;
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
        return org.nobody.multitts.cloud.core.ReaderPackageClassifier.isExcludedPackage(pkg);
    }

    public static boolean isKnownReaderPackage(String pkg) {
        return org.nobody.multitts.cloud.core.ReaderPackageClassifier.isKnownReaderPackage(pkg);
    }

    static boolean isMoonReaderPackage(String pkg) {
        return org.nobody.multitts.cloud.core.ReaderPackageClassifier.isMoonReaderPackage(pkg);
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
                                if (!org.nobody.multitts.cloud.core.BookTitleExtractionPolicy.hasBracketBook(combined) && !HAS_CHAPTER_HINT.matcher(combined).find()) {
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
                                if (!org.nobody.multitts.cloud.core.BookTitleExtractionPolicy.hasBracketBook(combined) && !HAS_CHAPTER_HINT.matcher(combined).find()) {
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
            if (!transportLike || (!org.nobody.multitts.cloud.core.BookTitleExtractionPolicy.hasBracketBook(combined) && !HAS_CHAPTER_HINT.matcher(combined).find())) {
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
        return org.nobody.multitts.cloud.core.BookTitleExtractionPolicy.extractCleanBookTitle(
                isMoonReaderPackage(pkg), title, text, subText, album);
    }

    static String sanitizeCandidate(String raw) {
        return org.nobody.multitts.cloud.core.BookTitleExtractionPolicy.sanitizeCandidate(raw);
    }

    private static String safeStr(String s) {
        return s != null ? s.trim() : "";
    }
}
