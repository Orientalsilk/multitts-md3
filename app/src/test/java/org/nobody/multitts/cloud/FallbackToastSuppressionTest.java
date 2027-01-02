package org.nobody.multitts.cloud;

import org.junit.Test;
import static org.junit.Assert.*;

public class FallbackToastSuppressionTest {
    @Test
    public void offlineFallbackErrorsAreSuppressedFromHostToast() {
        assertNull(DirectTtsPipeline.hostFacingError("Offline fallback completed without audio"));
        assertNull(DirectTtsPipeline.hostFacingError("Offline fallback: timeout"));
        assertNull(DirectTtsPipeline.hostFacingError("Offline bridge rejected unsupported format"));
        assertNull(DirectTtsPipeline.hostFacingError("主引擎失败 / 降级【亲切男声】失败: timeout"));
        assertNull(DirectTtsPipeline.hostFacingError("离线兜底无音频"));
    }

    @Test
    public void allTtsCallbackErrorsAreSuppressedFromHostToast() {
        assertNull(DirectTtsPipeline.hostFacingError("分段缺少可用音色（秦寿）"));
        assertNull(DirectTtsPipeline.hostFacingError("Cloud TTS Error"));
        assertNull(DirectTtsPipeline.hostFacingError("Host audio callback rejected completion"));
        assertNull(DirectTtsPipeline.hostFacingError("Host audio callback start rejected", false));
        assertNull(DirectTtsPipeline.hostFacingError("Cloud TTS Error", true));
        assertNull(DirectTtsPipeline.hostFacingError(null));
        assertNull(DirectTtsPipeline.hostFacingError(""));
    }
}
