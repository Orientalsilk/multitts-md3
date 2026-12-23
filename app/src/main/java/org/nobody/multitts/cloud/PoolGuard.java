package org.nobody.multitts.cloud;

import android.util.Log;

import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import org.nobody.multitts.cloud.core.TtsRuntime;

/**
 * 宿主线程池兜底（fix29）。
 *
 * 两个入口，任意一个进到产物里，「重载数据」就不会再抛 RejectedExecutionException：
 *   - submit(pool, task)：宿主 N6.a.f() 直接把 execute() 换成它，池满就地起线程；
 *   - ensure()：反射拿 h7.e.k() 的池，把 RejectedExecutionHandler 换成 AsyncFallbackHandler，
 *     让所有走这个池的宿主任务都不再抛。
 * 两者都吞异常，绝不反过来把正常流程弄挂。
 */
public final class PoolGuard {

    private static final String TAG = "PoolGuard";
    private static volatile boolean sEnsured;

    private PoolGuard() {
    }

    /** 日志本身绝不允许抛出来（宿主与单测环境都可能没有可用的 android.util.Log）。 */
    private static void safeLog(String msg) {
        try {
            Log.w("PoolGuard", msg);
        } catch (Throwable ignored) {
        }
    }

    /** 提交任务：池满 / 池已关 / handler 抛异常 → 换一根守护线程跑，绝不向上抛。 */
    public static void submit(ThreadPoolExecutor pool, Runnable task) {
        if (task == null) {
            return;
        }
        // fix33：每个重载任务收尾都回调一次，voice 被清空就地回滚（不等冷启动）。
        final Runnable inner = task;
        Runnable wrapped = new Runnable() {
            @Override
            public void run() {
                try {
                    inner.run();
                } finally {
                    try {
                        ReloadSafety.afterReloadTask();
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        task = wrapped;
        // fix117：重载/异步任务改用自有 TtsRuntime.reloadPool()，不再借宿主 h7.e.k() 的 5 线程池。
        // 池满由 SafeFallbackHandler 兜底起守护线程，不会再把 RejectedExecutionException 抛回 UI。
        try {
            TtsRuntime.submitReload(task);
            return;
        } catch (Throwable t) {
            safeLog("own reload pool rejected (" + t.getClass().getSimpleName() + "), fallback to thread");
        }
        spawn(task);
    }

    /** 给宿主 h7.e.k() 的池装拒单兜底；只装一次。 */
    public static void ensure() {
        if (sEnsured) {
            return;
        }
        synchronized (PoolGuard.class) {
            if (sEnsured) {
                return;
            }
            try {
                Class<?> cls = Class.forName("h7.e");
                Object pool = cls.getMethod("k").invoke(null);
                if (pool instanceof ThreadPoolExecutor) {
                    ThreadPoolExecutor tpe = (ThreadPoolExecutor) pool;
                    RejectedExecutionHandler cur = tpe.getRejectedExecutionHandler();
                    if (!(cur instanceof AsyncFallbackHandler)) {
                        tpe.setRejectedExecutionHandler(new AsyncFallbackHandler());
                    }
                }
            } catch (Throwable t) {
                safeLog("ensure: " + t);
            } finally {
                sEnsured = true;
            }
        }
    }

    /** 当前池上 handler 的类名；取不到就返回原因。启动时打进诊断页，出问题直接看这一行。 */
    public static String status() {
        String own = "own:" + TtsRuntime.status();
        try {
            Class<?> cls = Class.forName("h7.e");
            Object pool = cls.getMethod("k").invoke(null);
            if (!(pool instanceof ThreadPoolExecutor)) {
                return "非ThreadPoolExecutor · " + own;
            }
            RejectedExecutionHandler h = ((ThreadPoolExecutor) pool).getRejectedExecutionHandler();
            return (h == null ? "null" : h.getClass().getSimpleName()) + " · " + own;
        } catch (Throwable t) {
            return "取不到:" + t.getClass().getSimpleName() + " · " + own;
        }
    }

    /** 池上是不是已经是我们那个不抛异常的 handler。 */
    public static boolean installed() {
        try {
            Class<?> cls = Class.forName("h7.e");
            Object pool = cls.getMethod("k").invoke(null);
            return pool instanceof ThreadPoolExecutor
                    && ((ThreadPoolExecutor) pool).getRejectedExecutionHandler() instanceof AsyncFallbackHandler;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void spawn(Runnable task) {
        try {
            Thread t = new Thread(task, "mt-pool-fallback");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            safeLog("spawn failed: " + t);
        }
    }
}
