package com.ytdl.download;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Thrown when the target filesystem lacks sufficient usable disk space (including safety headroom)
 * to create or continue downloading a file.
 */
public class InsufficientDiskSpaceException extends IOException {

    private final long requiredBytes;
    private final long availableBytes;
    private final Path targetDirectory;

    public InsufficientDiskSpaceException(long requiredBytes, long availableBytes, Path targetDirectory) {
        super(buildMessage(requiredBytes, availableBytes, targetDirectory));
        this.requiredBytes = requiredBytes;
        this.availableBytes = availableBytes;
        this.targetDirectory = targetDirectory;
    }

    public long getRequiredBytes() {
        return requiredBytes;
    }

    public long getAvailableBytes() {
        return availableBytes;
    }

    public Path getTargetDirectory() {
        return targetDirectory;
    }

    private static String buildMessage(long requiredBytes, long availableBytes, Path targetDirectory) {
        String dirStr = targetDirectory != null ? targetDirectory.toAbsolutePath().toString() : "<unknown>";
        return String.format(
                "Insufficient disk space in %s: required %d bytes, available %d bytes",
                dirStr, requiredBytes, availableBytes);
    }
}
