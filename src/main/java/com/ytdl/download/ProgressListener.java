package com.ytdl.download;

/**
 * Callback interface for reporting stream download progress.
 */
public interface ProgressListener {

    void onStart(String label, long totalBytes);

    void onProgress(String label, long downloadedBytes, long totalBytes);

    void onComplete(String label, long totalBytes);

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
