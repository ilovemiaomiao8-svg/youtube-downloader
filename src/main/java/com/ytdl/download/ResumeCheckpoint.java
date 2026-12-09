package com.ytdl.download;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.BitSet;

/**
 * Persistent chunk-level checkpoint stored next to a {@code .part} file ({@code <file>.part.meta})
 * enabling reliable crash-safe and pause/resume downloads.
 */
public final class ResumeCheckpoint {

    private static final Gson GSON = new GsonBuilder().create();

    private final File metaFile;
    private final long totalLength;
    private final long chunkSize;
    private final int totalChunks;
    private final BitSet completedChunks;

    public ResumeCheckpoint(File metaFile, long totalLength, long chunkSize, int totalChunks, BitSet completedChunks) {
        this.metaFile = metaFile;
        this.totalLength = totalLength;
        this.chunkSize = chunkSize;
        this.totalChunks = totalChunks;
        this.completedChunks = completedChunks != null ? (BitSet) completedChunks.clone() : new BitSet(totalChunks);
    }

    public static File metaFileForPart(File partFile) {
        return new File(partFile.getAbsolutePath() + ".meta");
    }

    /**
     * Loads an existing checkpoint if it matches the expected totalLength and partFile size.
     * Otherwise creates a fresh checkpoint.
     */
    public static ResumeCheckpoint loadOrCreate(File partFile, long totalLength, long defaultChunkSize) {
        File metaFile = metaFileForPart(partFile);
        if (metaFile.isFile() && partFile.isFile() && partFile.length() == totalLength) {
            try {
                String json = new String(Files.readAllBytes(metaFile.toPath()), StandardCharsets.UTF_8);
                PersistedState state = GSON.fromJson(json, PersistedState.class);
                if (state != null
                        && state.totalLength == totalLength
                        && state.chunkSize > 0
                        && state.totalChunks > 0) {
                    int expectedChunks = (int) ((totalLength + state.chunkSize - 1L) / state.chunkSize);
                    if (expectedChunks == state.totalChunks) {
                        BitSet bits = decodeBitSet(state.completedBits, state.totalChunks);
                        return new ResumeCheckpoint(metaFile, totalLength, state.chunkSize, state.totalChunks, bits);
                    }
                }
            } catch (Exception ignored) {
                // Corrupt or incompatible meta file: start fresh
            }
        }
        int totalChunks = (int) ((totalLength + defaultChunkSize - 1L) / defaultChunkSize);
        return new ResumeCheckpoint(metaFile, totalLength, defaultChunkSize, totalChunks, new BitSet(totalChunks));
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

    public synchronized boolean isChunkCompleted(int chunkIndex) {
        return chunkIndex >= 0 && chunkIndex < totalChunks && completedChunks.get(chunkIndex);
    }

    public synchronized int getCompletedChunkCount() {
        return completedChunks.cardinality();
    }

    public synchronized long getCompletedBytes() {
        long sum = 0L;
        for (int i = completedChunks.nextSetBit(0); i >= 0 && i < totalChunks; i = completedChunks.nextSetBit(i + 1)) {
            sum += getChunkLength(i);
        }
        return Math.min(sum, totalLength);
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
     * Marks a chunk as completed and atomically persists the checkpoint to disk.
     */
    public synchronized void markChunkCompleted(int chunkIndex) {
        if (chunkIndex < 0 || chunkIndex >= totalChunks) {
            return;
        }
        completedChunks.set(chunkIndex);
        saveQuietly();
    }

    public synchronized void save() throws IOException {
        PersistedState state = new PersistedState();
        state.totalLength = totalLength;
        state.chunkSize = chunkSize;
        state.totalChunks = totalChunks;
        state.completedBits = encodeBitSet(completedChunks, totalChunks);

        File parent = metaFile.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(metaFile.getAbsolutePath() + ".tmp");
        Files.write(tmp.toPath(), GSON.toJson(state).getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(tmp.toPath(), metaFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(tmp.toPath(), metaFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public synchronized void saveQuietly() {
        try {
            save();
        } catch (IOException ignored) {
        }
    }

    public void deleteQuietly() {
        if (metaFile != null && metaFile.exists()) {
            metaFile.delete();
        }
        File tmp = new File(metaFile.getAbsolutePath() + ".tmp");
        if (tmp.exists()) {
            tmp.delete();
        }
    }

    private static String encodeBitSet(BitSet bits, int totalChunks) {
        StringBuilder sb = new StringBuilder(totalChunks);
        for (int i = 0; i < totalChunks; i++) {
            sb.append(bits.get(i) ? '1' : '0');
        }
        return sb.toString();
    }

    private static BitSet decodeBitSet(String encoded, int totalChunks) {
        BitSet bits = new BitSet(totalChunks);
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

    private static final class PersistedState {
        long totalLength;
        long chunkSize;
        int totalChunks;
        String completedBits;
    }
}
