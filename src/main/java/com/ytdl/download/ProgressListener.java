package com.ytdl.download;

/**
 * Callback interface for reporting stream download progress.
 */
public interface ProgressListener {

    void onStart(String label, long totalBytes);

    void onProgress(String label, long downloadedBytes, long totalBytes);

    void onComplete(String label, long totalBytes);

    /**
     * Optional lifecycle stage hook (e.g. "VERIFYING", "REMOTE_CHANGED", "FALLBACK_SINGLE_STREAM").
     */
    default void onStage(String label, String stage) {
    }

    ProgressListener NOOP = new ProgressListener() {
        @Override
        public void onStart(String label, long totalBytes) {
        }

        @Override
        public void onProgress(String label, long downloadedBytes, long totalBytes) {
        }

        @Override
        public void onComplete(String label, long totalBytes) {
        }
    };
}
