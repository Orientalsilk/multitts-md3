package org.nobody.multitts.cloud.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;

/**
 * 统一 Material 3 极简青色系规范（与原生界面 res/values/colors.xml 100% 同步）：
 * 浅色：柔和雾白底 (#F5F7F7) + 纯白描边卡片 (#FFFFFF / #DCE3E3) + 克制青色 (#00696C)
 * 深色：深岩灰底 (#111414) + 深炭灰卡片 (#1B1F1F / #2B3131) + 柔青色 (#80CBC4)
 */
public final class CloudThemeHelper {

    private CloudThemeHelper() {}

    public static boolean isNight(Context ctx) {
        if (ctx == null) return false;
        return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    public static int topBar(Context ctx) {
        return surface(ctx);
    }

    public static int onTopBar(Context ctx) {
        return textPrimary(ctx);
    }

    public static int topBarActionBg(Context ctx) {
        return card(ctx);
    }

    public static int surface(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#111414" : "#F5F7F7");
    }

    public static int card(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#1B1F1F" : "#FFFFFF");
    }

    public static int cardHigh(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#252B2B" : "#E8EEEE");
    }

    public static int primary(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#80CBC4" : "#00696C");
    }

    public static int primaryContainer(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#14383A" : "#DCEFEF");
    }

    public static int onPrimaryContainer(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#B2DFDB" : "#004D54");
    }

    public static int errorContainer(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#4D2422" : "#FDECEA");
    }

    public static int onErrorContainer(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#F5B8B3" : "#B3261E");
    }

    public static int textPrimary(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#E6EAEA" : "#191C1C");
    }

    public static int textSecondary(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#9EA7A7" : "#5F6B6B");
    }

    public static int divider(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#2B3131" : "#DCE3E3");
    }
}
