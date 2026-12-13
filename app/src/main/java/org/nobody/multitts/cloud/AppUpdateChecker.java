package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.Toast;
import org.nobody.multitts.cloud.ui.CloudThemeHelper;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 同 versionCode(85) 可覆盖降级的无打扰客户端更新器：
 * - 启动不弹大长条弹窗，仅静默检查一次并把新版本标记缓存在本地；
 * - 在「软件设置 -> 关于 -> 检查软件更新」及菜单中安静展示状态微标，点进去才弹出详情与下载。
 */
public final class AppUpdateChecker {

    public static final int PATCH_VERSION = 73;
    public static final String PATCH_LABEL = "v73";
    public static final String REPO_OWNER = "Orientalsilk";
    public static final String REPO_NAME = "multitts-md3";
    public static final String LATEST_RELEASE_API =
            "https://api.github.com/repos/" + REPO_OWNER + "/" + REPO_NAME + "/releases/latest";
    public static final String RELEASES_PAGE =
            "https://github.com/" + REPO_OWNER + "/" + REPO_NAME + "/releases";

    private static final String PREF_NAME = "cloud_app_updater";
    private static final String KEY_LAST_CHECK_MS = "last_check_ms";
    private static final String KEY_REMOTE_TAG = "remote_tag";
    private static final String KEY_HAS_NEWER = "has_newer";

    private AppUpdateChecker() {}

    public static String getCurrentVersionDisplay(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return PATCH_LABEL + " (内核 " + pi.versionName + "/" + code + ")";
        } catch (Throwable t) {
            return PATCH_LABEL;
        }
    }

    public static boolean hasCachedNewer(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_HAS_NEWER, false);
    }

    public static String getCachedRemoteTag(Context ctx) {
        if (ctx == null) return "";
        return ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .getString(KEY_REMOTE_TAG, "");
    }

    public static void silentCheckIfNeeded(final Context ctx) {
        if (ctx == null) return;
        final Context appCtx = ctx.getApplicationContext();
        SharedPreferences sp = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (now - sp.getLong(KEY_LAST_CHECK_MS, 0L) < 12 * 3600 * 1000L) {
            return;
        }
        sp.edit().putLong(KEY_LAST_CHECK_MS, now).apply();
        SynthesisLimiter.runBackground(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject json = fetchLatestReleaseJson();
                    if (json == null) return;
                    String tag = json.optString("tag_name", "").trim();
                    boolean newer = isRemotePatchNewer(tag, PATCH_VERSION);
                    appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
                            .putString(KEY_REMOTE_TAG, tag)
                            .putBoolean(KEY_HAS_NEWER, newer)
                            .apply();
                } catch (Throwable ignored) {}
            }
        });
    }

    public static void checkAndPrompt(final Activity activity) {
        if (!CloudThemeHelper.isActivityAlive(activity)) return;
        Toast.makeText(activity, "正在检查更新 (" + getCurrentVersionDisplay(activity) + ")…", Toast.LENGTH_SHORT).show();
        SynthesisLimiter.runBackground(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject json = fetchLatestReleaseJson();
                    if (json == null) {
                        CloudThemeHelper.safeRunOnUi(activity, () ->
                                CloudThemeHelper.safeToast(activity, "检查更新失败，请检查网络", Toast.LENGTH_SHORT));
                        return;
                    }
                    final String tagName = json.optString("tag_name", "").trim();
                    final String releaseName = json.optString("name", tagName).trim();
                    final String body = json.optString("body", "无更新说明").trim();
                    final String htmlUrl = json.optString("html_url", RELEASES_PAGE);

                    String apkUrl = "";
                    String apkName = "MultiTTS_update.apk";
                    JSONArray assets = json.optJSONArray("assets");
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject a = assets.optJSONObject(i);
                            if (a == null) continue;
                            String name = a.optString("name", "");
                            if (name.toLowerCase().endsWith(".apk")) {
                                apkUrl = a.optString("browser_download_url", "");
                                apkName = name;
                                break;
                            }
                        }
                    }

                    final boolean hasNewer = isRemotePatchNewer(tagName, PATCH_VERSION);
                    activity.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
                            .putString(KEY_REMOTE_TAG, tagName)
                            .putBoolean(KEY_HAS_NEWER, hasNewer)
                            .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                            .apply();

                    final String finalApkUrl = apkUrl;
                    final String finalApkName = apkName;
                    CloudThemeHelper.safeRunOnUi(activity, new Runnable() {
                        @Override
                        public void run() {
                            if (!CloudThemeHelper.isActivityAlive(activity)) return;
                            if (!hasNewer) {
                                CloudThemeHelper.safeShowAlert(activity, new AlertDialog.Builder(activity)
                                        .setTitle("已是最新版本")
                                        .setMessage("当前版本：" + getCurrentVersionDisplay(activity)
                                                + "\n远端最新：" + (TextUtils.isEmpty(tagName) ? "暂无 Release" : tagName))
                                        .setNeutralButton("查看所有历史版本", (d, w) -> openUrl(activity, RELEASES_PAGE))
                                        .setPositiveButton("确定", null));
                                return;
                            }
                            AlertDialog.Builder b = new AlertDialog.Builder(activity)
                                    .setTitle("发现新版本：" + (TextUtils.isEmpty(releaseName) ? tagName : releaseName))
                                    .setMessage("当前版本：" + getCurrentVersionDisplay(activity)
                                            + "\n远端版本：" + tagName
                                            + "\n(同 versionCode 打包，支持随时覆盖退回旧版)\n\n" + body)
                                    .setNegativeButton("暂不更新", null)
                                    .setNeutralButton("浏览器打开", (d, w) -> openUrl(activity, !TextUtils.isEmpty(finalApkUrl) ? finalApkUrl : htmlUrl));
                            if (!TextUtils.isEmpty(finalApkUrl)) {
                                b.setPositiveButton("立即下载安装", (d, w) -> downloadAndInstall(activity, finalApkUrl, finalApkName, htmlUrl));
                            } else {
                                b.setPositiveButton("前往下载页", (d, w) -> openUrl(activity, htmlUrl));
                            }
                            CloudThemeHelper.safeShowAlert(activity, b);
                        }
                    });
                } catch (final Throwable t) {
                    CloudThemeHelper.safeRunOnUi(activity, () ->
                            CloudThemeHelper.safeToast(activity, "检查更新异常: " + t.getMessage(), Toast.LENGTH_SHORT));
                }
            }
        });
    }

    private static JSONObject fetchLatestReleaseJson() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(LATEST_RELEASE_API).openConnection();
            conn.setConnectTimeout(9000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "MultiTTS-MD3-Updater");
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null && sb.length() < 512 * 1024) sb.append(line);
            }
            return new JSONObject(sb.toString());
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    public static boolean isRemotePatchNewer(String remoteTag, int localPatch) {
        if (TextUtils.isEmpty(remoteTag)) return false;
        String clean = remoteTag.trim();
        // 支持 "v59" / "MultiTTS-v59" 等纯补丁号；遇到 "MultiTTS-v1.8.4-V1.9" 这种带小数点的历史标签，不误拼成 18419
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:^|[-_])[vV](\\d+)$")
                .matcher(clean);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1)) > localPatch;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static Object newPreferenceCompat(Class<?> prefCls, Context ctx) throws Exception {
        try {
            return prefCls.getDeclaredConstructor(Context.class, android.util.AttributeSet.class).newInstance(ctx, null);
        } catch (Throwable ignored) {}
        try {
            return prefCls.getDeclaredConstructor(Context.class, android.util.AttributeSet.class, int.class).newInstance(ctx, null, 0);
        } catch (Throwable ignored) {}
        return prefCls.getDeclaredConstructor(Context.class).newInstance(ctx);
    }

    private static void addCustomSettingItem(
            final Class<?> prefCls,
            final Object aboutPref,
            final Object parentGroup,
            final Context ctx,
            final String key,
            final String title,
            final String summary,
            final Runnable onClick) {
        try {
            final Object newPref = newPreferenceCompat(prefCls, ctx);
            Field titleField = null;
            Field keyField = null;
            for (Field f : prefCls.getDeclaredFields()) {
                if (!CharSequence.class.isAssignableFrom(f.getType())) continue;
                f.setAccessible(true);
                Object val = f.get(aboutPref);
                if (val instanceof CharSequence) {
                    String s = val.toString();
                    if ("about_disclaimer".equals(s)) {
                        f.set(newPref, key);
                        keyField = f;
                    } else if (s.contains("免责") || s.contains("Disclaimer")) {
                        f.set(newPref, title);
                        titleField = f;
                    }
                }
            }
            for (Field f : prefCls.getDeclaredFields()) {
                if (!CharSequence.class.isAssignableFrom(f.getType())) continue;
                if (f == titleField || f == keyField) continue;
                f.setAccessible(true);
                if (f.get(newPref) == null) {
                    f.set(newPref, summary);
                    break;
                }
            }
            Field fField = prefCls.getDeclaredField("f");
            fField.setAccessible(true);
            Class<?> listenerCls = fField.getType();
            Object listenerProxy = Proxy.newProxyInstance(
                    listenerCls.getClassLoader(),
                    new Class<?>[] { listenerCls },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            onClick.run();
                            return Boolean.TRUE;
                        }
                    });
            fField.set(newPref, listenerProxy);

            Class<?> grpCls = parentGroup.getClass();
            List<Method> boolPrefMethods = new ArrayList<>();
            for (Class<?> c = grpCls; c != null; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 1 && pts[0] == prefCls && m.getReturnType() == boolean.class) {
                        m.setAccessible(true);
                        boolPrefMethods.add(m);
                    }
                }
            }
            int beforeCount = getGroupListSize(parentGroup);
            for (Method m : boolPrefMethods) {
                Object res = m.invoke(parentGroup, newPref);
                int afterCount = getGroupListSize(parentGroup);
                if (Boolean.TRUE.equals(res) && (beforeCount < 0 || afterCount > beforeCount)) {
                    break;
                }
            }
        } catch (Throwable ignored) {}
    }

    public static void attachAboutUpdatePreference(Object aboutPref) {
        if (aboutPref == null) return;
        try {
            Class<?> prefCls = aboutPref.getClass();
            while (prefCls != null && !"androidx.preference.Preference".equals(prefCls.getName())) {
                prefCls = prefCls.getSuperclass();
            }
            if (prefCls == null) return;

            Context ctx = null;
            try {
                Field aField = prefCls.getDeclaredField("a");
                aField.setAccessible(true);
                Object av = aField.get(aboutPref);
                if (av instanceof Context) ctx = (Context) av;
            } catch (Throwable ignored) {}
            if (ctx == null) return;

            silentCheckIfNeeded(ctx);
            AudioPostProcessCallback.ensureHostRolePrefSyncRegistered(ctx);

            Object parentGroup = null;
            for (Field f : prefCls.getDeclaredFields()) {
                f.setAccessible(true);
                Object val = f.get(aboutPref);
                if (val != null && isInstanceOfClassName(val.getClass(), "androidx.preference.PreferenceGroup")) {
                    parentGroup = val;
                    break;
                }
            }
            if (parentGroup == null) return;

            final Context finalCtx = ctx;
            addCustomSettingItem(prefCls, aboutPref, parentGroup, ctx,
                    "about_webdav_backup",
                    "WebDAV 与全量备份",
                    "备份云端引擎、Key、排序与替换规则",
                    () -> {
                        Activity act = findActivity(finalCtx);
                        if (act != null) CloudBackupManager.showDialog(act, null);
                    });
            addCustomSettingItem(prefCls, aboutPref, parentGroup, ctx,
                    "about_ai_polyphonic",
                    "AI 多音字纠错词库",
                    "扫描生僻人名地名并写入 replaces.yaml",
                    () -> {
                        Activity act = findActivity(finalCtx);
                        if (act != null) PolyphonicDictHelper.showDialog(act);
                    });

            String updTitle = hasCachedNewer(ctx)
                    ? ("检查软件更新  •  发现新版 " + getCachedRemoteTag(ctx))
                    : "检查软件更新";
            String updSummary = "当前版本：" + getCurrentVersionDisplay(ctx) + " · 点击检查更新";
            addCustomSettingItem(prefCls, aboutPref, parentGroup, ctx,
                    "about_check_update",
                    updTitle,
                    updSummary,
                    () -> {
                        Activity act = findActivity(finalCtx);
                        if (act != null) checkAndPrompt(act);
                    });
            syncHostRolePreferencesUi(prefCls, aboutPref, parentGroup, ctx);
        } catch (Throwable ignored) {}
    }

    private static final java.util.Map<Object, CharSequence> ORIG_PREF_SUMMARIES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<Object, Object> ORIG_PREF_CHANGE_LISTENERS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<Object, Object> ORIG_PREF_CLICK_LISTENERS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static final String PREF_KEY_AI_AUTO_ROLE = "cloud_ai_auto_role_bg";
    private static final String PREF_TITLE_AI_AUTO_ROLE = "AI 边读边静默分析新人物";
    private static final String SUMMARY_AI_AUTO_ROLE_ON = "已接管人物分析（关闭此项或开启上方「自动分配声音」可切回宿主）";
    private static final String SUMMARY_AI_AUTO_ROLE_OFF = "开启后由 AI 后台接管人物分析，并自动锁定下方宿主子开关";
    private static long sLastLockedToastAt = 0L;

    private static final java.util.Map<android.app.Activity, Boolean> WATCHED_SETTINGS_ACTS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static void syncHostRolePreferencesUi(final Class<?> prefCls, final Object aboutPref,
                                                  final Object parentGroup, final Context ctx) {
        try {
            final java.lang.ref.WeakReference<Object> aboutRef = new java.lang.ref.WeakReference<>(aboutPref);
            final java.lang.ref.WeakReference<Object> parentRef = new java.lang.ref.WeakReference<>(parentGroup);
            final Activity act = findActivity(ctx);
            final java.lang.ref.WeakReference<Activity> actRef = new java.lang.ref.WeakReference<>(act);
            final Context appCtx = ctx.getApplicationContext();
            AudioPostProcessCallback.setHostUiRefreshHook(() -> {
                Object a = aboutRef.get();
                Object g = parentRef.get();
                if (a != null && g != null) {
                    applyHostRolePreferencesUiState(prefCls, a, g, appCtx);
                }
                Activity hostAct = actRef.get();
                if (CloudThemeHelper.isActivityAlive(hostAct)) {
                    applyHostRoleUiLockToActivity(hostAct);
                }
            });
            applyHostRolePreferencesUiState(prefCls, aboutPref, parentGroup, ctx);
            if (CloudThemeHelper.isActivityAlive(act)) {
                attachHostSettingsScrollLock(act);
            }
        } catch (Throwable ignored) {}
    }

    private static void attachHostSettingsScrollLock(final Activity act) {
        if (!CloudThemeHelper.isActivityAlive(act)) return;
        final android.view.View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
        if (decor == null) return;
        decor.post(() -> applyHostRoleUiLockToActivity(act));
        if (Boolean.TRUE.equals(WATCHED_SETTINGS_ACTS.get(act))) return;
        WATCHED_SETTINGS_ACTS.put(act, Boolean.TRUE);
        final java.lang.ref.WeakReference<Activity> actRef = new java.lang.ref.WeakReference<>(act);
        final android.view.ViewTreeObserver vto = decor.getViewTreeObserver();
        if (vto != null && vto.isAlive()) {
            vto.addOnScrollChangedListener(() -> {
                Activity a = actRef.get();
                if (CloudThemeHelper.isActivityAlive(a)) {
                    applyHostRoleUiLockToActivity(a);
                }
            });
        }
    }

    private static void applyHostRoleUiLockToActivity(Activity act) {
        if (!CloudThemeHelper.isActivityAlive(act) || act.getWindow() == null) return;
        android.view.View decor = act.getWindow().getDecorView();
        if (decor == null) return;
        boolean aiActive = AudioPostProcessCallback.shouldUseAiAutoAssign(act);
        SharedPreferences hostSp = AudioPostProcessCallback.getHostDefaultPrefs(act);
        scanAndLockPreferenceRows(decor, act.getApplicationContext(), aiActive, hostSp);
    }

    private static boolean isListContainer(android.view.ViewParent parent) {
        if (parent instanceof android.widget.ListView) return true;
        if (parent == null) return false;
        String name = parent.getClass().getName();
        return name.contains("RecyclerView");
    }

    private static void setRowAlphaIfChanged(android.view.View v, float alpha) {
        if (Math.abs(v.getAlpha() - alpha) > 0.01f) {
            v.setAlpha(alpha);
        }
    }

    private static void setSwitchStateIfChanged(android.widget.CompoundButton sw, boolean enabled, boolean checked) {
        if (sw == null) return;
        if (sw.isEnabled() != enabled) sw.setEnabled(enabled);
        if (sw.isClickable() != enabled) sw.setClickable(enabled);
        if (sw.isChecked() != checked) {
            sw.setChecked(checked);
            sw.jumpDrawablesToCurrentState();
        }
    }

    private static void scanAndLockPreferenceRows(android.view.View view, final Context appCtx,
                                                  boolean aiActive, SharedPreferences hostSp) {
        if (!(view instanceof android.view.ViewGroup)) return;
        android.view.ViewGroup vg = (android.view.ViewGroup) view;
        if (isListContainer(vg.getParent())) {
            android.view.View titleView = vg.findViewById(android.R.id.title);
            if (titleView instanceof android.widget.TextView) {
                CharSequence cs = ((android.widget.TextView) titleView).getText();
                String title = cs != null ? cs.toString().trim() : "";
                android.widget.CompoundButton sw = findSwitchInViewGroup(vg);
                if ("自动分配声音".equals(title)) {
                    setRowAlphaIfChanged(vg, 1.0f);
                    vg.setOnTouchListener(null);
                    boolean want = hostSp.getBoolean(AudioPostProcessCallback.HOST_PREF_AUTO_ASSIGN_ROLE, !aiActive);
                    setSwitchStateIfChanged(sw, true, want);
                    return;
                } else if (PREF_TITLE_AI_AUTO_ROLE.equals(title)) {
                    setRowAlphaIfChanged(vg, 1.0f);
                    vg.setOnTouchListener(null);
                    setSwitchStateIfChanged(sw, true, aiActive);
                    android.view.View sumView = vg.findViewById(android.R.id.summary);
                    if (sumView instanceof android.widget.TextView) {
                        android.widget.TextView tv = (android.widget.TextView) sumView;
                        String wantSum = aiActive ? SUMMARY_AI_AUTO_ROLE_ON : SUMMARY_AI_AUTO_ROLE_OFF;
                        CharSequence curSum = tv.getText();
                        if (curSum == null || !wantSum.contentEquals(curSum)) {
                            tv.setText(wantSum);
                        }
                    }
                    return;
                }
                String prefKey = null;
                if ("记录最近声音".equals(title)) {
                    prefKey = AudioPostProcessCallback.HOST_PREF_RECORD_VOICE;
                } else if ("记录上文段落".equals(title)) {
                    prefKey = AudioPostProcessCallback.HOST_PREF_RECORD_TEXT;
                } else if ("继续未完对话".equals(title)) {
                    prefKey = AudioPostProcessCallback.HOST_PREF_CONTINUE_DIALOGUE;
                }
                if (prefKey != null) {
                    if (aiActive) {
                        setRowAlphaIfChanged(vg, 0.45f);
                        vg.setOnTouchListener((v, ev) -> {
                            if (AudioPostProcessCallback.shouldUseAiAutoAssign(appCtx)) {
                                if (ev.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                                    long now = android.os.SystemClock.uptimeMillis();
                                    if (now - sLastLockedToastAt > 1500L) {
                                        sLastLockedToastAt = now;
                                        Toast.makeText(appCtx, "当前由 AI 后台人物分析接管，请先关闭「AI 边读边静默分析新人物」或开启「自动分配声音」切回宿主模式", Toast.LENGTH_SHORT).show();
                                    }
                                }
                                return true;
                            }
                            return false;
                        });
                        setSwitchStateIfChanged(sw, false, false);
                    } else {
                        setRowAlphaIfChanged(vg, 1.0f);
                        vg.setOnTouchListener(null);
                        boolean want = hostSp.getBoolean(prefKey, false);
                        setSwitchStateIfChanged(sw, true, want);
                    }
                    return;
                } else {
                    // 防止 RecyclerView 复用 View 导致其他行残留拦截状态
                    setRowAlphaIfChanged(vg, 1.0f);
                    vg.setOnTouchListener(null);
                    if (sw != null && (!sw.isEnabled() || !sw.isClickable())) {
                        sw.setEnabled(true);
                        sw.setClickable(true);
                    }
                    return;
                }
            }
        }
        int count = vg.getChildCount();
        for (int i = 0; i < count; i++) {
            scanAndLockPreferenceRows(vg.getChildAt(i), appCtx, aiActive, hostSp);
        }
    }

    private static android.widget.CompoundButton findSwitchInViewGroup(android.view.ViewGroup vg) {
        android.view.View swView = vg.findViewById(android.R.id.switch_widget);
        if (swView instanceof android.widget.CompoundButton) {
            return (android.widget.CompoundButton) swView;
        }
        int count = vg.getChildCount();
        for (int i = 0; i < count; i++) {
            android.view.View ch = vg.getChildAt(i);
            if (ch instanceof android.widget.CompoundButton) {
                return (android.widget.CompoundButton) ch;
            }
            if (ch instanceof android.view.ViewGroup) {
                android.widget.CompoundButton nested = findSwitchInViewGroup((android.view.ViewGroup) ch);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static void applyHostRolePreferencesUiState(Class<?> prefCls, Object aboutPref, Object parentGroup, Context ctx) {
        try {
            Field keyField = null;
            for (Field f : prefCls.getDeclaredFields()) {
                if (!CharSequence.class.isAssignableFrom(f.getType())) continue;
                f.setAccessible(true);
                Object val = f.get(aboutPref);
                if (val instanceof CharSequence && "about_disclaimer".equals(val.toString())) {
                    keyField = f;
                    break;
                }
            }
            if (keyField == null) return;

            Field changeListenerField = findOnPreferenceChangeListenerField(prefCls);
            Field clickListenerField = null;
            try {
                clickListenerField = prefCls.getDeclaredField("f");
                clickListenerField.setAccessible(true);
            } catch (Throwable ignored) {}

            Object rootGroup = parentGroup;
            for (int depth = 0; depth < 6 && rootGroup != null; depth++) {
                Object up = findParentPreferenceGroup(prefCls, rootGroup);
                if (up == null) break;
                rootGroup = up;
            }
            if (rootGroup == null) return;

            boolean aiActive = AudioPostProcessCallback.shouldUseAiAutoAssign(ctx);
            SharedPreferences hostSp = AudioPostProcessCallback.getHostDefaultPrefs(ctx);
            final Context appCtx = ctx.getApplicationContext();
            java.util.List<Object> allPrefs = new ArrayList<>();
            collectPreferences(prefCls, rootGroup, allPrefs, 0);
            for (Object p : allPrefs) {
                if (p == null) continue;
                Object kObj = keyField.get(p);
                if (!(kObj instanceof CharSequence)) continue;
                String k = kObj.toString();
                if (AudioPostProcessCallback.HOST_PREF_AUTO_ASSIGN_ROLE.equals(k)) {
                    // 保留「自动分配声音」可点击，作为从 AI 切回宿主原生的入口
                    tryInvokeBooleanMethod(p, "setEnabled", true);
                    tryInvokeBooleanMethod(p, "setChecked", hostSp.getBoolean(k, !aiActive));
                } else if (AudioPostProcessCallback.HOST_PREF_RECORD_VOICE.equals(k)
                        || AudioPostProcessCallback.HOST_PREF_RECORD_TEXT.equals(k)
                        || AudioPostProcessCallback.HOST_PREF_CONTINUE_DIALOGUE.equals(k)) {
                    if (!ORIG_PREF_SUMMARIES.containsKey(p)) {
                        CharSequence origSum = tryGetSummary(p);
                        if (origSum != null) ORIG_PREF_SUMMARIES.put(p, origSum);
                    }
                    tryInvokeBooleanMethod(p, "setEnabled", !aiActive);
                    if (aiActive) {
                        tryInvokeBooleanMethod(p, "setChecked", false);
                        tryInvokeCharSeqMethod(p, "setSummary", "AI 静默分析接管中（开启上方「自动分配声音」即可切回）");
                        installBlockedClickListener(p, clickListenerField, appCtx);
                        installBlockedChangeListener(p, changeListenerField, appCtx);
                    } else {
                        restoreClickListener(p, clickListenerField);
                        restoreChangeListener(p, changeListenerField);
                        CharSequence origSum = ORIG_PREF_SUMMARIES.get(p);
                        if (origSum != null) {
                            tryInvokeCharSeqMethod(p, "setSummary", origSum);
                        }
                        tryInvokeBooleanMethod(p, "setChecked", hostSp.getBoolean(k, false));
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static Field findOnPreferenceChangeListenerField(Class<?> prefCls) {
        for (Field f : prefCls.getDeclaredFields()) {
            Class<?> t = f.getType();
            if (!t.isInterface()) continue;
            Method[] ms = t.getMethods();
            if (ms.length == 1 && ms[0].getReturnType() == boolean.class && ms[0].getParameterTypes().length == 2) {
                f.setAccessible(true);
                return f;
            }
        }
        return null;
    }

    private static void installBlockedChangeListener(Object pref, Field changeField, final Context appCtx) {
        if (pref == null || changeField == null) return;
        try {
            Object cur = changeField.get(pref);
            if (!ORIG_PREF_CHANGE_LISTENERS.containsKey(pref)) {
                ORIG_PREF_CHANGE_LISTENERS.put(pref, cur);
            }
            Class<?> listenerCls = changeField.getType();
            Object proxy = Proxy.newProxyInstance(
                    listenerCls.getClassLoader(),
                    new Class<?>[] { listenerCls },
                    (p, m, args) -> {
                        if (AudioPostProcessCallback.shouldUseAiAutoAssign(appCtx)) {
                            Toast.makeText(appCtx, "当前由 AI 后台人物分析接管，请先开启上方「自动分配声音」切回宿主模式", Toast.LENGTH_SHORT).show();
                            return Boolean.FALSE;
                        }
                        Object orig = ORIG_PREF_CHANGE_LISTENERS.get(pref);
                        if (orig != null) {
                            return m.invoke(orig, args);
                        }
                        return Boolean.TRUE;
                    });
            changeField.set(pref, proxy);
        } catch (Throwable ignored) {}
    }

    private static void restoreChangeListener(Object pref, Field changeField) {
        if (pref == null || changeField == null) return;
        try {
            if (ORIG_PREF_CHANGE_LISTENERS.containsKey(pref)) {
                changeField.set(pref, ORIG_PREF_CHANGE_LISTENERS.get(pref));
            }
        } catch (Throwable ignored) {}
    }

    private static CharSequence tryGetSummary(Object target) {
        try {
            Method m = target.getClass().getMethod("getSummary");
            Object res = m.invoke(target);
            return res instanceof CharSequence ? (CharSequence) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object findParentPreferenceGroup(Class<?> prefCls, Object pref) {
        for (Field f : prefCls.getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object val = f.get(pref);
                if (val != null && val != pref && isInstanceOfClassName(val.getClass(), "androidx.preference.PreferenceGroup")) {
                    return val;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static void installBlockedClickListener(Object pref, Field clickField, final Context appCtx) {
        if (pref == null || clickField == null) return;
        try {
            Object cur = clickField.get(pref);
            if (!ORIG_PREF_CLICK_LISTENERS.containsKey(pref)) {
                ORIG_PREF_CLICK_LISTENERS.put(pref, cur);
            }
            Class<?> listenerCls = clickField.getType();
            Object proxy = Proxy.newProxyInstance(
                    listenerCls.getClassLoader(),
                    new Class<?>[] { listenerCls },
                    (p, m, args) -> {
                        if (AudioPostProcessCallback.shouldUseAiAutoAssign(appCtx)) {
                            Toast.makeText(appCtx, "当前由 AI 后台人物分析接管，请先开启上方「自动分配声音」切回宿主模式", Toast.LENGTH_SHORT).show();
                            return Boolean.TRUE;
                        }
                        Object orig = ORIG_PREF_CLICK_LISTENERS.get(pref);
                        if (orig != null) {
                            return m.invoke(orig, args);
                        }
                        return Boolean.FALSE;
                    });
            clickField.set(pref, proxy);
        } catch (Throwable ignored) {}
    }

    private static void restoreClickListener(Object pref, Field clickField) {
        if (pref == null || clickField == null) return;
        try {
            if (ORIG_PREF_CLICK_LISTENERS.containsKey(pref)) {
                clickField.set(pref, ORIG_PREF_CLICK_LISTENERS.get(pref));
            }
        } catch (Throwable ignored) {}
    }

    private static void collectPreferences(Class<?> prefCls, Object group, List<Object> out, int depth) {
        if (group == null || depth > 6) return;
        for (Class<?> c = group.getClass(); c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!List.class.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(group);
                    if (!(v instanceof List)) continue;
                    List<?> list = (List<?>) v;
                    if (list.isEmpty()) continue;
                    boolean hasPref = false;
                    for (Object item : list) {
                        if (item != null && prefCls.isInstance(item)) {
                            hasPref = true;
                            out.add(item);
                            if (isInstanceOfClassName(item.getClass(), "androidx.preference.PreferenceGroup")) {
                                collectPreferences(prefCls, item, out, depth + 1);
                            }
                        }
                    }
                    if (hasPref) return;
                } catch (Throwable ignored) {}
            }
        }
    }

    private static void tryInvokeBooleanMethod(Object target, String name, boolean arg) {
        try {
            Method m = target.getClass().getMethod(name, boolean.class);
            m.invoke(target, arg);
        } catch (Throwable ignored) {}
    }

    private static void tryInvokeCharSeqMethod(Object target, String name, CharSequence arg) {
        try {
            Method m = target.getClass().getMethod(name, CharSequence.class);
            m.invoke(target, arg);
        } catch (Throwable ignored) {}
    }

    private static int getGroupListSize(Object group) {
        for (Class<?> c = group.getClass(); c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (List.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(group);
                        if (v instanceof List) return ((List<?>) v).size();
                    } catch (Throwable ignored) {}
                }
            }
        }
        return -1;
    }

    private static boolean isInstanceOfClassName(Class<?> cls, String targetName) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            if (targetName.equals(c.getName())) return true;
        }
        return false;
    }

    private static Activity findActivity(Context ctx) {
        while (ctx instanceof android.content.ContextWrapper) {
            if (ctx instanceof Activity) return (Activity) ctx;
            ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
        }
        return null;
    }

    private static void downloadAndInstall(final Activity activity, final String apkUrl, final String fileName, final String fallbackPage) {
        if (!CloudThemeHelper.isActivityAlive(activity)) return;
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            CloudThemeHelper.safeShowAlert(activity, new AlertDialog.Builder(activity)
                    .setTitle("需要安装权限")
                    .setMessage("请先允许 MultiTTS 安装未知应用，授权后再次点击安装。")
                    .setPositiveButton("去授权", (d, w) -> {
                        try {
                            Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName()));
                            activity.startActivity(intent);
                        } catch (Throwable ignored) {}
                    })
                    .setNegativeButton("取消", null));
            return;
        }

        final ProgressDialog pd = new ProgressDialog(activity);
        pd.setTitle("正在下载更新");
        pd.setMessage("准备下载 " + fileName + "…");
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        CloudThemeHelper.safeShowDialog(activity, pd);

        SynthesisLimiter.runBackground(new Runnable() {
            @Override
            public void run() {
                try {
                    HttpURLConnection conn = (HttpURLConnection) new URL(apkUrl).openConnection();
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(30000);
                    conn.setInstanceFollowRedirects(true);
                    conn.setRequestProperty("User-Agent", "MultiTTS-MD3-Updater");
                    if (conn.getResponseCode() != 200) {
                        throw new IllegalStateException("HTTP " + conn.getResponseCode());
                    }
                    final int total = conn.getContentLength();
                    InputStream is = conn.getInputStream();

                    Uri mediaUri = null;
                    File outFile = null;
                    java.io.OutputStream outStream;
                    if (Build.VERSION.SDK_INT >= 29) {
                        android.content.ContentValues cv = new android.content.ContentValues();
                        cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, fileName);
                        cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive");
                        cv.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/MultiTTS");
                        mediaUri = activity.getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                        if (mediaUri == null) throw new IllegalStateException("无法创建系统下载目录文件");
                        outStream = activity.getContentResolver().openOutputStream(mediaUri);
                        if (outStream == null) throw new IllegalStateException("无法写入系统下载目录");
                    } else {
                        outFile = pickWritableApkFile(activity, fileName);
                        outStream = new FileOutputStream(outFile);
                    }

                    byte[] buf = new byte[16384];
                    long downloaded = 0;
                    byte[] header = new byte[2];
                    int headerLen = 0;
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        if (headerLen < 2) {
                            int copy = Math.min(2 - headerLen, n);
                            System.arraycopy(buf, 0, header, headerLen, copy);
                            headerLen += copy;
                        }
                        outStream.write(buf, 0, n);
                        downloaded += n;
                        if (total > 0) {
                            final int pct = (int) ((downloaded * 100L) / total);
                            CloudThemeHelper.safeRunOnUi(activity, () -> { if (pd.isShowing()) pd.setProgress(pct); });
                        }
                    }
                    outStream.flush();
                    outStream.close();
                    is.close();

                    if (headerLen < 2 || header[0] != 'P' || header[1] != 'K') {
                        throw new IllegalStateException("下载内容非有效 APK 安装包");
                    }
                    if (total > 0 && downloaded != total) {
                        throw new IllegalStateException("安装包下载不完整 (" + downloaded + "/" + total + ")");
                    }

                    final Uri finalMediaUri = mediaUri;
                    final File finalApk = outFile;
                    CloudThemeHelper.safeRunOnUi(activity, () -> {
                        CloudThemeHelper.safeDismissDialog(pd);
                        installApkTarget(activity, finalMediaUri, finalApk, apkUrl, fallbackPage);
                    });
                } catch (final Throwable t) {
                    CloudThemeHelper.safeRunOnUi(activity, () -> {
                        CloudThemeHelper.safeDismissDialog(pd);
                        CloudThemeHelper.safeShowAlert(activity, new AlertDialog.Builder(activity)
                                .setTitle("下载失败")
                                .setMessage("直接下载出错：" + t.getMessage() + "\n你可以改用浏览器下载安装。")
                                .setPositiveButton("浏览器下载", (d, w) -> openUrl(activity, apkUrl))
                                .setNegativeButton("取消", null));
                    });
                }
            }
        });
    }

    private static File pickWritableApkFile(Context ctx, String fileName) {
        File[] dirs = new File[] {
                ctx.getExternalFilesDir("updates"),
                ctx.getExternalCacheDir(),
                ctx.getCacheDir(),
                ctx.getFilesDir()
        };
        for (File d : dirs) {
            if (d != null) {
                if (!d.exists()) d.mkdirs();
                if (d.exists() && d.canWrite()) return new File(d, fileName);
            }
        }
        return new File(ctx.getCacheDir(), fileName);
    }

    private static void installApkTarget(Activity activity, Uri mediaUri, File apkFile, String apkUrl, String fallbackPage) {
        try {
            Uri uri = mediaUri;
            if (uri == null) {
                Class<?> fpCls = Class.forName("androidx.core.content.FileProvider");
                Method getUri = fpCls.getMethod("getUriForFile", Context.class, String.class, File.class);
                uri = (Uri) getUri.invoke(null, activity, activity.getPackageName(), apkFile);
            }
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.setClipData(android.content.ClipData.newRawUri("APK", uri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (Throwable t) {
            CloudThemeHelper.safeShowAlert(activity, new AlertDialog.Builder(activity)
                    .setTitle("调起安装失败")
                    .setMessage("系统未允许直接安装：" + t.getMessage() + "\n安装包已保存到系统「Download/MultiTTS」目录，或点击用浏览器打开下载。")
                    .setPositiveButton("浏览器打开", (d, w) -> openUrl(activity, !TextUtils.isEmpty(apkUrl) ? apkUrl : fallbackPage))
                    .setNegativeButton("取消", null));
        }
    }

    private static void initHostRoleSettingsLockFromPref(Object pref) {
        if (pref == null) return;
        try {
            Field ctxField = pref.getClass().getField("a");
            Object raw = ctxField.get(pref);
            if (!(raw instanceof Context)) return;
            Context rawCtx = (Context) raw;
            AudioPostProcessCallback.ensureHostRolePrefSyncRegistered(rawCtx);
            Activity act = unwrapActivity(rawCtx);
            if (!CloudThemeHelper.isActivityAlive(act)) return;
            AudioPostProcessCallback.syncAiSwitchPrefToHost(rawCtx);
            final java.lang.ref.WeakReference<Activity> actRef = new java.lang.ref.WeakReference<>(act);
            AudioPostProcessCallback.setHostUiRefreshHook(() -> {
                Activity hostAct = actRef.get();
                if (CloudThemeHelper.isActivityAlive(hostAct)) {
                    applyHostRoleUiLockToActivity(hostAct);
                }
            });
            attachHostSettingsScrollLock(act);
        } catch (Throwable ignored) {}
    }

    private static Object ensureAiAutoRolePreferenceInserted(Object anyPref, final Activity act) {
        try {
            Class<?> prefCls = anyPref.getClass();
            while (prefCls != null && !"androidx.preference.Preference".equals(prefCls.getName())) {
                prefCls = prefCls.getSuperclass();
            }
            if (prefCls == null) return null;

            Object rootGroup = findParentPreferenceGroup(prefCls, anyPref);
            for (int depth = 0; depth < 6 && rootGroup != null; depth++) {
                Object up = findParentPreferenceGroup(prefCls, rootGroup);
                if (up == null) break;
                rootGroup = up;
            }
            if (rootGroup == null) return null;

            List<Object> allPrefs = new ArrayList<>();
            collectPreferences(prefCls, rootGroup, allPrefs, 0);

            Field keyField = null;
            Object autoAssignPref = null;
            Object aiCfgPref = null;
            for (Field f : prefCls.getDeclaredFields()) {
                if (!CharSequence.class.isAssignableFrom(f.getType())) continue;
                f.setAccessible(true);
                for (Object p : allPrefs) {
                    if (p == null) continue;
                    Object val = f.get(p);
                    if (!(val instanceof CharSequence)) continue;
                    String s = val.toString();
                    if (PREF_KEY_AI_AUTO_ROLE.equals(s)) {
                        return p;
                    }
                    if (AudioPostProcessCallback.HOST_PREF_AUTO_ASSIGN_ROLE.equals(s)) {
                        keyField = f;
                        autoAssignPref = p;
                    } else if ("cloud_ai_config".equals(s)) {
                        aiCfgPref = p;
                    }
                }
                if (autoAssignPref != null) break;
            }
            if (keyField == null || autoAssignPref == null) return null;

            Object autoAssignParent = findParentPreferenceGroup(prefCls, autoAssignPref);
            if (autoAssignParent == null) return null;

            List<Object> children = findGroupChildrenList(prefCls, autoAssignParent);
            if (children == null || children.isEmpty()) return null;

            Field orderField = findOrderField(prefCls, children);
            if (orderField == null) return null;

            int autoIdx = children.indexOf(autoAssignPref);
            if (autoIdx < 0) return null;
            for (int i = 0; i < children.size(); i++) {
                orderField.setInt(children.get(i), i * 10);
            }

            Field titleField = null;
            Field summaryField = null;
            Object samplePref = aiCfgPref != null ? aiCfgPref : autoAssignPref;
            for (Field f : prefCls.getDeclaredFields()) {
                if (!CharSequence.class.isAssignableFrom(f.getType()) || f == keyField) continue;
                f.setAccessible(true);
                Object v = f.get(samplePref);
                if (!(v instanceof CharSequence)) continue;
                String s = v.toString();
                if (aiCfgPref != null) {
                    if ("AI 模型与服务配置".equals(s)) titleField = f;
                    else if (s.startsWith("全局唯一配置")) summaryField = f;
                } else if ("自动分配声音".equals(s)) {
                    titleField = f;
                }
            }
            if (titleField == null) {
                for (Field f : prefCls.getDeclaredFields()) {
                    if (!CharSequence.class.isAssignableFrom(f.getType()) || f == keyField) continue;
                    f.setAccessible(true);
                    Object v = f.get(autoAssignPref);
                    if (v instanceof CharSequence && ((CharSequence) v).length() > 0) {
                        titleField = f;
                        break;
                    }
                }
            }
            if (summaryField == null) {
                for (Field f : prefCls.getDeclaredFields()) {
                    if (!CharSequence.class.isAssignableFrom(f.getType()) || f == keyField || f == titleField) continue;
                    f.setAccessible(true);
                    if (f.get(autoAssignPref) == null) {
                        summaryField = f;
                        break;
                    }
                }
            }

            Field aField = prefCls.getDeclaredField("a");
            aField.setAccessible(true);
            Object prefCtxObj = aField.get(autoAssignPref);
            if (!(prefCtxObj instanceof Context)) return null;
            Context prefCtx = (Context) prefCtxObj;

            java.lang.reflect.Constructor<?> ctor = autoAssignPref.getClass()
                    .getConstructor(Context.class, android.util.AttributeSet.class);
            final Object aiSwitchPref = ctor.newInstance(prefCtx, null);

            final Context appCtx = act.getApplicationContext();
            final boolean aiActive = AudioPostProcessCallback.shouldUseAiAutoAssign(appCtx);
            SharedPreferences hostSp = AudioPostProcessCallback.getHostDefaultPrefs(appCtx);
            hostSp.edit().putBoolean(PREF_KEY_AI_AUTO_ROLE, aiActive).apply();

            keyField.set(aiSwitchPref, PREF_KEY_AI_AUTO_ROLE);
            if (titleField != null) titleField.set(aiSwitchPref, PREF_TITLE_AI_AUTO_ROLE);
            if (summaryField != null) {
                summaryField.set(aiSwitchPref, aiActive ? SUMMARY_AI_AUTO_ROLE_ON : SUMMARY_AI_AUTO_ROLE_OFF);
            }
            orderField.setInt(aiSwitchPref, autoIdx * 10 + 5);

            final Field finalSummaryField = summaryField;
            final java.lang.ref.WeakReference<Activity> actRef = new java.lang.ref.WeakReference<>(act);
            Field changeField = findOnPreferenceChangeListenerField(prefCls);
            if (changeField != null) {
                Class<?> listenerCls = changeField.getType();
                Object proxy = Proxy.newProxyInstance(
                        listenerCls.getClassLoader(),
                        new Class<?>[] { listenerCls },
                        (p, m, args) -> {
                            Object newVal = (args != null && args.length >= 2) ? args[1] : null;
                            boolean wantAi = Boolean.TRUE.equals(newVal);
                            if (wantAi && !AiConfigHelper.isConfigured(appCtx)) {
                                Toast.makeText(appCtx, "请先在「AI 模型与服务配置」中配置可用 AI Key，再开启 AI 后台分析", Toast.LENGTH_SHORT).show();
                                return Boolean.FALSE;
                            }
                            AudioPostProcessCallback.applyRoleAssignMode(
                                    appCtx,
                                    wantAi ? AudioPostProcessCallback.ROLE_ASSIGN_MODE_AI
                                           : AudioPostProcessCallback.ROLE_ASSIGN_MODE_LEGACY);
                            if (finalSummaryField != null) {
                                try {
                                    finalSummaryField.set(aiSwitchPref, wantAi ? SUMMARY_AI_AUTO_ROLE_ON : SUMMARY_AI_AUTO_ROLE_OFF);
                                } catch (Throwable ignored) {}
                            }
                            Toast.makeText(
                                    appCtx,
                                    wantAi ? "已开启 AI 静默分析，已接管并锁定下方宿主子开关"
                                           : "已关闭 AI 静默分析，已切回宿主自动分配",
                                    Toast.LENGTH_SHORT).show();
                            Activity hostAct = actRef.get();
                            if (CloudThemeHelper.isActivityAlive(hostAct) && hostAct.getWindow() != null) {
                                android.view.View decor = hostAct.getWindow().getDecorView();
                                if (decor != null) {
                                    decor.post(() -> {
                                        Activity a = actRef.get();
                                        if (CloudThemeHelper.isActivityAlive(a)) {
                                            applyHostRoleUiLockToActivity(a);
                                        }
                                    });
                                }
                            }
                            return Boolean.TRUE;
                        });
                changeField.set(aiSwitchPref, proxy);
            }

            int beforeCount = getGroupListSize(autoAssignParent);
            for (Class<?> c = autoAssignParent.getClass(); c != null; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 1 && pts[0] == prefCls && m.getReturnType() == boolean.class) {
                        m.setAccessible(true);
                        Object res = m.invoke(autoAssignParent, aiSwitchPref);
                        int afterCount = getGroupListSize(autoAssignParent);
                        if (Boolean.TRUE.equals(res) && (beforeCount < 0 || afterCount > beforeCount)) {
                            trySetTwoStateChecked(aiSwitchPref, aiActive);
                            return aiSwitchPref;
                        }
                    }
                }
            }
            return aiSwitchPref;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> findGroupChildrenList(Class<?> prefCls, Object group) {
        for (Class<?> c = group.getClass(); c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!List.class.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(group);
                    if (v instanceof List) {
                        List<?> list = (List<?>) v;
                        if (!list.isEmpty() && prefCls.isInstance(list.get(0))) {
                            return (List<Object>) list;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static Field findOrderField(Class<?> prefCls, List<Object> children) {
        if (children.size() < 2) return null;
        for (Field f : prefCls.getDeclaredFields()) {
            if (f.getType() != int.class) continue;
            try {
                f.setAccessible(true);
                int prev = f.getInt(children.get(0));
                if (prev < 0 || prev > 1000) continue;
                boolean strictlyInc = true;
                for (int i = 1; i < children.size(); i++) {
                    int cur = f.getInt(children.get(i));
                    if (cur <= prev || cur > 1000) {
                        strictlyInc = false;
                        break;
                    }
                    prev = cur;
                }
                if (strictlyInc) return f;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static void trySetTwoStateChecked(Object pref, boolean checked) {
        if (pref == null) return;
        for (String name : new String[] { "B", "setChecked" }) {
            try {
                Method m = pref.getClass().getMethod(name, boolean.class);
                m.invoke(pref, checked);
                return;
            } catch (Throwable ignored) {}
        }
    }

    public static void bindDisclaimerPreference(Object disclaimerPref) {
        initHostRoleSettingsLockFromPref(disclaimerPref);
        bindClick(disclaimerPref, new ActivityAction() {
            @Override
            public void run(Activity act) {
                CloudThemeHelper.safeShowAlert(act, new AlertDialog.Builder(act)
                        .setTitle("免责声明")
                        .setMessage("1. 本软件仅为文本转语音（TTS）工具框架，不内置或提供任何第三方付费语音服务账号与侵权内容。\n"
                                + "2. 用户自行配置的云端 API Key、语音包及本地文本仅保存在设备本地，请妥善保管并遵守各服务商使用规范。\n"
                                + "3. 本增强版已移除设置内误触“拒绝”即清空数据的危险逻辑，可放心查阅。")
                        .setPositiveButton("我知道了", null));
            }
        });
    }

    private static void openUrl(Context ctx, String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(ctx, "无法打开链接: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 直接绑定 root_preferences.xml 中声明的三个云端增强入口，彻底规避 R8 反射创建 Preference 失败问题。
     */
    public static void bindSettingPreferences(Object webdavPref, Object dictPref, Object updatePref, Object audioPref, Object aiCfgPref, Object analyzeRolePref) {
        Object anyPref = aiCfgPref != null ? aiCfgPref : (webdavPref != null ? webdavPref : (updatePref != null ? updatePref : audioPref));
        initHostRoleSettingsLockFromPref(anyPref);
        bindClick(aiCfgPref, new ActivityAction() {
            @Override
            public void run(Activity act) {
                AiConfigHelper.showConfigDialog(act, null);
            }
        });
        bindClick(analyzeRolePref, new ActivityAction() {
            @Override
            public void run(Activity act) {
                act.startActivity(new Intent(act, org.nobody.multitts.cloud.ui.AiRoleAnalyzerActivity.class));
            }
        });
        bindClick(audioPref, new ActivityAction() {
            @Override
            public void run(Activity act) {
                AudioPostProcessCallback.showSettingsDialog(act);
            }
        });
        bindClick(webdavPref, new ActivityAction() {
            @Override
            public void run(Activity act) {
                CloudBackupManager.showDialog(act, null);
            }
        });
        bindClick(dictPref, new ActivityAction() {
            @Override
            public void run(Activity act) {
                PolyphonicDictHelper.showDialog(act);
            }
        });
        bindClick(updatePref, new ActivityAction() {
            @Override
            public void run(Activity act) {
                checkAndPrompt(act);
            }
        });
    }

    private interface ActivityAction {
        void run(Activity act);
    }

    private static Activity unwrapActivity(Context ctx) {
        while (ctx instanceof android.content.ContextWrapper) {
            if (ctx instanceof Activity) return (Activity) ctx;
            ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
        }
        return null;
    }

    private static void bindClick(Object pref, final ActivityAction action) {
        if (pref == null) return;
        try {
            java.lang.reflect.Field ctxField = pref.getClass().getField("a");
            final Activity act = unwrapActivity((Context) ctxField.get(pref));
            if (act == null) return;
            java.lang.reflect.Field clickField = pref.getClass().getField("f");
            Class<?> listenerType = clickField.getType();
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    listenerType.getClassLoader(),
                    new Class<?>[]{listenerType},
                    (p, method, args) -> {
                        action.run(act);
                        return Boolean.TRUE;
                    });
            clickField.set(pref, proxy);
        } catch (Throwable ignored) {}
    }
}
