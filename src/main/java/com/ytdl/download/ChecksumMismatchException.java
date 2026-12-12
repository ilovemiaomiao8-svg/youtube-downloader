package com.ytdl.download;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Thrown when a downloaded file's computed digest does not match the expected checksum.
 * The partial file is intentionally preserved on disk so the user can decide whether to retry
 * or keep it.
 */
public class ChecksumMismatchException extends IOException {

    private final ChecksumVerifier.Algorithm algorithm;
    private final String expectedHex;
    private final String actualHex;
    private final Path partialFile;

    public ChecksumMismatchException(ChecksumVerifier.Algorithm algorithm,
                                     String expectedHex,
                                     String actualHex,
                                     Path partialFile) {
        super("Checksum mismatch (" + algorithm.getPrefix() + "): expected "
                + expectedHex + ", actual " + actualHex
                + (partialFile != null ? " [kept partial file: " + partialFile + "]" : ""));
        this.algorithm = algorithm;
        this.expectedHex = expectedHex;
        this.actualHex = actualHex;
        this.partialFile = partialFile;
    }

    public ChecksumVerifier.Algorithm getAlgorithm() {
        return algorithm;
    }

    public String getExpectedHex() {
        return expectedHex;
    }

    public String getActualHex() {
        return actualHex;
    }

    public Path getPartialFile() {
        return partialFile;
    }
}
