package com.ytdl.download;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class RateLimiterAndChecksumTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testRateLimitSpecParsing() {
        assertEquals(0L, TokenBucketRateLimiter.parseRateLimit(null));
        assertEquals(0L, TokenBucketRateLimiter.parseRateLimit("0"));
        assertEquals(0L, TokenBucketRateLimiter.parseRateLimit("unlimited"));
        assertEquals(512_000L, TokenBucketRateLimiter.parseRateLimit("500K"));
        assertEquals(2L * 1024L * 1024L, TokenBucketRateLimiter.parseRateLimit("2M"));
        assertEquals(Math.round(1.5 * 1024 * 1024), TokenBucketRateLimiter.parseRateLimit("1.5MB/s"));
        assertEquals(1024L, TokenBucketRateLimiter.parseRateLimit("1024"));

        try {
            TokenBucketRateLimiter.parseRateLimit("fast");
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void testRateLimiterThrottlesAndRespondsQuicklyToCancel() throws Exception {
        // 128 KB/s with 64 KB burst -> consuming 128 KB should take ~400-600ms after draining burst
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(128 * 1024);
        assertEquals(128 * 1024 / 10, limiter.recommendedReadSize(128 * 1024));

        // Drain initial 64KB burst
        limiter.acquire(64 * 1024, DownloadControl.NONE);
        long t0 = System.nanoTime();
        limiter.acquire(32 * 1024, DownloadControl.NONE);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertTrue("Expected rate limiting delay >= 180ms, got " + elapsedMs + "ms", elapsedMs >= 180L);

        // Verify cancel interrupts a long rate-limit wait within < 300ms
        TokenBucketRateLimiter slowLimiter = new TokenBucketRateLimiter(1024); // 1 KB/s
        slowLimiter.acquire(64 * 1024, DownloadControl.NONE); // drain initial 64KB burst
        DownloadControl control = new DownloadControl();
        ScheduledExecutorService sched = Executors.newSingleThreadScheduledExecutor();
        try {
            sched.schedule(control::cancel, 80L, TimeUnit.MILLISECONDS);
            long cancelStart = System.nanoTime();
            try {
                slowLimiter.acquire(32 * 1024, control);
                fail("Expected DownloadCancelledException");
            } catch (DownloadCancelledException expected) {
                long stopLatencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStart);
                assertTrue("Cancel should wake up promptly (<500ms), got " + stopLatencyMs + "ms",
                        stopLatencyMs < 500L);
            }
        } finally {
            sched.shutdownNow();
        }
    }

    @Test
    public void testDynamicRateUnlimitedUnblocksImmediately() throws Exception {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(1024);
        limiter.acquire(64 * 1024, DownloadControl.NONE); // drain burst

        ScheduledExecutorService sched = Executors.newSingleThreadScheduledExecutor();
        try {
            sched.schedule(() -> limiter.setRateBytesPerSec(0L), 60L, TimeUnit.MILLISECONDS);
            long t0 = System.nanoTime();
            limiter.acquire(100 * 1024, DownloadControl.NONE);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            assertTrue("Switching to unlimited should unblock immediately, got " + elapsedMs + "ms",
                    elapsedMs < 500L);
        } finally {
            sched.shutdownNow();
        }
    }

    @Test
    public void testChecksumAllAlgorithmsAndMismatch() throws IOException {
        byte[] data = "hello world".getBytes(StandardCharsets.UTF_8);
        File f = new File(tempFolder.getRoot(), "sample.txt");
        Files.write(f.toPath(), data);

        // Known vectors for "hello world"
        String sha256 = "b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9";
        String sha1 = "2aae6c35c94fcfb415dbe95f408b9ce91ee846ed";
        String md5 = "5eb63bbbe01eeed093cb22bb8f5acdc3";
        String crc32 = "0d4a1185";

        // Prefix form & bare auto-detect
        assertTrue(ChecksumVerifier.verifyFile(f.toPath(), "sha256:" + sha256, DownloadControl.NONE).isMatched());
        assertTrue(ChecksumVerifier.verifyFile(f.toPath(), sha256.toUpperCase(), DownloadControl.NONE).isMatched());
        assertTrue(ChecksumVerifier.verifyFile(f.toPath(), "sha-1:" + sha1, DownloadControl.NONE).isMatched());
        assertTrue(ChecksumVerifier.verifyFile(f.toPath(), "md5:" + md5, DownloadControl.NONE).isMatched());
        assertTrue(ChecksumVerifier.verifyFile(f.toPath(), "crc32:" + crc32, DownloadControl.NONE).isMatched());

        // StreamHasher matches file hash
        ChecksumVerifier.StreamHasher hasher = ChecksumVerifier.newHasher(ChecksumVerifier.Algorithm.SHA256);
        hasher.update(data, 0, 5);
        hasher.update(data, 5, data.length - 5);
        assertEquals(sha256, hasher.finishHex());

        // Mismatch throws ChecksumMismatchException and keeps file intact
        try {
            ChecksumVerifier.verifyFile(f.toPath(), "sha256:" + sha256.replace('b', '0'), DownloadControl.NONE);
            fail("Expected ChecksumMismatchException");
        } catch (ChecksumMismatchException e) {
            assertEquals(ChecksumVerifier.Algorithm.SHA256, e.getAlgorithm());
            assertEquals(sha256, e.getActualHex());
            assertEquals(f.toPath(), e.getPartialFile());
            assertTrue("Partial file must remain on disk on checksum mismatch", f.isFile());
        }
    }
}
