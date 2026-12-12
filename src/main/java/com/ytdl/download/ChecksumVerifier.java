package com.ytdl.download;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.zip.CRC32;

/**
 * Integrity verifier supporting SHA-256, SHA-1, MD5, and CRC32 using JDK built-in primitives.
 * Supports both zero-extra-read streaming hashing (for single-stream downloads) and sequential
 * post-download {@link FileChannel} scanning (for multi-threaded chunked downloads).
 */
public final class ChecksumVerifier {

    private static final int VERIFY_BUFFER_SIZE = 1024 * 1024; // 1 MB sequential scan buffer
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private ChecksumVerifier() {
    }

    public enum Algorithm {
        SHA256("sha256", "SHA-256", 64),
        SHA1("sha1", "SHA-1", 40),
        MD5("md5", "MD5", 32),
        CRC32("crc32", null, 8);

        private final String prefix;
        private final String jcaName;
        private final int hexLength;

        Algorithm(String prefix, String jcaName, int hexLength) {
            this.prefix = prefix;
            this.jcaName = jcaName;
            this.hexLength = hexLength;
        }

        public String getPrefix() {
            return prefix;
        }

        public int getHexLength() {
            return hexLength;
        }

        public static Algorithm fromName(String name) {
            if (name == null) {
                throw new IllegalArgumentException("Checksum algorithm cannot be null");
            }
            String norm = name.trim().toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
            switch (norm) {
                case "sha256":
                    return SHA256;
                case "sha1":
                    return SHA1;
                case "md5":
                    return MD5;
                case "crc32":
                    return CRC32;
                default:
                    throw new IllegalArgumentException("Unsupported checksum algorithm: " + name
                            + " (supported: sha256, sha1, md5, crc32)");
            }
        }
    }

    public static final class ChecksumSpec {
        private final Algorithm algorithm;
        private final String expectedHex;

        public ChecksumSpec(Algorithm algorithm, String expectedHex) {
            if (algorithm == null) {
                throw new IllegalArgumentException("Algorithm cannot be null");
            }
            String norm = normalizeAndValidateHex(expectedHex, algorithm);
            this.algorithm = algorithm;
            this.expectedHex = norm;
        }

        public Algorithm getAlgorithm() {
            return algorithm;
        }

        public String getExpectedHex() {
            return expectedHex;
        }

        public String toNormalizedString() {
            return algorithm.getPrefix() + ":" + expectedHex;
        }

        @Override
        public String toString() {
            return toNormalizedString();
        }
    }

    public static final class VerificationResult {
        private final Algorithm algorithm;
        private final String expectedHex;
        private final String actualHex;
        private final boolean matched;

        public VerificationResult(Algorithm algorithm, String expectedHex, String actualHex, boolean matched) {
            this.algorithm = algorithm;
            this.expectedHex = expectedHex;
            this.actualHex = actualHex;
            this.matched = matched;
        }

        public Algorithm getAlgorithm() {
            return algorithm;
        }

        public String getExpectedHex() {
            return expectedHex;
        }

        public String getActualHex() {
            return actualHex;
        }

        public boolean isMatched() {
            return matched;
        }
    }

    /**
     * Streaming hasher for inline verification during single-stream downloads.
     */
    public static final class StreamHasher {
        private final Algorithm algorithm;
        private final MessageDigest digest;
        private final CRC32 crc32;

        private StreamHasher(Algorithm algorithm) {
            this.algorithm = algorithm;
            if (algorithm == Algorithm.CRC32) {
                this.digest = null;
                this.crc32 = new CRC32();
            } else {
                try {
                    this.digest = MessageDigest.getInstance(algorithm.jcaName);
                } catch (NoSuchAlgorithmException e) {
                    throw new IllegalStateException("Missing standard JDK digest: " + algorithm.jcaName, e);
                }
                this.crc32 = null;
            }
        }

        public Algorithm getAlgorithm() {
            return algorithm;
        }

        public void update(byte[] buffer, int offset, int length) {
            if (length <= 0) {
                return;
            }
            if (crc32 != null) {
                crc32.update(buffer, offset, length);
            } else {
                digest.update(buffer, offset, length);
            }
        }

        public String finishHex() {
            if (crc32 != null) {
                return String.format(Locale.ROOT, "%08x", crc32.getValue() & 0xFFFFFFFFL);
            }
            return toHex(digest.digest());
        }
    }

    /**
     * Parses a checksum string in either {@code "algo:hex"} form (e.g. {@code "sha256:abcd..."},
     * {@code "md5:..."}, {@code "sha-256:..."}, {@code "crc32:..."}) or bare hex (auto-detected by length).
     */
    public static ChecksumSpec parseSpec(String rawSpec) {
        if (rawSpec == null || rawSpec.trim().isEmpty()) {
            return null;
        }
        String trimmed = rawSpec.trim();
        int colon = trimmed.indexOf(':');
        if (colon > 0) {
            Algorithm algo = Algorithm.fromName(trimmed.substring(0, colon));
            String hex = trimmed.substring(colon + 1).trim();
            return new ChecksumSpec(algo, hex);
        }
        // Bare hex: infer algorithm by exact length
        String bare = trimmed.toLowerCase(Locale.ROOT);
        for (Algorithm algo : Algorithm.values()) {
            if (bare.length() == algo.getHexLength()) {
                return new ChecksumSpec(algo, bare);
            }
        }
        throw new IllegalArgumentException("Cannot infer checksum algorithm from '" + rawSpec
                + "': use 'sha256:<hex>', 'sha1:<hex>', 'md5:<hex>', or 'crc32:<hex>'");
    }

    public static StreamHasher newHasher(Algorithm algorithm) {
        if (algorithm == null) {
            throw new IllegalArgumentException("Algorithm cannot be null");
        }
        return new StreamHasher(algorithm);
    }

    /**
     * Computes the lowercase hex checksum of {@code file} sequentially using a 1MB heap buffer.
     */
    public static String computeFileHash(Path file,
                                         Algorithm algorithm,
                                         DownloadControl control) throws IOException {
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;
        StreamHasher hasher = newHasher(algorithm);
        byte[] buf = new byte[VERIFY_BUFFER_SIZE];
        ByteBuffer bb = ByteBuffer.wrap(buf);

        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            while (true) {
                if (ctrl.isCancelled()) {
                    throw new DownloadCancelledException();
                }
                if (ctrl.isPaused()) {
                    throw new DownloadPausedException();
                }
                bb.clear();
                int read = channel.read(bb);
                if (read < 0) {
                    break;
                }
                if (read > 0) {
                    hasher.update(buf, 0, read);
                }
            }
        }
        return hasher.finishHex();
    }

    /**
     * Verifies {@code file} against {@code expectedSpec}. Throws {@link ChecksumMismatchException}
     * if the computed digest does not match.
     */
    public static VerificationResult verifyFile(Path file,
                                                ChecksumSpec spec,
                                                DownloadControl control) throws IOException {
        String actual = computeFileHash(file, spec.getAlgorithm(), control);
        boolean matched = spec.getExpectedHex().equalsIgnoreCase(actual);
        if (!matched) {
            throw new ChecksumMismatchException(spec.getAlgorithm(), spec.getExpectedHex(), actual, file);
        }
        return new VerificationResult(spec.getAlgorithm(), spec.getExpectedHex(), actual, true);
    }

    public static VerificationResult verifyFile(Path file, String rawSpec, DownloadControl control)
            throws IOException {
        ChecksumSpec spec = parseSpec(rawSpec);
        if (spec == null) {
            throw new IllegalArgumentException("Expected checksum spec cannot be empty");
        }
        return verifyFile(file, spec, control);
    }

    public static VerificationResult verifyDigestValue(ChecksumSpec spec, String actualHex, Path partialFile)
            throws ChecksumMismatchException {
        boolean matched = spec.getExpectedHex().equalsIgnoreCase(actualHex);
        if (!matched) {
            throw new ChecksumMismatchException(spec.getAlgorithm(), spec.getExpectedHex(), actualHex, partialFile);
        }
        return new VerificationResult(spec.getAlgorithm(), spec.getExpectedHex(), actualHex, true);
    }

    private static String normalizeAndValidateHex(String rawHex, Algorithm algo) {
        if (rawHex == null || rawHex.trim().isEmpty()) {
            throw new IllegalArgumentException("Checksum value cannot be empty for " + algo.getPrefix());
        }
        String norm = rawHex.trim().toLowerCase(Locale.ROOT);
        if (norm.length() != algo.getHexLength()) {
            throw new IllegalArgumentException("Invalid " + algo.getPrefix() + " checksum length: expected "
                    + algo.getHexLength() + " hex chars, got " + norm.length());
        }
        for (int i = 0; i < norm.length(); i++) {
            char c = norm.charAt(i);
            boolean isHex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!isHex) {
                throw new IllegalArgumentException("Invalid hex character in checksum: '" + c + "'");
            }
        }
        return norm;
    }

    private static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX_DIGITS[v >>> 4];
            out[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
        }
        return new String(out);
    }
}
