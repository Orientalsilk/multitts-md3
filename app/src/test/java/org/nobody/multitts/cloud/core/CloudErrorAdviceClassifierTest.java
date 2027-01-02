package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class CloudErrorAdviceClassifierTest {

    @Test
    public void blankErrorFallsBackToDiagnostics() {
        CloudErrorAdviceClassifier.Advice a = CloudErrorAdviceClassifier.classify("  ");
        assertEquals("未检测到具体错误信息", a.summary);
        assertEquals("查看诊断", a.actionLabel);
        assertEquals(CloudErrorAdviceClassifier.ACTION_OPEN_DIAG, a.actionId);
    }

    @Test
    public void classifiesAuthQuotaPoolTimeoutAndUnknown() {
        assertEquals(CloudErrorAdviceClassifier.ACTION_EDIT_KEY,
                CloudErrorAdviceClassifier.classify("HTTP 401 Unauthorized").actionId);
        assertEquals(CloudErrorAdviceClassifier.ACTION_EDIT_KEY,
                CloudErrorAdviceClassifier.classify("鉴权失败").actionId);
        assertEquals(CloudErrorAdviceClassifier.ACTION_LOWER_CONCURRENCY,
                CloudErrorAdviceClassifier.classify("Too Many Requests / 429").actionId);
        assertEquals(CloudErrorAdviceClassifier.ACTION_COMPLETE_POOL,
                CloudErrorAdviceClassifier.classify("no voice available").actionId);
        assertEquals(CloudErrorAdviceClassifier.ACTION_OPEN_DIAG,
                CloudErrorAdviceClassifier.classify("request timed out").actionId);

        CloudErrorAdviceClassifier.Advice other = CloudErrorAdviceClassifier.classify(" 其他错误 ");
        assertEquals("其他错误", other.summary);
        assertEquals("查看诊断", other.actionLabel);
        assertEquals(CloudErrorAdviceClassifier.ACTION_OPEN_DIAG, other.actionId);
    }
}
