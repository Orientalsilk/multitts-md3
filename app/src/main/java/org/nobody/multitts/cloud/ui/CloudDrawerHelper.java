package org.nobody.multitts.cloud.ui;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.nobody.multitts.cloud.AudioPostProcessCallback;
import org.nobody.multitts.cloud.PolyphonicDictHelper;
import org.nobody.multitts.cloud.TtsDiagnostics;

/**
 * 主界面侧边抽屉增强与统一拦截器 + 日志页浅色图标修复：
 * - 将「AI 多音字纠错」「智能人物分析」「听书音质增强」放入主工具分组（引擎管理下方、使用帮助上方）。
 * - 使用 MenuItem.setOnMenuItemClickListener 绑定新增与覆盖项，不替换 NavigationView 原始监听器。
 * - 拦截「使用帮助」跳转至新版 MD3 CloudHelpActivity；「更新频道」跳转至 https://t.me/multitts_updates。
 * - 修复 LogsActivity / LogActivity 顶栏删除/分享白色图标在浅色模式下看不清的问题。
 */
public final class CloudDrawerHelper {

    public static final String UPDATE_CHANNEL_URL = "https://t.me/multitts_updates";
    private static final int ID_POLYPHONIC = 0x7F09F101;
    private static final int ID_ROLE_ANALYZER = 0x7F09F102;
    private static final int ID_AUDIO_ENHANCE = 0x7F09F103;
    private static final int ID_ROLE_FIX = 0x7F09F104;
    private static final AtomicBoolean LIFECYCLE_HOOKED = new AtomicBoolean(false);

    private CloudDrawerHelper() {}

    public static void setupDrawer(final Activity activity, final Object navView) {
        if (activity == null || navView == null) return;
        hookLifecycleOnce(activity);

        try {
            Method getMenu = navView.getClass().getMethod("getMenu");
            Menu menu = (Menu) getMenu.invoke(navView);
            if (menu != null) {
                injectAndBindDrawerItems(activity, navView, menu);
            }
        } catch (Throwable ignored) {}
    }

    private static void injectAndBindDrawerItems(final Activity activity, final Object navView, Menu menu) {
        int toolsGroup = 0;
        int insertAnchorIdx = -1;

        for (int i = 0; i < menu.size(); i++) {
            MenuItem mi = menu.getItem(i);
            String t = mi.getTitle() != null ? mi.getTitle().toString() : "";
            if (t.contains("引擎管理") || t.contains("替换规则")) {
                toolsGroup = mi.getGroupId();
            }
            if (insertAnchorIdx < 0 && t.contains("使用帮助")) {
                insertAnchorIdx = i;
            }

            if (t.contains("使用帮助")) {
                mi.setOnMenuItemClickListener(item -> {
                    closeDrawers(navView);
                    CloudHelpActivity.show(activity);
                    return true;
                });
            } else if (t.contains("更新频道")) {
                mi.setOnMenuItemClickListener(item -> {
                    closeDrawers(navView);
                    try {
                        activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(UPDATE_CHANNEL_URL)));
                    } catch (Throwable err) {
                        Toast.makeText(activity, "无法打开链接: " + UPDATE_CHANNEL_URL, Toast.LENGTH_SHORT).show();
                    }
                    return true;
                });
            }
        }

        MenuItem mPoly = menu.findItem(ID_POLYPHONIC);
        if (mPoly == null) {
            mPoly = menu.add(toolsGroup, ID_POLYPHONIC, 0, "AI 多音字纠错");
            setDrawableByName(activity, mPoly, "ic_text_analyze");
            mPoly.setOnMenuItemClickListener(item -> {
                closeDrawers(navView);
                PolyphonicDictHelper.showDialog(activity);
                return true;
            });
        }

        MenuItem mRole = menu.findItem(ID_ROLE_ANALYZER);
        if (mRole == null) {
            mRole = menu.add(toolsGroup, ID_ROLE_ANALYZER, 0, "角色与配音分配");
            setDrawableByName(activity, mRole, "ic_person");
        } else {
            mRole.setTitle("角色与配音分配");
        }
        mRole.setOnMenuItemClickListener(item -> {
            closeDrawers(navView);
            activity.startActivity(new Intent(activity, AiRoleAnalyzerActivity.class));
            return true;
        });

        MenuItem mRoleFix = menu.findItem(ID_ROLE_FIX);
        if (mRoleFix == null) {
            mRoleFix = menu.add(toolsGroup, ID_ROLE_FIX, 0, "听串了？角色纠错");
            setDrawableByName(activity, mRoleFix, "ic_text_analyze");
        } else {
            mRoleFix.setTitle("听串了？角色纠错");
        }
        mRoleFix.setOnMenuItemClickListener(item -> {
            closeDrawers(navView);
            TtsDiagnostics.showCorrectionDialog(activity);
            return true;
        });

        MenuItem mAudio = menu.findItem(ID_AUDIO_ENHANCE);
        if (mAudio == null) {
            mAudio = menu.add(toolsGroup, ID_AUDIO_ENHANCE, 0, "AI合成中枢");
            setDrawableByName(activity, mAudio, "ic_volume_1");
            mAudio.setOnMenuItemClickListener(item -> {
                closeDrawers(navView);
                AudioPostProcessCallback.showSettingsDialog(activity);
                return true;
            });
        }

        if (insertAnchorIdx >= 0) {
            // fix107：角色入口排在最前，其次纠错，再是词典与合成设置
            moveItemsBeforeAnchor(menu, insertAnchorIdx, mRole, mRoleFix, mPoly, mAudio);
        }
    }

    @SuppressWarnings("unchecked")
    private static void moveItemsBeforeAnchor(Menu menu, int anchorIdx, MenuItem... targets) {
        try {
            ArrayList<MenuItem> itemsList = null;
            for (Class<?> c = menu.getClass(); c != null && itemsList == null; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (ArrayList.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        Object val = f.get(menu);
                        if (val instanceof ArrayList) {
                            ArrayList<?> list = (ArrayList<?>) val;
                            if (list.size() == menu.size() && !list.isEmpty() && list.get(0) instanceof MenuItem) {
                                itemsList = (ArrayList<MenuItem>) list;
                                break;
                            }
                        }
                    }
                }
            }
            if (itemsList == null || anchorIdx < 0 || anchorIdx >= itemsList.size()) return;
            MenuItem anchorItem = itemsList.get(anchorIdx);
            for (MenuItem t : targets) {
                if (t != null) itemsList.remove(t);
            }
            int pos = itemsList.indexOf(anchorItem);
            if (pos < 0) pos = anchorIdx;
            for (int i = 0; i < targets.length; i++) {
                if (targets[i] != null) {
                    itemsList.add(pos + i, targets[i]);
                }
            }
            for (Class<?> c = menu.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Method m = c.getDeclaredMethod("p", boolean.class);
                    m.setAccessible(true);
                    m.invoke(menu, true);
                    return;
                } catch (Throwable ignored) {}
                try {
                    Method m = c.getDeclaredMethod("onItemsChanged", boolean.class);
                    m.setAccessible(true);
                    m.invoke(menu, true);
                    return;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private static void setDrawableByName(Activity activity, MenuItem item, String name) {
        try {
            int resId = activity.getResources().getIdentifier(name, "drawable", activity.getPackageName());
            if (resId != 0) item.setIcon(resId);
        } catch (Throwable ignored) {}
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
                if (a != null && a.getClass().getSimpleName().toLowerCase().contains("log")) {
                    final View root = a.getWindow() != null ? a.getWindow().getDecorView() : null;
                    if (root != null) {
                        final int color = CloudThemeHelper.onTopBar(a);
                        Runnable task = () -> { if (CloudThemeHelper.isActivityAlive(a)) tintToolbarIcons(root, color); };
                        root.post(task);
                        root.postDelayed(task, 120L);
                        root.postDelayed(task, 400L);
                    }
                }
            }
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
    }

    private static void tintToolbarIcons(View v, int color) {
        if (v instanceof androidx.appcompat.widget.Toolbar) {
            androidx.appcompat.widget.Toolbar tb = (androidx.appcompat.widget.Toolbar) v;
            tintDrawable(tb.getNavigationIcon(), color);
            tintDrawable(tb.getOverflowIcon(), color);
            Menu m = tb.getMenu();
            if (m != null) {
                for (int i = 0; i < m.size(); i++) {
                    tintDrawable(m.getItem(i).getIcon(), color);
                }
            }
            tintToolbarChildren(tb, color);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                tintToolbarIcons(vg.getChildAt(i), color);
            }
        }
    }

    private static void tintToolbarChildren(View v, int color) {
        if (v instanceof ImageView) {
            ((ImageView) v).setColorFilter(color, PorterDuff.Mode.SRC_IN);
        } else if (v instanceof TextView) {
            Drawable[] ds = ((TextView) v).getCompoundDrawables();
            for (Drawable d : ds) {
                tintDrawable(d, color);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                tintToolbarChildren(vg.getChildAt(i), color);
            }
        }
    }

    private static void tintDrawable(Drawable d, int color) {
        if (d != null) {
            d.mutate().setTintList(ColorStateList.valueOf(color));
            d.setColorFilter(color, PorterDuff.Mode.SRC_IN);
        }
    }
}
