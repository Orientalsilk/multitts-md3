package org.nobody.multitts.cloud.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;

/**
 * V60 统一 Material 3 护眼高对比配色规范（与原生 res/values/colors.xml 100% 同步）：
 * 浅色：冷雾灰衬底 (#EAEFF0) + 纯白锐利描边卡片 (#FFFFFF / #CFD8DA) + 矿石青 (#006B6F)
 * 深色：深岩灰衬底 (#101415) + 深炭灰卡片 (#1A2022 / #2C3538) + 柔矿青 (#76D1D4)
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
        return Color.parseColor(isNight(ctx) ? "#101415" : "#EAEFF0");
    }

    public static int card(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#1A2022" : "#FFFFFF");
    }

    public static int cardHigh(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#252D30" : "#DCE3E5");
    }

    public static int primary(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#76D1D4" : "#006B6F");
    }

    public static int primaryContainer(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#143A3D" : "#CBE5E6");
    }

    public static int onPrimaryContainer(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#BCEBEB" : "#003D40");
    }

    public static int errorContainer(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#4D2422" : "#FDECEA");
    }

    public static int onErrorContainer(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#F5B8B3" : "#B3261E");
    }

    public static int textPrimary(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#E4EAEB" : "#151B1C");
    }

    public static int textSecondary(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#98A4A6" : "#536062");
    }

    public static int divider(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#2C3538" : "#CFD8DA");
    }
}
