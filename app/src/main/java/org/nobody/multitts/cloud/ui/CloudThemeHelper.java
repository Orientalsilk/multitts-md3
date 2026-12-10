package org.nobody.multitts.cloud.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.widget.PopupMenu;
import android.widget.Toast;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 统一 Material 3 护眼高对比配色与组件工厂（与原生 res/values/colors.xml 100% 同步）：
 * 浅色：冷雾灰衬底 (#E3E9EB) + 纯白锐利描边卡片 (#FFFFFF / #BAC7CA) + 矿石青 (#006B6F)
 * 深色：深岩灰衬底 (#101415) + 深炭灰卡片 (#1A2022 / #2C3538) + 柔矿青 (#76D1D4)
 */
public final class CloudThemeHelper {

    private CloudThemeHelper() {}

    public static boolean isNight(Context ctx) {
        if (ctx == null) return false;
        return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    public static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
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
        return Color.parseColor(isNight(ctx) ? "#101415" : "#E3E9EB");
    }

    public static int card(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#1A2022" : "#FFFFFF");
    }

    public static int cardHigh(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#252D30" : "#D5DEE0");
    }

    public static int primary(Context ctx) {
        return Color.parseColor(isNight(ctx) ? "#76D1D4" : "#006B6F");
    }

    public static int onPrimary(Context ctx) {
        return isNight(ctx) ? 0xFF003738 : 0xFFFFFFFF;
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
        return Color.parseColor(isNight(ctx) ? "#2C3538" : "#BAC7CA");
    }

    public static LinearLayout createCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = dp(ctx, 14);
        card.setPadding(p, p, p, p);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(card(ctx));
        bg.setCornerRadius(dp(ctx, 14));
        bg.setStroke(dp(ctx, 1), divider(ctx));
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 10);
        card.setLayoutParams(lp);
        return card;
    }

    public static TextView createSectionTitle(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(primary(ctx));
        tv.setPadding(0, 0, 0, dp(ctx, 6));
        return tv;
    }

    public static EditText createInput(Context ctx, String hint, String value, int minLines) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setText(value != null ? value : "");
        et.setTextColor(textPrimary(ctx));
        et.setHintTextColor(textSecondary(ctx));
        et.setTextSize(13.5f);
        if (minLines > 1) {
            et.setMinLines(minLines);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setSingleLine(true);
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(surface(ctx));
        bg.setCornerRadius(dp(ctx, 10));
        bg.setStroke(dp(ctx, 1), divider(ctx));
        et.setBackground(bg);
        int p = dp(ctx, 10);
        et.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 8);
        et.setLayoutParams(lp);
        return et;
    }

    public static Button createPillButton(Context ctx, String text, boolean primaryBtn) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13f);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setTextColor(primaryBtn ? onPrimary(ctx) : onPrimaryContainer(ctx));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(primaryBtn ? primary(ctx) : primaryContainer(ctx));
        bg.setCornerRadius(dp(ctx, 20));
        b.setBackground(bg);
        b.setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8));
        return b;
    }

    public static Dialog createMd3Dialog(Activity activity, View contentView) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(contentView);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int w = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.94f);
            win.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        return dialog;
    }

    public static LinearLayout createDialogShell(Context ctx, String title, View rightAction) {
        LinearLayout outer = new LinearLayout(ctx);
        outer.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable shellBg = new GradientDrawable();
        shellBg.setColor(surface(ctx));
        shellBg.setCornerRadius(dp(ctx, 20));
        shellBg.setStroke(dp(ctx, 1), divider(ctx));
        outer.setBackground(shellBg);
        int p = dp(ctx, 16);
        outer.setPadding(p, p, p, p);

        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = dp(ctx, 12);
        topRow.setLayoutParams(topLp);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextSize(17.5f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleTv.setTextColor(textPrimary(ctx));
        topRow.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (rightAction != null) {
            topRow.addView(rightAction);
        }
        outer.addView(topRow);
        return outer;
    }

    public static boolean isActivityAlive(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    public static boolean isContextAlive(Context ctx) {
        if (ctx == null) return false;
        if (ctx instanceof Activity) {
            return isActivityAlive((Activity) ctx);
        }
        return true;
    }

    public static void safeRunOnUi(Activity activity, Runnable action) {
        if (!isActivityAlive(activity) || action == null) return;
        activity.runOnUiThread(() -> {
            if (isActivityAlive(activity)) {
                action.run();
            }
        });
    }

    public static void safeShowDialog(Activity activity, Dialog dialog) {
        if (!isActivityAlive(activity) || dialog == null) return;
        try {
            if (!dialog.isShowing()) {
                dialog.show();
            }
        } catch (Throwable ignored) {}
    }

    public static void safeDismissDialog(Dialog dialog) {
        if (dialog == null) return;
        try {
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        } catch (Throwable ignored) {}
    }

    public static AlertDialog safeShowAlert(Activity activity, AlertDialog.Builder builder) {
        if (!isActivityAlive(activity) || builder == null) return null;
        try {
            return builder.show();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void safeShowPopup(Activity activity, PopupMenu menu) {
        if (!isActivityAlive(activity) || menu == null) return;
        try {
            menu.show();
        } catch (Throwable ignored) {}
    }

    public static void safeToast(Context ctx, String msg, int duration) {
        if (!isContextAlive(ctx) || msg == null) return;
        try {
            Toast.makeText(ctx, msg, duration).show();
        } catch (Throwable ignored) {}
    }
}
