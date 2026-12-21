package org.nobody.multitts.cloud;

import android.util.Log;

import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 宿主 h7/e.k() 那个固定 5 线程池（SynchronousQueue + 默认 AbortPolicy）的拒单兜底（fix28）。
 *
 * 原行为：池满时 execute() 抛 RejectedExecutionException，而「重载数据」的提交点在 UI 线程且
 * 没有 try/catch → 直接崩。这里换成「另起一根线程跑」，任务一定被执行，UI 线程也绝不再抛。
 */
public final class AsyncFallbackHandler implements RejectedExecutionHandler {

    private static final String TAG = "AsyncFallback";

    @Override
    public void rejectedExecution(Runnable r, ThreadPoolExecutor e) {
        try {
            Thread t = new Thread(r, "mt-pool-fallback");
            t.setDaemon(true);
            t.start();
            Log.w(TAG, "pool full (active=" + e.getActiveCount() + "), fell back to thread");
        } catch (Throwable t) {
            Log.e(TAG, "fallback failed: " + t);
        }
    }
}
