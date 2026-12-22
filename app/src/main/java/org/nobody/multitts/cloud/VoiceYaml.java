package org.nobody.multitts.cloud;

import android.content.Context;

import java.io.File;

/**
 * fix50：宿主所有 yaml 的真实位置是 {@code Android/data/<pkg>/files/voice/}，
 * 不是 {@code files/} 根。这里做唯一的路径解析入口：
 *
 * <pre>
 *   files/voice/config.yaml       ← 真实位置（用户截图确认）
 *   files/voice/engines.yaml
 *   files/voice/voice_pool.yaml
 *   files/voice/roles.yaml / replaces.yaml / custom_voice_dict*.yaml
 * </pre>
 *
 * <p>历史包袱：我们自己有 4 处代码写成了 {@code new File(getFilesDir(), "voice_pool.yaml")}，
 * 在 {@code files/} 根找不到文件就静默降级（voice_pool 解析为空、引擎名权威表失效、
 * 重载备份 0 个都可能是它）。统一走这里，并兼容旧路径（{@code files/x} 与内部私有目录里
 * 老版本写下的文件仍能读到），避免升级后数据"消失"。</p>
 */
public final class VoiceYaml {

    /** 子目录名。 */
    public static final String DIR_NAME = "voice";

    private VoiceYaml() {
    }

    /** 外部可见的 voice 目录（不存在就建），拿不到退回内部私有同构目录。 */
    public static File dir(Context ctx) {
        if (ctx == null) return null;
        Context app = ctx.getApplicationContext();
        File ext = null;
        try {
            ext = app.getExternalFilesDir(null);
        } catch (Throwable ignored) {
        }
        if (ext != null) {
            File v = new File(ext, DIR_NAME);
            try {
                if (!v.isDirectory()) v.mkdirs();
            } catch (Throwable ignored) {
            }
            if (v.isDirectory()) return v;
        }
        File inner = null;
        try {
            inner = app.getFilesDir();
        } catch (Throwable ignored) {
        }
        if (inner == null) return null;
        File v = new File(inner, DIR_NAME);
        try {
            if (!v.isDirectory()) v.mkdirs();
        } catch (Throwable ignored) {
        }
        return v;
    }

    /** 写入目标：固定落在 {@code files/voice/<name>}。 */
    public static File writeTarget(Context ctx, String name) {
        File d = dir(ctx);
        return d == null || name == null ? null : new File(d, name);
    }

    /**
     * 读取：按优先级返回第一个存在的文件，都不存在则返回 {@code files/voice/<name>}（便于调用方当作写入目标）。
     * <ol>
     *   <li>{@code files/voice/<name>}（宿主真实位置）</li>
     *   <li>{@code files/<name>}（老版本/我们自己早先写错过的地方）</li>
     *   <li>{@code /data/user/0/<pkg>/files/<name>}（更老的私有目录）</li>
     * </ol>
     */
    public static File path(Context ctx, String name) {
        if (ctx == null || name == null) return null;
        File voice = writeTarget(ctx, name);
        if (voice != null && voice.isFile()) return voice;
        File legacy = legacyRoot(ctx, name);
        if (legacy != null && legacy.isFile()) return legacy;
        File priv = privateRoot(ctx, name);
        if (priv != null && priv.isFile()) return priv;
        return voice != null ? voice : legacy;
    }

    /** {@code files/<name>}（旧路径）。 */
    public static File legacyRoot(Context ctx, String name) {
        if (ctx == null || name == null) return null;
        try {
            File ext = ctx.getApplicationContext().getExternalFilesDir(null);
            return ext == null ? null : new File(ext, name);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 内部私有 {@code files/<name>}。 */
    public static File privateRoot(Context ctx, String name) {
        if (ctx == null || name == null) return null;
        try {
            File d = ctx.getApplicationContext().getFilesDir();
            return d == null ? null : new File(d, name);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 所有可能存在的副本（读兼容用）。 */
    public static java.util.List<File> candidates(Context ctx, String name) {
        java.util.List<File> out = new java.util.ArrayList<>(3);
        for (File f : new File[]{writeTarget(ctx, name), legacyRoot(ctx, name), privateRoot(ctx, name)}) {
            if (f == null) continue;
            boolean dup = false;
            for (File e : out) {
                if (e.getAbsolutePath().equals(f.getAbsolutePath())) {
                    dup = true;
                    break;
                }
            }
            if (!dup && f.isFile() && f.length() > 0) out.add(f);
        }
        return out;
    }
}
