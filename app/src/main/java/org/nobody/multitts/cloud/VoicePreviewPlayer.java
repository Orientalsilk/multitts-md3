package org.nobody.multitts.cloud;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;

/**
 * fix108/109：角色配音中心的音色试听播放器。
 * 先走 VoiceProbeSampler（云端与内置直连引擎直接采样）；离线/宿主内置音色再走 HostTtsPreview
 * （绑定本应用 TTS 服务合成 WAV）；最后在内存里做短淡入淡出播放，避免起播/收尾咔哒声；
 * 同一时间只播一条，重复点击自动停掉上一条。
 */
public final class VoicePreviewPlayer {

    public interface Callback {
        void onError(String message);
    }

    private static Handler MAIN;
    private static AudioTrack activeTrack;
    private static volatile int generation = 0;
    private static volatile String lastError = "";
    private static Runnable pendingStop;

    private VoicePreviewPlayer() {}

    private static synchronized Handler main() {
        if (MAIN == null) MAIN = new Handler(Looper.getMainLooper());
        return MAIN;
    }

    public static String getLastError() {
        return lastError;
    }

    public static void stop() {
        generation++;
        Handler h = main();
        if (pendingStop != null) {
            h.removeCallbacks(pendingStop);
            pendingStop = null;
        }
        h.post(() -> releaseTrack());
    }

    private static void releaseTrack() {
        AudioTrack t = activeTrack;
        activeTrack = null;
        if (t != null) {
            try { t.stop(); } catch (Throwable ignored) {}
            try { t.release(); } catch (Throwable ignored) {}
        }
    }

    public static void play(Context ctx, String voiceId, String text, Callback callback) {
        if (ctx == null || voiceId == null || voiceId.trim().isEmpty()) {
            if (callback != null) callback.onError("这条角色还没有绑定音色");
            return;
        }
        final Context appCtx = ctx.getApplicationContext();
        final String vid = voiceId.trim();
        final String say = (text == null || text.trim().isEmpty()) ? VoiceProbeSampler.PROBE_TEXT : text.trim();
        stop();
        final int gen = generation;
        final Handler main = main();
        Thread t = new Thread(() -> {
            VoiceProbeSampler.Sample sample = VoiceProbeSampler.probe(appCtx, vid, say, 2600);
            if (gen != generation) return;
            String probeErr = VoiceProbeSampler.lastError;
            if ((sample == null || sample.pcm == null || sample.pcm.length < 2)
                    && shouldFallbackToHost(probeErr)) {
                // fix109：离线/宿主内置音色不再直接判“不支持试听”，改走系统 TTS 绑定本应用引擎合成
                sample = HostTtsPreview.synthesize(appCtx, vid, say, 2600);
                if (gen != generation) return;
                if (sample == null || sample.pcm == null || sample.pcm.length < 2) {
                    probeErr = "host:" + HostTtsPreview.lastError;
                }
            }
            if (sample == null || sample.pcm == null || sample.pcm.length < 2) {
                String err = friendlyError(probeErr);
                lastError = err;
                main.post(() -> {
                    if (gen == generation && callback != null) callback.onError(err);
                });
                return;
            }
            final VoiceProbeSampler.Sample finalSample = sample;
            final AudioTrack track = buildAndPlayFaded(finalSample.pcm, finalSample.sampleRate);
            if (track == null) {
                lastError = "当前设备无法创建音频播放通道";
                main.post(() -> {
                    if (gen == generation && callback != null) callback.onError(lastError);
                });
                return;
            }
            main.post(() -> {
                if (gen != generation) {
                    try { track.stop(); } catch (Throwable ignored) {}
                    try { track.release(); } catch (Throwable ignored) {}
                    return;
                }
                releaseTrack();
                activeTrack = track;
                try {
                    track.play();
                } catch (Throwable ex) {
                    lastError = "试听播放失败：" + ex.getClass().getSimpleName();
                    releaseTrack();
                    if (callback != null) callback.onError(lastError);
                    return;
                }
                int ms = Math.max(600, (int) ((long) finalSample.pcm.length * 1000L / (Math.max(8000, finalSample.sampleRate) * 2L)));
                Runnable stopper = () -> {
                    releaseTrack();
                    pendingStop = null;
                };
                pendingStop = stopper;
                main.postDelayed(stopper, ms + 260L);
            });
        }, "mt-voice-preview");
        t.setDaemon(true);
        t.start();
    }

    /** fix113：直连探针不可用/太短、或非云端音色没匹配到 speaker 时，交给宿主 TTS 试听兜底。 */
    static boolean shouldFallbackToHost(String probeErr) {
        return "non_cloud".equals(probeErr)
                || "speaker_null".equals(probeErr)
                || (probeErr != null && (probeErr.startsWith("direct:") || probeErr.startsWith("direct_short:")));
    }

    private static String friendlyError(String raw) {
        String r = raw == null ? "" : raw;
        if ("empty_id".equals(r)) return "这条角色还没有绑定音色";
        if ("engine_null".equals(r) || "speaker_null".equals(r)) return "该音色当前不可用（引擎未启用或音色已移除）";
        if ("non_cloud".equals(r)) return "这款音色暂时无法试听，绑定后回阅读器听实际效果";
        if ("host:host_busy".equals(r) || "host:superseded".equals(r)) {
            return "试听正在切换，请再点一次";
        }
        if (r.startsWith("host:")) return "离线音色试听失败，先在系统设置里确认 MultiTTS 是可用朗读引擎";
        if (r.startsWith("direct:")) return "内置直连音色试听失败，稍后再试或换一个音色";
        if (r.startsWith("bad_audio") || "synth_empty".equals(r)) return "引擎没有返回可播放的音频，稍后再试或换一个音色";
        return "试听失败" + (r.isEmpty() ? "" : "：" + r);
    }

    private static AudioTrack buildAndPlayFaded(byte[] rawPcm, int sampleRate) {
        try {
            int sr = sampleRate >= 8000 ? sampleRate : 24000;
            byte[] pcm = fadeEdges(rawPcm, sr);
            int len = pcm.length & ~1;
            if (len < 2) return null;
            int min = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int buf = Math.max(min > 0 ? min : 4096, len);
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(buf)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            t.write(pcm, 0, len);
            return t;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 在样本边缘做 6ms 线性淡入 + 10ms 线性淡出，避免试听开头/结尾咔哒。 */
    static byte[] fadeEdges(byte[] raw, int sampleRate) {
        if (raw == null) return new byte[0];
        int n = raw.length & ~1;
        byte[] out = new byte[n];
        System.arraycopy(raw, 0, out, 0, n);
        int samples = n / 2;
        int inN = Math.max(1, Math.min(samples / 4, (int) ((long) sampleRate * 6L / 1000L)));
        int outN = Math.max(1, Math.min(samples / 4, (int) ((long) sampleRate * 10L / 1000L)));
        for (int i = 0; i < inN && i < samples; i++) {
            scaleSample(out, i, (float) i / (float) inN);
        }
        for (int i = 0; i < outN && i < samples; i++) {
            int idx = samples - 1 - i;
            scaleSample(out, idx, (float) i / (float) outN);
        }
        return out;
    }

    private static void scaleSample(byte[] pcm, int sampleIndex, float gain) {
        int p = sampleIndex * 2;
        if (p < 0 || p + 1 >= pcm.length) return;
        short v = (short) ((pcm[p] & 0xff) | (pcm[p + 1] << 8));
        int scaled = Math.round(v * gain);
        if (scaled > 32767) scaled = 32767;
        if (scaled < -32768) scaled = -32768;
        pcm[p] = (byte) (scaled & 0xff);
        pcm[p + 1] = (byte) ((scaled >> 8) & 0xff);
    }
}
