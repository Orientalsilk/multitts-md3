package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 全局音频后处理回调包装器（同时作用于离线 .so 引擎与在线/云端引擎）：
 * 1. RMS 自动响度平衡 + 防爆音软限幅（解决离线旁白与在线配角音量忽大忽小）
 * 2. 轻量护耳暖声 EQ（180Hz 微暖 + 4.5kHz 齿音柔化）
 * 3. 句末自然呼吸停顿（句号/感叹号/问号/省略号补齐短静音帧）
 */
public final class AudioPostProcessCallback implements SynthesisCallback {

    public static final String PREFS_NAME = "cloud_tts_prefs";
    public static final String KEY_AUTO_LOUDNESS = "audio_auto_loudness";
    public static final String KEY_WARM_EQ = "audio_warm_eq";
    public static final String KEY_BREATH_PAUSE = "audio_breath_pause";
    public static final String KEY_DIALOGUE_TRACKER = "dialogue_context_tracker";
    public static final String KEY_FILTER_EMPHASIS_QUOTES = "filter_emphasis_quotes";
    public static final String KEY_AUTO_ROLE_ANALYZE = "auto_role_analyze_bg";

    private static final float TARGET_RMS = 4200.0f;
    private static volatile float sSharedGain = 1.0f;

    private final SynthesisCallback delegate;
    private final boolean autoLoudness;
    private final boolean warmEq;
    private final int trailingPauseMs;

    private int sampleRate = 24000;
    private int audioFormat = AudioFormat.ENCODING_PCM_16BIT;
    private int channelCount = 1;
    private boolean started = false;
    private boolean finished = false;
    private byte[] scratchBuf;

    // 2-stage biquad states (left/mono channel)
    private float lsX1, lsX2, lsY1, lsY2;
    private float hsX1, hsX2, hsY1, hsY2;
    private float lsB0, lsB1, lsB2, lsA1, lsA2;
    private float hsB0, hsB1, hsB2, hsA1, hsA2;
    private boolean coeffsInit = false;

    private AudioPostProcessCallback(Context ctx, SynthesisRequest req, SynthesisCallback delegate) {
        this.delegate = delegate;
        SharedPreferences sp = ctx != null ? ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) : null;
        this.autoLoudness = sp == null || sp.getBoolean(KEY_AUTO_LOUDNESS, true);
        this.warmEq = sp == null || sp.getBoolean(KEY_WARM_EQ, true);
        boolean breath = sp == null || sp.getBoolean(KEY_BREATH_PAUSE, true);
        int pause = 0;
        if (breath && req != null && req.getCharSequenceText() != null) {
            String t = req.getCharSequenceText().toString().trim();
            if (t.endsWith("……") || t.endsWith("...")) {
                pause = 210;
            } else if (t.endsWith("。") || t.endsWith("！") || t.endsWith("？")
                    || t.endsWith(".") || t.endsWith("!") || t.endsWith("?")) {
                pause = 130;
            }
        }
        this.trailingPauseMs = pause;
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

    private void initEqCoeffs(int sr) {
        if (coeffsInit && sr == this.sampleRate) return;
        float fs = Math.max(8000, sr);
        // Low-shelf +2.0 dB @ 180 Hz
        double aLs = Math.pow(10.0, 2.0 / 40.0);
        double w0Ls = 2.0 * Math.PI * 180.0 / fs;
        double cosLs = Math.cos(w0Ls);
        double sinLs = Math.sin(w0Ls);
        double alphaLs = sinLs / Math.sqrt(2.0);
        double twoSqrtALs = 2.0 * Math.sqrt(aLs) * alphaLs;
        double a0Ls = (aLs + 1.0) + (aLs - 1.0) * cosLs + twoSqrtALs;
        lsB0 = (float) ((aLs * ((aLs + 1.0) - (aLs - 1.0) * cosLs + twoSqrtALs)) / a0Ls);
        lsB1 = (float) ((2.0 * aLs * ((aLs - 1.0) - (aLs + 1.0) * cosLs)) / a0Ls);
        lsB2 = (float) ((aLs * ((aLs + 1.0) - (aLs - 1.0) * cosLs - twoSqrtALs)) / a0Ls);
        lsA1 = (float) ((-2.0 * ((aLs - 1.0) + (aLs + 1.0) * cosLs)) / a0Ls);
        lsA2 = (float) (((aLs + 1.0) + (aLs - 1.0) * cosLs - twoSqrtALs) / a0Ls);

        // Peaking de-esser -3.5 dB @ 4500 Hz (Q = 1.2)
        double fc = Math.min(4500.0, fs * 0.42);
        double aHs = Math.pow(10.0, -3.5 / 40.0);
        double w0Hs = 2.0 * Math.PI * fc / fs;
        double cosHs = Math.cos(w0Hs);
        double alphaHs = Math.sin(w0Hs) / (2.0 * 1.2);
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
    public int start(int sampleRateInHz, int audioFormat, int channelCount) {
        this.sampleRate = sampleRateInHz > 0 ? sampleRateInHz : 24000;
        this.audioFormat = audioFormat;
        this.channelCount = channelCount > 0 ? channelCount : 1;
        this.started = true;
        initEqCoeffs(this.sampleRate);
        return delegate.start(sampleRateInHz, audioFormat, channelCount);
    }

    @Override
    public int audioAvailable(byte[] buffer, int offset, int length) {
        if (buffer == null || length <= 1 || audioFormat != AudioFormat.ENCODING_PCM_16BIT
                || (!autoLoudness && !warmEq)) {
            return delegate.audioAvailable(buffer, offset, length);
        }
        int evenLen = length & ~1;
        if (evenLen <= 0) {
            return delegate.audioAvailable(buffer, offset, length);
        }
        if (scratchBuf == null || scratchBuf.length < evenLen) {
            scratchBuf = new byte[evenLen];
        }
        int samples = evenLen / 2;
        double sumSq = 0.0;
        for (int i = 0; i < samples; i++) {
            int idx = offset + (i * 2);
            short s = (short) ((buffer[idx] & 0xFF) | ((buffer[idx + 1] & 0xFF) << 8));
            sumSq += (double) s * (double) s;
        }
        float rms = (float) Math.sqrt(sumSq / Math.max(1, samples));
        float gain = sSharedGain;
        if (autoLoudness && rms > 220.0f) {
            float desired = TARGET_RMS / rms;
            if (desired < 0.42f) desired = 0.42f;
            if (desired > 2.40f) desired = 2.40f;
            gain = gain * 0.72f + desired * 0.28f;
            sSharedGain = gain;
        } else if (!autoLoudness) {
            gain = 1.0f;
        }

        for (int i = 0; i < samples; i++) {
            int idx = offset + (i * 2);
            float x = (short) ((buffer[idx] & 0xFF) | ((buffer[idx + 1] & 0xFF) << 8));
            if (warmEq) {
                float y1 = lsB0 * x + lsB1 * lsX1 + lsB2 * lsX2 - lsA1 * lsY1 - lsA2 * lsY2;
                lsX2 = lsX1; lsX1 = x; lsY2 = lsY1; lsY1 = y1;
                float y2 = hsB0 * y1 + hsB1 * hsX1 + hsB2 * hsX2 - hsA1 * hsY1 - hsA2 * hsY2;
                hsX2 = hsX1; hsX1 = y1; hsY2 = hsY1; hsY1 = y2;
                x = y2;
            }
            x *= gain;
            // Soft-knee limiter above 26000 to eliminate clipping
            if (x > 26000.0f) {
                x = 26000.0f + 6767.0f * (float) Math.tanh((x - 26000.0f) / 6767.0f);
            } else if (x < -26000.0f) {
                x = -26000.0f - 6767.0f * (float) Math.tanh((-x - 26000.0f) / 6767.0f);
            }
            int out = Math.round(x);
            if (out > 32767) out = 32767;
            if (out < -32768) out = -32768;
            scratchBuf[i * 2] = (byte) (out & 0xFF);
            scratchBuf[i * 2 + 1] = (byte) ((out >> 8) & 0xFF);
        }
        return delegate.audioAvailable(scratchBuf, 0, evenLen);
    }

    @Override
    public int done() {
        if (!finished) {
            finished = true;
            if (started && trailingPauseMs > 0 && audioFormat == AudioFormat.ENCODING_PCM_16BIT) {
                try {
                    int totalBytes = ((sampleRate * trailingPauseMs) / 1000) * channelCount * 2;
                    int maxChunk = Math.max(1024, Math.min(8192, delegate.getMaxBufferSize()));
                    byte[] silence = new byte[Math.min(maxChunk, totalBytes)];
                    int rem = totalBytes;
                    while (rem > 0) {
                        int n = Math.min(rem, silence.length);
                        delegate.audioAvailable(silence, 0, n);
                        rem -= n;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return delegate.done();
    }

    @Override
    public void error() {
        delegate.error();
    }

    @Override
    public void error(int errorCode) {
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

    public static void showSettingsDialog(final Activity activity) {
        if (activity == null) return;
        final SharedPreferences sp = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        int pad = Math.round(18 * activity.getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad / 2, pad, pad / 2);

        TextView hint = new TextView(activity);
        hint.setText("以下音频增强同时对「离线旁白/主角」与「在线配角」生效，跨句对话记忆对所有阅读器通用：");
        hint.setTextSize(13f);
        hint.setPadding(0, 0, 0, pad / 2);
        root.addView(hint);

        final CheckBox cbLoud = new CheckBox(activity);
        cbLoud.setText("离线 + 在线音量自动拉齐（防爆音）");
        cbLoud.setChecked(sp.getBoolean(KEY_AUTO_LOUDNESS, true));
        root.addView(cbLoud);

        final CheckBox cbEq = new CheckBox(activity);
        cbEq.setText("护耳暖声 EQ（柔化高频齿音）");
        cbEq.setChecked(sp.getBoolean(KEY_WARM_EQ, true));
        root.addView(cbEq);

        final CheckBox cbPause = new CheckBox(activity);
        cbPause.setText("句末自然呼吸停顿（句号/省略号）");
        cbPause.setChecked(sp.getBoolean(KEY_BREATH_PAUSE, true));
        root.addView(cbPause);

        final CheckBox cbTracker = new CheckBox(activity);
        cbTracker.setText("跨句对话上下文状态机（双人连续对话接续）");
        cbTracker.setChecked(sp.getBoolean(KEY_DIALOGUE_TRACKER, true));
        root.addView(cbTracker);

        final CheckBox cbEmp = new CheckBox(activity);
        cbEmp.setText("表强调的双引号按旁白朗读（如“九转金身诀”不切配角）");
        cbEmp.setChecked(sp.getBoolean(KEY_FILTER_EMPHASIS_QUOTES, true));
        root.addView(cbEmp);

        final CheckBox cbAutoRole = new CheckBox(activity);
        cbAutoRole.setText("后台边读边静默自动分析新人物并分配音色（不卡顿朗读）");
        cbAutoRole.setChecked(sp.getBoolean(KEY_AUTO_ROLE_ANALYZE, false));
        root.addView(cbAutoRole);

        new AlertDialog.Builder(activity)
                .setTitle("听书音质与对话增强")
                .setView(root)
                .setPositiveButton("保存", (d, w) -> {
                    sp.edit()
                            .putBoolean(KEY_AUTO_LOUDNESS, cbLoud.isChecked())
                            .putBoolean(KEY_WARM_EQ, cbEq.isChecked())
                            .putBoolean(KEY_BREATH_PAUSE, cbPause.isChecked())
                            .putBoolean(KEY_DIALOGUE_TRACKER, cbTracker.isChecked())
                            .putBoolean(KEY_FILTER_EMPHASIS_QUOTES, cbEmp.isChecked())
                            .putBoolean(KEY_AUTO_ROLE_ANALYZE, cbAutoRole.isChecked())
                            .apply();
                    sSharedGain = 1.0f;
                    Toast.makeText(activity, "听书增强设置已保存并立即生效", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }
}