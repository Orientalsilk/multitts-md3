package org.nobody.multitts.cloud;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;

/**
 * 进程启动即执行的安全钩子（fix30）。
 *
 * 为什么用 ContentProvider：系统会在 Application.onCreate 之前实例化清单里声明的所有
 * provider，onCreate 一定跑在主进程主线程——不需要改宿主的 Application / Service，
 * 只靠清单一行就能拿到"最早的一次执行机会"。
 *
 * 做两件事：
 *   1. PoolGuard.ensure()：把宿主 h7.e.k() 的 5 线程池换成带拒单兜底的 handler，
 *      「重载数据」在池满时不再抛 RejectedExecutionException；
 *   2. ReloadSafety.heal()：上一次重载崩了留下的 voice.mtbak / config.yaml.mtbak 在这里回滚。
 *
 * 全部吞异常：这个 provider 出任何问题都不允许影响 App 启动。
 */
public final class BootGuard extends ContentProvider {

    private static final String TAG = "BootGuard";

    @Override
    public boolean onCreate() {
        try {
            PoolGuard.ensure();
            boolean ok = PoolGuard.installed();
            String handler = PoolGuard.status();
            Log.i(TAG, "pool handler=" + handler + " installed=" + ok);
            // 打进「实时合成诊断」，出问题不用连电脑就能看到兜底到底装没装上
            TtsDiagnostics.record("启动兜底", "BootGuard", "线程池", "PoolGuard", 0L, ok,
                    "handler=" + handler);
        } catch (Throwable t) {
            Log.w(TAG, "pool guard: " + t);
        }
        try {
            ReloadSafety.heal();
        } catch (Throwable t) {
            Log.w(TAG, "heal: " + t);
        }
        try {
            MainThreadWatchdog.start();
        } catch (Throwable t) {
            Log.w(TAG, "watchdog: " + t);
        }
        try {
            ReloadSafety.startGuard();
        } catch (Throwable t) {
            Log.w(TAG, "guard: " + t);
        }
        try {
            EngineNameAuthority.checkAndRepairAsync();
        } catch (Throwable t) {
            Log.w(TAG, "engine names: " + t);
        }
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
