package org.nobody.multitts.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * fix108：AI 锚点批量归属的磁盘状态。
 * - 每本书一份任务 JSON（窗进度、已归属锚点、失败窗、别名记忆、结果统计），随时可续跑/只重试失败窗；
 * - 每本书一份别名记忆（独立于任务，重新跑新任务也沿用）；
 * - 全书原文保存在应用私有目录，离开页面/杀进程后还能继续上次的整窗归属。
 */
public final class AnchorCastStore {

    private static final String PREF_JOB = "anchor_cast_jobs_v1";
    private static final String PREF_ALIAS = "anchor_cast_memory_v1";
    private static final String PREF_SOURCE = "anchor_cast_source_v1";

    private AnchorCastStore() {}

    public static String cleanBook(String book) {
        return AudioPostProcessCallback.cleanBookName(book);
    }

    public static AnchorCastEngine.Job loadJob(Context ctx, String book) {
        if (ctx == null) return null;
        String b = cleanBook(book);
        if (b.isEmpty()) return null;
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_JOB, Context.MODE_PRIVATE);
            String raw = sp.getString("job_" + b, "");
            if (TextUtils.isEmpty(raw)) return null;
            return AnchorCastEngine.Job.fromJson(new JSONObject(raw));
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static synchronized void saveJob(Context ctx, AnchorCastEngine.Job job) {
        if (ctx == null || job == null) return;
        String b = cleanBook(job.book);
        if (b.isEmpty()) return;
        try {
            ctx.getApplicationContext().getSharedPreferences(PREF_JOB, Context.MODE_PRIVATE)
                    .edit().putString("job_" + b, job.toJson().toString()).apply();
            if (!job.aliases.isEmpty()) {
                Map<String, String> merged = loadAliases(ctx, b);
                merged.putAll(job.aliases);
                saveAliases(ctx, b, merged);
            }
        } catch (Throwable ignored) {}
    }

    public static void clearJob(Context ctx, String book) {
        if (ctx == null) return;
        String b = cleanBook(book);
        if (b.isEmpty()) return;
        ctx.getApplicationContext().getSharedPreferences(PREF_JOB, Context.MODE_PRIVATE)
                .edit().remove("job_" + b).apply();
    }

    public static Map<String, String> loadAliases(Context ctx, String book) {
        Map<String, String> out = new LinkedHashMap<>();
        if (ctx == null) return out;
        String b = cleanBook(book);
        if (b.isEmpty()) return out;
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_ALIAS, Context.MODE_PRIVATE);
            String raw = sp.getString("aliases_" + b, "");
            if (TextUtils.isEmpty(raw)) return out;
            JSONObject o = new JSONObject(raw);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k, "");
                if (!k.trim().isEmpty() && !v.trim().isEmpty()) out.put(k, v);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static synchronized void saveAliases(Context ctx, String book, Map<String, String> aliases) {
        if (ctx == null) return;
        String b = cleanBook(book);
        if (b.isEmpty()) return;
        try {
            JSONObject o = new JSONObject();
            if (aliases != null) {
                for (Map.Entry<String, String> e : aliases.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null
                            && !e.getKey().trim().isEmpty() && !e.getValue().trim().isEmpty()) {
                        o.put(e.getKey().trim(), e.getValue().trim());
                    }
                }
            }
            ctx.getApplicationContext().getSharedPreferences(PREF_ALIAS, Context.MODE_PRIVATE)
                    .edit().putString("aliases_" + b, o.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static synchronized boolean putAlias(Context ctx, String book, String aliasRaw, String mainRaw) {
        String alias = AnchorCastEngine.normalizeRoleName(aliasRaw);
        String main = AnchorCastEngine.normalizeRoleName(mainRaw);
        if (alias.isEmpty() || main.isEmpty() || alias.equals(main)
                || AnchorCastEngine.isPlaceholder(alias) || AnchorCastEngine.isPlaceholder(main)) return false;
        Map<String, String> map = loadAliases(ctx, book);
        map.put(alias, main);
        saveAliases(ctx, book, map);
        AnchorCastEngine.Job job = loadJob(ctx, book);
        if (job != null) {
            job.aliases.put(alias, main);
            saveJob(ctx, job);
        }
        return true;
    }

    public static void clearAliases(Context ctx, String book) {
        if (ctx == null) return;
        String b = cleanBook(book);
        if (b.isEmpty()) return;
        ctx.getApplicationContext().getSharedPreferences(PREF_ALIAS, Context.MODE_PRIVATE)
                .edit().remove("aliases_" + b).apply();
        AnchorCastEngine.Job job = loadJob(ctx, b);
        if (job != null) {
            job.aliases.clear();
            saveJob(ctx, job);
        }
    }

    public static File sourceFile(Context ctx, String book) {
        if (ctx == null) return null;
        String b = cleanBook(book);
        if (b.isEmpty()) return null;
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "anchor_cast");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "source_" + Integer.toHexString(b.hashCode()) + "_" + b.length() + ".txt");
    }

    public static void saveSource(Context ctx, String book, String text) {
        try {
            File f = sourceFile(ctx, book);
            if (f == null || text == null) return;
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            fos.write(text.getBytes(StandardCharsets.UTF_8));
            fos.close();
        } catch (Throwable ignored) {}
    }

    public static String loadSource(Context ctx, String book) {
        try {
            File f = sourceFile(ctx, book);
            if (f == null || !f.exists()) return "";
            byte[] raw = java.nio.file.Files.readAllBytes(f.toPath());
            return new String(raw, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static List<String> allMemoryBooks(Context ctx) {
        List<String> out = new ArrayList<>();
        if (ctx == null) return out;
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_ALIAS, Context.MODE_PRIVATE);
            for (String k : sp.getAll().keySet()) {
                if (k != null && k.startsWith("aliases_") && k.length() > "aliases_".length()) {
                    out.add(k.substring("aliases_".length()));
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }
}
