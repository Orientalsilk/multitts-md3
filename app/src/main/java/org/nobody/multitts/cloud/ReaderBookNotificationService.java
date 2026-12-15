package org.nobody.multitts.cloud;

import android.content.ComponentName;
import android.os.Build;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.lang.ref.WeakReference;

/**
 * 轻量级系统通知监听服务，用于感知主流阅读器后台朗读时的书名变化。
 */
public class ReaderBookNotificationService extends NotificationListenerService {

    private static volatile WeakReference<ReaderBookNotificationService> sInstance = new WeakReference<>(null);

    public static ReaderBookNotificationService getInstance() {
        return sInstance.get();
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        sInstance = new WeakReference<>(this);
        try {
            ReaderBookDetector.forceSyncActiveBookFromReader(getApplicationContext());
        } catch (Throwable ignored) {}
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        if (sInstance.get() == this) {
            sInstance = new WeakReference<>(null);
        }
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                requestRebind(new ComponentName(this, ReaderBookNotificationService.class));
            } catch (Throwable ignored) {}
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        sInstance = new WeakReference<>(this);
        try {
            ReaderBookDetector.onNotificationEvent(getApplicationContext(), sbn);
        } catch (Throwable ignored) {}
    }
}
