package com.ytdl.download;

import com.ytdl.net.HttpHelper;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Multi-threaded, resumable pure-Java HLS ({@code .m3u8}) downloader supporting Master playlists,
 * AES-128-CBC segment decryption, segment-level pause/resume caching, and sequential concatenation.
 */
public final class HlsDownloader {

    private static final int MAX_SEGMENT_RETRIES = 3;

    private final HttpHelper http;

    public HlsDownloader(HttpHelper http) {
        this.http = http;
    }

    public Path download(String m3u8Url,
                         Path targetFile,
                         Map<String, String> headers,
                         int threads,
                         DownloadControl control,
                         ProgressListener listener) throws IOException {
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;
        int concurrency = Math.max(1, Math.min(16, threads));

        HlsPlaylistParser.ParsedPlaylist playlist = resolveMediaPlaylist(m3u8Url, headers);
        List<HlsPlaylistParser.MediaSegment> segments = playlist.getSegments();
        int totalSegments = segments.size();

        Path parent = targetFile.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        // Segment-level resume cache folder alongside target
        String safeCacheName = ".hls_cache_" + Integer.toHexString(m3u8Url.hashCode());
        Path cacheDir = parent.resolve(safeCacheName);
        Files.createDirectories(cacheDir);

        Map<String, byte[]> keyCache = new ConcurrentHashMap<>();
        AtomicInteger completedCount = new AtomicInteger(0);
        AtomicLong totalDownloadedBytes = new AtomicLong(0L);
        if (listener != null) {
            listener.onStart("HLS", -1L);
        }

        // Download optional fMP4 init segment first
        Path initFile = null;
        if (!playlist.getInitMapUrl().isEmpty()) {
            initFile = cacheDir.resolve("init.seg");
            if (!Files.isRegularFile(initFile) || Files.size(initFile) == 0L) {
                byte[] initBytes = fetchBytesWithRetry(playlist.getInitMapUrl(), headers, ctrl);
                Files.write(initFile, initBytes);
            }
        }

        ExecutorService pool = Executors.newFixedThreadPool(concurrency, r -> {
            Thread t = new Thread(r, "ytdl-hls-worker");
            t.setDaemon(true);
            return t;
        });

        try {
            List<Future<?>> futures = new ArrayList<>(totalSegments);
            for (int i = 0; i < totalSegments; i++) {
                final int segIndex = i;
                final HlsPlaylistParser.MediaSegment seg = segments.get(i);
                final Path segFile = cacheDir.resolve(String.format("seg_%06d.ts", segIndex));

                futures.add(pool.submit(() -> {
                    checkControl(ctrl);
                    if (Files.isRegularFile(segFile) && Files.size(segFile) > 0L) {
                        long sz = Files.size(segFile);
                        int done = completedCount.incrementAndGet();
                        long bytes = totalDownloadedBytes.addAndGet(sz);
                        emitProgress(listener, done, totalSegments, bytes);
                        return null;
                    }

                    byte[] raw = fetchBytesWithRetry(seg.getUrl(), headers, ctrl);
                    if (seg.getKey() != null && seg.getKey().isAes128()) {
                        byte[] keyBytes = loadAesKey(seg.getKey().getKeyUrl(), headers, keyCache, ctrl);
                        byte[] iv = seg.getKey().getExplicitIv() != null
                                ? seg.getKey().getExplicitIv()
                                : sequenceNumberToIv(seg.getSequenceNumber());
                        raw = decryptAes128Cbc(raw, keyBytes, iv);
                    }
                    Path tmp = cacheDir.resolve(String.format("seg_%06d.tmp", segIndex));
                    Files.write(tmp, raw);
                    Files.move(tmp, segFile, StandardCopyOption.REPLACE_EXISTING);

                    int done = completedCount.incrementAndGet();
                    long bytes = totalDownloadedBytes.addAndGet(raw.length);
                    emitProgress(listener, done, totalSegments, bytes);
                    return null;
                }));
            }

            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new DownloadCancelledException();
                } catch (ExecutionException ee) {
                    Throwable cause = ee.getCause();
                    if (cause instanceof IOException) {
                        throw (IOException) cause;
                    }
                    throw new IOException("HLS segment download failed: " + cause.getMessage(), cause);
                }
            }
        } finally {
            pool.shutdownNow();
        }

        // Concatenate all segments sequentially into targetFile
        Path tempOut = targetFile.resolveSibling(targetFile.getFileName().toString() + ".part");
        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(tempOut), 256 * 1024)) {
            if (initFile != null && Files.isRegularFile(initFile)) {
                Files.copy(initFile, out);
            }
            for (int i = 0; i < totalSegments; i++) {
                checkControl(ctrl);
                Path segFile = cacheDir.resolve(String.format("seg_%06d.ts", i));
                Files.copy(segFile, out);
            }
            out.flush();
        }

        Files.move(tempOut, targetFile, StandardCopyOption.REPLACE_EXISTING);
        deleteDirQuietly(cacheDir);
        if (listener != null) {
            long finalSize = Files.size(targetFile);
            listener.onComplete("HLS", finalSize);
        }
        return targetFile;
    }

    private HlsPlaylistParser.ParsedPlaylist resolveMediaPlaylist(String url, Map<String, String> headers)
            throws IOException {
        String currentUrl = url;
        for (int depth = 0; depth < 4; depth++) {
            HttpHelper.HttpResponse resp = http.get(currentUrl, headers);
            if (resp.getStatusCode() < 200 || resp.getStatusCode() >= 300) {
                throw new IOException("Failed to fetch M3U8 playlist (HTTP " + resp.getStatusCode() + ")");
            }
            HlsPlaylistParser.ParsedPlaylist parsed = HlsPlaylistParser.parse(resp.getBody(), currentUrl);
            if (!parsed.isMaster()) {
                return parsed;
            }
            HlsPlaylistParser.VariantStream best = parsed.getBestVariant();
            if (best == null) {
                throw new IOException("Master M3U8 playlist has no variants");
            }
            currentUrl = best.getUrl();
        }
        throw new IOException("Exceeded maximum nested HLS master playlist depth");
    }

    private byte[] loadAesKey(String keyUrl,
                              Map<String, String> headers,
                              Map<String, byte[]> cache,
                              DownloadControl ctrl) throws IOException {
        byte[] existing = cache.get(keyUrl);
        if (existing != null) {
            return existing;
        }
        byte[] fetched = fetchBytesWithRetry(keyUrl, headers, ctrl);
        if (fetched.length != 16) {
            throw new IOException("Invalid AES-128 key size (" + fetched.length + " bytes) from " + keyUrl);
        }
        cache.put(keyUrl, fetched);
        return fetched;
    }

    private byte[] fetchBytesWithRetry(String url, Map<String, String> headers, DownloadControl ctrl)
            throws IOException {
        IOException lastError = null;
        for (int attempt = 1; attempt <= MAX_SEGMENT_RETRIES; attempt++) {
            checkControl(ctrl);
            try (HttpHelper.OpenedConnection opened = http.openRequest("GET", url, headers)) {
                int code = opened.getStatusCode();
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code + " while fetching HLS resource: " + url);
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[32768];
                try (InputStream in = opened.getConnection().getInputStream()) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        checkControl(ctrl);
                        baos.write(buf, 0, n);
                    }
                }
                return baos.toByteArray();
            } catch (DownloadPausedException | DownloadCancelledException e) {
                throw e;
            } catch (IOException e) {
                lastError = e;
                if (attempt < MAX_SEGMENT_RETRIES) {
                    try {
                        Thread.sleep(350L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new DownloadCancelledException();
                    }
                }
            }
        }
        throw lastError != null ? lastError : new IOException("Failed to fetch HLS segment: " + url);
    }

    static byte[] decryptAes128Cbc(byte[] cipherText, byte[] keyBytes, byte[] ivBytes) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new IvParameterSpec(ivBytes));
            return cipher.doFinal(cipherText);
        } catch (GeneralSecurityException e) {
            throw new IOException("Failed to decrypt AES-128 HLS segment: " + e.getMessage(), e);
        }
    }

    static byte[] sequenceNumberToIv(long seq) {
        ByteBuffer bb = ByteBuffer.allocate(16);
        bb.putLong(0L);
        bb.putLong(seq);
        return bb.array();
    }

    private static void emitProgress(ProgressListener listener,
                                     int doneSegments,
                                     int totalSegments,
                                     long downloadedBytes) {
        if (listener == null) {
            return;
        }
        long estTotalBytes = doneSegments > 0
                ? Math.max(downloadedBytes, (downloadedBytes * totalSegments) / doneSegments)
                : -1L;
        listener.onProgress("HLS (" + doneSegments + "/" + totalSegments + ")", downloadedBytes, estTotalBytes);
    }

    private static void checkControl(DownloadControl ctrl) throws IOException {
        if (ctrl.isCancelled()) {
            throw new DownloadCancelledException();
        }
        if (ctrl.isPaused()) {
            throw new DownloadPausedException();
        }
    }

    private static void deleteDirQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(dir)) {
            walk.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}
