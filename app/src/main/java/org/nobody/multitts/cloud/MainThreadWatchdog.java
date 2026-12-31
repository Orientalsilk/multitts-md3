package org.nobody.multitts.cloud;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 主线程卡顿看门狗（fix32）。
 *
 * 「MultiTTS没有响应」只能说明主线程 >5s 没转，堆栈在系统 ANR 文件里（没 root 拿不到）。
 * 这里自己抓：每 300ms 往主线程投一次心跳，2.5s 还没回来就说明主线程被卡住了，
 * 立刻把主线程的完整堆栈落盘（files/stall/mainstall_*.log）并写进「实时合成诊断」，
 * 下次复现直接把文件发出来，不用猜。
 */
public final class MainThreadWatchdog {

    private static final String TAG = "MainStall";
    private static final long TICK_MS = 300L;
    private static final long STALL_MS = 2500L;
    private static final long COOLDOWN_MS = 15000L;

    private static volatile boolean sStarted;
    private static volatile long sBeat;
    private static volatile long sBeatPostedAt;
    private static volatile long sLastReport;
    /** perf179：同一时刻只允许一条心跳在途，避免阻塞期间重复投递把队列延迟清零。 */
    private static final java.util.concurrent.atomic.AtomicBoolean sPending =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** perf178：复用同一个心跳 Runnable，避免长期驻留时每 300ms 分配一个匿名对象。 */
    private static final Runnable HEARTBEAT = new Runnable() {
        @Override
        public void run() {
            sBeat = sBeatPostedAt;
            sPending.set(false);
        }
    };

    private MainThreadWatchdog() {
    }

    public static void start() {
        if (sStarted) {
            return;
        }
        sStarted = true;
        try {
            final Handler main = new Handler(Looper.getMainLooper());
            sBeat = SystemClock.uptimeMillis();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(TICK_MS);
                            if (sPending.compareAndSet(false, true)) {
                                sBeatPostedAt = SystemClock.uptimeMillis();
                                if (!main.post(HEARTBEAT)) {
                                    sPending.set(false);
                                }
                            }
                            long lag = SystemClock.uptimeMillis() - sBeat;
                            if (lag >= STALL_MS
                                    && SystemClock.uptimeMillis() - sLastReport >= COOLDOWN_MS) {
                                sLastReport = SystemClock.uptimeMillis();
                                report(lag);
                            }
                        } catch (InterruptedException e) {
                            return;
                        } catch (Throwable e) {
                            // 看门狗自己绝不允许把进程搞挂
                            try {
                                Log.w(TAG, "watchdog: " + e);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }, "mt-main-watchdog");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            try {
                Log.w(TAG, "start: " + t);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void report(long lagMs) {
        String stack;
        try {
            Thread main = Looper.getMainLooper().getThread();
            StackTraceElement[] st = main.getStackTrace();
            StringBuilder sb = new StringBuilder();
            sb.append("主线程卡顿 ").append(lagMs).append("ms\n");
            sb.append("thread=").append(main.getName()).append('\n');
            for (int i = 0; i < st.length; i++) {
                sb.append("  at ").append(st[i].toString()).append('\n');
            }
            stack = sb.toString();
        } catch (Throwable t) {
            stack = "取主线程堆栈失败: " + t;
        }

        String head = firstFrame(stack);
        try {
            TtsDiagnostics.record("主线程卡顿", "", head, "Watchdog", lagMs, false,
                    "堆栈已落盘 stall/mainstall_*.log");
        } catch (Throwable ignored) {
        }

        try {
            File dir = stallDir();
            if (dir != null) {
                String name = "mainstall_" + new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
                        .format(new Date()) + ".log";
                File f = new File(dir, name);
                FileOutputStream out = new FileOutputStream(f);
                out.write(stack.getBytes("UTF-8"));
                out.close();
            }
        } catch (Throwable t) {
            try {
                Log.w(TAG, "dump: " + t);
            } catch (Throwable ignored) {
            }
        }
        try {
            Log.w(TAG, stack);
        } catch (Throwable ignored) {
        }
    }

    private static String firstFrame(String stack) {
        try {
            String[] lines = stack.split("\n");
            for (int i = 0; i < lines.length; i++) {
                String s = lines[i].trim();
                if (s.startsWith("at ")) {
                    String f = s.substring(3);
                    return f.length() > 60 ? f.substring(0, 60) : f;
                }
            }
        } catch (Throwable ignored) {
        }
        return "未知";
    }

    private static File stallDir() {
        try {
            Context ctx = ReloadSafety.appContext();
            if (ctx == null) {
                return null;
            }
            File base = ctx.getExternalFilesDir(null);
            if (base == null) {
                base = ctx.getFilesDir();
            }
            if (base == null) {
                return null;
            }
            File dir = new File(base, "stall");
            if (!dir.isDirectory()) {
                dir.mkdirs();
            }
            return dir;
        } catch (Throwable t) {
            return null;
        }
    }
}
