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
import java.security.MessageDigest;
import java.util.Locale;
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

    public static final int PATCH_VERSION = 79;
    public static final int PATCH_MINOR = 0;
    public static final String PATCH_LABEL = "v79";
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
            return formatVersionDisplay(pi.versionName, code);
        } catch (Throwable t) {
            return PATCH_LABEL;
        }
    }

    /** 侧栏和设置页共用同一版本文本，避免两边各自拼接导致显示不一致。 */
    static String formatVersionDisplay(String versionName, long versionCode) {
        // 内核版本里带 -md3 之类的发行后缀，显示时去掉，避免和设置页其它地方的写法对不上
        String core = versionName == null ? "" : versionName.replace("-md3", "");
        return PATCH_LABEL + " (内核 " + core + "/" + versionCode + ")";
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
        SynthesisLimiter.runBackground(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject json = fetchLatestReleaseJson();
                    if (json == null) return;
                    String tag = json.optString("tag_name", "").trim();
                    boolean newer = isRemotePatchNewer(tag, PATCH_VERSION, PATCH_MINOR);
                    appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
                            .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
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
                    String apkSha256 = "";
                    JSONArray assets = json.optJSONArray("assets");
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject a = assets.optJSONObject(i);
                            if (a == null) continue;
                            String name = a.optString("name", "");
                            if (name.toLowerCase(Locale.US).endsWith(".apk")) {
                                String candidateUrl = a.optString("browser_download_url", "");
                                if (!CleartextPolicy.isGithubHttpsUrl(candidateUrl)) continue;
                                apkUrl = candidateUrl;
                                apkName = sanitizeApkFileName(name);
                                String digest = a.optString("digest", "");
                                if (digest != null && digest.toLowerCase(Locale.US).startsWith("sha256:")) {
                                    apkSha256 = digest.substring(7).trim().toLowerCase(Locale.US);
                                }
                                break;
                            }
                        }
                    }

                    final boolean hasNewer = isRemotePatchNewer(tagName, PATCH_VERSION, PATCH_MINOR);
                    activity.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
                            .putString(KEY_REMOTE_TAG, tagName)
                            .putBoolean(KEY_HAS_NEWER, hasNewer)
                            .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                            .apply();

                    final String finalApkUrl = apkUrl;
                    final String finalApkName = apkName;
                    final String finalApkSha = apkSha256;
                    CloudThemeHelper.safeRunOnUi(activity, new Runnable() {
                        @Override
                        public void run() {
                            if (!CloudThemeHelper.isActivityAlive(activity)) return;
                            if (!hasNewer) {
                                CloudThemeHelper.showMessage(activity, "已是最新版本",
                                        "当前版本：" + getCurrentVersionDisplay(activity)
                                                + "\n远端最新：" + (TextUtils.isEmpty(tagName) ? "暂无 Release" : tagName),
                                        new CloudThemeHelper.MsgAction("确定", true, null),
                                        new CloudThemeHelper.MsgAction("查看所有历史版本", false,
                                                () -> openUrl(activity, RELEASES_PAGE)));
                                return;
                            }
                            CloudThemeHelper.MsgAction primaryAction = !TextUtils.isEmpty(finalApkUrl)
                                    ? new CloudThemeHelper.MsgAction("立即下载安装", true,
                                            () -> downloadAndInstall(activity, finalApkUrl, finalApkName, htmlUrl, finalApkSha))
                                    : new CloudThemeHelper.MsgAction("前往下载页", true, () -> openUrl(activity, htmlUrl));
                            CloudThemeHelper.showMessage(activity,
                                    "发现新版本：" + (TextUtils.isEmpty(releaseName) ? tagName : releaseName),
                                    "当前版本：" + getCurrentVersionDisplay(activity)
                                            + "\n远端版本：" + tagName
                                            + "\n(同 versionCode 打包，支持随时覆盖退回旧版)\n\n" + body,
                                    primaryAction,
                                    new CloudThemeHelper.MsgAction("浏览器打开", false,
                                            () -> openUrl(activity, !TextUtils.isEmpty(finalApkUrl) ? finalApkUrl : htmlUrl)),
                                    new CloudThemeHelper.MsgAction("暂不更新", false, null));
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
        return isRemotePatchNewer(remoteTag, localPatch, 0);
    }

    public static boolean isRemotePatchNewer(String remoteTag, int localMajor, int localMinor) {
        if (TextUtils.isEmpty(remoteTag)) return false;
        String clean = remoteTag.trim();
        // 支持 "v75" / "multitts-V75.1" 等整数或小数补丁号；遇到 "MultiTTS-v1.8.4-V1.9" 仅匹配末尾 V1.9
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:^|[-_])[vV](\\d+)(?:\\.(\\d+))?$")
                .matcher(clean);
        if (m.find()) {
            try {
                int remoteMajor = Integer.parseInt(m.group(1));
                int remoteMinor = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
                if (remoteMajor != localMajor) {
                    return remoteMajor > localMajor;
                }
                return remoteMinor > localMinor;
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

    private static String sanitizeApkFileName(String rawName) {
        if (rawName == null) return "MultiTTS_update.apk";
        String base = new java.io.File(rawName.trim()).getName();
        if (base.isEmpty() || !base.toLowerCase(Locale.US).endsWith(".apk")) {
            return "MultiTTS_update.apk";
        }
        String stem = base.substring(0, base.length() - 4).replaceAll("[^A-Za-z0-9._-]", "_");
        if (stem.isEmpty() || stem.startsWith(".")) stem = "MultiTTS_update";
        if (stem.length() > 64) stem = stem.substring(0, 64);
        return stem + ".apk";
    }

    private static void verifyApkMatchesCurrentApp(Context ctx, File apk) throws Exception {
        android.content.pm.PackageManager pm = ctx.getPackageManager();
        android.content.pm.PackageInfo archive = pm.getPackageArchiveInfo(
                apk.getAbsolutePath(), android.content.pm.PackageManager.GET_SIGNATURES);
        if (archive == null) throw new IllegalStateException("下载的 APK 无法解析");
        if (!ctx.getPackageName().equals(archive.packageName)) {
            throw new IllegalStateException("下载的 APK 包名不一致，已拒绝安装");
        }
        android.content.pm.PackageInfo current = pm.getPackageInfo(
                ctx.getPackageName(), android.content.pm.PackageManager.GET_SIGNATURES);
        if (archive.signatures == null || archive.signatures.length == 0) {
            throw new IllegalStateException("下载的 APK 缺少签名，已拒绝安装");
        }
        if (current.signatures == null || current.signatures.length == 0) {
            throw new IllegalStateException("无法读取当前应用的签名，已拒绝安装");
        }
        byte[] a = archive.signatures[0].toByteArray();
        boolean matched = false;
        for (android.content.pm.Signature sig : current.signatures) {
            if (sig != null && java.util.Arrays.equals(a, sig.toByteArray())) {
                matched = true;
                break;
            }
        }
        if (!matched) throw new IllegalStateException("下载的 APK 签名与当前版本不一致，已拒绝安装");
    }

    private static HttpURLConnection openGithubDownloadConnection(String urlStr,
            java.util.concurrent.atomic.AtomicReference<HttpURLConnection> connRef) throws Exception {
        URL current = new URL(urlStr);
        for (int hop = 0; hop <= 5; hop++) {
            if (!CleartextPolicy.isGithubHttpsUrl(current.toString())) {
                throw new IllegalStateException("下载地址必须为 GitHub HTTPS");
            }
            HttpURLConnection c = (HttpURLConnection) current.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "MultiTTS-MD3-Updater");
            connRef.set(c);
            int code = c.getResponseCode();
            if (code == 200) return c;
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                try { c.disconnect(); } catch (Throwable ignored) {}
                if (loc == null || loc.trim().isEmpty()) throw new IllegalStateException("重定向缺少 Location");
                URL next = new URL(current, loc);
                if (!CleartextPolicy.isGithubHttpsUrl(next.toString())) {
                    throw new IllegalStateException("拒绝重定向到非 GitHub HTTPS 地址");
                }
                current = next;
                continue;
            }
            try { c.disconnect(); } catch (Throwable ignored) {}
            throw new IllegalStateException("HTTP " + code);
        }
        throw new IllegalStateException("下载重定向次数过多");
    }

    private static void downloadAndInstall(final Activity activity, final String apkUrl, final String fileName, final String fallbackPage, final String expectedSha256) {
        if (!CloudThemeHelper.isActivityAlive(activity)) return;
        if (!CleartextPolicy.isGithubHttpsUrl(apkUrl)) {
            CloudThemeHelper.safeToast(activity, "下载地址不可信：仅允许 GitHub HTTPS 发布地址", Toast.LENGTH_LONG);
            return;
        }
        final String safeFileName = sanitizeApkFileName(fileName);
        final String expectedSha = expectedSha256 == null ? "" : expectedSha256.trim().toLowerCase(Locale.US);
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            CloudThemeHelper.confirm(activity, "需要安装权限",
                    "请先允许 MultiTTS 安装未知应用，授权后再次点击安装。", "去授权", () -> {
                        try {
                            Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName()));
                            activity.startActivity(intent);
                        } catch (Throwable ignored) {}
                    });
            return;
        }

        final java.util.concurrent.atomic.AtomicBoolean userCancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicReference<HttpURLConnection> connRef =
                new java.util.concurrent.atomic.AtomicReference<>();

        final ProgressDialog pd = new ProgressDialog(activity);
        pd.setTitle("正在下载更新");
        pd.setMessage("准备下载 " + safeFileName + "…");
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.setButton(android.content.DialogInterface.BUTTON_NEGATIVE, "取消下载", (d, w) -> {
            userCancelled.set(true);
            final HttpURLConnection c = connRef.get();
            if (c != null) {
                SynthesisLimiter.runBackground(() -> {
                    try { c.disconnect(); } catch (Throwable ignored) {}
                });
            }
        });
        CloudThemeHelper.safeShowDialog(activity, pd);

        SynthesisLimiter.runBackground(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                InputStream is = null;
                java.io.OutputStream outStream = null;
                Uri mediaUri = null;
                File outFile = null;
                boolean success = false;
                try {
                    conn = openGithubDownloadConnection(apkUrl, connRef);
                    if (userCancelled.get()) {
                        throw new IllegalStateException("Cancelled");
                    }
                    final int total = conn.getContentLength();
                    if (total > 512L * 1024L * 1024L) {
                        throw new IllegalStateException("安装包体积异常，拒绝下载");
                    }
                    final MessageDigest md = MessageDigest.getInstance("SHA-256");
                    if (total <= 0) {
                        CloudThemeHelper.safeRunOnUi(activity, () -> {
                            if (pd.isShowing()) {
                                pd.setIndeterminate(true);
                                pd.setMessage("正在下载 " + safeFileName + "…");
                            }
                        });
                    }
                    is = conn.getInputStream();

                    if (Build.VERSION.SDK_INT >= 29) {
                        android.content.ContentValues cv = new android.content.ContentValues();
                        cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, safeFileName);
                        cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive");
                        cv.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/MultiTTS");
                        mediaUri = activity.getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                        if (mediaUri == null) throw new IllegalStateException("无法创建系统下载目录文件");
                        outStream = activity.getContentResolver().openOutputStream(mediaUri);
                        if (outStream == null) throw new IllegalStateException("无法写入系统下载目录");
                    } else {
                        outFile = pickWritableApkFile(activity, safeFileName);
                        outStream = new FileOutputStream(outFile);
                    }

                    byte[] buf = new byte[16384];
                    long downloaded = 0;
                    byte[] header = new byte[2];
                    int headerLen = 0;
                    int lastPct = -1;
                    long lastUiMs = 0L;
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        if (userCancelled.get()) {
                            throw new IllegalStateException("Cancelled");
                        }
                        if (headerLen < 2) {
                            int copy = Math.min(2 - headerLen, n);
                            System.arraycopy(buf, 0, header, headerLen, copy);
                            headerLen += copy;
                        }
                        if (downloaded + n > 512L * 1024L * 1024L) {
                            throw new IllegalStateException("安装包超过 512MB 上限");
                        }
                        md.update(buf, 0, n);
                        outStream.write(buf, 0, n);
                        downloaded += n;
                        long nowMs = System.currentTimeMillis();
                        if (total > 0) {
                            final int pct = (int) ((downloaded * 100L) / total);
                            if (pct != lastPct && (pct >= 100 || nowMs - lastUiMs >= 100L)) {
                                lastPct = pct;
                                lastUiMs = nowMs;
                                CloudThemeHelper.safeRunOnUi(activity, () -> {
                                    if (pd.isShowing()) pd.setProgress(pct);
                                });
                            }
                        } else if (nowMs - lastUiMs >= 250L) {
                            lastUiMs = nowMs;
                            final long kb = downloaded / 1024L;
                            CloudThemeHelper.safeRunOnUi(activity, () -> {
                                if (pd.isShowing()) pd.setMessage("已下载 " + kb + " KB…");
                            });
                        }
                    }
                    if (userCancelled.get()) {
                        throw new IllegalStateException("Cancelled");
                    }
                    outStream.flush();
                    outStream.close();
                    outStream = null;
                    is.close();
                    is = null;

                    if (headerLen < 2 || header[0] != 'P' || header[1] != 'K') {
                        throw new IllegalStateException("下载内容非有效 APK 安装包");
                    }
                    if (total > 0 && downloaded != total) {
                        throw new IllegalStateException("安装包下载不完整 (" + downloaded + "/" + total + ")");
                    }
                    byte[] digestBytes = md.digest();
                    StringBuilder hex = new StringBuilder(digestBytes.length * 2);
                    for (byte b : digestBytes) hex.append(String.format(Locale.US, "%02x", b & 0xFF));
                    final String actualSha = hex.toString();
                    if (!expectedSha.isEmpty() && !expectedSha.equalsIgnoreCase(actualSha)) {
                        throw new IllegalStateException("安装包 SHA-256 校验失败，已拒绝安装");
                    }
                    if (expectedSha.isEmpty()) {
                        if (outFile != null && outFile.exists()) {
                            verifyApkMatchesCurrentApp(activity, outFile);
                        } else {
                            // API 29+ 通过 MediaStore 落地：GitHub 未提供 digest 时，
                            // 最终由 Android 安装器强制校验同包名/同签名，无法用异签 APK 覆盖升级。
                            try {
                                android.util.Log.w("AppUpdateChecker",
                                        "GitHub asset digest missing; rely on Android installer signature check");
                            } catch (Throwable ignored) {}
                        }
                    }

                    success = true;
                    final Uri finalMediaUri = mediaUri;
                    final File finalApk = outFile;
                    CloudThemeHelper.safeRunOnUi(activity, () -> {
                        CloudThemeHelper.safeDismissDialog(pd);
                        installApkTarget(activity, finalMediaUri, finalApk, apkUrl, fallbackPage);
                    });
                } catch (final Throwable t) {
                    final boolean cancelled = userCancelled.get();
                    CloudThemeHelper.safeRunOnUi(activity, () -> {
                        CloudThemeHelper.safeDismissDialog(pd);
                        if (cancelled) {
                            CloudThemeHelper.safeToast(activity, "已取消下载", Toast.LENGTH_SHORT);
                            return;
                        }
                        CloudThemeHelper.confirm(activity, "下载失败",
                                "直接下载出错：" + t.getMessage() + "\n你可以改用浏览器下载安装。",
                                "浏览器下载", () -> openUrl(activity, apkUrl));
                    });
                } finally {
                    connRef.set(null);
                    if (outStream != null) {
                        try { outStream.close(); } catch (Throwable ignored) {}
                    }
                    if (is != null) {
                        try { is.close(); } catch (Throwable ignored) {}
                    }
                    if (conn != null) {
                        try { conn.disconnect(); } catch (Throwable ignored) {}
                    }
                    if (!success) {
                        if (mediaUri != null) {
                            try { activity.getContentResolver().delete(mediaUri, null, null); } catch (Throwable ignored) {}
                        }
                        if (outFile != null && outFile.exists()) {
                            try { outFile.delete(); } catch (Throwable ignored) {}
                        }
                    }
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

    private static Uri resolveInstallUri(Activity activity, Uri mediaUri, File apkFile) throws Exception {
        if (mediaUri != null) return mediaUri;
        if (apkFile == null) throw new IllegalStateException("安装包文件不存在");
        Throwable lastErr = null;
        try {
            Class<?> fpCls = Class.forName("androidx.core.content.FileProvider");
            Method getUri = fpCls.getMethod("getUriForFile", Context.class, String.class, File.class);
            String pkg = activity.getPackageName();
            String[] authorities = new String[] { pkg, pkg + ".fileprovider" };
            for (String auth : authorities) {
                try {
                    Uri u = (Uri) getUri.invoke(null, activity, auth, apkFile);
                    if (u != null) return u;
                } catch (Throwable t) {
                    lastErr = t;
                }
            }
        } catch (Throwable t) {
            lastErr = t;
        }
        if (Build.VERSION.SDK_INT < 24) {
            return Uri.fromFile(apkFile);
        }
        if (lastErr instanceof Exception) throw (Exception) lastErr;
        throw new IllegalStateException(lastErr != null ? lastErr.getMessage() : "FileProvider URI 解析失败");
    }

    private static void installApkTarget(Activity activity, Uri mediaUri, File apkFile, String apkUrl, String fallbackPage) {
        try {
            Uri uri = resolveInstallUri(activity, mediaUri, apkFile);
            Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.setClipData(android.content.ClipData.newRawUri("APK", uri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true);
            android.content.pm.PackageManager pm = activity.getPackageManager();
            android.content.pm.ResolveInfo resolved = pm != null ? pm.resolveActivity(intent, 0) : null;
            if (resolved == null || (resolved.activityInfo != null
                    && activity.getPackageName().equals(resolved.activityInfo.packageName))) {
                intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(uri, "application/vnd.android.package-archive");
                intent.setClipData(android.content.ClipData.newRawUri("APK", uri));
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            activity.startActivity(intent);
        } catch (Throwable t) {
            String savedLoc = mediaUri != null
                    ? "系统「Download/MultiTTS」目录"
                    : (apkFile != null ? apkFile.getAbsolutePath() : "本地缓存目录");
            CloudThemeHelper.confirm(activity, "调起安装失败",
                    "系统未允许直接安装：" + t.getMessage() + "\n安装包已保存到" + savedLoc + "，或点击用浏览器打开下载。",
                    "浏览器打开", () -> openUrl(activity, !TextUtils.isEmpty(apkUrl) ? apkUrl : fallbackPage));
        }
    }

    private static final String PREF_TITLE_AI_AUTO_ROLE = "AI 边读边静默分析新人物";
    private static final String SUMMARY_AI_AUTO_ROLE_ON = "已接管人物分析（关闭此项或开启上方「自动分配声音」可切回宿主）";
    private static final String SUMMARY_AI_AUTO_ROLE_OFF = "开启后由 AI 后台接管人物分析，并自动锁定下方宿主子开关";
    private static long sLastLockedToastAt = 0L;
    private static final java.util.Map<android.app.Activity, Boolean> WATCHED_SETTINGS_ACTS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static void initHostRoleSettingsLockFromPref(Object pref) {
        if (pref == null) return;
        try {
            Field ctxField = pref.getClass().getField("a");
            Object raw = ctxField.get(pref);
            if (!(raw instanceof Context)) return;
            Context rawCtx = (Context) raw;
            AudioPostProcessCallback.ensureHostRolePrefSyncRegistered(rawCtx);
            AudioPostProcessCallback.syncAiSwitchPrefToHost(rawCtx);
            Activity act = unwrapActivity(rawCtx);
            if (!CloudThemeHelper.isActivityAlive(act)) return;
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
        return parent.getClass().getName().contains("RecyclerView");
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

    public static void bindDisclaimerPreference(Object disclaimerPref) {
        initHostRoleSettingsLockFromPref(disclaimerPref);
        CloudThemeHelper.attachSettingsNightModeButton(disclaimerPref);
        bindClick(disclaimerPref, new ActivityAction() {
            @Override
            public void run(Activity act) {
                CloudThemeHelper.alert(act, "免责声明",
                        "1. 本软件仅为文本转语音（TTS）工具框架，不内置或提供任何第三方付费语音服务账号与侵权内容。\n"
                                + "2. 用户自行配置的云端 API Key、语音包及本地文本仅保存在设备本地，请妥善保管并遵守各服务商使用规范。\n"
                                + "3. 本增强版已移除设置内误触“拒绝”即清空数据的危险逻辑，可放心查阅。");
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
        refreshSettingUpdatePreference(updatePref);
        bindClick(aiCfgPref, new ActivityAction() {
            @Override
            public void run(Activity act) {
                AiConfigHelper.showConfigDialog(act, null);
            }
        });
        bindClick(analyzeRolePref, new ActivityAction() {
            @Override
            public void run(Activity act) {
                act.startActivity(new Intent(act, org.nobody.multitts.cloud.ui.RoleStudioActivity.class));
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

    /** 把设置页「检查软件更新」的摘要刷新为当前版本，替换 XML 里的静态占位文案。 */
    private static void refreshSettingUpdatePreference(Object updatePref) {
        if (updatePref == null) return;
        try {
            Field ctxField = updatePref.getClass().getField("a");
            Object ctxObj = ctxField.get(updatePref);
            if (!(ctxObj instanceof Context)) return;
            Context ctx = (Context) ctxObj;
            String summary = "当前版本：" + getCurrentVersionDisplay(ctx) + " · 点击检查更新";
            Method setSummary = updatePref.getClass().getMethod("setSummary", CharSequence.class);
            setSummary.invoke(updatePref, summary);
        } catch (Throwable ignored) {}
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
