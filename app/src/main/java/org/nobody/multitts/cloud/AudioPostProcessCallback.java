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
    public static final String KEY_AUTO_FALLBACK = "auto_offline_fallback";
    public static final String KEY_CONTEXT_EMOTION = "context_emotion_prosody";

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

    // 1-pole DC blocker + anti-click fade-in
    private float dcPrevX = 0.0f, dcPrevY = 0.0f;
    private int samplesProcessed = 0;

    // 3-band Crystal Broadcast EQ states (mono channel: warm + presence + de-esser)
    private float lsX1, lsX2, lsY1, lsY2;
    private float prX1, prX2, prY1, prY2;
    private float hsX1, hsX2, hsY1, hsY2;
    private float lsB0, lsB1, lsB2, lsA1, lsA2;
    private float prB0, prB1, prB2, prA1, prA2;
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
            } else if (t.endsWith("，") || t.endsWith("；") || t.endsWith("：")
                    || t.endsWith(",") || t.endsWith(";") || t.endsWith(":")) {
                pause = 70;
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

    private void initEqCoeffs(int sr) {
        if (coeffsInit && sr == this.sampleRate) return;
        float fs = Math.max(8000, sr);
        // Band 1: Low-shelf +1.2 dB @ 160 Hz（适度温润不浑浊）
        double aLs = Math.pow(10.0, 1.2 / 40.0);
        double w0Ls = 2.0 * Math.PI * 160.0 / fs;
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

        // Band 2: Presence +2.2 dB @ 2800 Hz (Q = 1.0) 提亮人声通透度与清晰度，消除发闷感
        double fcPr = Math.min(2800.0, fs * 0.35);
        double aPr = Math.pow(10.0, 2.2 / 40.0);
        double w0Pr = 2.0 * Math.PI * fcPr / fs;
        double cosPr = Math.cos(w0Pr);
        double alphaPr = Math.sin(w0Pr) / (2.0 * 1.0);
        double a0Pr = 1.0 + alphaPr / aPr;
        prB0 = (float) ((1.0 + alphaPr * aPr) / a0Pr);
        prB1 = (float) ((-2.0 * cosPr) / a0Pr);
        prB2 = (float) ((1.0 - alphaPr * aPr) / a0Pr);
        prA1 = (float) ((-2.0 * cosPr) / a0Pr);
        prA2 = (float) ((1.0 - alphaPr / aPr) / a0Pr);

        // Band 3: Gentle De-esser -2.0 dB @ 5200 Hz (Q = 1.4) 柔化刺耳齿音同时保留空气感
        double fc = Math.min(5200.0, fs * 0.43);
        double aHs = Math.pow(10.0, -2.0 / 40.0);
        double w0Hs = 2.0 * Math.PI * fc / fs;
        double cosHs = Math.cos(w0Hs);
        double alphaHs = Math.sin(w0Hs) / (2.0 * 1.4);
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
        if (autoLoudness && rms > 450.0f) {
            float desired = TARGET_RMS / rms;
            if (desired < 0.45f) desired = 0.45f;
            if (desired > 2.00f) desired = 2.00f;
            // 快攻慢放 AGC：变响时快速压制防突兀，变轻时缓慢抬升防呼吸抽吸感
            float alpha = (desired < gain) ? 0.35f : 0.08f;
            gain = gain * (1.0f - alpha) + desired * alpha;
            sSharedGain = gain;
        } else if (!autoLoudness) {
            gain = 1.0f;
        }

        final int fadeInSamples = Math.max(1, (sampleRate * 4) / 1000);
        for (int i = 0; i < samples; i++) {
            int idx = offset + (i * 2);
            float raw = (short) ((buffer[idx] & 0xFF) | ((buffer[idx + 1] & 0xFF) << 8));
            // 1-pole DC blocker (~20Hz) 消除段间切换直流咔哒声
            float x = raw - dcPrevX + 0.995f * dcPrevY;
            dcPrevX = raw;
            dcPrevY = x;

            if (warmEq && channelCount == 1) {
                float y1 = lsB0 * x + lsB1 * lsX1 + lsB2 * lsX2 - lsA1 * lsY1 - lsA2 * lsY2;
                lsX2 = lsX1; lsX1 = x; lsY2 = lsY1; lsY1 = y1;
                float y2 = prB0 * y1 + prB1 * prX1 + prB2 * prX2 - prA1 * prY1 - prA2 * prY2;
                prX2 = prX1; prX1 = y1; prY2 = prY1; prY1 = y2;
                float y3 = hsB0 * y2 + hsB1 * hsX1 + hsB2 * hsX2 - hsA1 * hsY1 - hsA2 * hsY2;
                hsX2 = hsX1; hsX1 = y2; hsY2 = hsY1; hsY1 = y3;
                x = y3;
            }
            x *= gain;
            if (samplesProcessed < fadeInSamples) {
                x *= ((float) samplesProcessed / (float) fadeInSamples);
            }
            samplesProcessed++;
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

        // 卡片 0：高频工具一键直达（零层级埋藏）
        LinearLayout cardQuick = CloudThemeHelper.createCard(activity);
        cardQuick.addView(CloudThemeHelper.createSectionTitle(activity, "快捷直达"));
        LinearLayout quickRow = new LinearLayout(activity);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnProsody = CloudThemeHelper.createPillButton(activity, "分角色微调", false);
        btnProsody.setTextSize(12f);
        btnProsody.setSingleLine(true);
        LinearLayout.LayoutParams t1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f);
        t1.rightMargin = CloudThemeHelper.dp(activity, 6);
        quickRow.addView(btnProsody, t1);
        Button btnDiag = CloudThemeHelper.createPillButton(activity, "实时诊断", false);
        btnDiag.setTextSize(12f);
        btnDiag.setSingleLine(true);
        LinearLayout.LayoutParams t2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        t2.rightMargin = CloudThemeHelper.dp(activity, 6);
        quickRow.addView(btnDiag, t2);
        Button btnAiCfg = CloudThemeHelper.createPillButton(activity, "AI 配置", false);
        btnAiCfg.setTextSize(12f);
        btnAiCfg.setSingleLine(true);
        quickRow.addView(btnAiCfg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardQuick.addView(quickRow);
        body.addView(cardQuick);

        // 卡片 1：音质美化与断句
        LinearLayout cardAudio = CloudThemeHelper.createCard(activity);
        cardAudio.addView(CloudThemeHelper.createSectionTitle(activity, "音质美化与节奏（离线 / 在线全局生效）"));
        final CheckBox cbLoud = makeStyledCheck(activity, "音量自动拉齐 + 防抽吸限幅", sp.getBoolean(KEY_AUTO_LOUDNESS, true));
        final CheckBox cbEq = makeStyledCheck(activity, "清澈播音 EQ（提亮人声不发闷 + 柔化齿音）", sp.getBoolean(KEY_WARM_EQ, true));
        final CheckBox cbPause = makeStyledCheck(activity, "句末/逗号自然呼吸停顿", sp.getBoolean(KEY_BREATH_PAUSE, true));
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
        cardRole.addView(cbTracker);
        cardRole.addView(cbEmp);
        cardRole.addView(cbAutoRole);
        cardRole.addView(cbFallback);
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
        btnProsody.setOnClickListener(v -> {
            dialog.dismiss();
            RoleProsodyManager.showManageDialog(activity);
        });
        btnDiag.setOnClickListener(v -> {
            dialog.dismiss();
            TtsDiagnostics.showDialog(activity);
        });
        btnAiCfg.setOnClickListener(v -> {
            dialog.dismiss();
            AiConfigHelper.showConfigDialog(activity, null);
        });
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnSave.setOnClickListener(v -> {
            sp.edit()
                    .putBoolean(KEY_AUTO_LOUDNESS, cbLoud.isChecked())
                    .putBoolean(KEY_WARM_EQ, cbEq.isChecked())
                    .putBoolean(KEY_BREATH_PAUSE, cbPause.isChecked())
                    .putBoolean(KEY_CONTEXT_EMOTION, cbEmotion.isChecked())
                    .putBoolean(KEY_DIALOGUE_TRACKER, cbTracker.isChecked())
                    .putBoolean(KEY_FILTER_EMPHASIS_QUOTES, cbEmp.isChecked())
                    .putBoolean(KEY_AUTO_ROLE_ANALYZE, cbAutoRole.isChecked())
                    .putBoolean(KEY_AUTO_FALLBACK, cbFallback.isChecked())
                    .apply();
            sSharedGain = 1.0f;
            dialog.dismiss();
            Toast.makeText(activity, "听书增强设置已保存并立即生效", Toast.LENGTH_SHORT).show();
        });
        dialog.show();
    }
}
