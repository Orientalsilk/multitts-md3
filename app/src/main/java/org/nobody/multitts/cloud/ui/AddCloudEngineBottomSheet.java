package org.nobody.multitts.cloud.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.nobody.multitts.cloud.CloudAiTtsEngine;
import org.nobody.multitts.cloud.CloudTtsConfig;
import org.nobody.multitts.cloud.CloudTtsProviderType;
import org.nobody.multitts.cloud.EngineSecretStore;
import org.nobody.multitts.cloud.HostBridge;
import org.nobody.multitts.cloud.SynthesisLimiter;
import org.nobody.multitts.tts.engine.Engine;
import org.nobody.multitts.tts.speaker.Speaker;

public class AddCloudEngineBottomSheet {

    public static final int REQ_PICK_MIMO_AUDIO = 9527;
    private static final int MAX_STORED_DATA_URL_LENGTH = 1_500_000;
    private static final String[] MIMO_MODELS = new String[] {
            "mimo-v2.5-tts",
            "mimo-v2.5-tts-voicedesign",
            "mimo-v2.5-tts-voiceclone"
    };

    private static WeakReference<CloudTtsConfig> activeConfigRef = new WeakReference<>(null);
    private static WeakReference<Button> activePickAudioBtnRef = new WeakReference<>(null);
    private static WeakReference<Button> activeClearAudioBtnRef = new WeakReference<>(null);
    private static WeakReference<TextView> activeStatusTvRef = new WeakReference<>(null);
    private static WeakReference<EditText> activeAliVoiceEditRef = new WeakReference<>(null);
    private static WeakReference<EditText> activeAliNameEditRef = new WeakReference<>(null);
    private static WeakReference<CloudTtsConfig> activeAliCfgRef = new WeakReference<>(null);
    public static final int REQ_PICK_ALI_CLONE_AUDIO = 9528;

    public interface OnSavedListener {
        void onSaved(Engine engine);
    }

    private AddCloudEngineBottomSheet() {
    }

    public static void handleActivityResult(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_PICK_ALI_CLONE_AUDIO && resultCode == Activity.RESULT_OK && data != null) {
            Uri aliUri = data.getData();
            CloudTtsConfig aliCfg = activeAliCfgRef.get();
            EditText aliVoiceEdit = activeAliVoiceEditRef.get();
            EditText aliNameEdit = activeAliNameEditRef.get();
            if (aliUri != null && aliCfg != null && aliVoiceEdit != null) {
                try {
                    String fName = queryDisplayName(activity, aliUri);
                    String mime = resolveAudioMime(activity, aliUri, fName);
                    byte[] bytes;
                    try (InputStream is = activity.getContentResolver().openInputStream(aliUri);
                         ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                        if (is == null) throw new IllegalStateException("无法读取音频流");
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) != -1) {
                            bos.write(buf, 0, n);
                            if (bos.size() > 1_200_000) {
                                throw new IllegalStateException("音频过大，请选择 3~15 秒清晰人声");
                            }
                        }
                        bytes = bos.toByteArray();
                    }
                    String dataUrl = "data:" + mime + ";base64," + Base64.encodeToString(bytes, Base64.NO_WRAP);
                    String baseName = fName.contains(".") ? fName.substring(0, fName.lastIndexOf('.')) : fName;
                    Toast.makeText(activity, "正在上传音频到阿里云百炼复刻音色...", Toast.LENGTH_SHORT).show();
                    SynthesisLimiter.runBackground(() -> {
                        try {
                            String enrolledId = CloudAiTtsEngine.enrollAlibabaVoice(aliCfg, dataUrl, baseName);
                            CloudThemeHelper.safeRunOnUi(activity, () -> {
                                aliVoiceEdit.setText(enrolledId);
                                if (aliNameEdit != null && TextUtils.isEmpty(aliNameEdit.getText().toString().trim())) {
                                    aliNameEdit.setText(baseName);
                                }
                                Toast.makeText(activity, "阿里云复刻成功！Voice ID 已自动填入", Toast.LENGTH_LONG).show();
                            });
                        } catch (Throwable t) {
                            CloudThemeHelper.safeRunOnUi(activity, () -> { if (!activity.isFinishing() && !activity.isDestroyed()) Toast.makeText(activity, "阿里云复刻失败：" + t.getMessage(), Toast.LENGTH_LONG).show(); });
                        }
                    });
                } catch (Throwable t) {
                    Toast.makeText(activity, "读取音频失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
            return;
        }
        if (requestCode != REQ_PICK_MIMO_AUDIO || resultCode != Activity.RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        CloudTtsConfig cfg = activeConfigRef.get();
        if (uri == null || cfg == null) {
            return;
        }
        try {
            String fileName = queryDisplayName(activity, uri);
            String mime = resolveAudioMime(activity, uri, fileName);
            String prefix = "data:" + mime + ";base64,";
            int maxRawBytes = ((MAX_STORED_DATA_URL_LENGTH - prefix.length()) / 4) * 3;

            byte[] bytes;
            try (InputStream is = activity.getContentResolver().openInputStream(uri);
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                if (is == null) {
                    throw new IllegalStateException("无法读取所选音频文件");
                }
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                    if (bos.size() > maxRawBytes) {
                        throw new IllegalStateException("参考音频过大（本机最多保存约 1.5 MB），请选择 10～30 秒的短片段");
                    }
                }
                bytes = bos.toByteArray();
            }
            if (bytes.length == 0) {
                throw new IllegalStateException("所选音频文件为空");
            }
            String dataUrl = prefix + Base64.encodeToString(bytes, Base64.NO_WRAP);
            if (dataUrl.length() > MAX_STORED_DATA_URL_LENGTH) {
                throw new IllegalStateException("参考音频过大（本机最多保存约 1.5 MB），请选择更短的音频");
            }
            java.io.File dir = new java.io.File(activity.getFilesDir(), "cloud_clone_audio");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            String storedName = "clone_" + UUID.randomUUID().toString().substring(0, 8) + ".txt";
            java.io.File outFile = new java.io.File(dir, storedName);
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(outFile)) {
                fos.write(dataUrl.getBytes("UTF-8"));
            }
            cfg.referenceAudioBase64 = "cloud_file:" + storedName;
            cfg.referenceAudioName = fileName;

            Button pickBtn = activePickAudioBtnRef.get();
            if (pickBtn != null) {
                int kb = Math.max(1, bytes.length / 1024);
                pickBtn.setText("重新选择参考音频（" + fileName + " · " + kb + " KB）");
            }
            Button clearBtn = activeClearAudioBtnRef.get();
            if (clearBtn != null) {
                clearBtn.setVisibility(View.VISIBLE);
            }
            TextView statusTv = activeStatusTvRef.get();
            if (statusTv != null) {
                statusTv.setVisibility(View.VISIBLE);
                statusTv.setTextColor(CloudThemeHelper.primary(activity));
                statusTv.setText("参考音频已载入，可点击「连接测试」或「保存引擎」。");
            }
        } catch (Throwable t) {
            Toast.makeText(activity, "参考音频导入失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static String resolveAudioMime(Activity activity, Uri uri, String displayName) {
        String type = activity.getContentResolver().getType(uri);
        if (type != null) {
            String lower = type.toLowerCase();
            if ("audio/mpeg".equals(lower) || "audio/mp3".equals(lower)) {
                return "audio/mpeg";
            }
            if ("audio/wav".equals(lower) || "audio/x-wav".equals(lower) || "audio/wave".equals(lower)) {
                return "audio/wav";
            }
        }
        String lowerName = displayName != null ? displayName.toLowerCase() : "";
        if (lowerName.endsWith(".mp3")) {
            return "audio/mpeg";
        }
        if (lowerName.endsWith(".wav")) {
            return "audio/wav";
        }
        throw new IllegalStateException("只支持 MP3 或 WAV 参考音频");
    }

    private static String queryDisplayName(Activity activity, Uri uri) {
        try (Cursor c = activity.getContentResolver().query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (!TextUtils.isEmpty(name)) {
                    return name;
                }
            }
        } catch (Throwable ignored) {
        }
        String last = uri.getLastPathSegment();
        return !TextUtils.isEmpty(last) ? last : "reference.wav";
    }

    private static String providerGuideFor(CloudTtsProviderType pt) {
        if (pt == null) return "";
        switch (pt) {
            case OPENAI:
                return "官方及中转站接口 /v1/audio/speech；gpt-4o-mini-tts 支持「音色指令」，Base URL 留空即用官方地址。";
            case OPENAI_COMPAT:
                return "对接 VoxCPM、CloneTTS、Kokoro、GPT-SoVITS 等 OpenAI 兼容服务端（/v1/audio/speech）；不掺入 OpenAI 预设音色，API Key 无鉴权可留空。";
            case GEMINI:
                return "填 Google AI Studio API Key；内置 30 个官方预设音色，支持「导演指令」控制语气。";
            case MIMO:
                return "填小米 MiMo API Key；可在下方切换标准合成、音色设计或声音克隆（支持单音色独立音频）。";
            case FISHAUDIO:
                return "填 Fish Audio Bearer Token；默认 s2.1-pro-free（当前实测稳定可用，s3-pro-free 可在下方切换），音色填 32 位 reference_id。";
            case AZURE:
                return "填 Azure 语音订阅密钥与区域 Region（如 eastasia），Base URL 留空自动拼接。";
            case ALIBABA:
                return "填阿里云百炼 DashScope API Key；qwen-audio-3.x 系列支持预设音色与上传 WAV/MP3 一键复刻，qwen3-tts-flash 仅支持预设音色。";
            case POLLY:
                return "填 AWS Access Key、Secret Key 与 Region（如 us-east-1），支持 neural / generative。";
            case VOLCENGINE:
                return "填火山引擎 Access Token 与 App ID；默认集群 volcano_tts，支持情感 style 字段。";
            case ZHIPU:
                return "填智谱开放平台 API Key；官方端点 open.bigmodel.cn/api/paas/v4，支持 glm-tts 及彤彤/小陈/锤锤等超拟人音色（兼可用于 AI 人物/多音字分析）。";
            default:
                return "";
        }
    }

    private static String modelMenuLabel(CloudTtsProviderType pt, String model) {
        if (pt == null || model == null) return model;
        switch (model) {
            case "glm-tts": return "glm-tts · 超拟人情感语音合成（官方默认，支持复刻音色ID）";
            case "qwen-audio-3.1-tts-flash": return "qwen-audio-3.1-tts-flash · 极速版（支持音色复刻）";
            case "qwen-audio-3.1-tts-plus": return "qwen-audio-3.1-tts-plus · 旗舰版（支持音色复刻）";
            case "qwen-audio-3.0-tts-flash": return "qwen-audio-3.0-tts-flash · 3.0 极速版";
            case "qwen-audio-3.0-tts-plus": return "qwen-audio-3.0-tts-plus · 3.0 旗舰版";
            case "qwen3-tts-flash": return "qwen3-tts-flash · 预设音色极速版";
            case "qwen3-tts-instruct-flash": return "qwen3-tts-instruct-flash · 指令情感控制版";
            case "s3-pro-free": return "s3-pro-free · 免费 S3 旗舰（推荐）";
            case "s3-pro": return "s3-pro · 商用 S3 旗舰";
            case "drama-3": return "drama-3 · 戏剧有声书专用";
            case "gemini-3.8-flash-tts": return "gemini-3.8-flash-tts · 最新极速情感合成";
            case "gemini-3.8-flash-lite-tts": return "gemini-3.8-flash-lite-tts · 轻量省额度";
            case "gemini-2.5-flash-preview-tts": return "gemini-2.5-flash-preview-tts · 稳定 Flash 版";
            case "gemini-2.5-pro-preview-tts": return "gemini-2.5-pro-preview-tts · 高表现力 Pro 版";
            case "gpt-4o-mini-tts": return "gpt-4o-mini-tts · 支持导演指令控制";
            case "tts-1": return "tts-1 · 标准低延迟";
            case "tts-1-hd": return "tts-1-hd · 高清音质";
            case "mimo-v2.5-tts": return "mimo-v2.5-tts · 标准超拟人合成";
            case "mimo-v2.5-tts-voicedesign": return "mimo-v2.5-tts-voicedesign · 文字捏音色";
            case "mimo-v2.5-tts-voiceclone": return "mimo-v2.5-tts-voiceclone · 参考音频克隆";
            default: return model;
        }
    }

    private static String voiceMenuLabel(CloudTtsProviderType pt, String voice) {
        if (pt == CloudTtsProviderType.ZHIPU && voice != null) {
            switch (voice) {
                case "tongtong": return "tongtong · 彤彤（默认超拟人女声）";
                case "xiaochen": return "xiaochen · 小陈（自然男声）";
                case "chuichui": return "chuichui · 锤锤（活力少年）";
                case "jam": return "jam · 动动动物圈 jam";
                case "kazi": return "kazi · 动动动物圈 kazi";
                case "douji": return "douji · 动动动物圈 douji";
                case "luodo": return "luodo · 动动动物圈 luodo";
                case "female": return "female · 通用女声";
                case "male": return "male · 通用男声";
                default: return voice;
            }
        }
        if (pt != CloudTtsProviderType.GEMINI || voice == null) return voice;
        switch (voice) {
            case "Zephyr": return "Zephyr · 明亮";
            case "Puck": return "Puck · 轻快";
            case "Charon": return "Charon · 稳重播报";
            case "Kore": return "Kore · 坚定";
            case "Fenrir": return "Fenrir · 活力";
            case "Leda": return "Leda · 年轻";
            case "Orus": return "Orus · 沉稳";
            case "Aoede": return "Aoede · 自然舒展";
            case "Callirrhoe": return "Callirrhoe · 随和";
            case "Autonoe": return "Autonoe · 明朗";
            case "Enceladus": return "Enceladus · 气声";
            case "Iapetus": return "Iapetus · 清晰";
            case "Umbriel": return "Umbriel · 轻松";
            case "Algieba": return "Algieba · 顺滑";
            case "Despina": return "Despina · 柔和顺滑";
            case "Erinome": return "Erinome · 清澈";
            case "Algenib": return "Algenib · 沙哑质感";
            case "Rasalgethi": return "Rasalgethi · 资讯解说";
            case "Laomedeia": return "Laomedeia · 昂扬";
            case "Achernar": return "Achernar · 轻柔";
            case "Alnilam": return "Alnilam · 笃定";
            case "Schedar": return "Schedar · 均衡";
            case "Gacrux": return "Gacrux · 成熟";
            case "Pulcherrima": return "Pulcherrima · 前倾饱满";
            case "Achird": return "Achird · 亲切";
            case "Zubenelgenubi": return "Zubenelgenubi · 休闲";
            case "Vindemiatrix": return "Vindemiatrix · 温和";
            case "Sadachbia": return "Sadachbia · 活泼";
            case "Sadaltager": return "Sadaltager · 博学";
            case "Sulafat": return "Sulafat · 温暖";
            default: return voice;
        }
    }

    private static String[] presetModelsFor(CloudTtsProviderType pt) {
        if (pt == null) {
            return new String[0];
        }
        switch (pt) {
            case OPENAI:
                return new String[] { "gpt-4o-mini-tts", "gpt-4o-mini-tts-2025-12-15", "tts-1", "tts-1-hd" };
            case GEMINI:
                return new String[] {
                        "gemini-3.8-flash-tts",
                        "gemini-3.8-flash-lite-tts",
                        "gemini-3.1-flash-tts-preview",
                        "gemini-2.5-flash-preview-tts",
                        "gemini-2.5-pro-preview-tts"
                };
            case MIMO:
                return MIMO_MODELS;
            case FISHAUDIO:
                return new String[] { "s2.1-pro-free", "s3-pro-free", "s3-pro", "drama-3", "s2.1-pro", "s2-pro" };
            case AZURE:
                return new String[] { "neural", "hd", "multilingual" };
            case ALIBABA:
                return new String[] { "qwen-audio-3.1-tts-flash", "qwen-audio-3.1-tts-plus", "qwen-audio-3.0-tts-flash", "qwen-audio-3.0-tts-plus", "qwen3-tts-flash", "qwen3-tts-instruct-flash" };
            case POLLY:
                return new String[] { "neural", "generative", "long-form", "standard" };
            case VOLCENGINE:
                return new String[] { "volcano_tts", "volcano_mega" };
            case ZHIPU:
                return new String[] { "glm-tts" };
            default:
                return new String[0];
        }
    }

    private static String[] presetVoicesFor(CloudTtsProviderType type, String model) {
        if (type == CloudTtsProviderType.ALIBABA && model != null && model.trim().startsWith("qwen-audio-")) {
            return new String[] {
                    "longanhuan_v3.1", "yeqinghe_v3.1", "yunhuanhuan_v3.1",
                    "xuxiaoqiao_v3.1", "xiaoxingzhi_v3.1", "guyunshu_v3.1", "huozhuoshi_v3.1"
            };
        }
        return presetVoicesFor(type);
    }

    private static String[] presetVoicesFor(CloudTtsProviderType type) {
        switch (type) {
            case OPENAI:
                return new String[] { "alloy", "ash", "ballad", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer", "verse", "marin", "cedar" };
            case GEMINI:
                return new String[] {
                        "Zephyr", "Puck", "Charon", "Kore", "Fenrir",
                        "Leda", "Orus", "Aoede", "Callirrhoe", "Autonoe",
                        "Enceladus", "Iapetus", "Umbriel", "Algieba", "Despina",
                        "Erinome", "Algenib", "Rasalgethi", "Laomedeia", "Achernar",
                        "Alnilam", "Schedar", "Gacrux", "Pulcherrima", "Achird",
                        "Zubenelgenubi", "Vindemiatrix", "Sadachbia", "Sadaltager", "Sulafat"
                };
            case MIMO:
                return new String[] { "mimo_default", "冰糖", "茉莉", "苏打", "白桦", "Mia", "Chloe", "Milo", "Dean" };
            case ALIBABA:
                return new String[] { "Cherry", "Ethan", "Chelsie", "Serena", "Dylan", "Jada", "Sunny" };
            case VOLCENGINE:
                return new String[] { "BV001_streaming", "BV002_streaming", "BV700_streaming", "BV701_streaming" };
            case AZURE:
                return new String[] { "zh-CN-XiaoxiaoNeural", "zh-CN-YunxiNeural", "zh-CN-YunjianNeural", "zh-CN-XiaoyiNeural" };
            case POLLY:
                return new String[] { "Zhiyu", "Joanna", "Matthew", "Ivy" };
            case ZHIPU:
                return new String[] { "tongtong", "xiaochen", "chuichui", "jam", "kazi", "douji", "luodo", "female", "male" };
            default:
                return new String[0];
        }
    }

    public static void show(Activity activity, CloudTtsProviderType initialType, OnSavedListener listener) {
        Engine preset = null;
        if (initialType != null) {
            preset = new Engine();
            preset.type = initialType.engineType;
            preset.name = initialType.displayName;
        }
        show(activity, preset, listener);
    }

    public static void show(Activity activity, Engine existing, OnSavedListener listener) {
        CloudTtsConfig config = CloudTtsConfig.fromEngine(existing);

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        boolean night = isNight(activity);
        root.setBackgroundColor(Color.parseColor(night ? "#121212" : "#FAFAFA"));
        root.setPadding(dp(activity, 20), dp(activity, 14), dp(activity, 20), dp(activity, 24));

        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(Color.parseColor("#C2C7BA"));
        handleBg.setCornerRadius(dp(activity, 2));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(activity, 36), dp(activity, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(activity, 14);
        root.addView(handle, handleLp);

        TextView title = new TextView(activity);
        title.setText("云端 AI 朗读引擎");
        title.setTextSize(17);
        title.setTextColor(Color.parseColor(isNight(activity) ? "#E8E8E8" : "#212121"));
        title.setPadding(0, 0, 0, dp(activity, 14));
        root.addView(title);

        TextView typeLabel = new TextView(activity);
        typeLabel.setText("云引擎类型");
        typeLabel.setTextSize(12);
        typeLabel.setTextColor(Color.parseColor("#5C6057"));
        root.addView(typeLabel);

        Button typeBtn = makePillButton(activity, config.providerType.displayName,
                night ? "#1E1E1E" : "#FFFFFF", night ? "#E8E8E8" : "#212121");
        root.addView(typeBtn, lpMarginTop(activity, 6));

        TextView guideTv = new TextView(activity);
        guideTv.setTextSize(12);
        guideTv.setTextColor(CloudThemeHelper.onPrimaryContainer(activity));
        guideTv.setBackground(roundedBoxColor(activity, CloudThemeHelper.primaryContainer(activity)));
        guideTv.setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8));
        root.addView(guideTv, lpMarginTop(activity, 10));

        EditText nameEdit = addInput(activity, root, "引擎名称",
                TextUtils.isEmpty(config.name) ? config.providerType.displayName : config.name, false);
        EditText urlEdit = addInput(activity, root, "自定义 Base URL（留空使用官方默认）", config.baseUrl, false);
        urlEdit.setHint(config.providerType.defaultBaseUrl);
        final List<EditText> keyEdits = new ArrayList<>();
        final boolean[] keyVisible = new boolean[] { false };
        LinearLayout keySection = new LinearLayout(activity);
        keySection.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams keySecLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        keySecLp.topMargin = dp(activity, 10);

        TextView keyHeaderTv = new TextView(activity);
        keyHeaderTv.setText("API Key / Access Key（支持多 Key 额度耗尽自动轮换）");
        keyHeaderTv.setTextSize(12);
        keyHeaderTv.setTextColor(Color.parseColor(night ? "#B0B0B0" : "#666666"));
        keyHeaderTv.setPadding(dp(activity, 4), 0, dp(activity, 4), dp(activity, 4));
        keySection.addView(keyHeaderTv);

        final LinearLayout keyRowsContainer = new LinearLayout(activity);
        keyRowsContainer.setOrientation(LinearLayout.VERTICAL);
        keySection.addView(keyRowsContainer);

        final Runnable[] refreshLabelsRef = new Runnable[1];
        refreshLabelsRef[0] = () -> {
            for (int i = 0; i < keyRowsContainer.getChildCount(); i++) {
                View rowView = keyRowsContainer.getChildAt(i);
                if (rowView instanceof LinearLayout) {
                    LinearLayout row = (LinearLayout) rowView;
                    if (row.getChildCount() >= 2) {
                        View et = row.getChildAt(0);
                        if (et instanceof EditText) {
                            ((EditText) et).setHint(i == 0 ? "API Key 1（主密钥）" : ("API Key " + (i + 1) + "（备用）"));
                        }
                        View delBtn = row.getChildAt(1);
                        delBtn.setVisibility(keyEdits.size() > 1 ? View.VISIBLE : View.GONE);
                    }
                }
            }
        };

        final java.util.function.Consumer<String> addKeyRow = (initialVal) -> {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(activity, 6);

            EditText et = new EditText(activity);
            et.setText(initialVal != null ? initialVal : "");
            et.setTextSize(14);
            et.setSingleLine(true);
            et.setHorizontallyScrolling(true);
            et.setTextColor(Color.parseColor(night ? "#ECECEC" : "#1F1F1F"));
            et.setHintTextColor(Color.parseColor(night ? "#777777" : "#999999"));
            et.setInputType(keyVisible[0]
                    ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
            et.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor(night ? "#252525" : "#F0F2F5"));
            bg.setCornerRadius(dp(activity, 12));
            et.setBackground(bg);

            TextView delBtn = new TextView(activity);
            delBtn.setText("×");
            delBtn.setTextSize(18);
            delBtn.setGravity(Gravity.CENTER);
            delBtn.setTextColor(Color.parseColor(night ? "#F5B8B3" : "#B3261E"));
            delBtn.setPadding(dp(activity, 10), dp(activity, 4), dp(activity, 6), dp(activity, 4));
            delBtn.setOnClickListener(v -> {
                if (keyEdits.size() <= 1) return;
                keyEdits.remove(et);
                keyRowsContainer.removeView(row);
                refreshLabelsRef[0].run();
            });

            keyEdits.add(et);
            row.addView(et, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(delBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            keyRowsContainer.addView(row, rLp);
            refreshLabelsRef[0].run();
        };

        List<String> initialKeys = config.getApiKeyList();
        if (initialKeys.isEmpty()) {
            addKeyRow.accept("");
        } else {
            for (String k : initialKeys) addKeyRow.accept(k);
        }

        LinearLayout keyActionRow = new LinearLayout(activity);
        keyActionRow.setOrientation(LinearLayout.HORIZONTAL);
        keyActionRow.setGravity(Gravity.CENTER_VERTICAL);
        keyActionRow.setPadding(dp(activity, 4), dp(activity, 2), dp(activity, 4), 0);

        TextView toggleKeyBtn = new TextView(activity);
        toggleKeyBtn.setText("显示密钥");
        toggleKeyBtn.setTextSize(12);
        toggleKeyBtn.setTextColor(CloudThemeHelper.primary(activity));
        toggleKeyBtn.setOnClickListener(v -> {
            keyVisible[0] = !keyVisible[0];
            int it = keyVisible[0]
                    ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            for (EditText et : keyEdits) {
                int sel = et.getSelectionEnd();
                et.setInputType(it);
                if (sel >= 0 && sel <= et.getText().length()) et.setSelection(sel);
            }
            toggleKeyBtn.setText(keyVisible[0] ? "隐藏密钥" : "显示密钥");
        });

        TextView addKeyBtn = new TextView(activity);
        addKeyBtn.setText("+ 添加备用 Key");
        addKeyBtn.setTextSize(12);
        addKeyBtn.setTextColor(CloudThemeHelper.primary(activity));
        addKeyBtn.setOnClickListener(v -> {
            addKeyRow.accept("");
            EditText last = keyEdits.get(keyEdits.size() - 1);
            last.requestFocus();
        });

        keyActionRow.addView(toggleKeyBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        keyActionRow.addView(addKeyBtn);
        keySection.addView(keyActionRow);
        root.addView(keySection, keySecLp);

        EditText secretKeyEdit = addInput(activity, root, "Secret Access Key（Amazon Polly 必填）", config.secretKey, true);
        View secretKeyWrap = (View) secretKeyEdit.getParent();

        EditText appIdEdit = addInput(activity, root, "App ID（火山引擎必填）", config.appId, false);
        View appIdWrap = (View) appIdEdit.getParent();

        EditText regionEdit = addInput(activity, root, "区域 Region（如 eastasia / us-east-1）", config.region, false);
        View regionWrap = (View) regionEdit.getParent();

        Button modelSelectBtn = makePillButton(activity, "合成引擎 / 模型：" + config.model,
                night ? "#1E1E1E" : "#FFFFFF", night ? "#E8E8E8" : "#212121");
        root.addView(modelSelectBtn, lpMarginTop(activity, 12));

        EditText modelEdit = addInput(activity, root, "自定义模型 ID", config.model, false);
        View modelContainer = (View) modelEdit.getParent();
        final boolean[] customModelMode = new boolean[] { false };

        EditText voiceEdit = addInput(activity, root, "音色 / Voice ID（可选，Fish Audio 填 reference_id）", config.voice, false);
        View voiceWrap = (View) voiceEdit.getParent();

        Button quickVoiceBtn = makePillButton(activity, "快捷选择预设音色", "#EEF2F6", "#1565C0");
        root.addView(quickVoiceBtn, lpMarginTop(activity, 8));

        Button aliEnrollBtn = CloudThemeHelper.createPillButton(activity, "上传 WAV / MP3 一键复刻阿里云音色", false);
        root.addView(aliEnrollBtn, lpMarginTop(activity, 8));

        EditText instructionsEdit = addInput(activity, root, "音色描述 / 情感指令（可选，MiMo 音色设计必填）", config.instructions, false);
        View instructionsWrap = (View) instructionsEdit.getParent();

        EditText styleEdit = addInput(activity, root, "情感 / 风格 Style（可选，MiMo/Azure/火山支持）", config.style, false);
        View styleWrap = (View) styleEdit.getParent();
        Button quickStyleBtn = makePillButton(activity, "快捷选择情感风格",
                CloudThemeHelper.primaryContainer(activity), CloudThemeHelper.onPrimaryContainer(activity));
        ((LinearLayout) styleWrap).addView(quickStyleBtn, lpMarginTop(activity, 8));

        LinearLayout perfRow = new LinearLayout(activity);
        perfRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText concEdit = addInput(activity, perfRow, "并发数 (1~8)", String.valueOf(Math.max(1, Math.min(8, config.maxConcurrency))), false);
        concEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        View concWrap = (View) concEdit.getParent();
        EditText timeoutEdit = addInput(activity, perfRow, "超时 (秒, 10~180)", String.valueOf(Math.max(10, Math.min(180, config.timeoutSeconds))), false);
        timeoutEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        View timeoutWrap = (View) timeoutEdit.getParent();
        perfRow.removeView(concWrap);
        perfRow.removeView(timeoutWrap);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = dp(activity, 8);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        perfRow.addView(concWrap, cLp);
        perfRow.addView(timeoutWrap, tLp);
        root.addView(perfRow, lpMarginTop(activity, 4));

        Button pickAudioBtn = makePillButton(activity,
                !TextUtils.isEmpty(config.referenceAudioBase64)
                        ? ("重新选择参考音频（" + (TextUtils.isEmpty(config.referenceAudioName) ? "已载入" : config.referenceAudioName) + "）")
                        : "选择 MP3 / WAV 参考音频",
                "#FFFFFF", "#212121");
        root.addView(pickAudioBtn, lpMarginTop(activity, 10));

        Button clearAudioBtn = makePillButton(activity, "清除参考音频", "#F0F0F0", "#424242");
        root.addView(clearAudioBtn, lpMarginTop(activity, 8));

        TextView mimoCloneHint = new TextView(activity);
        mimoCloneHint.setText("从手机文件中选择 MP3 或 WAV（约 10～30 秒，不超过 1.5 MB）。应用会在本机编码为 Data URL 并保存在引擎配置中；克隆模型使用非流式请求。");
        mimoCloneHint.setTextSize(12);
        mimoCloneHint.setTextColor(Color.parseColor("#5C6057"));
        mimoCloneHint.setPadding(dp(activity, 4), dp(activity, 8), dp(activity, 4), dp(activity, 4));
        root.addView(mimoCloneHint);

        TextView statusTv = new TextView(activity);
        statusTv.setTextSize(13);
        statusTv.setPadding(dp(activity, 4), dp(activity, 10), dp(activity, 4), 0);
        statusTv.setVisibility(View.GONE);
        root.addView(statusTv);

        LinearLayout actionBar = new LinearLayout(activity);
        actionBar.setOrientation(LinearLayout.HORIZONTAL);
        Button testBtn = makePillButton(activity, "连接测试",
                CloudThemeHelper.primaryContainer(activity), CloudThemeHelper.onPrimaryContainer(activity));
        Button saveBtn = makePillButton(activity, "保存引擎",
                CloudThemeHelper.primary(activity), CloudThemeHelper.onPrimary(activity));
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1Lp.rightMargin = dp(activity, 10);
        LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
        actionBar.addView(testBtn, b1Lp);
        actionBar.addView(saveBtn, b2Lp);
        root.addView(actionBar, lpMarginTop(activity, 16));

        activeConfigRef = new WeakReference<>(config);
        activePickAudioBtnRef = new WeakReference<>(pickAudioBtn);
        activeClearAudioBtnRef = new WeakReference<>(clearAudioBtn);
        activeStatusTvRef = new WeakReference<>(statusTv);

        Runnable refreshDynamicViews = () -> {
            CloudTtsProviderType pt = config.providerType;
            guideTv.setText(providerGuideFor(pt));
            urlEdit.setHint(pt == CloudTtsProviderType.OPENAI_COMPAT ? "必填，如 http://192.168.1.9:8080/v1" : pt.defaultBaseUrl);
            boolean isMimo = pt == CloudTtsProviderType.MIMO;
            boolean isAlibaba = pt == CloudTtsProviderType.ALIBABA;
            boolean isPolly = pt == CloudTtsProviderType.POLLY;
            boolean isAzure = pt == CloudTtsProviderType.AZURE;
            boolean isVolc = pt == CloudTtsProviderType.VOLCENGINE;

            secretKeyWrap.setVisibility(isPolly ? View.VISIBLE : View.GONE);
            appIdWrap.setVisibility(isVolc ? View.VISIBLE : View.GONE);
            regionWrap.setVisibility((isPolly || isAzure) ? View.VISIBLE : View.GONE);

            String[] modelChoices = presetModelsFor(pt);
            boolean hasPresets = modelChoices.length > 0;
            modelSelectBtn.setVisibility(hasPresets ? View.VISIBLE : View.GONE);
            modelContainer.setVisibility((!hasPresets || customModelMode[0]) ? View.VISIBLE : View.GONE);

            boolean isOaiCompat = (pt == CloudTtsProviderType.OPENAI_COMPAT);
            if (isOaiCompat) {
                modelEdit.setHint("如 voxcpm / kokoro（可留空）");
                voiceEdit.setHint("填服务端音色名 / alias（可留空由服务端兜底）");
            } else {
                modelEdit.setHint("");
                voiceEdit.setHint("");
            }
            String curModel = TextUtils.isEmpty(config.model) ? pt.defaultModel : config.model.trim();
            config.model = curModel;
            if (!customModelMode[0]) {
                modelEdit.setText(curModel);
            }
            modelSelectBtn.setText("合成引擎 / 模型：" + curModel);

            boolean isClone = isMimo && "mimo-v2.5-tts-voiceclone".equalsIgnoreCase(curModel);
            boolean isDesign = isMimo && "mimo-v2.5-tts-voicedesign".equalsIgnoreCase(curModel);
            if (isMimo) {
                String curName = nameEdit.getText().toString().trim();
                String targetDefaultName = isClone ? "Xiaomi MiMo (克隆)"
                        : (isDesign ? "Xiaomi MiMo (音色设计)" : "Xiaomi MiMo");
                if (TextUtils.isEmpty(curName)
                        || "Xiaomi MiMo".equals(curName)
                        || "Xiaomi MiMo (克隆)".equals(curName)
                        || "Xiaomi MiMo (音色设计)".equals(curName)) {
                    if (!targetDefaultName.equals(curName)) {
                        nameEdit.setText(targetDefaultName);
                    }
                }
            }

            boolean isAliCloneModel = isAlibaba && curModel.startsWith("qwen-audio-");
            boolean isAliInstruct = isAlibaba && (curModel.startsWith("qwen-audio-") || curModel.toLowerCase(java.util.Locale.US).contains("instruct"));
            if (isAlibaba) {
                String curV = voiceEdit.getText().toString().trim();
                if (isAliCloneModel && (TextUtils.isEmpty(curV) || "Cherry".equalsIgnoreCase(curV))) {
                    voiceEdit.setText("longanhuan_v3.1");
                    config.voice = "longanhuan_v3.1";
                } else if (!isAliCloneModel && (TextUtils.isEmpty(curV) || "longanhuan_v3.1".equalsIgnoreCase(curV))) {
                    voiceEdit.setText("Cherry");
                    config.voice = "Cherry";
                }
            }
            voiceWrap.setVisibility((isClone || isDesign) ? View.GONE : View.VISIBLE);
            quickVoiceBtn.setVisibility((!isClone && !isDesign && presetVoicesFor(pt, curModel).length > 0) ? View.VISIBLE : View.GONE);
            aliEnrollBtn.setVisibility(isAliCloneModel ? View.VISIBLE : View.GONE);
            instructionsWrap.setVisibility((isAlibaba ? isAliInstruct : (pt.usesInstruction || isMimo)) ? View.VISIBLE : View.GONE);
            styleWrap.setVisibility((isMimo || isAzure || isVolc) ? View.VISIBLE : View.GONE);
            pickAudioBtn.setVisibility(isClone ? View.VISIBLE : View.GONE);
            clearAudioBtn.setVisibility(isClone && !TextUtils.isEmpty(config.referenceAudioBase64) ? View.VISIBLE : View.GONE);
            mimoCloneHint.setVisibility(isClone ? View.VISIBLE : View.GONE);
        };
        refreshDynamicViews.run();

        typeBtn.setOnClickListener(v -> {
            CloudTtsProviderType[] values = CloudTtsProviderType.values();
            java.util.List<CloudThemeHelper.Item> items = new java.util.ArrayList<>();
            for (CloudTtsProviderType t : values) {
                items.add(new CloudThemeHelper.Item(t.displayName,
                        TextUtils.isEmpty(t.defaultModel) ? "模型自填" : t.defaultModel,
                        t.usesInstruction ? "支持指令" : null));
            }
            CloudThemeHelper.showActionList(activity, "选择平台", "共 " + values.length + " 个云端 TTS 平台", null, items, idx -> {
                if (idx < 0 || idx >= values.length) return;
                CloudTtsProviderType selected = values[idx];
                customModelMode[0] = false;
                config.providerType = selected;
                config.voice = selected.defaultVoice;
                config.model = selected.defaultModel;
                typeBtn.setText(selected.displayName);
                nameEdit.setText(selected.displayName);
                urlEdit.setText("");
                modelEdit.setText(selected.defaultModel);
                voiceEdit.setText(selected.defaultVoice);
                refreshDynamicViews.run();
            });
        });

        modelSelectBtn.setOnClickListener(v -> {
            String[] choices = presetModelsFor(config.providerType);
            java.util.List<CloudThemeHelper.Item> items = new java.util.ArrayList<>();
            for (String c : choices) {
                items.add(new CloudThemeHelper.Item(modelMenuLabel(config.providerType, c)));
            }
            items.add(new CloudThemeHelper.Item("自定义模型 ID…", "手动填写，不受预设限制", "自定义", true));
            CloudThemeHelper.showActionList(activity, "选择模型",
                    "当前平台：" + (config.providerType != null ? config.providerType.displayName : "自定义"), null, items, idx -> {
                        if (idx < 0) return;
                        if (idx < choices.length) {
                            customModelMode[0] = false;
                            config.model = choices[idx];
                        } else {
                            customModelMode[0] = true;
                        }
                        refreshDynamicViews.run();
                    });
        });

        quickStyleBtn.setOnClickListener(v -> {
            String[] styles;
            if (config.providerType == CloudTtsProviderType.MIMO) {
                styles = new String[] { "开心", "悲伤", "生气", "温柔", "耳语", "紧张", "撒娇" };
            } else if (config.providerType == CloudTtsProviderType.AZURE) {
                styles = new String[] { "cheerful", "sad", "angry", "gentle", "whispering", "newscast", "narration-professional" };
            } else {
                styles = new String[] { "happy", "sad", "angry", "gentle", "fear", "surprise" };
            }
            CloudThemeHelper.showSingleChoice(activity, "选择语气风格", "选中即写入表单", styles, -1, idx -> {
                if (idx < 0 || idx >= styles.length) return;
                config.style = styles[idx];
                styleEdit.setText(styles[idx]);
            });
        });

        aliEnrollBtn.setOnClickListener(v -> {
            sync(config, nameEdit, urlEdit, keyEdits, secretKeyEdit, appIdEdit, regionEdit, modelEdit, voiceEdit, instructionsEdit);
            if (TextUtils.isEmpty(config.apiKey)) {
                Toast.makeText(activity, "请先填写阿里云百炼 API Key", Toast.LENGTH_SHORT).show();
                return;
            }
            activeAliCfgRef = new WeakReference<>(config);
            activeAliVoiceEditRef = new WeakReference<>(voiceEdit);
            activeAliNameEditRef = new WeakReference<>(nameEdit);
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("audio/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {
                    "audio/mpeg", "audio/mp3", "audio/wav", "audio/x-wav", "audio/wave"
            });
            activity.startActivityForResult(intent, REQ_PICK_ALI_CLONE_AUDIO);
        });

        quickVoiceBtn.setOnClickListener(v -> {
            String[] presets = presetVoicesFor(config.providerType, config.model);
            if (presets.length == 0) {
                return;
            }
            java.util.List<CloudThemeHelper.Item> items = new java.util.ArrayList<>();
            for (String p : presets) {
                items.add(new CloudThemeHelper.Item(voiceMenuLabel(config.providerType, p)));
            }
            CloudThemeHelper.showActionList(activity, "选择音色", "共 " + presets.length + " 个预设音色", null, items, idx -> {
                if (idx < 0 || idx >= presets.length) return;
                config.voice = presets[idx];
                voiceEdit.setText(presets[idx]);
            });
        });

        pickAudioBtn.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("audio/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {
                    "audio/mpeg", "audio/mp3", "audio/wav", "audio/x-wav", "audio/wave"
            });
            activity.startActivityForResult(intent, REQ_PICK_MIMO_AUDIO);
        });

        clearAudioBtn.setOnClickListener(v -> {
            config.referenceAudioBase64 = "";
            config.referenceAudioName = "";
            pickAudioBtn.setText("选择 MP3 / WAV 参考音频");
            clearAudioBtn.setVisibility(View.GONE);
            Toast.makeText(activity, "已清除参考音频", Toast.LENGTH_SHORT).show();
        });

        testBtn.setOnClickListener(v -> {
            sync(config, nameEdit, urlEdit, keyEdits, secretKeyEdit, appIdEdit, regionEdit, modelEdit, voiceEdit, instructionsEdit);
            config.style = styleEdit.getText().toString().trim();
            try {
                config.maxConcurrency = Math.max(1, Math.min(8, Integer.parseInt(concEdit.getText().toString().trim())));
            } catch (Throwable ignored) {}
            try {
                config.timeoutSeconds = Math.max(10, Math.min(180, Integer.parseInt(timeoutEdit.getText().toString().trim())));
            } catch (Throwable ignored) {}
            statusTv.setVisibility(View.VISIBLE);
            statusTv.setTextColor(Color.parseColor("#5C6057"));
            statusTv.setText("正在逐条检测连接与密钥...");
            testBtn.setEnabled(false);
            SynthesisLimiter.runBackground(() -> {
                String res = CloudAiTtsEngine.testConnectionPerKey(activity, config);
                CloudThemeHelper.safeRunOnUi(activity, () -> {
                    if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) return;
                    testBtn.setEnabled(true);
                    statusTv.setTextColor(res.startsWith("连接成功")
                            ? CloudThemeHelper.primary(activity)
                            : Color.parseColor("#BA1A1A"));
                    statusTv.setText(res);
                });
            });
        });

        saveBtn.setOnClickListener(v -> {
            sync(config, nameEdit, urlEdit, keyEdits, secretKeyEdit, appIdEdit, regionEdit, modelEdit, voiceEdit, instructionsEdit);
            config.style = styleEdit.getText().toString().trim();
            try {
                config.maxConcurrency = Math.max(1, Math.min(8, Integer.parseInt(concEdit.getText().toString().trim())));
            } catch (Throwable ignored) {}
            try {
                config.timeoutSeconds = Math.max(10, Math.min(180, Integer.parseInt(timeoutEdit.getText().toString().trim())));
            } catch (Throwable ignored) {}
            boolean isEdit = existing != null && !TextUtils.isEmpty(existing.code);
            Engine target = isEdit ? existing : new Engine();
            if (TextUtils.isEmpty(target.code)) {
                target.code = generateCloudEngineCode(config.providerType);
            }
            target.name = TextUtils.isEmpty(config.name) ? config.providerType.displayName : config.name;
            target.type = config.providerType.engineType;
            target.url = config.effectiveBaseUrl();
            if (!TextUtils.isEmpty(target.code)) {
                EngineSecretStore.save(activity, target.code, config.apiKey, config.secretKey);
            }
            CloudTtsConfig.prepareStoredEngine(activity, target, config);
            target.header = "";
            if (target.note == null) target.note = "";

            if (!saveEngineViaReflection(activity, target)) {
                return;
            }
            int speakerCount = isEdit ? 0 : ensureDefaultSpeakerViaReflection(activity, target, config);
            HostBridge.reloadSpeakerMap();
            HostBridge.reloadHostCaches();
            if (speakerCount > 0) {
                Toast.makeText(activity, "已保存云引擎（" + target.name + "，共 " + speakerCount + " 个）", Toast.LENGTH_SHORT).show();
            }
            if (listener != null) {
                listener.onSaved(target);
            }
            CloudThemeHelper.safeDismissDialog(dialog);
        });

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(root);
        dialog.setContentView(scroll);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            win.setGravity(Gravity.BOTTOM);
            win.setBackgroundDrawable(sheetBg(activity));
        }
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    private static void sync(
            CloudTtsConfig config,
            EditText nameEdit,
            EditText urlEdit,
            List<EditText> keyEdits,
            EditText secretKeyEdit,
            EditText appIdEdit,
            EditText regionEdit,
            EditText modelEdit,
            EditText voiceEdit,
            EditText instructionsEdit) {
        config.name = nameEdit.getText().toString().trim();
        config.baseUrl = urlEdit.getText().toString().trim();
        StringBuilder keySb = new StringBuilder();
        for (EditText et : keyEdits) {
            String v = et.getText().toString().trim();
            if (!v.isEmpty()) {
                if (keySb.length() > 0) keySb.append("\n");
                keySb.append(v);
            }
        }
        config.apiKey = keySb.toString();
        config.secretKey = secretKeyEdit.getText().toString().trim();
        config.appId = appIdEdit.getText().toString().trim();
        config.region = regionEdit.getText().toString().trim();
        config.instructions = instructionsEdit.getText().toString().trim();
        String m = modelEdit.getText().toString().trim();
        if (config.providerType == CloudTtsProviderType.OPENAI_COMPAT) {
            config.model = m;
        } else if (!TextUtils.isEmpty(m)) {
            config.model = m;
        } else if (TextUtils.isEmpty(config.model)) {
            config.model = config.providerType.defaultModel;
        }
        String v = voiceEdit.getText().toString().trim();
        config.voice = TextUtils.isEmpty(v) ? config.providerType.defaultVoice : v;
    }

    public static String sanitizeSpeakerCode(String raw, String fallbackPrefix) {
        String prefix = !TextUtils.isEmpty(fallbackPrefix)
                ? fallbackPrefix.replaceAll("[^a-zA-Z0-9_]", "_")
                : "sp";
        if (TextUtils.isEmpty(prefix)) prefix = "sp";
        if (!TextUtils.isEmpty(raw)) {
            int dot = raw.lastIndexOf('.');
            String stem = (dot > 0 && raw.length() - dot <= 5) ? raw.substring(0, dot) : raw;
            String cleaned = stem.replaceAll("[^a-zA-Z0-9_]", "_").replaceAll("_+", "_");
            cleaned = cleaned.replaceAll("^_+|_+$", "");
            if (!TextUtils.isEmpty(cleaned) && cleaned.matches(".*[a-zA-Z0-9].*")) {
                return cleaned.length() > 48 ? cleaned.substring(0, 48) : cleaned;
            }
        }
        return prefix + "_" + UUID.randomUUID().toString().substring(0, 6);
    }

    static String generateCloudEngineCode(CloudTtsProviderType providerType) {
        String base = baseCloudEngineCode(providerType);
        if (!engineExistsInDb(base)) return base;
        for (int i = 2; i <= 99; i++) {
            String candidate = base + i;
            if (!engineExistsInDb(candidate)) return candidate;
        }
        return base + UUID.randomUUID().toString().replace("-", "").substring(0, 4);
    }

    static String baseCloudEngineCode(CloudTtsProviderType providerType) {
        String raw = (providerType != null && !TextUtils.isEmpty(providerType.engineType))
                ? providerType.engineType.trim().toLowerCase(java.util.Locale.ROOT)
                : "cloud_custom";
        String suffix = raw.startsWith("cloud_") ? raw.substring("cloud_".length()) : raw;
        suffix = suffix.replace("_", "").replaceAll("[^a-z0-9]", "");
        return "cloud_" + (suffix.isEmpty() ? "custom" : suffix);
    }

    private static boolean saveEngineViaReflection(Activity activity, Engine target) {
        Throwable firstErr = null;
        try {
            Class<?> helper = Class.forName("K6.d");
            Method saveMethod = helper.getMethod("l", Engine.class);
            saveMethod.invoke(null, target);
            if (engineExistsInDb(target.code)) {
                CloudTtsConfig.invalidateRuntimeEngineCache();
                return true;
            }
        } catch (Throwable t) {
            firstErr = t.getCause() != null ? t.getCause() : t;
        }

        // Fallback: write directly via AppDatabase.engineDao() + B6.f (mode 1 / 2)
        try {
            Class<?> helper = Class.forName("K6.d");
            Class<?> bfClass = Class.forName("B6.f");
            Class<?> rqClass = Class.forName("r2.q");
            Class<?> roomC = Class.forName("androidx.room.C");
            Class<?> fnIf = Class.forName("A5.l");

            for (int mode = 1; mode <= 2; mode++) {
                Object db = helper.getMethod("a").invoke(null);
                try {
                    Object dao = db.getClass().getMethod("engineDao").invoke(db);
                    Object fn = bfClass.getConstructor(dao.getClass(), Engine.class, int.class)
                            .newInstance(dao, target, mode);
                    rqClass.getMethod("C", roomC, boolean.class, boolean.class, fnIf)
                            .invoke(null, db, false, true, fn);
                } finally {
                    try { db.getClass().getMethod("close").invoke(db); } catch (Throwable ignored) {}
                }
                if (engineExistsInDb(target.code)) {
                    try { helper.getMethod("k").invoke(null); } catch (Throwable ignored) {}
                    CloudTtsConfig.invalidateRuntimeEngineCache();
                    return true;
                }
            }
        } catch (Throwable t2) {
            if (firstErr == null) {
                firstErr = t2.getCause() != null ? t2.getCause() : t2;
            }
        }

        String errMsg = firstErr != null ? firstErr.getClass().getSimpleName() + ": " + firstErr.getMessage() : "未写入数据库";
        Toast.makeText(activity, "引擎保存失败：" + errMsg, Toast.LENGTH_LONG).show();
        return false;
    }

    private static boolean engineExistsInDb(String code) {
        if (TextUtils.isEmpty(code)) return false;
        try {
            Class<?> helper = Class.forName("K6.d");
            Object db = helper.getMethod("a").invoke(null);
            try {
                Object dao = db.getClass().getMethod("engineDao").invoke(db);
                Object found = dao.getClass().getMethod("e", String.class).invoke(dao, code);
                if (found != null) return true;
            } finally {
                try { db.getClass().getMethod("close").invoke(db); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return false;
    }

    @SuppressWarnings("unchecked")
    private static int ensureDefaultSpeakerViaReflection(Activity activity, Engine target, CloudTtsConfig config) {
        try {
            boolean isCloneOrDesign = config.providerType == CloudTtsProviderType.MIMO
                    && ("mimo-v2.5-tts-voiceclone".equalsIgnoreCase(config.model)
                        || "mimo-v2.5-tts-voicedesign".equalsIgnoreCase(config.model));
            Speaker sp = new Speaker();
            if (isCloneOrDesign) {
                sp.code = sanitizeSpeakerCode(config.referenceAudioName, target.code + "_sp");
            } else if (!TextUtils.isEmpty(config.voice)) {
                sp.code = sanitizeSpeakerCode(config.voice, target.code + "_sp");
            } else {
                // 无默认音色（如 Fish Audio）时不再生成 param 为空的 *_default 占位音色
                return 0;
            }
            sp.group = target.code;
            sp.name = target.name;
            sp.locale = "zh-CN";
            sp.desc = "";
            sp.note = "";
            sp.extendUI = "";
            sp.avatar = "";
            sp.sampleRate = (config.providerType == CloudTtsProviderType.POLLY) ? 16000
                    : (config.providerType == CloudTtsProviderType.FISHAUDIO ? 44100 : 24000);
            sp.type = 1;
            sp.gender = 0;
            sp.speed = 1.0f;
            sp.pitch = 1.0f;
            sp.volume = 1.0f;
            if ("mimo-v2.5-tts-voiceclone".equalsIgnoreCase(config.model)
                    && config.providerType == CloudTtsProviderType.MIMO) {
                sp.param = config.referenceAudioBase64 != null ? config.referenceAudioBase64 : "";
            } else if ("mimo-v2.5-tts-voicedesign".equalsIgnoreCase(config.model)
                    && config.providerType == CloudTtsProviderType.MIMO) {
                sp.param = config.instructions != null ? config.instructions : "";
            } else {
                sp.param = config.voice != null ? config.voice : "";
            }

            Class<?> qc = Class.forName("Q6.c");
            try {
                Object computedId = qc.getMethod("B", Speaker.class).invoke(null, sp);
                if (computedId instanceof String && !TextUtils.isEmpty((String) computedId)) {
                    sp.id = (String) computedId;
                }
            } catch (Throwable ignored) {
            }
            if (TextUtils.isEmpty(sp.id)) {
                sp.id = "sp_" + target.code;
            }

            List<Speaker> list = new ArrayList<>();
            try {
                Object existingList = qc.getMethod("z", String.class).invoke(null, target.code);
                if (existingList instanceof List<?>) {
                    for (Object o : (List<?>) existingList) {
                        if (o instanceof Speaker) {
                            list.add((Speaker) o);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (!list.isEmpty()) {
                return list.size();
            }
            list.add(sp);

            // Q6.c.a0 会先清理该 group 旧数据再执行 Room @Insert 插入整组音色并触发 Q6.c.Z()
            qc.getMethod("a0", String.class, List.class).invoke(null, target.code, list);

            Object verified = qc.getMethod("z", String.class).invoke(null, target.code);
            int count = (verified instanceof List<?>) ? ((List<?>) verified).size() : list.size();
            if (count <= 0) {
                Toast.makeText(activity, "音色未写入数据库，请检查日志", Toast.LENGTH_LONG).show();
            }
            return count;
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            Toast.makeText(activity, "音色生成失败：" + cause.getMessage(), Toast.LENGTH_LONG).show();
            return 0;
        }
    }


    public static void showCustomHttpDialog(Activity activity, Engine existing, OnSavedListener listener) {
        boolean isEdit = existing != null && !TextUtils.isEmpty(existing.code);
        boolean night = isNight(activity);

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor(night ? "#121212" : "#FAFAFA"));
        root.setPadding(dp(activity, 20), dp(activity, 14), dp(activity, 20), dp(activity, 24));

        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(Color.parseColor("#C2C7BA"));
        handleBg.setCornerRadius(dp(activity, 2));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(activity, 36), dp(activity, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(activity, 14);
        root.addView(handle, handleLp);

        TextView title = new TextView(activity);
        title.setText(isEdit ? "编辑 HTTP 协议 TTS" : "添加自定义 HTTP 协议 TTS");
        title.setTextSize(17);
        title.setTextColor(Color.parseColor(night ? "#E8E8E8" : "#212121"));
        title.setPadding(0, 0, 0, dp(activity, 10));
        root.addView(title);

        TextView guideTv = new TextView(activity);
        guideTv.setText("支持任意自定义 HTTP 接口或 MultiTTS / 开源阅读 JS 规则，保存后自动走原生 HTTP 引擎解析。");
        guideTv.setTextSize(12);
        guideTv.setTextColor(CloudThemeHelper.onPrimaryContainer(activity));
        guideTv.setBackground(roundedBoxColor(activity, CloudThemeHelper.primaryContainer(activity)));
        guideTv.setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8));
        root.addView(guideTv);

        EditText nameEdit = addInput(activity, root, "引擎名称（如：自定义 TTS）",
                isEdit && existing.name != null ? existing.name : "", false);
        EditText urlEdit = addInput(activity, root, "请求 URL 或 <js> 脚本规则（必填）",
                isEdit && existing.url != null ? existing.url : "", false);
        urlEdit.setHint("https://example.com/tts?text={{speakText}}");
        urlEdit.setSingleLine(false);
        urlEdit.setMaxLines(6);
        EditText headerEdit = addInput(activity, root, "请求头 Headers（JSON 格式，可选）",
                isEdit && existing.header != null ? existing.header : "", false);
        headerEdit.setSingleLine(false);
        headerEdit.setMaxLines(4);
        EditText paramEdit = addInput(activity, root, "默认参数 / 音色模板 Param（可选）",
                isEdit && existing.param != null ? existing.param : "", false);
        paramEdit.setSingleLine(false);
        paramEdit.setMaxLines(4);
        EditText noteEdit = addInput(activity, root, "备注（可选）",
                isEdit && existing.note != null ? existing.note : "", false);

        Button saveBtn = makePillButton(activity, "保存 HTTP 引擎",
                CloudThemeHelper.primary(activity), CloudThemeHelper.onPrimary(activity));
        root.addView(saveBtn, lpMarginTop(activity, 16));

        saveBtn.setOnClickListener(v -> {
            String name = nameEdit.getText().toString().trim();
            String url = urlEdit.getText().toString().trim();
            if (TextUtils.isEmpty(url)) {
                Toast.makeText(activity, "请填写请求 URL 或 JS 规则", Toast.LENGTH_SHORT).show();
                return;
            }
            Engine target = isEdit ? existing : new Engine();
            if (TextUtils.isEmpty(target.code)) {
                target.code = "http_" + UUID.randomUUID().toString().substring(0, 8);
            }
            target.name = TextUtils.isEmpty(name) ? "自定义 HTTP TTS" : name;
            target.type = "http";
            target.url = url;
            target.header = headerEdit.getText().toString().trim();
            target.param = paramEdit.getText().toString().trim();
            target.note = noteEdit.getText().toString().trim();

            if (!saveEngineViaReflection(activity, target)) {
                return;
            }
            try {
                Class<?> qc = Class.forName("Q6.c");
                Object existingSpList = qc.getMethod("z", String.class).invoke(null, target.code);
                boolean hasSp = (existingSpList instanceof List<?>) && !((List<?>) existingSpList).isEmpty();
                if (!hasSp) {
                    Speaker sp = new Speaker();
                    sp.group = target.code;
                    sp.code = target.code + "_default";
                    sp.name = target.name;
                    sp.param = "";
                    sp.locale = "zh-CN";
                    sp.desc = "";
                    sp.note = "";
                    sp.extendUI = "";
                    sp.avatar = "";
                    sp.sampleRate = 24000;
                    sp.type = 1;
                    sp.speed = 1.0f;
                    sp.pitch = 1.0f;
                    sp.volume = 1.0f;
                    try {
                        Object cid = qc.getMethod("B", Speaker.class).invoke(null, sp);
                        if (cid instanceof String && !TextUtils.isEmpty((String) cid)) sp.id = (String) cid;
                    } catch (Throwable ignored) {}
                    if (TextUtils.isEmpty(sp.id)) sp.id = sp.code;
                    List<Speaker> spList = new ArrayList<>();
                    spList.add(sp);
                    qc.getMethod("a0", String.class, List.class).invoke(null, target.code, spList);
                }
                qc.getMethod("Z").invoke(null);
            } catch (Throwable ignored) {}
            HostBridge.reloadHostCaches();
            Toast.makeText(activity, "已保存 HTTP 引擎：" + target.name, Toast.LENGTH_SHORT).show();
            if (listener != null) {
                listener.onSaved(target);
            }
            CloudThemeHelper.safeDismissDialog(dialog);
        });

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(root);
        dialog.setContentView(scroll);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            win.setGravity(Gravity.BOTTOM);
            win.setBackgroundDrawable(sheetBg(activity));
        }
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    public static void showSpeakerDialog(Activity activity, Engine engine, Speaker existingSp, Runnable onSaved) {
        if (engine == null) {
            return;
        }
        CloudTtsConfig cfg = CloudTtsConfig.fromEngine(engine);
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor(isNight(activity) ? "#121212" : "#FAFAFA"));
        root.setPadding(dp(activity, 20), dp(activity, 14), dp(activity, 20), dp(activity, 24));

        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(Color.parseColor("#C2C7BA"));
        handleBg.setCornerRadius(dp(activity, 2));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(activity, 36), dp(activity, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(activity, 14);
        root.addView(handle, handleLp);

        TextView title = new TextView(activity);
        title.setText((existingSp == null ? "添加音色 · " : "编辑音色 · ") + engine.name);
        title.setTextSize(17);
        title.setTextColor(Color.parseColor(isNight(activity) ? "#E8E8E8" : "#212121"));
        title.setPadding(0, 0, 0, dp(activity, 12));
        root.addView(title);

        boolean isHttp = "http".equalsIgnoreCase(engine.type)
                || (engine.code != null && engine.code.startsWith("http_") && !CloudTtsProviderType.isCloudType(engine.type));
        boolean isMimoSp = !isHttp && cfg.providerType == CloudTtsProviderType.MIMO;
        final int[] mimoMode = new int[] { 0 }; // 0=preset, 1=clone, 2=design
        if (isMimoSp) {
            String ep = (existingSp != null && !TextUtils.isEmpty(existingSp.param)) ? existingSp.param.trim() : "";
            if (!TextUtils.isEmpty(ep)) {
                if (ep.startsWith("cloud_file:") || ep.startsWith("data:audio/") || ep.length() > 128) {
                    mimoMode[0] = 1;
                } else if (ep.startsWith("design:") || "mimo-v2.5-tts-voicedesign".equalsIgnoreCase(cfg.model)) {
                    mimoMode[0] = 2;
                } else {
                    mimoMode[0] = 0;
                }
            } else {
                if ("mimo-v2.5-tts-voiceclone".equalsIgnoreCase(cfg.model)) {
                    mimoMode[0] = 1;
                } else if ("mimo-v2.5-tts-voicedesign".equalsIgnoreCase(cfg.model)) {
                    mimoMode[0] = 2;
                } else {
                    mimoMode[0] = 0;
                }
            }
        }
        boolean initIsClone = isMimoSp && mimoMode[0] == 1;
        boolean initIsDesign = isMimoSp && mimoMode[0] == 2;

        String initName = existingSp != null && !TextUtils.isEmpty(existingSp.name) ? existingSp.name : "";
        String initVoice = "";
        if (initIsDesign) {
            String rawDesign = existingSp != null && !TextUtils.isEmpty(existingSp.param) ? existingSp.param.trim() : cfg.instructions;
            if (rawDesign != null && rawDesign.startsWith("design:")) {
                rawDesign = rawDesign.substring("design:".length()).trim();
            }
            initVoice = rawDesign != null ? rawDesign : "";
        } else if (isHttp) {
            initVoice = existingSp != null
                    ? (!TextUtils.isEmpty(existingSp.param)
                        ? existingSp.param
                        : (!TextUtils.isEmpty(existingSp.code) && !existingSp.code.equals(engine.code) && !existingSp.code.endsWith("_default") ? existingSp.code : ""))
                    : "";
        } else if (!initIsClone) {
            initVoice = existingSp != null && !TextUtils.isEmpty(existingSp.param) ? existingSp.param : cfg.voice;
        }

        Button mimoModeBtn = makePillButton(activity, "音色类型：预设音色 (mimo-v2.5-tts)", "#EEF2F6", "#1565C0");
        if (isMimoSp) {
            root.addView(mimoModeBtn, lpMarginTop(activity, 2));
        }

        EditText spNameEdit = addInput(activity, root, "音色显示名称（如：旁白男声 / 御姐音）", initName, false);
        boolean isOaiCompatSp = (!isHttp && cfg.providerType == CloudTtsProviderType.OPENAI_COMPAT);
        EditText spVoiceEdit = addInput(activity, root,
                initIsDesign ? "音色设计描述词（如：温柔知性的年轻女声）"
                        : (isHttp ? "音色代号（如：aobing，可在 URL 中用 {{voiceCode}} 引用）"
                                  : (isOaiCompatSp ? "服务端音色名 / alias（例如 aobing，留空由服务端兜底）"
                                                   : (isMimoSp ? "Voice ID（如：mimo_default / 白桦 / 冰糖）" : "Voice ID / Fish Audio reference_id"))),
                initVoice, false);
        View spVoiceWrap = (View) spVoiceEdit.getParent();
        spVoiceWrap.setVisibility(initIsClone ? View.GONE : View.VISIBLE);

        final CloudTtsConfig cloneHolder = new CloudTtsConfig();
        if (isMimoSp && existingSp != null && !TextUtils.isEmpty(existingSp.param)
                && (existingSp.param.startsWith("cloud_file:")
                    || existingSp.param.startsWith("data:audio/")
                    || existingSp.param.length() > 128)) {
            cloneHolder.referenceAudioBase64 = existingSp.param;
            cloneHolder.referenceAudioName = !TextUtils.isEmpty(existingSp.code) ? existingSp.code : cfg.referenceAudioName;
        }

        Button pickAudioBtn = makePillButton(activity,
                TextUtils.isEmpty(cloneHolder.referenceAudioName)
                        ? "选择 MP3 / WAV 参考音频"
                        : "重新选择参考音频（" + cloneHolder.referenceAudioName + "）",
                "#EEF2F6", "#1565C0");
        Button clearAudioBtn = makePillButton(activity, "清除参考音频", "#F2E4E4", "#8C1D18");
        TextView cloneStatusTv = new TextView(activity);
        cloneStatusTv.setTextSize(12);
        cloneStatusTv.setPadding(dp(activity, 4), dp(activity, 8), dp(activity, 4), 0);

        Button quickBtn = makePillButton(activity, "快捷选择预设音色", "#EEF2F6", "#1565C0");
        String[] presets = isHttp ? new String[0]
                : presetVoicesFor(cfg.providerType, isMimoSp ? CloudTtsProviderType.MIMO.defaultModel : cfg.model);

        if (isMimoSp) {
            root.addView(pickAudioBtn, lpMarginTop(activity, 10));
            root.addView(clearAudioBtn, lpMarginTop(activity, 8));
            cloneStatusTv.setTextColor(Color.parseColor("#5C6057"));
            root.addView(cloneStatusTv);
            if (presets.length > 0) {
                root.addView(quickBtn, lpMarginTop(activity, 8));
            }

            pickAudioBtn.setOnClickListener(v -> {
                activeConfigRef = new WeakReference<>(cloneHolder);
                activePickAudioBtnRef = new WeakReference<>(pickAudioBtn);
                activeClearAudioBtnRef = new WeakReference<>(clearAudioBtn);
                activeStatusTvRef = new WeakReference<>(cloneStatusTv);
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.setType("audio/*");
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/mpeg", "audio/wav", "audio/x-wav", "audio/mp3"});
                activity.startActivityForResult(intent, REQ_PICK_MIMO_AUDIO);
            });
            clearAudioBtn.setOnClickListener(v -> {
                cloneHolder.referenceAudioBase64 = "";
                cloneHolder.referenceAudioName = "";
                pickAudioBtn.setText("选择 MP3 / WAV 参考音频");
                clearAudioBtn.setVisibility(View.GONE);
                cloneStatusTv.setText("已清除参考音频，请重新选择");
            });
            if (presets.length > 0) {
                quickBtn.setOnClickListener(v -> {
                    java.util.List<CloudThemeHelper.Item> vItems = new java.util.ArrayList<>();
                    for (String pv : presets) {
                        vItems.add(new CloudThemeHelper.Item(voiceMenuLabel(cfg.providerType, pv)));
                    }
                    CloudThemeHelper.showActionList(activity, "选择音色", "共 " + presets.length + " 个预设音色", null, vItems, idx -> {
                        if (idx < 0 || idx >= presets.length) return;
                        String chosen = presets[idx];
                        spVoiceEdit.setText(chosen);
                        if (TextUtils.isEmpty(spNameEdit.getText().toString().trim())) {
                            spNameEdit.setText(chosen);
                        }
                    });
                });
            }

            Runnable refreshSpMode = () -> {
                int m = mimoMode[0];
                mimoModeBtn.setText(m == 1 ? "音色类型：声音克隆 (voiceclone)"
                        : (m == 2 ? "音色类型：音色设计 (voicedesign)" : "音色类型：预设音色 (mimo-v2.5-tts)"));
                spVoiceWrap.setVisibility(m == 1 ? View.GONE : View.VISIBLE);
                spVoiceEdit.setHint(m == 2 ? "音色设计描述词（如：温柔知性的年轻女声）" : "Voice ID（如：mimo_default / 白桦 / 冰糖）");
                pickAudioBtn.setVisibility(m == 1 ? View.VISIBLE : View.GONE);
                clearAudioBtn.setVisibility(m == 1 && !TextUtils.isEmpty(cloneHolder.referenceAudioBase64) ? View.VISIBLE : View.GONE);
                cloneStatusTv.setVisibility(m == 1 ? View.VISIBLE : View.GONE);
                if (m == 1) {
                    cloneStatusTv.setText(TextUtils.isEmpty(cloneHolder.referenceAudioBase64)
                            ? "请为该克隆音色选择 10～30 秒清晰人声（MP3 / WAV，≤ 1.5 MB）"
                            : "已绑定参考音频：" + cloneHolder.referenceAudioName);
                    activeConfigRef = new WeakReference<>(cloneHolder);
                    activePickAudioBtnRef = new WeakReference<>(pickAudioBtn);
                    activeClearAudioBtnRef = new WeakReference<>(clearAudioBtn);
                    activeStatusTvRef = new WeakReference<>(cloneStatusTv);
                }
                quickBtn.setVisibility((m == 0 && presets.length > 0) ? View.VISIBLE : View.GONE);
            };
            refreshSpMode.run();

            mimoModeBtn.setOnClickListener(v -> {
                String[] mimoModes = {"预设音色 (mimo-v2.5-tts)", "声音克隆 (mimo-v2.5-tts-voiceclone)", "音色设计 (mimo-v2.5-tts-voicedesign)"};
                CloudThemeHelper.showSingleChoice(activity, "音色类型", "克隆需上传参考音频，设计需填描述词", mimoModes, mimoMode[0], idx -> {
                    if (idx < 0 || idx >= mimoModes.length) return;
                    mimoMode[0] = idx;
                    refreshSpMode.run();
                });
            });
        } else {
            if (!isHttp && cfg.providerType == CloudTtsProviderType.ALIBABA && cfg.model != null && cfg.model.trim().startsWith("qwen-audio-")) {
                Button aliEnrollBtn = CloudThemeHelper.createPillButton(activity, "上传音频一键复刻阿里云音色 (Qwen-Audio-TTS)", false);
                root.addView(aliEnrollBtn, lpMarginTop(activity, 8));
                aliEnrollBtn.setOnClickListener(v -> {
                    activeAliCfgRef = new WeakReference<>(cfg);
                    activeAliVoiceEditRef = new WeakReference<>(spVoiceEdit);
                    activeAliNameEditRef = new WeakReference<>(spNameEdit);
                    Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                    intent.setType("audio/*");
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/mpeg", "audio/wav", "audio/x-wav", "audio/mp3"});
                    activity.startActivityForResult(intent, REQ_PICK_ALI_CLONE_AUDIO);
                });
            }
            if (presets.length > 0) {
                root.addView(quickBtn, lpMarginTop(activity, 8));
                quickBtn.setOnClickListener(v -> {
                    java.util.List<CloudThemeHelper.Item> vItems = new java.util.ArrayList<>();
                    for (String pv : presets) {
                        vItems.add(new CloudThemeHelper.Item(voiceMenuLabel(cfg.providerType, pv)));
                    }
                    CloudThemeHelper.showActionList(activity, "选择音色", "共 " + presets.length + " 个预设音色", null, vItems, idx -> {
                        if (idx < 0 || idx >= presets.length) return;
                        String chosen = presets[idx];
                        spVoiceEdit.setText(chosen);
                        if (TextUtils.isEmpty(spNameEdit.getText().toString().trim())) {
                            spNameEdit.setText(chosen);
                        }
                    });
                });
            }
        }

        Button saveBtn = CloudThemeHelper.createPillButton(activity, "保存音色", true);
        root.addView(saveBtn, lpMarginTop(activity, 16));

        saveBtn.setOnClickListener(v -> {
            boolean curIsClone = isMimoSp && mimoMode[0] == 1;
            boolean curIsDesign = isMimoSp && mimoMode[0] == 2;
            String vName = spNameEdit.getText().toString().trim();
            String vId = curIsClone ? cloneHolder.referenceAudioBase64 : spVoiceEdit.getText().toString().trim();
            if (curIsClone && TextUtils.isEmpty(vId)) {
                Toast.makeText(activity, "请先选择 MP3 / WAV 参考音频", Toast.LENGTH_SHORT).show();
                return;
            }
            if (curIsDesign && TextUtils.isEmpty(vId)) {
                Toast.makeText(activity, "请填写音色设计描述词", Toast.LENGTH_SHORT).show();
                return;
            }
            if (TextUtils.isEmpty(vName)) {
                if (curIsClone && !TextUtils.isEmpty(cloneHolder.referenceAudioName)) {
                    int dot = cloneHolder.referenceAudioName.lastIndexOf('.');
                    vName = dot > 0 ? cloneHolder.referenceAudioName.substring(0, dot) : cloneHolder.referenceAudioName;
                } else if (!curIsClone && !TextUtils.isEmpty(vId)) {
                    vName = vId.length() > 24 ? vId.substring(0, 24) : vId;
                } else {
                    vName = engine.name;
                }
            }
            if (curIsDesign && !vId.startsWith("design:")) {
                vId = "design:" + vId;
            }
            try {
                Class<?> qc = Class.forName("Q6.c");
                List<Speaker> list = new ArrayList<>();
                Object existingList = qc.getMethod("z", String.class).invoke(null, engine.code);
                if (existingList instanceof List<?>) {
                    for (Object o : (List<?>) existingList) {
                        if (o instanceof Speaker) {
                            list.add((Speaker) o);
                        }
                    }
                }
                Speaker sp = existingSp != null ? existingSp : new Speaker();
                sp.group = engine.code;
                if (curIsClone) {
                    sp.code = sanitizeSpeakerCode(cloneHolder.referenceAudioName, engine.code + "_clone");
                } else if (curIsDesign) {
                    sp.code = sanitizeSpeakerCode(vName, engine.code + "_design");
                } else if (!TextUtils.isEmpty(vId)) {
                    sp.code = sanitizeSpeakerCode(vId, engine.code + "_sp");
                } else {
                    sp.code = sanitizeSpeakerCode(sp.code, engine.code + "_sp");
                }
                sp.name = vName;
                sp.param = vId;
                sp.locale = "zh-CN";
                if (sp.desc == null) sp.desc = "";
                if (sp.note == null) sp.note = "";
                if (sp.extendUI == null) sp.extendUI = "";
                if (sp.avatar == null) sp.avatar = "";
                if (existingSp == null || sp.sampleRate <= 0) {
                    sp.sampleRate = (cfg.providerType == CloudTtsProviderType.POLLY) ? 16000
                            : (cfg.providerType == CloudTtsProviderType.FISHAUDIO ? 44100 : 24000);
                }
                if (existingSp == null) {
                    sp.type = 1;
                    sp.speed = 1.0f;
                    sp.pitch = 1.0f;
                    sp.volume = 1.0f;
                }
                if (TextUtils.isEmpty(sp.id)) {
                    try {
                        Object computedId = qc.getMethod("B", Speaker.class).invoke(null, sp);
                        if (computedId instanceof String && !TextUtils.isEmpty((String) computedId)) {
                            sp.id = (String) computedId;
                        }
                    } catch (Throwable ignored) {}
                    if (TextUtils.isEmpty(sp.id)) {
                        sp.id = sp.code;
                    }
                }

                if (existingSp == null) {
                    boolean collision = true;
                    while (collision) {
                        collision = false;
                        for (Speaker sItem : list) {
                            if (sp.id.equals(sItem.id)) {
                                sp.id = sp.id + "_" + UUID.randomUUID().toString().substring(0, 4);
                                collision = true;
                                break;
                            }
                        }
                    }
                    list.add(sp);
                } else {
                    boolean replaced = false;
                    for (int i = 0; i < list.size(); i++) {
                        if (sp.id.equals(list.get(i).id)) {
                            list.set(i, sp);
                            replaced = true;
                            break;
                        }
                    }
                    if (!replaced) {
                        list.add(sp);
                    }
                }

                if (isHttp && !TextUtils.isEmpty(engine.url) && !engine.url.contains("<js>") && !engine.url.contains("@js:")) {
                    String fixedUrl = ensureHttpVoicePlaceholder(engine.url);
                    if (!fixedUrl.equals(engine.url)) {
                        engine.url = fixedUrl;
                        CloudTtsConfig.restoreEngines(java.util.Collections.singletonList(engine));
                    }
                }
                qc.getMethod("a0", String.class, List.class).invoke(null, engine.code, list);
                HostBridge.reloadSpeakerMap();
                HostBridge.reloadHostCaches();
                Object verified = qc.getMethod("z", String.class).invoke(null, engine.code);
                int realCount = (verified instanceof List<?>) ? ((List<?>) verified).size() : list.size();
                CloudTtsConfig.invalidateRuntimeEngineCache();
                Toast.makeText(activity, "已保存音色：" + vName + "（数据库共 " + realCount + " 个）", Toast.LENGTH_SHORT).show();
                if (onSaved != null) {
                    onSaved.run();
                }
                CloudThemeHelper.safeDismissDialog(dialog);
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                Toast.makeText(activity, "保存音色失败：" + cause.getMessage(), Toast.LENGTH_LONG).show();
            }
        });

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(root);
        dialog.setContentView(scroll);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            win.setGravity(Gravity.BOTTOM);
            win.setBackgroundDrawable(sheetBg(activity));
        }
        CloudThemeHelper.safeShowDialog(activity, dialog);
    }

    public static String ensureHttpVoicePlaceholder(String rawUrl) {
        if (TextUtils.isEmpty(rawUrl)) return rawUrl;
        String u = rawUrl.trim();
        if (u.contains("<js>") || u.contains("@js:")) return u;
        if (u.contains("{{voice}}")) {
            u = u.replace("{{voice}}", "{{voiceCode}}");
        }
        if (u.contains("{{voiceCode}}") || u.contains("voice=")) {
            return u;
        }
        int optIdx = u.indexOf(",{");
        if (optIdx > 0) {
            String base = u.substring(0, optIdx).trim();
            String suffix = u.substring(optIdx);
            return base + (base.contains("?") ? "&" : "?") + "voice={{voiceCode}}" + suffix;
        }
        return u + (u.contains("?") ? "&" : "?") + "voice={{voiceCode}}";
    }

    private static EditText addInput(Activity activity, LinearLayout parent, String label, String val, boolean password) {
        LinearLayout wrap = new LinearLayout(activity);
        wrap.setOrientation(LinearLayout.VERTICAL);

        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextSize(12);
        boolean night = isNight(activity);
        tv.setTextColor(Color.parseColor(night ? "#A0A0A0" : "#757575"));
        wrap.addView(tv);

        EditText et = new EditText(activity);
        et.setText(val != null ? val : "");
        et.setTextSize(14);
        et.setTextColor(Color.parseColor(night ? "#E8E8E8" : "#212121"));
        et.setBackground(inputBox(activity));
        et.setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11));
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        wrap.addView(et, lpMarginTop(activity, 6));
        parent.addView(wrap, lpMarginTop(activity, 12));
        return et;
    }

    private static Button makePillButton(Activity activity, String text, int bgColor, int fgColor) {
        Button btn = new Button(activity);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextSize(14);
        btn.setTextColor(fgColor);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bgColor);
        d.setCornerRadius(dp(activity, 20));
        btn.setBackground(d);
        return btn;
    }

    private static GradientDrawable roundedBoxColor(Activity activity, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(activity, 12));
        return d;
    }

    private static Button makePillButton(Activity activity, String text, String bgHex, String fgHex) {
        Button btn = new Button(activity);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(Color.parseColor(fgHex));
        btn.setBackground(roundedBox(activity, bgHex));
        btn.setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12));
        return btn;
    }

    private static boolean isNight(Activity activity) {
        return (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private static GradientDrawable sheetBg(Activity activity) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(isNight(activity) ? "#121212" : "#FAFAFA"));
        float r = dp(activity, 24);
        d.setCornerRadii(new float[] { r, r, r, r, 0, 0, 0, 0 });
        return d;
    }

    private static GradientDrawable inputBox(Activity activity) {
        boolean night = isNight(activity);
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(night ? "#222222" : "#F2F3F5"));
        d.setCornerRadius(dp(activity, 12));
        d.setStroke(dp(activity, 1), Color.parseColor(night ? "#3A3A3A" : "#D6D8DC"));
        return d;
    }

    private static GradientDrawable roundedBox(Activity activity, String hex) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(hex));
        d.setCornerRadius(dp(activity, 14));
        return d;
    }

    private static LinearLayout.LayoutParams lpMarginTop(Activity activity, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(activity, topDp);
        return lp;
    }

    private static int dp(Activity activity, int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }
}
