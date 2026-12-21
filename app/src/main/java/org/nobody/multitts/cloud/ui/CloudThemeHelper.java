package org.nobody.multitts.cloud.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.UiModeManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Build;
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
import android.view.WindowManager;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 统一 Material 3 护眼高对比配色与组件工厂（与原生 res/values/colors.xml 100% 同步）：
 * 浅色：冷雾灰衬底 (#E3E9EB) + 纯白锐利描边卡片 (#FFFFFF / #BAC7CA) + 矿石青 (#006B6F)
 * 深色：深岩灰衬底 (#101415) + 深炭灰卡片 (#1A2022 / #2C3538) + 柔矿青 (#76D1D4)
 */
public final class CloudThemeHelper {

    private CloudThemeHelper() {}

    private static final String PREFS_THEME = "cloud_theme_prefs";
    private static final String KEY_NIGHT_MODE = "night_mode"; // 0=跟随系统, 1=浅色, 2=深色

    public static int getSavedNightMode(Context ctx) {
        if (ctx == null) return 0;
        try {
            return ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_THEME, Context.MODE_PRIVATE)
                    .getInt(KEY_NIGHT_MODE, 0);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static boolean isNight(Context ctx) {
        if (ctx == null) return false;
        int saved = getSavedNightMode(ctx);
        if (saved == 1) return false;
        if (saved == 2) return true;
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
            // 输入法弹出时收缩窗口，避免 MIUI/OriginOS 上键盘盖住 Base URL 输入框
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED);
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int w = (int) (screenW * 0.94f);
            int maxW = dp(activity, 560);   // 平板/折叠屏不要拉成一条超宽横条
            if (w > maxW && maxW < screenW) w = maxW;
            win.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        return dialog;
    }

    /**
     * Android 15（targetSdk 35）起强制 edge-to-edge：setStatusBarColor 变成空操作。
     * 这里把状态栏/导航栏设为透明，并给顶栏和根布局补 Insets，保证标题栏颜色铺进状态栏、内容不被手势条压住。
     * 低版本保持原有 setStatusBarColor 行为，不动。真实逻辑放在嵌套类里，避免老系统校验 WindowInsets.Type。
     */
    public static void applyEdgeToEdgeInsets(Activity activity, View root, View topBar) {
        if (activity == null || root == null) return;
        if (android.os.Build.VERSION.SDK_INT < 35) return;
        try {
            EdgeToEdge.apply(activity, root, topBar);
        } catch (Throwable ignored) {}
    }

    private static final class EdgeToEdge {
        static void apply(final Activity activity, final View root, final View topBar) {
            final Window win = activity.getWindow();
            if (win == null) return;
            win.setStatusBarColor(Color.TRANSPARENT);
            win.setNavigationBarColor(Color.TRANSPARENT);
            root.setFitsSystemWindows(false);

            final int rootTop = root.getPaddingTop();
            final int rootLeft = root.getPaddingLeft();
            final int rootRight = root.getPaddingRight();
            final int rootBottom = root.getPaddingBottom();
            final int[] topBarBase = topBar == null ? null : new int[]{
                    topBar.getPaddingLeft(), topBar.getPaddingTop(),
                    topBar.getPaddingRight(), topBar.getPaddingBottom()};

            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(rootLeft + bars.left, rootTop, rootRight + bars.right, rootBottom + bars.bottom);
                if (topBar != null && topBarBase != null) {
                    topBar.setPadding(topBarBase[0], topBarBase[1] + bars.top,
                            topBarBase[2], topBarBase[3]);
                }
                return insets;
            });
            root.requestApplyInsets();
        }
    }

    /** Android 13+ 通知权限：不申请的话前台服务通知会被系统静默隐藏，用户以为引擎没在跑。 */
    public static void ensureNotificationPermission(Activity activity) {
        if (activity == null || android.os.Build.VERSION.SDK_INT < 33) return;
        try {
            if (activity.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
            activity.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 0x9A01);
        } catch (Throwable ignored) {}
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

    /**
     * 统一 MD3 单选列表弹窗：卡片式行 + 涟漪 + 右侧箭头，长列表自动滚动。
     * 用于替代原生 AlertDialog.setItems（原生白底黑字、无分隔、完全不像可点）。
     */
    public static Dialog showChoiceDialog(final Activity activity, String title, String subtitle,
                                          final String[] labels,
                                          final android.content.DialogInterface.OnClickListener listener) {
        if (!isActivityAlive(activity) || labels == null || labels.length == 0) return null;
        LinearLayout outer = createDialogShell(activity, title, null);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView st = new TextView(activity);
            st.setText(subtitle);
            st.setTextSize(12.5f);
            st.setTextColor(textSecondary(activity));
            st.setPadding(0, 0, 0, dp(activity, 10));
            outer.addView(st);
        }

        final Dialog dialog = createMd3Dialog(activity, outer);

        ScrollView sv = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            body.addView(createChoiceRow(activity, labels[i], v -> {
                safeDismissDialog(dialog);
                if (listener != null) listener.onClick(dialog, idx);
            }));
        }

        int maxH = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.6f);
        outer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        Button cancel = createPillButton(activity, "取消", false);
        cancel.setOnClickListener(v -> safeDismissDialog(dialog));
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cancelLp.topMargin = dp(activity, 12);
        outer.addView(cancel, cancelLp);

        safeShowDialog(activity, dialog);
        return dialog;
    }

    /** 单选行：文字自适应换行，右侧「›」提示可点，整行涟漪。 */
    public static View createChoiceRow(Context ctx, String label, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int hp = dp(ctx, 14);
        int vp = dp(ctx, 12);
        row.setPadding(hp, vp, hp, vp);
        row.setClickable(true);
        row.setFocusable(true);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(card(ctx));
        bg.setCornerRadius(dp(ctx, 14));
        bg.setStroke(dp(ctx, 1), divider(ctx));

        GradientDrawable mask = new GradientDrawable();
        mask.setColor(android.graphics.Color.WHITE);
        mask.setCornerRadius(dp(ctx, 14));
        row.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((primary(ctx) & 0x00FFFFFF) | 0x33000000),
                bg, mask));

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(14f);
        tv.setTextColor(textPrimary(ctx));
        tv.setLineSpacing(dp(ctx, 2), 1f);
        tv.setMaxLines(4);
        row.addView(tv, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView chevron = new TextView(ctx);
        chevron.setText("›");
        chevron.setTextSize(20f);
        chevron.setTextColor(textSecondary(ctx));
        chevron.setPadding(dp(ctx, 8), 0, 0, 0);
        row.addView(chevron);

        row.setOnClickListener(onClick);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 9);
        row.setLayoutParams(lp);
        return row;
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

    public static String getNightModeChipLabel(Context ctx) {
        int m = getSavedNightMode(ctx);
        if (m == 1) return "☀ 浅色";
        if (m == 2) return "🌙 深色";
        return "🌓 自动";
    }

    private static java.lang.ref.WeakReference<Activity> sMainActivityRef;
    private static volatile String sLastNightDiag = "";

    public static void applySavedNightMode(Context ctx) {
        if (ctx == null) return;
        if (ctx instanceof Activity) {
            sMainActivityRef = new java.lang.ref.WeakReference<>((Activity) ctx);
        }
        int saved = getSavedNightMode(ctx);
        if (saved == 0) return;
        applyNightModeInternal(ctx, saved, false);
    }

    public static void applyNightMode(Context ctx, int mode) {
        if (ctx == null) return;
        try {
            ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_THEME, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(KEY_NIGHT_MODE, mode)
                    .apply();
        } catch (Throwable ignored) {}
        applyNightModeInternal(ctx, mode, true);
    }

    private static void applyNightModeInternal(Context ctx, int mode, boolean interactive) {
        // mode: 0=跟随系统(-1), 1=浅色(1), 2=深色(2)
        int appCompatMode = -1;
        if (mode == 1) appCompatMode = 1;
        else if (mode == 2) appCompatMode = 2;

        boolean applied = invokeAppCompatSetDefaultNightMode(ctx, appCompatMode, interactive);
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                UiModeManager um = (UiModeManager) ctx.getSystemService(Context.UI_MODE_SERVICE);
                if (um != null) {
                    int sysMode = UiModeManager.MODE_NIGHT_AUTO;
                    if (mode == 1) sysMode = UiModeManager.MODE_NIGHT_NO;
                    else if (mode == 2) sysMode = UiModeManager.MODE_NIGHT_YES;
                    um.setApplicationNightMode(sysMode);
                    applied = true;
                }
            } catch (Throwable ignored) {}
        }
        if (interactive && !applied) {
            safeToast(ctx, "已保存主题偏好（" + sLastNightDiag + "）", Toast.LENGTH_LONG);
        }
    }

    private static boolean invokeAppCompatSetDefaultNightMode(Context ctx, int appCompatMode, boolean allowRestart) {
        try {
            // 1. 先尝试未混淆的 AppCompatDelegate
            try {
                Class<?> cls = Class.forName("androidx.appcompat.app.AppCompatDelegate");
                java.lang.reflect.Method m = cls.getMethod("setDefaultNightMode", int.class);
                m.invoke(null, appCompatMode);
                return true;
            } catch (Throwable ignored) {}

            // 2. 从宿主 AppCompatActivity（如 MainActivity/SettingActivity 的父类 Lh/m）提取混淆后的 AppCompatDelegate
            Activity act = null;
            Context c = ctx;
            while (c instanceof ContextWrapper && !(c instanceof Activity)) {
                c = ((ContextWrapper) c).getBaseContext();
            }
            if (c instanceof Activity) act = (Activity) c;
            Class<?> actCls = act != null ? act.getClass() : Class.forName("org.nobody.multitts.ui.main.MainActivity");
            Object delegateObj = null;
            sLastNightDiag = "init";
            for (Class<?> sup = actCls; sup != null && sup != Activity.class; sup = sup.getSuperclass()) {
                try {
                    for (java.lang.reflect.Field f : sup.getDeclaredFields()) {
                        try {
                            Class<?> ft = f.getType();
                            if (ft.isPrimitive() || ft.getName().startsWith("android.") || ft.getName().startsWith("java.")) {
                                continue;
                            }
                            java.lang.reflect.Method target = findSetDefaultNightModeMethod(ft);
                            if (target != null) {
                                target.setAccessible(true);
                                target.invoke(null, appCompatMode);
                                if (allowRestart) restartForNightMode(act);
                                return true;
                            }
                            if (act != null && delegateObj == null) {
                                f.setAccessible(true);
                                Object val = f.get(act);
                                if (val != null && val.getClass().getSuperclass() != Object.class && ft.isAssignableFrom(val.getClass())) {
                                    delegateObj = val;
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                } catch (Throwable ignored) {}
                try {
                    for (java.lang.reflect.Method gm : sup.getDeclaredMethods()) {
                        try {
                            if (gm.getParameterTypes().length == 0) {
                                Class<?> rt = gm.getReturnType();
                                if (!rt.isPrimitive() && !rt.getName().startsWith("android.") && !rt.getName().startsWith("java.")) {
                                    java.lang.reflect.Method target = findSetDefaultNightModeMethod(rt);
                                    if (target != null) {
                                        target.setAccessible(true);
                                        target.invoke(null, appCompatMode);
                                        restartForNightMode(act);
                                        return true;
                                    }
                                    if (act != null && delegateObj == null) {
                                        gm.setAccessible(true);
                                        Object val = gm.invoke(act);
                                        if (val != null && val.getClass().getSuperclass() != Object.class && rt.isAssignableFrom(val.getClass())) {
                                            delegateObj = val;
                                        }
                                    }
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                } catch (Throwable ignored) {}
            }

            sLastNightDiag = "del=" + (delegateObj == null ? "null" : delegateObj.getClass().getName());
            // 3. 若 R8 把 setDefaultNightMode 抹掉了，尝试直接修改 AppCompatDelegate 的非 final 字段 sDefaultNightMode / mLocalNightMode
            if (delegateObj != null) {
                boolean patched = false;
                Class<?>[] clsCandidates = { delegateObj.getClass().getSuperclass(), delegateObj.getClass() };
                for (Class<?> baseCls : clsCandidates) {
                    if (baseCls == null || baseCls == Object.class) continue;
                    try {
                        for (java.lang.reflect.Field sf : baseCls.getDeclaredFields()) {
                            try {
                                int mod = sf.getModifiers();
                                if (java.lang.reflect.Modifier.isStatic(mod)
                                        && sf.getType() == int.class) {
                                    sf.setAccessible(true);
                                    int cur = sf.getInt(null);
                                    if ((cur == -100 || cur == -1 || cur == 1 || cur == 2) && cur != appCompatMode) {
                                        sf.setInt(null, appCompatMode);
                                        patched = true;
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    } catch (Throwable ignored) {}
                }
                try {
                    for (java.lang.reflect.Field df : delegateObj.getClass().getDeclaredFields()) {
                        try {
                            int mod = df.getModifiers();
                            if (!java.lang.reflect.Modifier.isStatic(mod)
                                    && df.getType() == int.class) {
                                df.setAccessible(true);
                                int cur = df.getInt(delegateObj);
                                if ((cur == -100 || cur == -1 || cur == 1 || cur == 2) && cur != appCompatMode) {
                                    df.setInt(delegateObj, appCompatMode);
                                    patched = true;
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                } catch (Throwable ignored) {}
                if (patched) {
                    if (allowRestart) restartForNightMode(act);
                    return true;
                }
            }
        } catch (Throwable t) {
            sLastNightDiag = "err=" + t.getClass().getSimpleName() + ":" + t.getMessage();
        }
        return false;
    }

    private static void restartForNightMode(Activity act) {
        Activity mainAct = sMainActivityRef != null ? sMainActivityRef.get() : null;
        if (isActivityAlive(mainAct) && mainAct != act) {
            try { mainAct.recreate(); } catch (Throwable ignored) {}
        }
        if (act != null) {
            try {
                android.content.Intent restart = act.getIntent();
                if (restart != null) {
                    android.content.Intent i = new android.content.Intent(restart);
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    act.finish();
                    act.overridePendingTransition(0, 0);
                    act.startActivity(i);
                    act.overridePendingTransition(0, 0);
                } else {
                    act.recreate();
                }
            } catch (Throwable ignored) {}
        }
    }

    private static java.lang.reflect.Method findSetDefaultNightModeMethod(Class<?> cls) {
        try {
            java.lang.reflect.Method candidate = null;
            int count = 0;
            for (java.lang.reflect.Method m : cls.getDeclaredMethods()) {
                int mod = m.getModifiers();
                if (java.lang.reflect.Modifier.isStatic(mod)
                        && m.getReturnType() == void.class) {
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 1 && pts[0] == int.class) {
                        candidate = m;
                        count++;
                    }
                }
            }
            return count == 1 ? candidate : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void showNightModeDialog(final Activity activity, final Runnable onChanged) {
        if (!isActivityAlive(activity)) return;
        final String[] items = {"跟随系统", "浅色模式", "深色模式"};
        final int[] modes = {0, 1, 2};
        int cur = getSavedNightMode(activity);
        int checked = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == cur) {
                checked = i;
                break;
            }
        }
        safeShowAlert(activity, new AlertDialog.Builder(activity)
                .setTitle("外观主题（日 / 夜间模式）")
                .setSingleChoiceItems(items, checked, (dialog, which) -> {
                    int chosen = modes[which];
                    dialog.dismiss();
                    applyNightMode(activity, chosen);
                    if (onChanged != null) onChanged.run();
                })
                .setNegativeButton("取消", null));
    }

    public static void attachSettingsNightModeButton(Object anyPref) {
        if (anyPref == null) return;
        try {
            java.lang.reflect.Field f = anyPref.getClass().getField("a");
            Context ctx = (Context) f.get(anyPref);
            while (ctx instanceof ContextWrapper && !(ctx instanceof Activity)) {
                ctx = ((ContextWrapper) ctx).getBaseContext();
            }
            if (!(ctx instanceof Activity)) return;
            final Activity act = (Activity) ctx;
            if (!isActivityAlive(act)) return;
            final View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
            if (decor == null) return;
            decor.post(() -> {
                try {
                    if (!isActivityAlive(act)) return;
                    ViewGroup toolbar = findToolbar(decor);
                    if (toolbar == null) return;
                    View existing = toolbar.findViewWithTag("cloud_night_mode_btn");
                    if (existing instanceof TextView) {
                        ((TextView) existing).setText(getNightModeChipLabel(act));
                        return;
                    }
                    final TextView btn = new TextView(act);
                    btn.setTag("cloud_night_mode_btn");
                    btn.setText(getNightModeChipLabel(act));
                    btn.setTextSize(12.5f);
                    btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    btn.setTextColor(textPrimary(act));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(topBarActionBg(act));
                    bg.setCornerRadius(dp(act, 999));
                    bg.setStroke(dp(act, 1), divider(act));
                    btn.setBackground(bg);
                    int hPad = dp(act, 12);
                    int vPad = dp(act, 6);
                    btn.setPadding(hPad, vPad, hPad, vPad);
                    btn.setOnClickListener(v -> showNightModeDialog(act, () -> btn.setText(getNightModeChipLabel(act))));

                    // 直接由 Toolbar 生成默认 LayoutParams，避免直接引用被 R8 混淆的 Toolbar$LayoutParams
                    toolbar.addView(btn);
                    ViewGroup.LayoutParams lp = btn.getLayoutParams();
                    if (lp != null) {
                        lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                        if (lp instanceof ViewGroup.MarginLayoutParams) {
                            ((ViewGroup.MarginLayoutParams) lp).rightMargin = dp(act, 12);
                        }
                        setToolbarLayoutGravityEnd(lp);
                        btn.setLayoutParams(lp);
                    }
                } catch (Throwable ignored) {}
            });
        } catch (Throwable ignored) {}
    }

    private static void setToolbarLayoutGravityEnd(ViewGroup.LayoutParams lp) {
        if (lp == null) return;
        int endCenter = Gravity.END | Gravity.CENTER_VERTICAL;
        for (Class<?> c = lp.getClass(); c != null && c != ViewGroup.MarginLayoutParams.class; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field gf = c.getDeclaredField("gravity");
                gf.setAccessible(true);
                gf.setInt(lp, endCenter);
                return;
            } catch (Throwable ignored) {}
            try {
                java.lang.reflect.Field af = c.getDeclaredField("a");
                if (af.getType() == int.class) {
                    af.setAccessible(true);
                    af.setInt(lp, endCenter);
                    return;
                }
            } catch (Throwable ignored) {}
        }
    }

    private static ViewGroup findToolbar(View root) {
        if (root instanceof ViewGroup && root.getClass().getName().endsWith("Toolbar")) {
            return (ViewGroup) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                ViewGroup found = findToolbar(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }
}
