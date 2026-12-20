package org.nobody.multitts.cloud;

import java.util.Locale;

/**
 * 常见错误翻译与可执行修复建议中心：
 * 将 401 / 429 / 超时 / 声音池为空 等技术错误翻译成用户能直接点走的修复动作。
 */
public final class CloudErrorActionHelper {

    public static final class Advice {
        public final String summary;
        public final String actionLabel;
        public final String actionId;

        public Advice(String summary, String actionLabel, String actionId) {
            this.summary = summary;
            this.actionLabel = actionLabel;
            this.actionId = actionId;
        }
    }

    public static final String ACTION_EDIT_KEY = "edit_key";
    public static final String ACTION_LOWER_CONCURRENCY = "lower_concurrency";
    public static final String ACTION_COMPLETE_POOL = "complete_pool";
    public static final String ACTION_OPEN_DIAG = "open_diag";

    private CloudErrorActionHelper() {}

    public static Advice classify(String rawError) {
        if (rawError == null || rawError.trim().isEmpty()) {
            return new Advice("未检测到具体错误信息", "查看诊断", ACTION_OPEN_DIAG);
        }
        String m = rawError.toLowerCase(Locale.US);
        if (m.contains("401") || m.contains("403") || m.contains("unauthorized")
                || m.contains("invalid api key") || m.contains("api key")
                || m.contains("authentication") || m.contains("鉴权")) {
            return new Advice("API Key 无效或已过期，请检查对应引擎密钥配置", "去填写 Key", ACTION_EDIT_KEY);
        }
        if (m.contains("429") || m.contains("rate limit") || m.contains("too many")
                || m.contains("quota") || m.contains("限流") || m.contains("配额")) {
            return new Advice("触发接口限流或配额不足，建议切换 Key 或降低并发", "降低并发", ACTION_LOWER_CONCURRENCY);
        }
        if (m.contains("声音池为空") || m.contains("empty pool") || m.contains("no voice")) {
            return new Advice("当前原生声音池为空，无法自动分配角色音色", "去补全模板", ACTION_COMPLETE_POOL);
        }
        if (m.contains("timeout") || m.contains("timed out") || m.contains("超时")) {
            return new Advice("网络请求超时，系统会自动暂切离线兜底并在冷却后重试", "查看诊断", ACTION_OPEN_DIAG);
        }
        return new Advice(rawError.trim(), "查看诊断", ACTION_OPEN_DIAG);
    }

    /** 弹出带一键修复按钮的统一报错提示框。 */
    public static void showAdviceDialog(android.app.Activity activity, String title, String rawError) {
        if (activity == null || activity.isFinishing()) return;
        final Advice advice = classify(rawError);
        try {
            new android.app.AlertDialog.Builder(activity)
                    .setTitle(title != null && !title.isEmpty() ? title : "操作遇到问题")
                    .setMessage(advice.summary)
                    .setPositiveButton(advice.actionLabel, (d, w) -> executeAction(activity, advice.actionId))
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Throwable ignored) {}
    }

    public static void executeAction(android.app.Activity activity, String actionId) {
        if (activity == null || actionId == null) return;
        try {
            if (ACTION_EDIT_KEY.equals(actionId) || ACTION_LOWER_CONCURRENCY.equals(actionId)) {
                activity.startActivity(new android.content.Intent(activity,
                        org.nobody.multitts.cloud.ui.CloudEngineActivity.class));
            } else if (ACTION_COMPLETE_POOL.equals(actionId)) {
                SynthesisLimiter.runBackground(() -> {
                    RoleTemplateHelper.TemplateResult tr = RoleTemplateHelper.completeTemplates(activity);
                    org.nobody.multitts.cloud.ui.CloudThemeHelper.safeRunOnUi(activity, () ->
                            android.widget.Toast.makeText(activity,
                                    tr != null && tr.message != null ? tr.message : "模板补全已完成",
                                    android.widget.Toast.LENGTH_LONG).show());
                });
            } else {
                TtsDiagnostics.showDialog(activity);
            }
        } catch (Throwable ignored) {}
    }
}
