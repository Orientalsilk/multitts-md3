package org.nobody.multitts.cloud.core;

import java.util.Locale;

/**
 * 云引擎错误 → 用户可执行修复建议的分类策略（纯 Java）。
 * 只做文本判定与建议产出，不依赖 Android 弹窗。
 */
public final class CloudErrorAdviceClassifier {

    public static final String ACTION_EDIT_KEY = "edit_key";
    public static final String ACTION_LOWER_CONCURRENCY = "lower_concurrency";
    public static final String ACTION_COMPLETE_POOL = "complete_pool";
    public static final String ACTION_OPEN_DIAG = "open_diag";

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

    private CloudErrorAdviceClassifier() {
    }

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
}
