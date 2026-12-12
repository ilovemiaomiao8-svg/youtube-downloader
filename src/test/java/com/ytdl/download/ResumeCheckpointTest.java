package com.ytdl.download;

import com.ytdl.net.DirectFileMetadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ResumeCheckpointTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testV2RoundTripAndCompatibilityChecks() throws IOException {
        File partFile = new File(tempFolder.getRoot(), "archive.tar.gz.part");
        Files.write(partFile.toPath(), new byte[1024]);

        DirectFileMetadata meta = DirectFileMetadata.builder("https://example.com/archive.tar.gz")
                .finalUrl("https://cdn.example.com/objects/archive.tar.gz?sig=1")
                .contentLength(1024L)
                .supportsRange(true)
                .etag("\"strong-etag-1\"")
                .lastModified("Fri, 11 Dec 2026 12:00:00 GMT")
                .contentType("application/gzip", "application/gzip")
                .build();

        ResumeCheckpoint cp = ResumeCheckpoint.createFreshForDirect(partFile, meta, 256L, "sha256:" + repeat('a', 64));
        cp.markChunkCompleted(0, true);
        cp.markChunkCompleted(2, true);
        cp.flush();

        String rawJson = new String(Files.readAllBytes(ResumeCheckpoint.metaFileForPart(partFile).toPath()), StandardCharsets.UTF_8);
        assertTrue(rawJson.contains("\"schemaVersion\":2"));

        ResumeCheckpoint loaded = ResumeCheckpoint.loadExisting(partFile);
        assertNotNull(loaded);
        assertEquals(1024L, loaded.getTotalLength());
        assertEquals(256L, loaded.getChunkSize());
        assertEquals(4, loaded.getTotalChunks());
        assertEquals(2, loaded.getCompletedChunkCount());
        assertTrue(loaded.isChunkCompleted(0));
        assertFalse(loaded.isChunkCompleted(1));
        assertTrue(loaded.isChunkCompleted(2));
        assertFalse(loaded.isChunkCompleted(3));
        assertEquals("https://example.com/archive.tar.gz", loaded.getSourceUrl());
        assertEquals("https://cdn.example.com/objects/archive.tar.gz?sig=1", loaded.getFinalUrl());
        assertEquals("\"strong-etag-1\"", loaded.getEtag());
        assertFalse(loaded.isEtagWeak());
        assertEquals("Fri, 11 Dec 2026 12:00:00 GMT", loaded.getLastModified());
        assertEquals("application/gzip", loaded.getContentType());
        assertTrue(loaded.isSupportsRange());
        assertEquals("sha256:" + repeat('a', 64), loaded.getExpectedChecksum());

        // Same metadata -> compatible
        assertTrue(loaded.isCompatibleWith(meta));

        // Different strong ETag -> incompatible
        DirectFileMetadata changedEtag = DirectFileMetadata.builder("https://example.com/archive.tar.gz")
                .contentLength(1024L)
                .etag("\"strong-etag-2\"")
                .lastModified("Fri, 11 Dec 2026 12:00:00 GMT")
                .build();
        assertFalse(loaded.isCompatibleWith(changedEtag));

        // Different length -> incompatible
        DirectFileMetadata changedLen = DirectFileMetadata.builder("https://example.com/archive.tar.gz")
                .contentLength(2048L)
                .etag("\"strong-etag-1\"")
                .build();
        assertFalse(loaded.isCompatibleWith(changedLen));

        // Different Last-Modified when ETag absent -> incompatible
        DirectFileMetadata changedLm = DirectFileMetadata.builder("https://example.com/archive.tar.gz")
                .contentLength(1024L)
                .lastModified("Sat, 12 Dec 2026 12:00:00 GMT")
                .build();
        assertFalse(loaded.isCompatibleWith(changedLm));
    }

    @Test
    public void testBackwardCompatibleV1Read() throws IOException {
        File partFile = new File(tempFolder.getRoot(), "legacy.mp4.part");
        Files.write(partFile.toPath(), new byte[400]);
        File metaFile = ResumeCheckpoint.metaFileForPart(partFile);

        String v1Json = "{\"totalLength\":400,\"chunkSize\":100,\"totalChunks\":4,\"completedBits\":\"1010\"}";
        Files.write(metaFile.toPath(), v1Json.getBytes(StandardCharsets.UTF_8));

        ResumeCheckpoint loaded = ResumeCheckpoint.loadOrCreate(partFile, 400L, 100L);
        assertEquals(4, loaded.getTotalChunks());
        assertEquals(2, loaded.getCompletedChunkCount());
        assertEquals(200L, loaded.getCompletedBytes());
        assertTrue(loaded.isChunkCompleted(0));
        assertFalse(loaded.isChunkCompleted(1));
        assertTrue(loaded.isChunkCompleted(2));
        assertFalse(loaded.isChunkCompleted(3));
    }

    @Test
    public void testConcurrentMarkCompletedAndFlush() throws Exception {
        File partFile = new File(tempFolder.getRoot(), "concurrent.bin.part");
        int chunks = 64;
        ResumeCheckpoint cp = new ResumeCheckpoint(
                ResumeCheckpoint.metaFileForPart(partFile), chunks * 1024L, 1024L, chunks, null, 500L);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Void>> futures = new ArrayList<Future<Void>>();
            for (int i = 0; i < chunks; i++) {
                final int idx = i;
                futures.add(pool.submit(new Callable<Void>() {
                    @Override
                    public Void call() {
                        cp.markChunkCompleted(idx);
                        return null;
                    }
                }));
            }
            for (Future<Void> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        cp.flush();

        ResumeCheckpoint reloaded = ResumeCheckpoint.loadExisting(partFile);
        assertNotNull(reloaded);
        assertEquals(chunks, reloaded.getCompletedChunkCount());
        assertTrue(reloaded.isAllCompleted());
    }

    private static String repeat(char c, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }
}
