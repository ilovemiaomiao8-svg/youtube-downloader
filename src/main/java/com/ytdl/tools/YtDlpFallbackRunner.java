package com.ytdl.tools;

import com.ytdl.download.DownloadCancelledException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.download.ProgressListener;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Executes an optional managed or PATH-installed {@code yt-dlp} binary as a resilient fallback
 * for YouTube/Bilibili API changes and 1000+ external video sites (X/Twitter, TikTok, Instagram,
 * Twitch, Vimeo, SoundCloud, etc.).
 */
public final class YtDlpFallbackRunner {

    private static final String FINAL_FILE_MARKER = "YTDL_FINAL_FILE:";
    private static final Pattern PROGRESS_PATTERN = Pattern.compile(
            "\\[download\\]\\s+([0-9]+(?:\\.[0-9]+)?)%\\s+of\\s+~?\\s*([0-9]+(?:\\.[0-9]+)?)\\s*([KMGTP]?i?B)",
            Pattern.CASE_INSENSITIVE);

    private YtDlpFallbackRunner() {
    }

    public static final class Options {
        public Path ytDlpExe;
        public Path ffmpegExe;
        public String url;
        public String quality = "best";
        public Path outputDir;
        public String proxyUrl;
        public String cookiesPath;
        public boolean downloadSubtitles;
        public boolean downloadThumbnail;
        public boolean overwrite;
    }

    public static final class ParsedProgress {
        public final double percent;
        public final long totalBytes;
        public final long downloadedBytes;

        public ParsedProgress(double percent, long totalBytes, long downloadedBytes) {
            this.percent = percent;
            this.totalBytes = totalBytes;
            this.downloadedBytes = downloadedBytes;
        }
    }

    /**
     * Maps our application quality preset to a clean {@code yt-dlp -f} format selector.
     */
    public static String mapQualityToFormatSelector(String quality) {
        if (quality == null || quality.trim().isEmpty() || "best".equalsIgnoreCase(quality.trim())) {
            return "bv*+ba/b";
        }
        String q = quality.trim().toLowerCase(Locale.ROOT);
        switch (q) {
            case "audio":
                return "ba/b";
            case "2160p":
            case "4k":
                return "bv*[height<=2160]+ba/b[height<=2160]/b";
            case "1440p":
            case "2k":
                return "bv*[height<=1440]+ba/b[height<=1440]/b";
            case "1080p":
                return "bv*[height<=1080]+ba/b[height<=1080]/b";
            case "720p":
                return "bv*[height<=720]+ba/b[height<=720]/b";
            case "480p":
                return "bv*[height<=480]+ba/b[height<=480]/b";
            case "360p":
            case "progressive":
                return "b[height<=360]/bv*[height<=360]+ba/b";
            default:
                return "bv*+ba/b";
        }
    }

    public static List<String> buildCommand(Options opts) {
        List<String> cmd = new ArrayList<>();
        cmd.add(opts.ytDlpExe.toAbsolutePath().toString());
        cmd.add("--newline");
        cmd.add("--no-color");
        cmd.add("--no-playlist");
        cmd.add("-f");
        cmd.add(mapQualityToFormatSelector(opts.quality));

        if (!"audio".equalsIgnoreCase(opts.quality)) {
            cmd.add("--merge-output-format");
            cmd.add("mp4");
        }
        if (opts.ffmpegExe != null && Files.isRegularFile(opts.ffmpegExe)) {
            Path ffDir = opts.ffmpegExe.toAbsolutePath().getParent();
            if (ffDir != null) {
                cmd.add("--ffmpeg-location");
                cmd.add(ffDir.toString());
            }
        }
        if (opts.proxyUrl != null && !opts.proxyUrl.trim().isEmpty()) {
            cmd.add("--proxy");
            cmd.add(opts.proxyUrl.trim());
        }
        if (opts.cookiesPath != null && !opts.cookiesPath.trim().isEmpty()
                && new File(opts.cookiesPath.trim()).isFile()) {
            cmd.add("--cookies");
            cmd.add(opts.cookiesPath.trim());
        }
        if (opts.downloadSubtitles) {
            cmd.add("--write-subs");
            cmd.add("--write-auto-subs");
            cmd.add("--sub-format");
            cmd.add("srt/best");
        }
        if (opts.downloadThumbnail) {
            cmd.add("--write-thumbnail");
        }
        if (opts.overwrite) {
            cmd.add("--force-overwrites");
        }

        cmd.add("-o");
        cmd.add(opts.outputDir.toAbsolutePath().resolve("%(title)s [%(id)s].%(ext)s").toString());
        cmd.add("--print");
        cmd.add("after_move:" + FINAL_FILE_MARKER + "%(filepath)s");
        cmd.add("--");
        cmd.add(opts.url);
        return cmd;
    }

    /**
     * Parses a {@code yt-dlp --newline} progress line, returning {@code null} for non-progress lines.
     */
    public static ParsedProgress parseProgressLine(String line) {
        if (line == null) {
            return null;
        }
        Matcher m = PROGRESS_PATTERN.matcher(line);
        if (!m.find()) {
            return null;
        }
        double pct = Double.parseDouble(m.group(1));
        double sizeVal = Double.parseDouble(m.group(2));
        String unit = m.group(3).toUpperCase(Locale.ROOT);
        long multiplier = 1L;
        if (unit.startsWith("K")) {
            multiplier = 1024L;
        } else if (unit.startsWith("M")) {
            multiplier = 1024L * 1024L;
        } else if (unit.startsWith("G")) {
            multiplier = 1024L * 1024L * 1024L;
        } else if (unit.startsWith("T")) {
            multiplier = 1024L * 1024L * 1024L * 1024L;
        }
        long total = Math.max(1L, Math.round(sizeVal * multiplier));
        long done = Math.min(total, Math.round(total * (pct / 100.0)));
        return new ParsedProgress(pct, total, done);
    }

    /**
     * Executes {@code yt-dlp}, forwarding progress and honoring pause/cancel via {@link DownloadControl}.
     */
    public static Path execute(Options opts, DownloadControl control, ProgressListener listener) throws IOException {
        if (opts == null || opts.ytDlpExe == null || !Files.isRegularFile(opts.ytDlpExe)) {
            throw new IOException("yt-dlp executable not available");
        }
        Files.createDirectories(opts.outputDir);
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;

        ProcessBuilder pb = new ProcessBuilder(buildCommand(opts));
        pb.redirectErrorStream(true);
        Process proc = pb.start();

        if (listener != null) {
            listener.onStart("yt-dlp", -1L);
        }

        // Control monitor thread terminates subprocess promptly on pause/cancel
        Thread monitor = new Thread(() -> {
            while (proc.isAlive()) {
                if (ctrl.isCancelled() || ctrl.isPaused()) {
                    terminateProcessTree(proc);
                    return;
                }
                try {
                    Thread.sleep(200L);
                } catch (InterruptedException ignored) {
                    return;
                }
            }
        }, "ytdl-ytdlp-control");
        monitor.setDaemon(true);
        monitor.start();

        Path finalFile = null;
        String lastErrorLine = "";
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (ctrl.isCancelled()) {
                    terminateProcessTree(proc);
                    throw new DownloadCancelledException();
                }
                if (ctrl.isPaused()) {
                    terminateProcessTree(proc);
                    throw new DownloadPausedException();
                }
                if (line.startsWith(FINAL_FILE_MARKER)) {
                    String pathStr = line.substring(FINAL_FILE_MARKER.length()).trim();
                    if (!pathStr.isEmpty()) {
                        finalFile = Paths.get(pathStr);
                    }
                    continue;
                }
                if (line.startsWith("ERROR:")) {
                    lastErrorLine = line.substring("ERROR:".length()).trim();
                }
                ParsedProgress pp = parseProgressLine(line);
                if (pp != null && listener != null) {
                    listener.onProgress("yt-dlp", pp.downloadedBytes, pp.totalBytes);
                }
            }
            int exit = proc.waitFor();
            if (ctrl.isCancelled()) {
                throw new DownloadCancelledException();
            }
            if (ctrl.isPaused()) {
                throw new DownloadPausedException();
            }
            if (exit != 0) {
                throw new IOException("yt-dlp exited with code " + exit
                        + (lastErrorLine.isEmpty() ? "" : (": " + lastErrorLine)));
            }
            if (listener != null) {
                long sz = (finalFile != null && Files.isRegularFile(finalFile)) ? Files.size(finalFile) : -1L;
                listener.onComplete("yt-dlp", sz);
            }
            return finalFile;
        } catch (InterruptedException ie) {
            terminateProcessTree(proc);
            Thread.currentThread().interrupt();
            throw new DownloadCancelledException();
        } finally {
            terminateProcessTree(proc);
        }
    }

    private static void terminateProcessTree(Process proc) {
        if (proc == null) {
            return;
        }
        try {
            proc.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (Throwable ignored) {
        }
        proc.destroyForcibly();
    }
}
