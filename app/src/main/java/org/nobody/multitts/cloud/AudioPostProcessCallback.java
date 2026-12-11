package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.Dialog;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ScrollView;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 全局音频后处理回调包装器（同时作用于离线 .so 引擎与在线/云端引擎）：
 * 1. RMS 自动响度平衡 + 防爆音软限幅（解决离线旁白与在线配角音量忽大忽小）
 * 2. 轻量人声 EQ（3kHz 轻度提亮 + 6kHz 柔化齿音）
 * 3. 句末自然呼吸停顿（句号/感叹号/问号/省略号补齐短静音帧）
 */
public final class AudioPostProcessCallback implements SynthesisCallback {

    public static final String PREFS_NAME = "cloud_tts_prefs";
    public static final String KEY_AUTO_LOUDNESS = "audio_auto_loudness";
    public static final String KEY_WARM_EQ = "audio_warm_eq";
    public static final String KEY_BREATH_PAUSE = "audio_breath_pause";
    public static final String KEY_POST_PROCESS_V2 = "audio_post_process_v2_enabled";
    public static final String KEY_DIALOGUE_TRACKER = "dialogue_context_tracker";
    public static final String KEY_FILTER_EMPHASIS_QUOTES = "filter_emphasis_quotes";
    public static final String KEY_AUTO_ROLE_ANALYZE = "auto_role_analyze_bg";
    public static final String KEY_AUTO_FALLBACK = "auto_offline_fallback";
    public static final String KEY_CONTEXT_EMOTION = "context_emotion_prosody";
    public static final String KEY_CLOUD_PREFETCH_CACHE = "cloud_prefetch_cache";

    private static final float TARGET_RMS = 3200.0f;
    private static final float GAIN_SMOOTH_REFERENCE_MS = 20.0f;

    static float smoothRmsGain(float previousGain, float desiredGain, int sampleValues,
                               int sampleRate, int channelCount, boolean hasPrevious) {
        if (sampleValues <= 0 || sampleRate <= 0) return previousGain;
        int channels = Math.max(1, channelCount);
        double frames = (double) sampleValues / channels;
        double referenceFrames = sampleRate * (GAIN_SMOOTH_REFERENCE_MS / 1000.0);
        double durationRatio = frames / Math.max(1.0, referenceFrames);
        float baseAlpha = hasPrevious
                ? (desiredGain < previousGain ? 0.16f : 0.15f)
                : 0.45f;
        float alpha = (float) (1.0 - Math.pow(1.0 - baseAlpha, durationRatio));
        if (alpha < 0.0f) alpha = 0.0f;
        if (alpha > 1.0f) alpha = 1.0f;
        return previousGain * (1.0f - alpha) + desiredGain * alpha;
    }
    static final class SpeakerGainCache {
        private final int maxEntries;
        private final java.util.LinkedHashMap<String, Float> gains =
                new java.util.LinkedHashMap<String, Float>(16, 0.75f, true);

        SpeakerGainCache(int maxEntries) {
            this.maxEntries = Math.max(1, maxEntries);
        }

        synchronized Float get(String key) {
            return key != null ? gains.get(key) : null;
        }

        synchronized void put(String key, float gain) {
            if (key == null) return;
            gains.put(key, gain);
            while (gains.size() > maxEntries) {
                String eldest = gains.keySet().iterator().next();
                gains.remove(eldest);
            }
        }

        synchronized void clear() {
            gains.clear();
        }

        synchronized int size() {
            return gains.size();
        }
    }

    private static final SpeakerGainCache SPEAKER_GAINS = new SpeakerGainCache(64);
    private volatile String activeSpeakerKey = "default";
    private volatile float volumeScale = 1.0f;

    public void setVolumeScale(float scale) {
        if (Float.isNaN(scale) || Float.isInfinite(scale)) return;
        this.volumeScale = Math.max(0.0f, Math.min(3.0f, scale));
    }

    static String normalizeSpeakerKey(String key) {
        return (key != null && !key.trim().isEmpty()) ? key.trim() : "default";
    }

    static boolean hasSpeakerKeyChanged(String current, String next) {
        return !normalizeSpeakerKey(current).equals(normalizeSpeakerKey(next));
    }

    public synchronized void setActiveSpeakerKey(String key) {
        String next = normalizeSpeakerKey(key);
        if (hasSpeakerKeyChanged(this.activeSpeakerKey, next)) {
            this.activeSpeakerKey = next;
            if (started) {
                resetForNextSegment();
            }
        }
    }

    public synchronized void resetForNextSegment() {
        if (started && !finished) {
            if (postProcessEnabled && hasAudioSinceReset && audioFormat == AudioFormat.ENCODING_PCM_16BIT) {
                try {
                    int padBytes = ((sampleRate * 12) / 1000) * channelCount * 2;
                    if (padBytes > 0) {
                        byte[] tail = buildFadeOutSilence(
                                sampleRate, channelCount, padBytes,
                                lastOutputSampleLeft, lastOutputSampleRight);
                        delegate.audioAvailable(tail, 0, tail.length);
                    }
                } catch (Throwable ignored) {}
            }
            resetStreamState();
        }
    }

    public static void onHostSegmentBoundary(SynthesisCallback cb) {
        if (cb instanceof AudioPostProcessCallback) {
            ((AudioPostProcessCallback) cb).resetForNextSegment();
        }
    }

    private final SynthesisCallback delegate;
    private final boolean postProcessEnabled;
    private final boolean autoLoudness;
    private final boolean warmEq;
    private final int trailingPauseMs;

    private int sampleRate = 24000;
    private int audioFormat = AudioFormat.ENCODING_PCM_16BIT;
    private int channelCount = 1;
    private boolean started = false;
    private boolean finished = false;
    private boolean hasAudioSinceReset = false;
    private float lastAppliedGain = 1.0f;
    private boolean hasAppliedGain = false;
    private byte[] scratchBuf;
    private int lastOutputSampleLeft = 0;
    private int lastOutputSampleRight = 0;

    // 1-pole DC blocker + anti-click fade-in. 立体声左右各一份，避免交织采样互相污染。
    private float dcPrevX = 0.0f, dcPrevY = 0.0f;
    private float dcPrevXR = 0.0f, dcPrevYR = 0.0f;
    private int samplesProcessed = 0;
    private boolean hasPendingByte = false;
    private byte pendingByte = 0;

    // 2-band voice EQ states (mono channel: presence + de-esser)
    private float prX1, prX2, prY1, prY2;
    private float hsX1, hsX2, hsY1, hsY2;
    private float prB0, prB1, prB2, prA1, prA2;
    private float hsB0, hsB1, hsB2, hsA1, hsA2;
    private boolean coeffsInit = false;

    private AudioPostProcessCallback(Context ctx, SynthesisRequest req, SynthesisCallback delegate) {
        this.delegate = delegate;
        SharedPreferences sp = ctx != null ? ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) : null;
        this.postProcessEnabled = sp != null && sp.getBoolean(KEY_POST_PROCESS_V2, false);
        this.autoLoudness = this.postProcessEnabled && sp.getBoolean(KEY_AUTO_LOUDNESS, false);
        this.warmEq = this.postProcessEnabled && sp.getBoolean(KEY_WARM_EQ, false);
        boolean breath = this.postProcessEnabled && sp.getBoolean(KEY_BREATH_PAUSE, false);
        int pause = 0;
        if (breath && req != null && req.getCharSequenceText() != null) {
            String t = req.getCharSequenceText().toString().trim();
            if (t.endsWith("……") || t.endsWith("...")) {
                pause = 210;
            } else if (t.endsWith("。") || t.endsWith("！") || t.endsWith("？")
                    || t.endsWith(".") || t.endsWith("!") || t.endsWith("?")) {
                pause = 130;
            } else if (t.endsWith("，") || t.endsWith("；") || t.endsWith("：")
                    || t.endsWith(",") || t.endsWith(";") || t.endsWith(":")) {
                pause = 70;
            }
        }
        this.trailingPauseMs = pause;
        float initScale = 1.0f;
        try {
            float rawVol = -1.0f;
            if (req != null && req.getParams() != null && req.getParams().containsKey("volume")) {
                rawVol = req.getParams().getFloat("volume", -1.0f);
            }
            if (rawVol >= 0.0f) {
                initScale = rawVol <= 2.0f ? rawVol : (rawVol / 50.0f);
            } else {
                Class<?> zaCls = Class.forName("z6.a");
                Object za = zaCls.getField("a0").get(null);
                if (za != null) {
                    float hostVol = zaCls.getField("d").getFloat(za);
                    if (hostVol >= 0.0f) initScale = hostVol / 50.0f;
                }
            }
        } catch (Throwable ignored) {}
        this.volumeScale = Math.max(0.0f, Math.min(3.0f, initScale));
    }

    public static SynthesisCallback wrap(Context ctx, SynthesisRequest req, SynthesisCallback delegate) {
        if (ctx != null && req != null && req.getCharSequenceText() != null) {
            BackgroundRoleAnalyzer.onUtterance(ctx, req.getCharSequenceText().toString());
        }
        if (delegate == null) return null;
        if (delegate instanceof AudioPostProcessCallback) return delegate;
        return new AudioPostProcessCallback(ctx, req, delegate);
    }

    public static boolean isAutoRoleAnalyzeEnabled(Context ctx) {
        if (ctx == null) return false;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_ROLE_ANALYZE, false);
    }

    public static boolean isBreathPauseEnabled(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_POST_PROCESS_V2, false) && sp.getBoolean(KEY_BREATH_PAUSE, false);
    }

    public static boolean isDialogueTrackerEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_DIALOGUE_TRACKER, true);
    }

    public static boolean isFilterEmphasisQuotesEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_FILTER_EMPHASIS_QUOTES, true);
    }

    public static boolean isAutoFallbackEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_FALLBACK, true);
    }

    public static boolean isContextEmotionEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_CONTEXT_EMOTION, true);
    }

    public static boolean isCloudPrefetchCacheEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_CLOUD_PREFETCH_CACHE, true);
    }

    private void initEqCoeffs(int sr) {
        if (coeffsInit && sr == this.sampleRate) return;
        float fs = Math.max(8000, sr);
        // Band 2: Presence +1.0 dB @ 3000 Hz (Q = 0.9) 温和提亮人声且不发尖破音
        double fcPr = Math.min(3000.0, fs * 0.36);
        double aPr = Math.pow(10.0, 1.0 / 40.0);
        double w0Pr = 2.0 * Math.PI * fcPr / fs;
        double cosPr = Math.cos(w0Pr);
        double alphaPr = Math.sin(w0Pr) / (2.0 * 0.9);
        double a0Pr = 1.0 + alphaPr / aPr;
        prB0 = (float) ((1.0 + alphaPr * aPr) / a0Pr);
        prB1 = (float) ((-2.0 * cosPr) / a0Pr);
        prB2 = (float) ((1.0 - alphaPr * aPr) / a0Pr);
        prA1 = (float) ((-2.0 * cosPr) / a0Pr);
        prA2 = (float) ((1.0 - alphaPr / aPr) / a0Pr);

        // Band 3: Gentle De-esser -0.8 dB @ 6000 Hz (Q = 1.6) 轻微去刺耳齿音且不压高频空气感
        double fc = Math.min(6000.0, fs * 0.43);
        double aHs = Math.pow(10.0, -0.8 / 40.0);
        double w0Hs = 2.0 * Math.PI * fc / fs;
        double cosHs = Math.cos(w0Hs);
        double alphaHs = Math.sin(w0Hs) / (2.0 * 1.6);
        double a0Hs = 1.0 + alphaHs / aHs;
        hsB0 = (float) ((1.0 + alphaHs * aHs) / a0Hs);
        hsB1 = (float) ((-2.0 * cosHs) / a0Hs);
        hsB2 = (float) ((1.0 - alphaHs * aHs) / a0Hs);
        hsA1 = (float) ((-2.0 * cosHs) / a0Hs);
        hsA2 = (float) ((1.0 - alphaHs / aHs) / a0Hs);
        coeffsInit = true;
    }

    @Override
    public int getMaxBufferSize() {
        return delegate.getMaxBufferSize();
    }

    @Override
    public synchronized int start(int sampleRateInHz, int audioFormat, int channelCount) {
        this.sampleRate = sampleRateInHz > 0 ? sampleRateInHz : 24000;
        this.audioFormat = audioFormat;
        this.channelCount = channelCount > 0 ? channelCount : 1;
        this.started = true;
        this.finished = false;
        resetStreamState();
        initEqCoeffs(this.sampleRate);
        return delegate.start(sampleRateInHz, audioFormat, channelCount);
    }

    private void resetStreamState() {
        hasPendingByte = false;
        pendingByte = 0;
        dcPrevX = 0.0f;
        dcPrevY = 0.0f;
        dcPrevXR = 0.0f;
        dcPrevYR = 0.0f;
        samplesProcessed = 0;
        hasAudioSinceReset = false;
        lastOutputSampleLeft = 0;
        lastOutputSampleRight = 0;
        lastAppliedGain = 1.0f;
        hasAppliedGain = false;
        prX1 = prX2 = prY1 = prY2 = 0.0f;
        hsX1 = hsX2 = hsY1 = hsY2 = 0.0f;
    }

    @Override
    public synchronized int audioAvailable(byte[] buffer, int offset, int length) {
        if (buffer == null || length <= 0 || audioFormat != AudioFormat.ENCODING_PCM_16BIT) {
            if (length > 0) hasAudioSinceReset = true;
            return delegate.audioAvailable(buffer, offset, length);
        }
        byte[] src = buffer;
        int srcOff = offset;
        int srcLen = length;
        if (hasPendingByte) {
            src = new byte[length + 1];
            src[0] = pendingByte;
            System.arraycopy(buffer, offset, src, 1, length);
            srcOff = 0;
            srcLen = src.length;
            hasPendingByte = false;
        }
        int evenLen = srcLen & ~1;
        if ((srcLen & 1) == 1) {
            pendingByte = src[srcOff + evenLen];
            hasPendingByte = true;
        }
        if (evenLen <= 0) {
            return TextToSpeech.SUCCESS;
        }
        hasAudioSinceReset = true;
        int samples = evenLen / 2;

        // 纯直通模式：未开启后处理且无需软件衰减音量时，bit-for-bit 透传原声；
        // 当宿主音量滑块 > 50 (volumeScale > 1.0) 时也不在软件层强行放大 PCM，避免顶破 32767 产生电流破音
        float effectiveVolScale = postProcessEnabled ? volumeScale : Math.min(1.0f, volumeScale);
        if (!autoLoudness && !warmEq && effectiveVolScale >= 0.995f) {
            if (samples >= 1) {
                if (channelCount == 2 && samples >= 2) {
                    int rIdx = srcOff + evenLen - 2;
                    int lIdx = srcOff + evenLen - 4;
                    lastOutputSampleLeft = (short) ((src[lIdx] & 0xFF) | ((src[lIdx + 1] & 0xFF) << 8));
                    lastOutputSampleRight = (short) ((src[rIdx] & 0xFF) | ((src[rIdx + 1] & 0xFF) << 8));
                } else {
                    int idx = srcOff + evenLen - 2;
                    int last = (short) ((src[idx] & 0xFF) | ((src[idx + 1] & 0xFF) << 8));
                    lastOutputSampleLeft = last;
                    lastOutputSampleRight = last;
                }
            }
            samplesProcessed += samples;
            return delegate.audioAvailable(src, srcOff, evenLen);
        }

        if (scratchBuf == null || scratchBuf.length < evenLen) {
            scratchBuf = new byte[evenLen];
        }
        double sumSq = 0.0;
        if (autoLoudness) {
            for (int i = 0; i < samples; i++) {
                int idx = srcOff + (i * 2);
                short s = (short) ((src[idx] & 0xFF) | ((src[idx + 1] & 0xFF) << 8));
                sumSq += (double) s * (double) s;
            }
        }
        float rms = autoLoudness ? (float) Math.sqrt(sumSq / Math.max(1, samples)) : 0.0f;
        String spkKey = activeSpeakerKey;
        Float prevGain = SPEAKER_GAINS.get(spkKey);
        float gain = prevGain != null ? prevGain : 1.0f;
        if (autoLoudness && rms > 450.0f) {
            float desired = TARGET_RMS / rms;
            if (desired >= 0.85f && desired <= 1.15f) {
                desired = 1.0f;
            }
            if (desired < 0.78f) desired = 0.78f;
            if (desired > 1.25f) desired = 1.25f;
            gain = smoothRmsGain(gain, desired, samples, sampleRate, channelCount, prevGain != null);
            SPEAKER_GAINS.put(spkKey, gain);
        } else if (!autoLoudness) {
            gain = 1.0f;
        }

        final float targetGain = gain * effectiveVolScale;
        final float startGain = hasAppliedGain ? lastAppliedGain : targetGain;
        final int fadeInSamples = Math.max(1, (sampleRate * 4) / 1000);
        for (int i = 0; i < samples; i++) {
            int idx = srcOff + (i * 2);
            float x = (short) ((src[idx] & 0xFF) | ((src[idx + 1] & 0xFF) << 8));
            if (warmEq && channelCount == 1) {
                float y2 = prB0 * x + prB1 * prX1 + prB2 * prX2 - prA1 * prY1 - prA2 * prY2;
                prX2 = prX1; prX1 = x; prY2 = prY1; prY1 = y2;
                float y3 = hsB0 * y2 + hsB1 * hsX1 + hsB2 * hsX2 - hsA1 * hsY1 - hsA2 * hsY2;
                hsX2 = hsX1; hsX1 = y2; hsY2 = hsY1; hsY1 = y3;
                x = y3;
            }
            float sampleGain = (samples > 1)
                    ? (startGain + (targetGain - startGain) * ((float) i / (float) (samples - 1)))
                    : targetGain;
            x *= sampleGain;
            if (samplesProcessed < fadeInSamples) {
                x *= ((float) samplesProcessed / (float) fadeInSamples);
            }
            samplesProcessed++;
            // 仅在真正接近 16-bit 满度 (29500+) 时才做软限幅防硬削波，正常人声动态完全不碰
            if (x > 29500.0f) {
                x = 29500.0f + 3000.0f * (float) Math.tanh((x - 29500.0f) / 3000.0f);
            } else if (x < -29500.0f) {
                x = -29500.0f - 3000.0f * (float) Math.tanh((-x - 29500.0f) / 3000.0f);
            }
            int out = Math.round(x);
            if (out > 32767) out = 32767;
            if (out < -32768) out = -32768;
            if (channelCount == 2 && (i & 1) == 1) {
                lastOutputSampleRight = out;
            } else {
                lastOutputSampleLeft = out;
                if (channelCount != 2) lastOutputSampleRight = out;
            }
            scratchBuf[i * 2] = (byte) (out & 0xFF);
            scratchBuf[i * 2 + 1] = (byte) ((out >> 8) & 0xFF);
        }
        lastAppliedGain = targetGain;
        hasAppliedGain = true;
        return delegate.audioAvailable(scratchBuf, 0, evenLen);
    }

    static byte[] buildFadeOutSilence(int sampleRate, int channelCount, int totalBytes,
                                      int lastLeft, int lastRight) {
        int channels = Math.max(1, channelCount);
        int evenBytes = Math.max(0, totalBytes & ~1);
        byte[] silence = new byte[evenBytes];
        int frames = evenBytes / (channels * 2);
        if (frames <= 0) return silence;
        int fadeFrames = Math.min(frames, Math.max(1, (Math.max(1, sampleRate) * 6) / 1000));
        for (int frame = 0; frame < fadeFrames; frame++) {
            float gain = 1.0f - ((float) (frame + 1) / (float) fadeFrames);
            for (int channel = 0; channel < channels; channel++) {
                int sample = Math.round((channel == 1 ? lastRight : lastLeft) * gain);
                int index = (frame * channels + channel) * 2;
                silence[index] = (byte) (sample & 0xFF);
                silence[index + 1] = (byte) ((sample >> 8) & 0xFF);
            }
        }
        return silence;
    }

    static int alignedSilenceChunkSize(int preferredMax, int remaining) {
        if (remaining < 2) return 0;
        int max = Math.max(2, Math.min(8192, preferredMax));
        max &= ~1;
        if (max < 2) max = 2;
        return Math.min(max, remaining & ~1);
    }

    @Override
    public synchronized int done() {
        hasPendingByte = false;
        if (finished) {
            return TextToSpeech.SUCCESS;
        }
        finished = true;
        if (started && trailingPauseMs > 0 && audioFormat == AudioFormat.ENCODING_PCM_16BIT) {
            try {
                int totalBytes = ((sampleRate * trailingPauseMs) / 1000) * channelCount * 2;
                int maxChunk = Math.max(1024, Math.min(8192, delegate.getMaxBufferSize()));
                maxChunk &= ~1;
                byte[] silence = buildFadeOutSilence(
                        sampleRate, channelCount, totalBytes,
                        lastOutputSampleLeft, lastOutputSampleRight);
                int rem = silence.length;
                int offset = 0;
                while (rem >= 2) {
                    int n = alignedSilenceChunkSize(maxChunk, rem);
                    if (n <= 0) break;
                    delegate.audioAvailable(silence, offset, n);
                    offset += n;
                    rem -= n;
                }
            } catch (Throwable ignored) {}
        }
        return delegate.done();
    }

    @Override
    public synchronized void error() {
        hasPendingByte = false;
        delegate.error();
    }

    @Override
    public synchronized void error(int errorCode) {
        hasPendingByte = false;
        delegate.error(errorCode);
    }

    @Override
    public boolean hasStarted() {
        return delegate.hasStarted();
    }

    @Override
    public boolean hasFinished() {
        return delegate.hasFinished();
    }

    private static CheckBox makeStyledCheck(Activity act, String label, boolean checked) {
        CheckBox cb = new CheckBox(act);
        cb.setText(label);
        cb.setChecked(checked);
        cb.setTextSize(13.5f);
        cb.setTextColor(CloudThemeHelper.textPrimary(act));
        int p = CloudThemeHelper.dp(act, 4);
        cb.setPadding(p, p, p, p);
        return cb;
    }

    public static void showSettingsDialog(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        final SharedPreferences sp = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        LinearLayout outer = CloudThemeHelper.createDialogShell(activity, "听书音质与对话增强", null);
        ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 卡片 0：实时诊断直达
        LinearLayout cardQuick = CloudThemeHelper.createCard(activity);
        cardQuick.addView(CloudThemeHelper.createSectionTitle(activity, "合成诊断与状态"));
        Button btnDiag = CloudThemeHelper.createPillButton(activity, "打开实时合成诊断与日志", false);
        btnDiag.setTextSize(13f);
        cardQuick.addView(btnDiag, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(cardQuick);

        // 卡片 1：音质美化与断句
        LinearLayout cardAudio = CloudThemeHelper.createCard(activity);
        cardAudio.addView(CloudThemeHelper.createSectionTitle(activity, "音质美化与节奏（离线 / 在线全局生效）"));
        boolean postV2 = sp.getBoolean(KEY_POST_PROCESS_V2, false);
        final CheckBox cbLoud = makeStyledCheck(activity, "音量自动拉齐（默认关闭，保持原声动态）", postV2 && sp.getBoolean(KEY_AUTO_LOUDNESS, false));
        final CheckBox cbEq = makeStyledCheck(activity, "清澈播音 EQ（默认关闭，保持原声质感）", postV2 && sp.getBoolean(KEY_WARM_EQ, false));
        final CheckBox cbPause = makeStyledCheck(activity, "句末/逗号自然呼吸停顿", postV2 && sp.getBoolean(KEY_BREATH_PAUSE, false));
        final CheckBox cbEmotion = makeStyledCheck(activity, "上下文情绪与语速自适应（紧张加快/悲伤放缓）", sp.getBoolean(KEY_CONTEXT_EMOTION, true));
        cardAudio.addView(cbLoud);
        cardAudio.addView(cbEq);
        cardAudio.addView(cbPause);
        cardAudio.addView(cbEmotion);
        body.addView(cardAudio);

        // 卡片 2：智能角色与防断流
        LinearLayout cardRole = CloudThemeHelper.createCard(activity);
        cardRole.addView(CloudThemeHelper.createSectionTitle(activity, "多角色分配与弱网兜底"));
        final CheckBox cbTracker = makeStyledCheck(activity, "跨句对话记忆（双人/多人交替 + 章节重置）", sp.getBoolean(KEY_DIALOGUE_TRACKER, true));
        final CheckBox cbEmp = makeStyledCheck(activity, "表强调双引号按旁白朗读（不乱切配角）", sp.getBoolean(KEY_FILTER_EMPHASIS_QUOTES, true));
        final CheckBox cbAutoRole = makeStyledCheck(activity, "边读边静默分析新人物（后台自动入表）", sp.getBoolean(KEY_AUTO_ROLE_ANALYZE, false));
        final CheckBox cbFallback = makeStyledCheck(activity, "弱网/熔断自动降级本地兜底音色（不断流）", sp.getBoolean(KEY_AUTO_FALLBACK, true));
        final CheckBox cbPrefetch = makeStyledCheck(activity, "云端分段并发预取 + 本地 PCM 缓存（大幅降低换角色延迟）", sp.getBoolean(KEY_CLOUD_PREFETCH_CACHE, true));
        cardRole.addView(cbTracker);
        cardRole.addView(cbEmp);
        cardRole.addView(cbAutoRole);
        cardRole.addView(cbFallback);
        cardRole.addView(cbPrefetch);
        body.addView(cardRole);



        // 底部按钮栏
        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = CloudThemeHelper.dp(activity, 6);
        btnRow.setLayoutParams(brLp);

        Button btnCancel = CloudThemeHelper.createPillButton(activity, "取消", false);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = CloudThemeHelper.dp(activity, 8);
        btnRow.addView(btnCancel, cLp);

        Button btnSave = CloudThemeHelper.createPillButton(activity, "保存并生效", true);
        btnRow.addView(btnSave, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        outer.addView(btnRow);

        final Dialog dialog = CloudThemeHelper.createMd3Dialog(activity, outer);
        btnDiag.setOnClickListener(v -> TtsDiagnostics.showDialog(activity));
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnSave.setOnClickListener(v -> {
            boolean anyAudioPost = cbLoud.isChecked() || cbEq.isChecked() || cbPause.isChecked();
            sp.edit()
                    .putBoolean(KEY_POST_PROCESS_V2, anyAudioPost)
                    .putBoolean(KEY_AUTO_LOUDNESS, cbLoud.isChecked())
                    .putBoolean(KEY_WARM_EQ, cbEq.isChecked())
                    .putBoolean(KEY_BREATH_PAUSE, cbPause.isChecked())
                    .putBoolean(KEY_CONTEXT_EMOTION, cbEmotion.isChecked())
                    .putBoolean(KEY_DIALOGUE_TRACKER, cbTracker.isChecked())
                    .putBoolean(KEY_FILTER_EMPHASIS_QUOTES, cbEmp.isChecked())
                    .putBoolean(KEY_AUTO_ROLE_ANALYZE, cbAutoRole.isChecked())
                    .putBoolean(KEY_AUTO_FALLBACK, cbFallback.isChecked())
                    .putBoolean(KEY_CLOUD_PREFETCH_CACHE, cbPrefetch.isChecked())
                    .apply();
            SPEAKER_GAINS.clear();
            dialog.dismiss();
            Toast.makeText(activity, "听书增强设置已保存并立即生效", Toast.LENGTH_SHORT).show();
        });
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }
}