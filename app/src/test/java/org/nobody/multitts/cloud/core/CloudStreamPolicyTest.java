package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CloudStreamPolicyTest {

    @Test
    public void retriesOnlyBeforeAnyAudioAndWithinLimits() {
        assertTrue(CloudStreamPolicy.shouldRetryStreamTimeout(false, false, 1, 100, 200, 0, 3));
        assertFalse(CloudStreamPolicy.shouldRetryStreamTimeout(true, false, 1, 100, 200, 0, 3));
        assertFalse(CloudStreamPolicy.shouldRetryStreamTimeout(false, true, 1, 100, 200, 0, 3));
        assertFalse(CloudStreamPolicy.shouldRetryStreamTimeout(false, false, 2, 100, 200, 0, 3));
        assertFalse(CloudStreamPolicy.shouldRetryStreamTimeout(false, false, 1, 200, 200, 0, 3));
        assertFalse(CloudStreamPolicy.shouldRetryStreamTimeout(false, false, 1, 100, 200, 2, 3));

        assertTrue(CloudStreamPolicy.shouldRetryStreamIoError(false, false, 1, 100, 200, 0, 3));
        assertFalse(CloudStreamPolicy.shouldRetryStreamIoError(true, false, 1, 100, 200, 0, 3));
        assertFalse(CloudStreamPolicy.shouldRetryStreamIoError(false, true, 1, 100, 200, 0, 3));
        assertFalse(CloudStreamPolicy.shouldRetryStreamIoError(false, false, 2, 100, 200, 0, 3));
        assertFalse(CloudStreamPolicy.shouldRetryStreamIoError(false, false, 1, 100, 200, 2, 3));
    }

    @Test
    public void classifiesRetryableStatusAndChunkState() {
        assertTrue(CloudStreamPolicy.shouldRetryStreamHttpStatus(401));
        assertTrue(CloudStreamPolicy.shouldRetryStreamHttpStatus(429));
        assertTrue(CloudStreamPolicy.shouldRetryStreamHttpStatus(504));
        assertFalse(CloudStreamPolicy.shouldRetryStreamHttpStatus(400));
        assertFalse(CloudStreamPolicy.shouldRetryStreamHttpStatus(200));

        assertTrue(CloudStreamPolicy.isUsableStreamedFirstChunk(true, 1L, false));
        assertFalse(CloudStreamPolicy.isUsableStreamedFirstChunk(true, 0L, false));
        assertFalse(CloudStreamPolicy.isUsableStreamedFirstChunk(false, 10L, false));
        assertFalse(CloudStreamPolicy.isUsableStreamedFirstChunk(true, 10L, true));

        assertTrue(CloudStreamPolicy.canFallbackAfterUnsupportedGeminiCodec(false));
        assertFalse(CloudStreamPolicy.canFallbackAfterUnsupportedGeminiCodec(true));
        assertTrue(CloudStreamPolicy.isUnsupportedGeminiCodec("audio/MPEG"));
        assertTrue(CloudStreamPolicy.isUnsupportedGeminiCodec("audio/mp3"));
        assertFalse(CloudStreamPolicy.isUnsupportedGeminiCodec("audio/L16;rate=24000"));
        assertFalse(CloudStreamPolicy.isUnsupportedGeminiCodec(null));

        assertTrue(CloudStreamPolicy.isRequestCallbackCurrent(false, 7L, 7L));
        assertFalse(CloudStreamPolicy.isRequestCallbackCurrent(true, 7L, 7L));
        assertFalse(CloudStreamPolicy.isRequestCallbackCurrent(false, 8L, 7L));
    }
}
