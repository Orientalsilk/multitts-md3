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
 * - 置顶「30 秒快速上手」，直接对应新版按钮名称与操作路径
 * - 把高频听书、懒人预设、常见问题放前面，进阶功能收在底部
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
        title.setText("使用帮助（新手版）");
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

        addSection(body, "一、30 秒快速上手（照着点 3 步就能听）",
                "第 1 步：选个好听的声音\n"
                        + "• 主界面点一下发音人 → 设为「旁白」声音。\n"
                        + "• 长按发音人 → 设为「对话」默认声音。\n"
                        + "• 宿主在线引擎需导入 .yaml 音色配置；也可以去侧边栏「引擎管理」顶部的「主流平台一键接入」卡片，选平台填入自己的 API Key 即用。\n\n"
                        + "第 2 步：一键补齐配置\n"
                        + "• 首次使用打开「AI合成中枢」，点青绿色的「自动配置并开始」；完成首次向导后，入口在「高级与维护 → 补全模板」。\n"
                        + "• 它会自动帮你把声音池和基础角色规则补齐，不用自己一条条建。\n\n"
                        + "第 3 步：打开阅读软件直接听\n"
                        + "• 去 Legado / 微信读书 / 番茄 / 起点等软件点朗读即可。\n"
                        + "• 想听第一人称小说更自然？点「当前在听小说」→「「我」的声音（第一人称）」，给主角选一个固定声音。");

        addSection(body, "二、三种模式怎么选？（不用自己调参数）",
                "在「AI合成中枢 → 一键模式预设」里点一下就能切换：\n\n"
                        + "• 均衡推荐（默认）：音质、对话连贯和弱网稳定性都照顾到了，不知道选啥就用它。\n"
                        + "• 省流快读：关掉后台 AI 和情绪分析，出声更快、最省流量，适合老手机或通勤弱网。\n"
                        + "• 稳定高质：优先保住云端好听的声音，不轻易切回本地离线音色，适合家里 Wi-Fi 听书。");

        addSection(body, "三、多角色听书 & 换书不串台",
                "• 给整本书自动配声音（全本本地预扫）：\n"
                        + "  在「声音池 → 音色元数据校对 → YAML词典」点「导入图书分析人物」，扫完全书会弹出结果，点「写入本书分配表」即可；默认只对这本书生效。\n"
                        + "• 导入外部书本人物表：\n"
                        + "  同一菜单点「导入书本人物表」，会先问「导入到哪本书」，再决定只写本书还是同时写全局；支持 aliases 别名合并（如 中年妇女/娘 → 贾蓉）与指定分组/音色。\n"
                        + "• 多本书同一个角色名（都有「张三」）：\n"
                        + "  互不影响——分配表按《书名》分开存；全局「角色管理」只放通用模板，不要再往里堆具体书里的人物。\n"
                        + "• 角色名里带 * ? [ ] 这类符号：\n"
                        + "  系统写入前会自动清掉；老的坏规则在启动时会自动修好，不用手动删。\n"
                        + "• 觉得某个角色声音不好听：\n"
                        + "  在分析结果里点「同性换」，马上换一个同性别音色，不用自己翻列表。\n"
                        + "• 看好几本书怕角色重名串台：\n"
                        + "  软件会自动按《书名》把角色分开存。想让它跟着阅读器自动切书，点「当前在听小说」→「去授权」，给 MultiTTS 打开「通知使用权」就行；想锁定某本书，关掉「自动跟随阅读器书名」即可。\n"
                        + "• 锁屏容易断？\n"
                        + "  在手机系统设置里把 MultiTTS 的省电策略改成「无限制」，并允许自启动。");

        addSection(body, "四、不小心点错了怎么办？（随时能撤销）",
                "平时常用的维护功能都收在「AI合成中枢 → 高级与维护」里（默认折叠，不挡眼睛）：\n\n"
                        + "• 清理与重置：\n"
                        + "  想重来时，可以分别清空声音池、全部分配表或角色管理。清空前软件会自动在本地存一份快照。\n"
                        + "• 撤销上次清空：\n"
                        + "  真删错了不用慌，再打开「清理与重置」，点顶部的「撤销上次清空」就能把刚才的数据恢复回来。\n"
                        + "• 缓存清理：\n"
                        + "  空间紧张或听着不对劲时，点这里清一下本地音频缓存。\n"
                        + "• 恢复被停用的引擎：\n"
                        + "  某个引擎连着失败后会被临时暂停；网络好了以后，去引擎页点「恢复被停用的引擎」就能马上重新用。");

        addSection(body, "五、常见问题速查",
                "• 问：点朗读没声音 / 一直转圈？\n"
                        + "  答：打开「高级与维护 → 实时合成诊断」看一眼是不是引擎超时或被停用；切到「省流快读」通常立刻能出声。\n\n"
                        + "• 问：某个角色男女声音搞反了？\n"
                        + "  答：在「智能人物分析」里找到该角色点「同性换」或手动重选一次；手动改过的条目不会被自动覆盖。\n\n"
                        + "• 问：声音池是空的，点补全还是没反应？\n"
                        + "  答：弹窗如果问「保留旧库」还是「清空残留并重建」，直接选「清空残留并重建」就会重新生成。\n\n"
                        + "• 问：为什么角色名后面不显示一长串英文 ID 了？\n"
                        + "  答：新版已经把难懂的内部 ID 藏起来了，直接看「[分组] 音色名」更清爽。");

        addSection(body, "六、进阶功能与原版手势（老玩家看这里）",
                "• 自定义 YAML / ZIP 音色词典：在「声音池 → 音色元数据校对 → YAML词典 → 从文件导入 (.yaml / .zip)」导入离线或在线音色元数据，支持 gender / age / tags / base_group 以及自定义角色分组 groups（如 男主 / 女主 / 女性中年 / 男性老年）。\n"
                        + "• 自动打标优化：仅对可采样的云端音色发起试听探针，非云端/离线音色自动跳过，避免白占配额。\n"
                        + "• 常用手势：单击设旁白、长按设对话、按住名称拖动排序、左右滑删除、下拉批量管理。\n"
                        + "• AI 多音字纠错：侧边栏打开后可自动提取生僻人名/地名生成替换词，还能一键复制给 Legado。\n"
                        + "• 导入 / 导出 & WebDAV 备份：换手机前把引擎、Key、排序和规则备份一份，新手机一键恢复。\n"
                        + "• 自定义标记与转发接口：开启「转发服务」后可用 http://localhost:8774/forward；文本支持 [[PAUSE:1000]]、[[SPEED:1.2]]、[[PITCH:1.2]] 和 <<角色名>>。");

        addSection(body, "七、版本与更新",
                "• 当前版本：" + AppUpdateChecker.getCurrentVersionDisplay(this) + "\n"
                        + "• 更新频道：https://t.me/multitts_updates\n"
                        + "• 检查更新：软件设置 → 关于 → 检查软件更新（下载中可随时取消）。");

        setContentView(root);
        CloudThemeHelper.applyEdgeToEdgeInsets(this, root, topBar);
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
        tvBody.setLineSpacing(dp(4), 1.0f);
        tvBody.setTextColor(CloudThemeHelper.textPrimary(this));
        card.addView(tvBody);

        parent.addView(card);
    }
}
