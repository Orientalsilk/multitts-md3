package org.nobody.multitts.cloud;

/**
 * fix166：离线宿主引擎（MS/小米/字节/百度本地 .so）与在线 JS 共用同一个宿主运行时对象，
 * 合成期必须串行，因此离线侧只提前严格 1 句预取：不并发、不跨句多开，避免挤占当前句合成。
 */
final class OfflinePrefetchPolicy {
    private OfflinePrefetchPolicy() {}

    static boolean shouldPrefetchNext(int index, int total,
                                      boolean nextUsesOfflineBridge,
                                      boolean nextAllowPrefetch,
                                      boolean nextLateBindCandidate,
                                      boolean nextAlreadyPrefetched,
                                      boolean nextAlreadyCached,
                                      boolean pipelineHealthy,
                                      boolean speakerPresent,
                                      String text) {
        if (index < 0 || index + 1 >= total) return false;
        if (!pipelineHealthy) return false;
        if (!nextUsesOfflineBridge || !nextAllowPrefetch) return false;
        if (nextLateBindCandidate || nextAlreadyPrefetched || nextAlreadyCached) return false;
        if (!speakerPresent || text == null || text.trim().isEmpty()) return false;
        return true;
    }
}
