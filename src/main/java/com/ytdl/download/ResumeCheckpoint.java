package com.ytdl.download;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.ytdl.net.DirectFileMetadata;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.BitSet;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Persistent chunk-level checkpoint stored next to a {@code .part} file ({@code <file>.part.meta})
 * enabling crash-safe pause/resume downloads.
 *
 * <p>Schema v2 records remote validators ({@code finalUrl}, {@code etag}, {@code etagWeak},
 * {@code lastModified}, {@code contentType}, {@code supportsRange}, {@code expectedChecksum})
 * while remaining backward-compatible with legacy v1 checkpoints.</p>
 *
 * <p>Uses a short-lived {@link ReentrantLock} for in-memory state snapshots, serializes disk I/O
 * on a dedicated I/O lock outside the state lock, flushes temporary metadata via
 * {@link FileChannel#force(boolean) force(true)}, retries Windows atomic moves against transient
 * AV/indexer locks, and coalesces frequent chunk completion writes with a 500ms throttle.</p>
 */
public final class ResumeCheckpoint {

    public static final int SCHEMA_VERSION = 2;
    public static final int MAX_TOTAL_CHUNKS = 1_000_000;
    public static final long DEFAULT_FLUSH_INTERVAL_MS = 500L;

    private static final int ATOMIC_MOVE_RETRIES = 3;
    private static final long[] MOVE_RETRY_BACKOFF_MS = {30L, 60L, 100L};
    private static final Gson GSON = new GsonBuilder().create();

    private final File metaFile;
    private final long totalLength;
    private final long chunkSize;
    private final int totalChunks;
    private final BitSet completedChunks;

    private final ReentrantLock stateLock = new ReentrantLock();
    private final ReentrantLock ioLock = new ReentrantLock();

    private String sourceUrl;
    private String finalUrl;
    private String etag;
    private boolean etagWeak;
    private String lastModified;
    private String contentType;
    private boolean supportsRange;
    private String expectedChecksum;
    private long updatedAtEpochMs;
    private long stateVersion;

    private final long flushIntervalNs;
    private volatile boolean dirty;
    private volatile long lastFlushNs;

    public ResumeCheckpoint(File metaFile, long totalLength, long chunkSize, int totalChunks, BitSet completedChunks) {
        this(metaFile, totalLength, chunkSize, totalChunks, completedChunks, DEFAULT_FLUSH_INTERVAL_MS);
    }

    public ResumeCheckpoint(File metaFile,
                            long totalLength,
                            long chunkSize,
                            int totalChunks,
                            BitSet completedChunks,
                            long flushIntervalMs) {
        this.metaFile = metaFile;
        this.totalLength = totalLength;
        this.chunkSize = chunkSize;
        this.totalChunks = totalChunks;
        this.completedChunks = completedChunks != null ? (BitSet) completedChunks.clone() : new BitSet(Math.max(0, totalChunks));
        this.flushIntervalNs = Math.max(0L, flushIntervalMs) * 1_000_000L;
        this.updatedAtEpochMs = System.currentTimeMillis();
    }

    public static File metaFileForPart(File partFile) {
        return new File(partFile.getAbsolutePath() + ".meta");
    }

    public static int computeTotalChunks(long totalLength, long chunkSize) {
        if (totalLength <= 0L || chunkSize <= 0L) {
            return 0;
        }
        long chunks = (totalLength + chunkSize - 1L) / chunkSize;
        if (chunks > MAX_TOTAL_CHUNKS) {
            throw new IllegalArgumentException("Chunk count exceeds limit (" + MAX_TOTAL_CHUNKS + "): " + chunks);
        }
        return (int) chunks;
    }

    /**
     * Loads an existing checkpoint (v1 or v2) if the {@code .part.meta} file is valid, regardless of
     * whether the remote length matches. Returns {@code null} if absent or corrupt.
     */
    public static ResumeCheckpoint loadExisting(File partFile) {
        if (partFile == null) {
            return null;
        }
        File metaFile = metaFileForPart(partFile);
        if (!metaFile.isFile()) {
            return null;
        }
        try {
            String json = new String(Files.readAllBytes(metaFile.toPath()), StandardCharsets.UTF_8);
            PersistedState state = GSON.fromJson(json, PersistedState.class);
            if (state == null || state.totalLength < 0 || state.chunkSize <= 0 || state.totalChunks < 0) {
                return null;
            }
            if (state.totalLength > 0) {
                long expectedChunks = (state.totalLength + state.chunkSize - 1L) / state.chunkSize;
                if (expectedChunks != state.totalChunks || state.totalChunks > MAX_TOTAL_CHUNKS) {
                    return null;
                }
            }
            BitSet bits = decodeBitSet(state.completedBits, state.totalChunks);
            ResumeCheckpoint cp = new ResumeCheckpoint(metaFile, state.totalLength, state.chunkSize, state.totalChunks, bits);
            cp.sourceUrl = state.sourceUrl;
            cp.finalUrl = state.finalUrl;
            cp.etag = state.etag;
            cp.etagWeak = state.etagWeak;
            cp.lastModified = state.lastModified;
            cp.contentType = state.contentType;
            cp.supportsRange = state.supportsRange;
            cp.expectedChecksum = state.expectedChecksum;
            cp.updatedAtEpochMs = state.updatedAtEpochMs > 0 ? state.updatedAtEpochMs : System.currentTimeMillis();
            return cp;
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Loads an existing checkpoint if it matches the expected totalLength and partFile size.
     * Otherwise creates a fresh checkpoint.
     */
    public static ResumeCheckpoint loadOrCreate(File partFile, long totalLength, long defaultChunkSize) {
        ResumeCheckpoint existing = loadExisting(partFile);
        if (existing != null
                && partFile.isFile()
                && partFile.length() == totalLength
                && existing.totalLength == totalLength) {
            return existing;
        }
        File metaFile = metaFileForPart(partFile);
        int totalChunks = computeTotalChunks(totalLength, defaultChunkSize);
        return new ResumeCheckpoint(metaFile, totalLength, defaultChunkSize, totalChunks, new BitSet(totalChunks));
    }

    /**
     * Loads an existing checkpoint for a direct HTTP download if the {@code .part} file exists,
     * matches {@code totalLength}, and passes remote validator consistency checks (strong ETag /
     * Last-Modified). Otherwise creates a fresh v2 checkpoint populated with the metadata.
     */
    public static ResumeCheckpoint loadOrCreateForDirect(File partFile,
                                                         DirectFileMetadata metadata,
                                                         long defaultChunkSize,
                                                         String expectedChecksum) {
        long totalLength = metadata.getContentLength();
        ResumeCheckpoint existing = loadExisting(partFile);
        if (existing != null
                && partFile.isFile()
                && partFile.length() == totalLength
                && existing.isCompatibleWith(metadata)) {
            existing.applyMetadataUpdates(metadata, expectedChecksum);
            return existing;
        }
        return createFreshForDirect(partFile, metadata, defaultChunkSize, expectedChecksum);
    }

    /**
     * Always creates a fresh v2 checkpoint populated with remote metadata.
     */
    public static ResumeCheckpoint createFreshForDirect(File partFile,
                                                        DirectFileMetadata metadata,
                                                        long defaultChunkSize,
                                                        String expectedChecksum) {
        File metaFile = metaFileForPart(partFile);
        long totalLength = Math.max(0L, metadata.getContentLength());
        long effectiveChunkSize = Math.max(1L, defaultChunkSize);
        int totalChunks = totalLength > 0L ? computeTotalChunks(totalLength, effectiveChunkSize) : 0;
        ResumeCheckpoint cp = new ResumeCheckpoint(metaFile, totalLength, effectiveChunkSize, totalChunks, new BitSet(totalChunks));
        cp.applyMetadataUpdates(metadata, expectedChecksum);
        return cp;
    }

    /**
     * Checks whether this checkpoint is consistent with freshly probed remote metadata.
     * Enforces byte length equality, strong ETag equality, and Last-Modified consistency.
     */
    public boolean isCompatibleWith(DirectFileMetadata remote) {
        if (remote == null || !remote.isKnownLength()) {
            return false;
        }
        stateLock.lock();
        try {
            if (this.totalLength != remote.getContentLength()) {
                return false;
            }
            boolean localHasStrongEtag = hasText(this.etag) && !this.etagWeak;
            boolean remoteHasStrongEtag = hasText(remote.getEtag()) && !remote.isEtagWeak();
            if (localHasStrongEtag && remoteHasStrongEtag) {
                return this.etag.equals(remote.getEtag());
            }
            if (hasText(this.etag) && hasText(remote.getEtag()) && !this.etag.equals(remote.getEtag())) {
                return false;
            }
            if (hasText(this.lastModified) && hasText(remote.getLastModified())
                    && !this.lastModified.equals(remote.getLastModified())) {
                return false;
            }
            return true;
        } finally {
            stateLock.unlock();
        }
    }

    public void applyMetadataUpdates(DirectFileMetadata metadata, String expectedChecksumOverride) {
        if (metadata == null) {
            return;
        }
        stateLock.lock();
        try {
            if (hasText(metadata.getSourceUrl())) {
                this.sourceUrl = metadata.getSourceUrl();
            }
            if (hasText(metadata.getFinalUrl())) {
                this.finalUrl = metadata.getFinalUrl();
            }
            if (hasText(metadata.getEtag())) {
                this.etag = metadata.getEtag();
                this.etagWeak = metadata.isEtagWeak();
            }
            if (hasText(metadata.getLastModified())) {
                this.lastModified = metadata.getLastModified();
            }
            if (hasText(metadata.getContentType())) {
                this.contentType = metadata.getContentType();
            }
            this.supportsRange = metadata.isSupportsRange();
            if (hasText(expectedChecksumOverride)) {
                this.expectedChecksum = expectedChecksumOverride.trim();
            } else if (!hasText(this.expectedChecksum) && hasText(metadata.getServerDigest())) {
                this.expectedChecksum = metadata.getServerDigest();
            }
            this.updatedAtEpochMs = System.currentTimeMillis();
            this.stateVersion++;
            this.dirty = true;
        } finally {
            stateLock.unlock();
        }
    }

    public void updateUrls(String newSourceUrl, String newFinalUrl) {
        stateLock.lock();
        try {
            if (hasText(newSourceUrl)) {
                this.sourceUrl = newSourceUrl;
            }
            if (hasText(newFinalUrl)) {
                this.finalUrl = newFinalUrl;
            }
            this.updatedAtEpochMs = System.currentTimeMillis();
            this.stateVersion++;
            this.dirty = true;
        } finally {
            stateLock.unlock();
        }
    }

    public File getMetaFile() {
        return metaFile;
    }

    public long getTotalLength() {
        return totalLength;
    }

    public long getChunkSize() {
        return chunkSize;
    }

    public int getTotalChunks() {
        return totalChunks;
    }

    public String getSourceUrl() {
        stateLock.lock();
        try {
            return sourceUrl;
        } finally {
            stateLock.unlock();
        }
    }

    public String getFinalUrl() {
        stateLock.lock();
        try {
            return finalUrl;
        } finally {
            stateLock.unlock();
        }
    }

    public String getEtag() {
        stateLock.lock();
        try {
            return etag;
        } finally {
            stateLock.unlock();
        }
    }

    public boolean isEtagWeak() {
        stateLock.lock();
        try {
            return etagWeak;
        } finally {
            stateLock.unlock();
        }
    }

    public String getLastModified() {
        stateLock.lock();
        try {
            return lastModified;
        } finally {
            stateLock.unlock();
        }
    }

    public String getContentType() {
        stateLock.lock();
        try {
            return contentType;
        } finally {
            stateLock.unlock();
        }
    }

    public boolean isSupportsRange() {
        stateLock.lock();
        try {
            return supportsRange;
        } finally {
            stateLock.unlock();
        }
    }

    public String getExpectedChecksum() {
        stateLock.lock();
        try {
            return expectedChecksum;
        } finally {
            stateLock.unlock();
        }
    }

    public long getUpdatedAtEpochMs() {
        stateLock.lock();
        try {
            return updatedAtEpochMs;
        } finally {
            stateLock.unlock();
        }
    }

    public boolean isChunkCompleted(int chunkIndex) {
        stateLock.lock();
        try {
            return chunkIndex >= 0 && chunkIndex < totalChunks && completedChunks.get(chunkIndex);
        } finally {
            stateLock.unlock();
        }
    }

    public int getCompletedChunkCount() {
        stateLock.lock();
        try {
            return completedChunks.cardinality();
        } finally {
            stateLock.unlock();
        }
    }

    public boolean isAllCompleted() {
        stateLock.lock();
        try {
            return totalChunks == 0 || completedChunks.cardinality() >= totalChunks;
        } finally {
            stateLock.unlock();
        }
    }

    public long getCompletedBytes() {
        stateLock.lock();
        try {
            long sum = 0L;
            for (int i = completedChunks.nextSetBit(0); i >= 0 && i < totalChunks; i = completedChunks.nextSetBit(i + 1)) {
                sum += getChunkLength(i);
            }
            return Math.min(sum, totalLength);
        } finally {
            stateLock.unlock();
        }
    }

    public long getChunkStart(int chunkIndex) {
        return chunkIndex * chunkSize;
    }

    public long getChunkEnd(int chunkIndex) {
        return Math.min(getChunkStart(chunkIndex) + chunkSize - 1L, totalLength - 1L);
    }

    public long getChunkLength(int chunkIndex) {
        return getChunkEnd(chunkIndex) - getChunkStart(chunkIndex) + 1L;
    }

    /**
     * Marks a chunk as completed and persists the checkpoint with coalesced throttling
     * (default 500ms) to avoid excessive fsync overhead on high-speed downloads.
     * Callers must call {@link #flushQuietly()} or {@link #save()} on pause, cancel, error,
     * shutdown, or completion to guarantee persistence of any pending updates.
     */
    public void markChunkCompleted(int chunkIndex) {
        markChunkCompleted(chunkIndex, false);
    }

    /**
     * Marks a chunk as completed, optionally forcing an immediate durable flush to disk.
     */
    public void markChunkCompleted(int chunkIndex, boolean forceFlush) {
        if (chunkIndex < 0 || chunkIndex >= totalChunks) {
            return;
        }
        boolean completedAll;
        stateLock.lock();
        try {
            completedChunks.set(chunkIndex);
            updatedAtEpochMs = System.currentTimeMillis();
            stateVersion++;
            dirty = true;
            completedAll = completedChunks.cardinality() >= totalChunks;
        } finally {
            stateLock.unlock();
        }

        long now = System.nanoTime();
        if (forceFlush || completedAll || flushIntervalNs <= 0L
                || lastFlushNs == 0L || (now - lastFlushNs) >= flushIntervalNs) {
            saveQuietly();
        }
    }

    /**
     * Immediately flushes any pending in-memory changes to disk.
     */
    public void flush() throws IOException {
        if (dirty) {
            save();
        }
    }

    public void flushQuietly() {
        try {
            flush();
        } catch (IOException ignored) {
        }
    }

    /**
     * Atomically writes the current checkpoint snapshot to disk using {@code FileChannel.force(true)}
     * and Windows-resilient atomic rename retries.
     */
    public void save() throws IOException {
        ioLock.lock();
        try {
            long snapshotVersion;
            PersistedState snapshot;
            stateLock.lock();
            try {
                snapshotVersion = stateVersion;
                snapshot = captureSnapshotLocked();
            } finally {
                stateLock.unlock();
            }
            byte[] jsonBytes = GSON.toJson(snapshot).getBytes(StandardCharsets.UTF_8);

            File parent = metaFile.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            Path tmpPath = new File(metaFile.getAbsolutePath() + ".tmp").toPath();
            Path targetPath = metaFile.toPath();

            try (FileChannel ch = FileChannel.open(tmpPath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buf = ByteBuffer.wrap(jsonBytes);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }

            moveWithWindowsRetry(tmpPath, targetPath);
            lastFlushNs = System.nanoTime();
            // Clear dirty only if no newer mutation happened since snapshot
            stateLock.lock();
            try {
                if (stateVersion == snapshotVersion) {
                    dirty = false;
                }
            } finally {
                stateLock.unlock();
            }
        } finally {
            ioLock.unlock();
        }
    }

    public void saveQuietly() {
        try {
            save();
        } catch (IOException ignored) {
        }
    }

    public void deleteQuietly() {
        if (metaFile != null && metaFile.exists()) {
            metaFile.delete();
        }
        if (metaFile != null) {
            File tmp = new File(metaFile.getAbsolutePath() + ".tmp");
            if (tmp.exists()) {
                tmp.delete();
            }
        }
    }

    private PersistedState captureSnapshotLocked() {
        PersistedState state = new PersistedState();
        state.schemaVersion = SCHEMA_VERSION;
        state.sourceUrl = sourceUrl;
        state.finalUrl = finalUrl;
        state.totalLength = totalLength;
        state.chunkSize = chunkSize;
        state.totalChunks = totalChunks;
        state.completedBits = encodeBitSet(completedChunks, totalChunks);
        state.etag = etag;
        state.etagWeak = etagWeak;
        state.lastModified = lastModified;
        state.contentType = contentType;
        state.supportsRange = supportsRange;
        state.expectedChecksum = expectedChecksum;
        state.updatedAtEpochMs = updatedAtEpochMs;
        return state;
    }

    static void moveWithWindowsRetry(Path source, Path target) throws IOException {
        IOException lastError = null;
        for (int attempt = 0; attempt < ATOMIC_MOVE_RETRIES; attempt++) {
            try {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (FileSystemException e) {
                lastError = e;
                sleepQuietly(MOVE_RETRY_BACKOFF_MS[Math.min(attempt, MOVE_RETRY_BACKOFF_MS.length - 1)]);
            }
        }
        // Final fallback without ATOMIC_MOVE
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException fallbackErr) {
            if (lastError != null) {
                fallbackErr.addSuppressed(lastError);
            }
            throw fallbackErr;
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean hasText(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static String encodeBitSet(BitSet bits, int totalChunks) {
        StringBuilder sb = new StringBuilder(totalChunks);
        for (int i = 0; i < totalChunks; i++) {
            sb.append(bits.get(i) ? '1' : '0');
        }
        return sb.toString();
    }

    private static BitSet decodeBitSet(String encoded, int totalChunks) {
        BitSet bits = new BitSet(Math.max(0, totalChunks));
        if (encoded == null) {
            return bits;
        }
        int len = Math.min(encoded.length(), totalChunks);
        for (int i = 0; i < len; i++) {
            if (encoded.charAt(i) == '1') {
                bits.set(i);
            }
        }
        return bits;
    }

    @Override
    public String toString() {
        return "ResumeCheckpoint{v" + SCHEMA_VERSION
                + ", totalLength=" + totalLength
                + ", chunkSize=" + chunkSize
                + ", completed=" + getCompletedChunkCount() + "/" + totalChunks
                + ", etag=" + Objects.toString(getEtag(), "")
                + "}";
    }

    private static final class PersistedState {
        int schemaVersion;
        String sourceUrl;
        String finalUrl;
        long totalLength;
        long chunkSize;
        int totalChunks;
        String completedBits;
        String etag;
        boolean etagWeak;
        String lastModified;
        String contentType;
        boolean supportsRange;
        String expectedChecksum;
        long updatedAtEpochMs;
    }
}
