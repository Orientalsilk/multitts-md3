package org.nobody.multitts.cloud.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;

/**
 * 统一 MD3 主题色板：优先读取 Android 12+ 系统莫奈动态取色，
 * 其余系统对齐 MultiTTS 原生青色 (Teal) 基调，保证整体视觉一致、无补丁割裂感。
 */
public final class CloudThemeHelper {

    private CloudThemeHelper() {}

    public static boolean isNight(Context ctx) {
        if (ctx == null) return false;
        return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    public static int surface(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#111414" : "#F4F7F7");
    }

    public static int card(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#1B1F1F" : "#FFFFFF");
    }

    public static int cardHigh(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#252B2B" : "#E8EEEE");
    }

    public static int primary(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31 && ctx != null) {
            try {
                return ctx.getColor(isNight(ctx)
                        ? android.R.color.system_accent1_200
                        : android.R.color.system_accent1_600);
            } catch (Throwable ignored) {}
        }
        return Color.parseColor(isNight(ctx) ? "#80CBC4" : "#00696C");
    }

    public static int primaryContainer(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31 && ctx != null) {
            try {
                return ctx.getColor(isNight(ctx)
                        ? android.R.color.system_accent1_800
                        : android.R.color.system_accent1_100);
            } catch (Throwable ignored) {}
        }
        return Color.parseColor(isNight(ctx) ? "#14383A" : "#DCEFEF");
    }

    public static int onPrimaryContainer(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31 && ctx != null) {
            try {
                return ctx.getColor(isNight(ctx)
                        ? android.R.color.system_accent1_100
                        : android.R.color.system_accent1_900);
            } catch (Throwable ignored) {}
        }
        return Color.parseColor(isNight(ctx) ? "#B2DFDB" : "#004D4F");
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

    public static int okColor(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#81C784" : "#2E7D32");
    }

    public static int warnColor(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#FFB74D" : "#EF6C00");
    }
}
