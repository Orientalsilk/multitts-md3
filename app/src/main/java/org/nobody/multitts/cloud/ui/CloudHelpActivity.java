package org.nobody.multitts.cloud.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.nobody.multitts.cloud.AppUpdateChecker;

/**
 * 统一 MD3 风格的新手友好「使用帮助」页面：
 * - 置顶「新手 3 分钟快速上手」
 * - 简洁介绍云端 AI、人物分析、多音字纠错、音质增强、WebDAV 备份
 * - 保留原版手势、角色正则、转发器接口与 [[PAUSE]] 等自定义标记
 * - 动态展示当前补丁版本（v72+）
 */
public class CloudHelpActivity extends Activity {

    public static void show(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        try {
            activity.startActivity(new Intent(activity, CloudHelpActivity.class));
        } catch (Throwable ignored) {}
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean isNight = CloudThemeHelper.isNight(this);

        Window win = getWindow();
        if (win != null) {
            win.setStatusBarColor(CloudThemeHelper.topBar(this));
            win.setNavigationBarColor(CloudThemeHelper.surface(this));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                View decor = win.getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (!isNight) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                decor.setSystemUiVisibility(flags);
            }
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(CloudThemeHelper.surface(this));
        root.setFitsSystemWindows(true);

        // Top Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(10), dp(14), dp(8));

        TextView back = new TextView(this);
        back.setText("←");
        back.setTextSize(20f);
        back.setGravity(Gravity.CENTER);
        back.setTextColor(CloudThemeHelper.onTopBar(this));
        GradientDrawable backBg = new GradientDrawable();
        backBg.setShape(GradientDrawable.OVAL);
        backBg.setColor(CloudThemeHelper.topBarActionBg(this));
        backBg.setStroke(dp(1), CloudThemeHelper.divider(this));
        back.setBackground(backBg);
        back.setElevation(dp(2));
        back.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        backLp.rightMargin = dp(10);
        topBar.addView(back, backLp);

        TextView title = new TextView(this);
        title.setText("使用帮助与新手指南");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(CloudThemeHelper.onTopBar(this));
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(topBar);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(6), dp(14), dp(24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        addSection(body, "一、新手 3 分钟快速上手",
                "1. 选声音（旁白 & 对话）：\n"
                        + "   • 主界面单击发音人 → 设为「旁白」主音色。\n"
                        + "   • 长按发音人头像/列表 → 设为「对话」音色，或编辑参数。\n"
                        + "   • 没有本地语音包时，可在「引擎管理」直接添加云端 AI 音色或内置免费 Edge 音色。\n\n"
                        + "2. 开启多角色自动配音：\n"
                        + "   • 先在「声音の池」勾选一批男女音色。\n"
                        + "   • 从侧边栏打开「智能人物分析」，导入 TXT/EPUB 前几章或粘贴文本，一键识别角色并写入分配表。\n"
                        + "   • 也可在分析页勾选「朗读时后台边读边静默分析」。\n\n"
                        + "3. 调音质与防错读：\n"
                        + "   • 侧边栏进「对话增强与诊断」，可按需开关「上下文情绪语速」「跨句对话记忆」「弱网自动降级本地兜底」。\n"
                        + "   • 遇到生僻人名/地名读错时，进「AI 多音字纠错」一键生成替换规则。");

        addSection(body, "二、新增核心功能速查",
                "• AI 模型与服务统一配置：\n"
                        + "  只需在「软件设置 → 智能听书与 AI 增强 → AI 模型与服务配置」填一次（或直接「引用已配云端引擎」），人物分析与多音字纠错自动共用，支持每行一个 Key 自动轮换。\n\n"
                        + "• 云端 AI 引擎与声音克隆：\n"
                        + "  引擎管理支持 智谱 GLM-TTS、Google Gemini、小米 MiMo、Fish Audio、阿里云百炼、OpenAI 及兼容接口（VoxCPM / Kokoro / GPT-SoVITS 等）、Azure、火山引擎与自定义 HTTP。阿里云百炼（qwen-audio-3.x）与 MiMo 支持上传 3~15 秒人声复刻。\n\n"
                        + "• 跨句对话记忆与情绪自适应：\n"
                        + "  自动过滤「表强调双引号」和「内心独白（心想/暗道）」，支持双人交替识别、章节标题自动重置记忆，并根据轻声/欢快/悲伤/紧张/疑问微调语速与云端语气。\n\n"
                        + "• WebDAV 与全量备份：\n"
                        + "  换机或重装前可在「软件设置」一键备份云端引擎、Key、排序与替换规则。");

        addSection(body, "三、基本操作与手势",
                "• 单击选择/取消主合成引擎；长按选择/取消对话合成引擎。\n"
                        + "• 按住发音人名称上下拖动排序，左右滑动删除。\n"
                        + "• 主界面列表顶部下拉可进入批量管理界面。\n"
                        + "• 侧边栏「导入数据」支持导入包含合法 config.yaml 的离线语音压缩包。");

        addSection(body, "四、转发器接口与自定义标记",
                "• HTTP 转发接口（需开启侧边栏「转发服务」）：\n"
                        + "  合成：http://localhost:8774/forward（参数 text, speed, volume, pitch, voice）\n"
                        + "  列表：http://localhost:8774/voices\n\n"
                        + "• 文本内嵌自定义控制标记：\n"
                        + "  [[PAUSE:1000]] 添加 1000ms 静音\n"
                        + "  [[SPEED:1.2]] / [[PITCH:1.2]] / [[VOLUME:1.2]] 局部倍率调节\n"
                        + "  对话引号内可用 <<角色名>> 手动指定当前说话人。\n\n"
                        + "• 防杀后台提示：\n"
                        + "  请在系统设置中关闭 MultiTTS 电池优化并允许后台自启动；崩溃或异常可去「查看日志」或「对话增强与诊断 → 实时合成诊断」排查。");

        addSection(body, "五、版本与更新渠道",
                "• 当前版本：" + AppUpdateChecker.getCurrentVersionDisplay(this) + "\n"
                        + "• 更新频道：https://t.me/multitts_updates\n"
                        + "• 检查更新：软件设置 → 关于 → 检查软件更新（支持同版本号覆盖/退回）。");

        setContentView(root);
    }

    private void addSection(LinearLayout parent, String titleText, String bodyText) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(CloudThemeHelper.card(this));
        bg.setStroke(dp(1), CloudThemeHelper.divider(this));
        card.setBackground(bg);
        card.setElevation(dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(titleText);
        tvTitle.setTextSize(15f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(CloudThemeHelper.primary(this));
        tvTitle.setPadding(0, 0, 0, dp(6));
        card.addView(tvTitle);

        TextView tvBody = new TextView(this);
        tvBody.setText(bodyText);
        tvBody.setTextSize(13f);
        tvBody.setLineSpacing(dp(3), 1.0f);
        tvBody.setTextColor(CloudThemeHelper.textPrimary(this));
        card.addView(tvBody);

        parent.addView(card);
    }
}
