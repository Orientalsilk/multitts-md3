package org.nobody.multitts.cloud.core;

/**
 * 合成管线完成态判定：预取是否仍有效、音频是否完整、云端/离线段落是否成功，
 * 以及宿主离线首次无音频错误识别。纯布尔规则，不依赖 Android。
 */
public final class PipelineCompletionPolicy {

    private PipelineCompletionPolicy() {
    }

    public static boolean isPrefetchResultCurrent(boolean cancelled, long taskEpoch, long currentEpoch,
                                                  boolean errored, boolean clientStopped) {
        return !cancelled && taskEpoch == currentEpoch && !errored && !clientStopped;
    }

    public static boolean isPrefetchAudioComplete(boolean completed, boolean failed, boolean hasAudio) {
        return completed && !failed && hasAudio;
    }

    public static boolean isCloudSegmentComplete(boolean completed, boolean audioWritten, String error) {
        return completed && audioWritten && error == null;
    }

    /** fix171：宿主离线首次调用未吐任何 PCM 的可重试错误。 */
    public static boolean isOfflineNoAudioFailure(String err) {
        return err != null && err.contains("completed without audio");
    }

    public static boolean isOfflineSegmentComplete(boolean completed, boolean audioWritten, String error,
                                                   boolean clientStopped, boolean epochCurrent) {
        return completed && audioWritten && error == null && !clientStopped && epochCurrent;
    }
}
