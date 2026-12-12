package com.ytdl.download;

import com.ytdl.net.DirectFileMetadata;

import java.io.File;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable parameter object describing a direct HTTP/HTTPS file download.
 */
public final class DirectDownloadRequest {

    public static final long DEFAULT_STALL_TIMEOUT_MS = 45_000L;
    public static final long DEFAULT_MIN_STALL_BYTES_PER_SEC = 512L;
    public static final long DEFAULT_DISK_RESERVE_BYTES = 64L * 1024L * 1024L; // 64 MB

    private final String url;
    private final DirectFileMetadata metadata;
    private final File outputFile;
    private final String label;
    private final Map<String, String> headers;
    private final Path cookieFile;
    private final boolean resumable;
    private final boolean strictRangeCheck;
    private final boolean dynamicWorkStealing;
    private final String expectedChecksum;
    private final ConflictPolicy conflictPolicy;
    private final TokenBucketRateLimiter globalRateLimiter;
    private final TokenBucketRateLimiter taskRateLimiter;
    private final long stallTimeoutMs;
    private final long minStallBytesPerSec;
    private final long diskReserveBytes;

    private DirectDownloadRequest(Builder b) {
        this.url = b.url;
        this.metadata = b.metadata;
        this.outputFile = b.outputFile;
        this.label = b.label != null ? b.label : (b.outputFile != null ? b.outputFile.getName() : "file");
        this.headers = b.headers.isEmpty()
                ? Collections.<String, String>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, String>(b.headers));
        this.cookieFile = b.cookieFile;
        this.resumable = b.resumable;
        this.strictRangeCheck = b.strictRangeCheck;
        this.dynamicWorkStealing = b.dynamicWorkStealing;
        this.expectedChecksum = b.expectedChecksum;
        this.conflictPolicy = b.conflictPolicy != null ? b.conflictPolicy : ConflictPolicy.AUTO_RENAME;
        this.globalRateLimiter = b.globalRateLimiter;
        this.taskRateLimiter = b.taskRateLimiter;
        this.stallTimeoutMs = b.stallTimeoutMs;
        this.minStallBytesPerSec = b.minStallBytesPerSec;
        this.diskReserveBytes = b.diskReserveBytes;
    }

    public static Builder builder(String url, File outputFile) {
        return new Builder(url, outputFile);
    }

    public String getUrl() {
        return url;
    }

    public DirectFileMetadata getMetadata() {
        return metadata;
    }

    public File getOutputFile() {
        return outputFile;
    }

    public String getLabel() {
        return label;
    }

    public Map<String, String> getHeaders() {
        return headers;
    }

    public Path getCookieFile() {
        return cookieFile;
    }

    public boolean isResumable() {
        return resumable;
    }

    public boolean isStrictRangeCheck() {
        return strictRangeCheck;
    }

    public boolean isDynamicWorkStealing() {
        return dynamicWorkStealing;
    }

    public String getExpectedChecksum() {
        return expectedChecksum;
    }

    public ConflictPolicy getConflictPolicy() {
        return conflictPolicy;
    }

    public TokenBucketRateLimiter getGlobalRateLimiter() {
        return globalRateLimiter;
    }

    public TokenBucketRateLimiter getTaskRateLimiter() {
        return taskRateLimiter;
    }

    public long getStallTimeoutMs() {
        return stallTimeoutMs;
    }

    public long getMinStallBytesPerSec() {
        return minStallBytesPerSec;
    }

    public long getDiskReserveBytes() {
        return diskReserveBytes;
    }

    public Builder toBuilder() {
        return new Builder(url, outputFile)
                .metadata(metadata)
                .label(label)
                .headers(headers)
                .cookieFile(cookieFile)
                .resumable(resumable)
                .strictRangeCheck(strictRangeCheck)
                .dynamicWorkStealing(dynamicWorkStealing)
                .expectedChecksum(expectedChecksum)
                .conflictPolicy(conflictPolicy)
                .globalRateLimiter(globalRateLimiter)
                .taskRateLimiter(taskRateLimiter)
                .stallTimeoutMs(stallTimeoutMs)
                .minStallBytesPerSec(minStallBytesPerSec)
                .diskReserveBytes(diskReserveBytes);
    }

    public static final class Builder {
        private final String url;
        private File outputFile;
        private DirectFileMetadata metadata;
        private String label;
        private final Map<String, String> headers = new LinkedHashMap<String, String>();
        private Path cookieFile;
        private boolean resumable = true;
        private boolean strictRangeCheck = true;
        private boolean dynamicWorkStealing = true;
        private String expectedChecksum;
        private ConflictPolicy conflictPolicy = ConflictPolicy.AUTO_RENAME;
        private TokenBucketRateLimiter globalRateLimiter;
        private TokenBucketRateLimiter taskRateLimiter;
        private long stallTimeoutMs = DEFAULT_STALL_TIMEOUT_MS;
        private long minStallBytesPerSec = DEFAULT_MIN_STALL_BYTES_PER_SEC;
        private long diskReserveBytes = DEFAULT_DISK_RESERVE_BYTES;

        private Builder(String url, File outputFile) {
            if (url == null || url.trim().isEmpty()) {
                throw new IllegalArgumentException("Download URL cannot be empty");
            }
            this.url = url.trim();
            this.outputFile = outputFile;
        }

        public Builder outputFile(File outputFile) {
            this.outputFile = outputFile;
            return this;
        }

        public Builder metadata(DirectFileMetadata metadata) {
            this.metadata = metadata;
            return this;
        }

        public Builder label(String label) {
            this.label = label;
            return this;
        }

        public Builder header(String name, String value) {
            if (name != null && value != null) {
                this.headers.put(name, value);
            }
            return this;
        }

        public Builder headers(Map<String, String> headers) {
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        this.headers.put(e.getKey(), e.getValue());
                    }
                }
            }
            return this;
        }

        public Builder cookieFile(Path cookieFile) {
            this.cookieFile = cookieFile;
            return this;
        }

        public Builder resumable(boolean resumable) {
            this.resumable = resumable;
            return this;
        }

        public Builder strictRangeCheck(boolean strictRangeCheck) {
            this.strictRangeCheck = strictRangeCheck;
            return this;
        }

        public Builder dynamicWorkStealing(boolean dynamicWorkStealing) {
            this.dynamicWorkStealing = dynamicWorkStealing;
            return this;
        }

        public Builder expectedChecksum(String expectedChecksum) {
            this.expectedChecksum = expectedChecksum;
            return this;
        }

        public Builder conflictPolicy(ConflictPolicy conflictPolicy) {
            this.conflictPolicy = conflictPolicy;
            return this;
        }

        public Builder globalRateLimiter(TokenBucketRateLimiter globalRateLimiter) {
            this.globalRateLimiter = globalRateLimiter;
            return this;
        }

        public Builder taskRateLimiter(TokenBucketRateLimiter taskRateLimiter) {
            this.taskRateLimiter = taskRateLimiter;
            return this;
        }

        public Builder stallTimeoutMs(long stallTimeoutMs) {
            this.stallTimeoutMs = stallTimeoutMs;
            return this;
        }

        public Builder minStallBytesPerSec(long minStallBytesPerSec) {
            this.minStallBytesPerSec = Math.max(0L, minStallBytesPerSec);
            return this;
        }

        public Builder diskReserveBytes(long diskReserveBytes) {
            this.diskReserveBytes = Math.max(0L, diskReserveBytes);
            return this;
        }

        public DirectDownloadRequest build() {
            return new DirectDownloadRequest(this);
        }
    }
}
