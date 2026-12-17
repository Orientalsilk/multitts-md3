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
 * - 动态展示当前补丁版本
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
                        + "   • 长按发音人头像/列表 → 设为「对话」默认音色，或编辑参数。\n"
                        + "   • 没有本地语音包时，可在「引擎管理」添加云端 AI 音色，或直接启用内置免费直连引擎（EdgeV2 / 讯飞配音 / 火山翻译 / 百度 bdotts）。\n\n"
                        + "2. 开启多角色与按书分组：\n"
                        + "   • 先在「声音池」勾选一批男女音色，并设置当前在听小说书名（或开启「自动跟随阅读器书名」）。\n"
                        + "   • 从侧边栏打开「智能人物分析」，导入 TXT/EPUB/MD 或粘贴章节，一键提取人物并写入当前书目的《书名》+角色分组。\n"
                        + "   • 也可在「AI合成中枢」或分析页开启「朗读时后台边读边静默分析」，无需手动导入即可自动扩充角色库。\n\n"
                        + "3. 防杀后台与权限建议（小米/MIUI 等机型必看）：\n"
                        + "   • 若需自动切书：点「当前在听小说」→「去授权」，在系统「通知使用权」中开启 MultiTTS。\n"
                        + "   • 在系统应用管理中将 MultiTTS 省电策略设为「无限制」并允许自启动，锁屏听书不会中断。");

        addSection(body, "二、按书分组与自动跟随切书",
                "• 严格隔离不同小说：\n"
                        + "  分配表自动按《书名》+角色名归档，即使《楚臣》和《猛卒》有同名角色，音色也互不串台；支持单本书目一键「移动」或「清理/删除」。\n\n"
                        + "• 自动跟随阅读器书名：\n"
                        + "  支持开源阅读（Legado）、微信读书、番茄小说、起点读书、QQ阅读、掌阅、静读天下等主流阅读器；已硬性屏蔽音乐、视频、微信/QQ 等非阅读软件通知，不会误切。\n\n"
                        + "• 主动媒体同步：\n"
                        + "  每次朗读前与打开选书弹窗时自动向系统 MediaSession 拉取当前正在播报的小说书名；如需临时锁定某本书，取消勾选「自动跟随阅读器书名」即可。");

        addSection(body, "三、内置直连与 10 大云端 AI 引擎",
                "• 纯 Java 并发直连通道（绕过宿主排队锁，不拦截本地离线音色）：\n"
                        + "  已内置 EdgeV2、讯飞配音（xfpeiyin）、火山翻译（volctranslate）、百度在线（bdotts）四条并发直连通道，支持与本地离线旁白并发预取、零等待无缝切换。\n\n"
                        + "• 10 大云端 AI 引擎与声音复刻：\n"
                        + "  支持 OpenAI、OpenAI 兼容接口（VoxCPM / CosyVoice / GPT-SoVITS 等）、Google Gemini TTS、Xiaomi MiMo、Fish Audio、Azure Speech、阿里云百炼 DashScope、Amazon Polly、火山引擎、智谱 GLM-TTS。\n"
                        + "  在「软件设置 → 智能听书与 AI 增强 → AI 模型与服务配置」填一次 Key（支持多行自动轮询），人物分析与多音字纠错自动共用。");

        addSection(body, "四、对话增强、防卡死保护与角色库治理",
                "• 通用称谓归一、呼语反转与防粘连：\n"
                        + "  支持通用词根称谓双向归一（如「清阳」↔「清阳郡主」「沈漾」↔「沈漾参军」），并泛化识别台词开头的官职/敬称呼语（如「姚宫使」「云道长」「赵织造」「陈副使」），避免把对方称呼误绑给说话人；自动剥离「哂然/苦涩/也不/看向」等粘连词并拦截常见错字说动词。\n\n"
                        + "• 分级落库、双层性别纠偏与只读体检：\n"
                        + "  临时角色出现 3 次才自动入库，「疤脸汉子」「太监」「侍卫」等泛指路人仅保留在内存临时池，防止角色库膨胀；多处语境线索累计后自动纠正性别（绝不改动手动条目）。「智能人物分析 → 体检清理」支持一键清理脏词，并对疑似重复与空/失效音色提供只读核对提示（不会自动删除）；页面顶部「已有角色」显示真实条数。\n\n"
                        + "• 回调看门狗、超时软冷却与音质控制：\n"
                        + "  合成回调已加入终态去重与 15 秒无新音频看门狗，防止异常卡死（流式长句持续出声自动续期）；引擎单次超时后进入 20 秒软冷却并在新角色分配时自动降权避让（不影响已锁定音色）。每个角色支持独立音量、Sonic 变速不变调、首尾静音压缩与防削波保护。\n\n"
                        + "• 诊断报告关键指标：\n"
                        + "  「诊断日志」新增「通用对话回退」占比与「看门狗放行」计数，配合各引擎耗时分布（均值/P95）可快速定位误判、慢引擎或异常放行。");

        addSection(body, "五、基本手势、多音字与转发器接口",
                "• 基本手势：单击设旁白、长按设对话、按住名称拖动排序、左/右滑删除、顶部下拉批量管理。\n"
                        + "• AI 多音字纠错：在侧边栏「AI 多音字纠错」一键提取生僻人名/地名并生成替换规则，支持一键复制给 Legado。\n"
                        + "• WebDAV 备份：支持在「软件设置」一键备份/恢复云端引擎、Key、排序与替换规则。\n"
                        + "• HTTP 转发器：开启「转发服务」后可用 http://localhost:8774/forward 与 /voices；文本支持 [[PAUSE:1000]]、[[SPEED:1.2]]、[[PITCH:1.2]] 及 <<角色名>> 强制指定。");

        addSection(body, "六、版本与更新渠道",
                "• 当前版本：" + AppUpdateChecker.getCurrentVersionDisplay(this) + "\n"
                        + "• 更新频道：https://t.me/multitts_updates\n"
                        + "• 检查更新：软件设置 → 关于 → 检查软件更新（支持小数版本如 V75.1，下载中支持随时取消）。");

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
