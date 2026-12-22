package org.nobody.multitts.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.widget.Toast;

/**
 * fix50：词典导入确认 —— **只弹两个按钮，绝不列条目**。
 *
 * <p>用户明确要求：几百条冲突全列出来会把软件卡崩，界面只要「跳过重复项 / 覆盖安装」。
 * 弹窗只显示三个数字（新增 / 完全一致 / 重复冲突），点窗外或返回 = 取消整次导入，
 * 一条不写，避免写一半的中间状态。</p>
 */
public final class VoiceDictImportPrompt {

    private VoiceDictImportPrompt() {
    }

    public interface After {
        void run(CustomVoiceDictStore.ImportResult res);
    }

    /**
     * @param plan 已在后台线程算好（planImport 的结果）
     */
    public static void show(final Context ctx, final CustomVoiceDictStore.ImportPlan plan, final After after) {
        if (ctx == null || plan == null) return;
        final Activity act = unwrap(ctx);
        if (act == null || act.isFinishing()) {
            // 没有界面（比如从广播/无 Activity 场景触发）：按"跳过重复项"落地，绝不静默覆盖
            applyAsync(ctx, plan, false, after);
            return;
        }
        if (plan.incoming.isEmpty()) {
            Toast.makeText(ctx, "未解析到有效条目（请检查是否包含 id 或 engine+code）",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (plan.nothingToDo()) {
            // 没有新条目、也没有冲突：无需打扰，直接给一句结果
            Toast.makeText(ctx, "没有需要导入的内容（" + plan.identical + " 条已存在且完全一致）",
                    Toast.LENGTH_LONG).show();
            return;
        }
        StringBuilder msg = new StringBuilder();
        if (!android.text.TextUtils.isEmpty(plan.sourceName)) {
            msg.append("文件：").append(plan.sourceName).append("\n\n");
        }
        msg.append("新增 ").append(plan.added).append(" 条");
        if (plan.identical > 0) msg.append(" · 已存在 ").append(plan.identical).append(" 条");
        msg.append('\n');
        if (plan.conflicts > 0) {
            msg.append("\n有 ").append(plan.conflicts)
                    .append(" 条重复项（同一引擎同一 id，但内容不同）。\n")
                    .append("「跳过重复项」保留现有内容；\n「覆盖安装」用文件里的新内容替换。");
        } else {
            msg.append("\n没有重复项，直接导入即可。");
        }
        if (plan.invalid > 0) msg.append("\n\n另有 ").append(plan.invalid).append(" 条格式无效，将被忽略。");

        AlertDialog.Builder b = new AlertDialog.Builder(act)
                .setTitle("词典导入")
                .setMessage(msg.toString())
                .setCancelable(true)
                .setPositiveButton("覆盖安装", (d, w) -> applyAsync(ctx, plan, true, after))
                .setNegativeButton("跳过重复项", (d, w) -> applyAsync(ctx, plan, false, after));
        // 取消（点窗外/返回）= 什么都不做，一条不写
        AlertDialog dlg = b.create();
        try {
            dlg.show();
        } catch (Throwable t) {
            applyAsync(ctx, plan, false, after);
        }
    }

    private static void applyAsync(final Context ctx, final CustomVoiceDictStore.ImportPlan plan,
                                   final boolean overwrite, final After after) {
        SynthesisLimiter.runBackground(() -> {
            CustomVoiceDictStore.ImportResult res = CustomVoiceDictStore.applyImport(ctx, plan, overwrite);
            int synced = 0;
            try {
                if (res.count > 0) synced = VoiceMetaStore.syncCustomDictAndAliasesPublic(ctx);
            } catch (Throwable ignored) {
            }
            final int fSynced = synced;
            post(ctx, () -> {
                Toast.makeText(ctx, res.message + (fSynced > 0 ? "，已同步 " + fSynced + " 个音色" : ""),
                        Toast.LENGTH_LONG).show();
                if (after != null) after.run(res);
            });
        });
    }

    private static void post(Context ctx, Runnable r) {
        try {
            if (ctx instanceof Activity) {
                ((Activity) ctx).runOnUiThread(r);
            } else {
                r.run();
            }
        } catch (Throwable t) {
            r.run();
        }
    }

    private static Activity unwrap(Context ctx) {
        Context c = ctx;
        int guard = 0;
        while (c instanceof android.content.ContextWrapper && !(c instanceof Activity) && guard++ < 8) {
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        return c instanceof Activity ? (Activity) c : null;
    }
}
