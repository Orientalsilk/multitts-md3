package org.nobody.multitts.cloud.ui;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import org.nobody.multitts.cloud.AudioPostProcessCallback;
import org.nobody.multitts.cloud.PolyphonicDictHelper;

/**
 * 主界面侧边抽屉增强与统一拦截器 + 日志页浅色图标修复：
 * 1. 克制新增 3 个高频入口并就近归组：
 *    - 「AI 多音字纠错」紧邻「替换规则」
 *    - 「智能人物分析」紧邻「声音の池」
 *    - 「听书音质增强」紧邻「查看日志」
 * 2. 拦截「使用帮助」跳转至新版 MD3 CloudHelpActivity。
 * 3. 拦截「更新频道」跳转至 https://t.me/multitts_updates。
 * 4. 全局监听 LogsActivity 浅色模式顶栏图标着深色，解决白色图标看不清问题。
 */
public final class CloudDrawerHelper {

    public static final String UPDATE_CHANNEL_URL = "https://t.me/multitts_updates";
    private static final int ID_POLYPHONIC = 0x7F09F101;
    private static final int ID_ROLE_ANALYZER = 0x7F09F102;
    private static final int ID_AUDIO_ENHANCE = 0x7F09F103;
    private static final AtomicBoolean LIFECYCLE_HOOKED = new AtomicBoolean(false);

    private CloudDrawerHelper() {}

    public static void setupDrawer(final Activity activity, final Object navView, final Object originalListener) {
        if (activity == null || navView == null) return;
        hookLifecycleOnce(activity);

        try {
            Method getMenu = navView.getClass().getMethod("getMenu");
            Menu menu = (Menu) getMenu.invoke(navView);
            if (menu != null) {
                injectDrawerItems(activity, menu);
            }
        } catch (Throwable ignored) {}

        try {
            Class<?> listenerCls = null;
            Method setListenerMethod = null;
            for (Method m : navView.getClass().getMethods()) {
                if ("setNavigationItemSelectedListener".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    setListenerMethod = m;
                    listenerCls = m.getParameterTypes()[0];
                    break;
                }
            }
            if (setListenerMethod != null && listenerCls != null) {
                Object proxy = Proxy.newProxyInstance(
                        listenerCls.getClassLoader(),
                        new Class<?>[] { listenerCls },
                        (p, method, args) -> {
                            if (args != null && args.length == 1 && args[0] instanceof MenuItem) {
                                MenuItem item = (MenuItem) args[0];
                                if (handleCustomItem(activity, navView, item)) {
                                    return Boolean.TRUE;
                                }
                            }
                            if (originalListener != null) {
                                return method.invoke(originalListener, args);
                            }
                            return Boolean.FALSE;
                        });
                setListenerMethod.invoke(navView, proxy);
            }
        } catch (Throwable ignored) {}
    }

    private static void injectDrawerItems(Activity activity, Menu menu) {
        if (menu.findItem(ID_POLYPHONIC) != null) return;

        int replaceGroup = 0, replaceOrder = 0;
        int poolGroup = 0, poolOrder = 0;
        int logGroup = 0, logOrder = 0;

        for (int i = 0; i < menu.size(); i++) {
            MenuItem mi = menu.getItem(i);
            String t = mi.getTitle() != null ? mi.getTitle().toString() : "";
            if (t.contains("替换规则")) {
                replaceGroup = mi.getGroupId();
                replaceOrder = mi.getOrder();
            } else if (t.contains("声音") && t.contains("池")) {
                poolGroup = mi.getGroupId();
                poolOrder = mi.getOrder();
            } else if (t.contains("查看日志") || t.contains("使用帮助")) {
                logGroup = mi.getGroupId();
                logOrder = mi.getOrder();
            }
        }

        MenuItem mPoly = menu.add(replaceGroup, ID_POLYPHONIC, replaceOrder + 1, "AI 多音字纠错");
        setDrawableByName(activity, mPoly, "ic_text_analyze");

        MenuItem mRole = menu.add(poolGroup, ID_ROLE_ANALYZER, poolOrder + 1, "智能人物分析");
        setDrawableByName(activity, mRole, "ic_person");

        MenuItem mAudio = menu.add(logGroup, ID_AUDIO_ENHANCE, logOrder + 1, "听书音质增强");
        setDrawableByName(activity, mAudio, "ic_volume_1");
    }

    private static void setDrawableByName(Activity activity, MenuItem item, String name) {
        try {
            int resId = activity.getResources().getIdentifier(name, "drawable", activity.getPackageName());
            if (resId != 0) item.setIcon(resId);
        } catch (Throwable ignored) {}
    }

    private static boolean handleCustomItem(Activity activity, Object navView, MenuItem item) {
        int id = item.getItemId();
        String title = item.getTitle() != null ? item.getTitle().toString() : "";
        if (id == ID_POLYPHONIC) {
            closeDrawers(navView);
            PolyphonicDictHelper.showDialog(activity);
            return true;
        }
        if (id == ID_ROLE_ANALYZER) {
            closeDrawers(navView);
            activity.startActivity(new Intent(activity, AiRoleAnalyzerActivity.class));
            return true;
        }
        if (id == ID_AUDIO_ENHANCE) {
            closeDrawers(navView);
            AudioPostProcessCallback.showSettingsDialog(activity);
            return true;
        }
        if (title.contains("使用帮助")) {
            closeDrawers(navView);
            CloudHelpActivity.show(activity);
            return true;
        }
        if (title.contains("更新频道")) {
            closeDrawers(navView);
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(UPDATE_CHANNEL_URL));
                activity.startActivity(i);
            } catch (Throwable t) {
                Toast.makeText(activity, "无法打开链接: " + UPDATE_CHANNEL_URL, Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        return false;
    }

    private static void closeDrawers(Object navView) {
        try {
            if (navView instanceof View) {
                Object parent = ((View) navView).getParent();
                if (parent != null) {
                    parent.getClass().getMethod("closeDrawers").invoke(parent);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void hookLifecycleOnce(Activity activity) {
        if (!LIFECYCLE_HOOKED.compareAndSet(false, true)) return;
        Application app = activity.getApplication();
        if (app == null) return;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityResumed(Activity a) {
                if (a != null && a.getClass().getSimpleName().contains("LogsActivity")) {
                    View root = a.getWindow() != null ? a.getWindow().getDecorView() : null;
                    if (root != null) {
                        root.post(() -> tintToolbarIcons(a, root, CloudThemeHelper.onTopBar(a)));
                    }
                }
            }
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
    }

    private static void tintToolbarIcons(Activity act, View v, int color) {
        if (v instanceof androidx.appcompat.widget.Toolbar) {
            androidx.appcompat.widget.Toolbar tb = (androidx.appcompat.widget.Toolbar) v;
            tintDrawable(tb.getNavigationIcon(), color);
            tintDrawable(tb.getOverflowIcon(), color);
            Menu m = tb.getMenu();
            if (m != null) {
                for (int i = 0; i < m.size(); i++) {
                    MenuItem mi = m.getItem(i);
                    tintDrawable(mi.getIcon(), color);
                }
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                tintToolbarIcons(act, vg.getChildAt(i), color);
            }
        }
    }

    private static void tintDrawable(Drawable d, int color) {
        if (d != null) {
            d.mutate().setTintList(ColorStateList.valueOf(color));
        }
    }
}
