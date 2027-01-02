package org.nobody.multitts.cloud.core;

/**
 * 多 API Key 轮换/失败切换的纯索引与重试判定。
 */
public final class CloudKeyFailoverPolicy {

    private CloudKeyFailoverPolicy() {
    }

    /** 从上次成功索引开始（null 或负数由 floorMod 归位），空 Key 列表返回 0。 */
    public static int startIndex(Integer stored, int keyCount) {
        if (keyCount <= 0) return 0;
        return stored != null ? Math.floorMod(stored, keyCount) : 0;
    }

    /** 第 offset 次尝试使用的 Key 索引，环绕回起点。 */
    public static int indexForOffset(int startIndex, int offset, int keyCount) {
        if (keyCount <= 0) return 0;
        return Math.floorMod(startIndex + offset, keyCount);
    }

    /** 非流式超时：最多容忍两次超时，且还有后续 Key 时才换 Key。 */
    public static boolean shouldRetryTimeout(int timeoutFailures, int offset, int keyCount) {
        return timeoutFailures < 2 && offset < keyCount - 1;
    }

    /** 非流式其它异常：仅额度/鉴权错误或临时网关/网络错误允许换 Key，且还有后续 Key。 */
    public static boolean shouldRetryOtherFailure(boolean quotaOrAuth, boolean transientGatewayOrNet,
                                                  int offset, int keyCount) {
        return offset < keyCount - 1 && (quotaOrAuth || transientGatewayOrNet);
    }
}
