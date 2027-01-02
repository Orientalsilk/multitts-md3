package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PipelineCompletionPolicyTest {

    @Test
    public void validatesPrefetchFreshnessAndAudioCompleteness() {
        assertTrue(PipelineCompletionPolicy.isPrefetchResultCurrent(false, 7L, 7L, false, false));
        assertFalse(PipelineCompletionPolicy.isPrefetchResultCurrent(true, 7L, 7L, false, false));
        assertFalse(PipelineCompletionPolicy.isPrefetchResultCurrent(false, 7L, 8L, false, false));
        assertFalse(PipelineCompletionPolicy.isPrefetchResultCurrent(false, 7L, 7L, true, false));
        assertFalse(PipelineCompletionPolicy.isPrefetchResultCurrent(false, 7L, 7L, false, true));

        assertTrue(PipelineCompletionPolicy.isPrefetchAudioComplete(true, false, true));
        assertFalse(PipelineCompletionPolicy.isPrefetchAudioComplete(false, false, true));
        assertFalse(PipelineCompletionPolicy.isPrefetchAudioComplete(true, true, true));
        assertFalse(PipelineCompletionPolicy.isPrefetchAudioComplete(true, false, false));
    }

    @Test
    public void evaluatesCloudAndOfflineSegmentCompletion() {
        assertTrue(PipelineCompletionPolicy.isCloudSegmentComplete(true, true, null));
        assertFalse(PipelineCompletionPolicy.isCloudSegmentComplete(false, true, null));
        assertFalse(PipelineCompletionPolicy.isCloudSegmentComplete(true, false, null));
        assertFalse(PipelineCompletionPolicy.isCloudSegmentComplete(true, true, "late provider error"));

        assertTrue(PipelineCompletionPolicy.isOfflineSegmentComplete(true, true, null, false, true));
        assertFalse(PipelineCompletionPolicy.isOfflineSegmentComplete(false, true, null, false, true));
        assertFalse(PipelineCompletionPolicy.isOfflineSegmentComplete(true, false, null, false, true));
        assertFalse(PipelineCompletionPolicy.isOfflineSegmentComplete(true, true, "late host error", false, true));
        assertFalse(PipelineCompletionPolicy.isOfflineSegmentComplete(true, true, null, true, true));
        assertFalse(PipelineCompletionPolicy.isOfflineSegmentComplete(true, true, null, false, false));

        assertTrue(PipelineCompletionPolicy.isOfflineNoAudioFailure("Offline fallback completed without audio"));
        assertFalse(PipelineCompletionPolicy.isOfflineNoAudioFailure("Unsupported offline PCM format"));
        assertFalse(PipelineCompletionPolicy.isOfflineNoAudioFailure(null));
    }
}
