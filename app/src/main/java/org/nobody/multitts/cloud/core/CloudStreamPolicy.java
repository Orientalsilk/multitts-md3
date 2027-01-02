package org.nobody.multitts.cloud.core;

import java.util.Locale;

/**
 * 云端流式合成的重试/回退/回调代际判定（纯 Java）。
 */
public final class CloudStreamPolicy {

    private CloudStreamPolicy() {
    }

    public static boolean shouldRetryStreamTimeout(boolean sentAny, boolean cancelled, int timeoutFailures,
                                                   long nowMs, long deadlineMs, int offset, int keyCount) {
        if (sentAny || cancelled) return false;
        if (timeoutFailures >= 2 || nowMs >= deadlineMs) return false;
        return offset < keyCount - 1;
    }

    public static boolean shouldRetryStreamIoError(boolean sentAny, boolean cancelled, int ioFailures,
                                                   long nowMs, long deadlineMs, int offset, int keyCount) {
        if (sentAny || cancelled) return false;
        if (ioFailures >= 2 || nowMs >= deadlineMs) return false;
        return offset < keyCount - 1;
    }

    public static boolean shouldRetryStreamHttpStatus(int code) {
        return code == 401 || code == 403 || code == 429 || code == 502 || code == 503 || code == 504;
    }

    public static boolean isUsableStreamedFirstChunk(boolean started, long pcmBytes, boolean failed) {
        return started && pcmBytes > 0L && !failed;
    }

    public static boolean canFallbackAfterUnsupportedGeminiCodec(boolean sentAnyPcm) {
        return !sentAnyPcm;
    }

    public static boolean isUnsupportedGeminiCodec(String mimeType) {
        if (mimeType == null) return false;
        String mime = mimeType.toLowerCase(Locale.US);
        return mime.contains("mpeg") || mime.contains("mp3");
    }

    public static boolean isRequestCallbackCurrent(boolean cancelled, long currentEpoch, long requestEpoch) {
        return !cancelled && currentEpoch == requestEpoch;
    }
}
