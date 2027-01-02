package org.nobody.multitts.cloud;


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

    public static final String ACTION_EDIT_KEY = org.nobody.multitts.cloud.core.CloudErrorAdviceClassifier.ACTION_EDIT_KEY;
    public static final String ACTION_LOWER_CONCURRENCY = org.nobody.multitts.cloud.core.CloudErrorAdviceClassifier.ACTION_LOWER_CONCURRENCY;
    public static final String ACTION_COMPLETE_POOL = org.nobody.multitts.cloud.core.CloudErrorAdviceClassifier.ACTION_COMPLETE_POOL;
    public static final String ACTION_OPEN_DIAG = org.nobody.multitts.cloud.core.CloudErrorAdviceClassifier.ACTION_OPEN_DIAG;

    private CloudErrorActionHelper() {}

    public static Advice classify(String rawError) {
        org.nobody.multitts.cloud.core.CloudErrorAdviceClassifier.Advice a =
                org.nobody.multitts.cloud.core.CloudErrorAdviceClassifier.classify(rawError);
        return new Advice(a.summary, a.actionLabel, a.actionId);
    }

    /** 弹出带一键修复按钮的统一报错提示框。 */
    public static void showAdviceDialog(android.app.Activity activity, String title, String rawError) {
        if (activity == null || activity.isFinishing()) return;
        final Advice advice = classify(rawError);
        try {
            org.nobody.multitts.cloud.ui.CloudThemeHelper.confirm(activity,
                    title != null && !title.isEmpty() ? title : "操作遇到问题",
                    advice.summary, advice.actionLabel,
                    () -> executeAction(activity, advice.actionId), "关闭", null);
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
