package com.ytdl;

import com.ytdl.cli.FormatTablePrinter;
import com.ytdl.cli.ProgressBar;
import com.ytdl.download.ChunkedDownloader;
import com.ytdl.mux.FfmpegMuxer;
import com.ytdl.mux.MediaMuxer;
import com.ytdl.mux.PureJavaMp4Muxer;
import com.ytdl.net.CookieLoader;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;
import com.ytdl.util.FilenameSanitizer;
import com.ytdl.util.FormatUtils;
import com.ytdl.youtube.FormatSelector;
import com.ytdl.youtube.InnerTubeClient;
import com.ytdl.youtube.StreamFormat;
import com.ytdl.youtube.UrlParser;
import com.ytdl.youtube.VideoInfo;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.util.Locale;

/**
 * Coordinates metadata fetching, format selection, chunked downloading, and media muxing.
 */
public final class DownloadService {

    private final ProxyConfig proxyConfig;
    private final HttpHelper http;
    private final InnerTubeClient innerTubeClient;
    private final ChunkedDownloader downloader;
    private final String ffmpegExecutable;
    private final boolean verbose;
    private final PrintStream out;

    public DownloadService(ProxyConfig proxyConfig,
                           String cookiesPath,
                           String ffmpegPath,
                           int threads,
                           boolean verbose,
                           PrintStream out) throws IOException {
        this.proxyConfig = proxyConfig;
        this.http = new HttpHelper(proxyConfig);
        String cookieHeader = (cookiesPath != null && !cookiesPath.trim().isEmpty())
                ? CookieLoader.loadYouTubeCookieHeader(new File(cookiesPath))
                : null;
        this.innerTubeClient = new InnerTubeClient(http, cookieHeader, verbose);
        this.downloader = new ChunkedDownloader(http, threads);
        this.ffmpegExecutable = FfmpegMuxer.detectFfmpeg(ffmpegPath);
        this.verbose = verbose;
        this.out = out != null ? out : System.out;
    }

    public ProxyConfig getProxyConfig() {
        return proxyConfig;
    }

    public boolean isFfmpegAvailable() {
        return ffmpegExecutable != null;
    }

    public VideoInfo fetchInfo(String urlOrId) throws IOException {
        String videoId = UrlParser.extractVideoId(urlOrId);
        out.println("Fetching video metadata (ID: " + videoId + ")...");
        if (verbose) {
            out.println("[DEBUG] Proxy  : " + proxyConfig.getSourceDescription());
            out.println("[DEBUG] FFmpeg : " + (isFfmpegAvailable() ? "available (" + ffmpegExecutable + ")" : "not installed (using pure-Java MP4 muxer)"));
        }
        return innerTubeClient.fetchVideoInfo(videoId);
    }

    /**
     * Downloads the video according to quality/format options and returns the final output file.
     */
    public File download(VideoInfo info,
                         String outputPath,
                         String formatSpec,
                         String quality,
                         boolean overwrite) throws IOException {
        FormatSelector.DownloadPlan plan = FormatSelector.select(
                info, formatSpec, quality, isFfmpegAvailable());

        File targetFile = resolveOutputFile(info, outputPath, plan.getOutputExtension(), overwrite);

        out.println("Strategy : " + plan.getNote());
        if (plan.isMuxed()) {
            out.println("Video    : itag=" + plan.getVideoStream().getItag()
                    + " (" + plan.getVideoStream().getResolutionLabel()
                    + ", " + plan.getVideoStream().getShortCodecLabel()
                    + ", " + FormatUtils.formatBytes(plan.getVideoStream().getContentLength()) + ")");
            out.println("Audio    : itag=" + plan.getAudioStream().getItag()
                    + " (" + plan.getAudioStream().getResolutionLabel()
                    + ", " + plan.getAudioStream().getShortCodecLabel()
                    + ", " + FormatUtils.formatBytes(plan.getAudioStream().getContentLength()) + ")");
        } else {
            StreamFormat s = plan.getPrimaryStream();
            out.println("Stream   : itag=" + s.getItag()
                    + " (" + s.getResolutionLabel()
                    + ", " + s.getShortCodecLabel()
                    + ", " + FormatUtils.formatBytes(s.getContentLength()) + ")");
        }
        out.println("Output   : " + targetFile.getAbsolutePath());
        out.println();

        long startMs = System.currentTimeMillis();
        ProgressBar progressBar = new ProgressBar(out);

        try {
            if (!plan.isMuxed()) {
                downloader.download(plan.getPrimaryStream(), targetFile, "Download", progressBar);
            } else {
                downloadAndMux(plan, targetFile, progressBar);
            }
        } catch (IOException e) {
            progressBar.finishLineIfActive();
            throw e;
        } catch (RuntimeException e) {
            progressBar.finishLineIfActive();
            throw e;
        }

        long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
        long finalSize = targetFile.length();
        double avgSpeed = (finalSize * 1000.0) / elapsedMs;

        out.println();
        out.println("Download complete!");
        out.println("File     : " + targetFile.getAbsolutePath());
        out.println("Size     : " + FormatUtils.formatBytes(finalSize)
                + "   |   Elapsed : " + String.format(Locale.US, "%.1fs", elapsedMs / 1000.0)
                + "   |   Avg Speed : " + FormatUtils.formatSpeed(avgSpeed));
        return targetFile;
    }

    private void downloadAndMux(FormatSelector.DownloadPlan plan,
                                File targetFile,
                                ProgressBar progressBar) throws IOException {
        File parentDir = targetFile.getAbsoluteFile().getParentFile();
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            throw new IOException("Failed to create output directory: " + parentDir.getAbsolutePath());
        }

        String tempPrefix = ".ytdl_" + System.currentTimeMillis() + "_";
        final File tempVideo = new File(parentDir, tempPrefix + "video." + plan.getVideoStream().getFileExtension());
        final File tempAudio = new File(parentDir, tempPrefix + "audio." + plan.getAudioStream().getFileExtension());

        Thread cleanupHook = new Thread(new Runnable() {
            @Override
            public void run() {
                deleteQuietly(tempVideo);
                deleteQuietly(tempAudio);
                deleteQuietly(new File(tempVideo.getAbsolutePath() + ".part"));
                deleteQuietly(new File(tempAudio.getAbsolutePath() + ".part"));
            }
        });
        Runtime.getRuntime().addShutdownHook(cleanupHook);

        try {
            downloader.download(plan.getVideoStream(), tempVideo, "Video", progressBar);
            downloader.download(plan.getAudioStream(), tempAudio, "Audio", progressBar);

            MediaMuxer muxer = plan.isRequiresFfmpeg()
                    ? new FfmpegMuxer(ffmpegExecutable)
                    : new PureJavaMp4Muxer();

            out.print("[Mux] Merging video and audio with " + muxer.getName() + "...");
            out.flush();
            muxer.mux(tempVideo, tempAudio, targetFile);
            out.println(" Done!");
        } finally {
            deleteQuietly(tempVideo);
            deleteQuietly(tempAudio);
            try {
                Runtime.getRuntime().removeShutdownHook(cleanupHook);
            } catch (IllegalStateException ignored) {
                // JVM is already shutting down
            }
        }
    }

    /**
     * Prints video summary and full format list.
     */
    public void printFormats(VideoInfo info) {
        FormatTablePrinter.printVideoSummary(out, info);
        FormatTablePrinter.printFormatTable(out, info);
    }

    /**
     * Resolves target file path from user's -o/--output argument (either directory or explicit file).
     */
    public static File resolveOutputFile(VideoInfo info, String outputPath, String extension, boolean overwrite) {
        String ext = (extension == null || extension.isEmpty()) ? "mp4" : extension.toLowerCase(Locale.ROOT);
        String baseName = FilenameSanitizer.sanitize(info.getTitle(), info.getVideoId());

        File requested = new File((outputPath == null || outputPath.trim().isEmpty()) ? "downloads" : outputPath.trim());
        boolean treatAsFile = !requested.isDirectory() && hasMediaExtension(requested.getName());

        File candidate;
        if (treatAsFile) {
            candidate = requested;
        } else {
            candidate = new File(requested, baseName + "." + ext);
        }

        if (overwrite || !candidate.exists()) {
            return candidate;
        }

        // Auto-number to avoid overwriting existing files: "Title (1).mp4", "Title (2).mp4"
        File parent = candidate.getParentFile();
        String name = candidate.getName();
        int dot = name.lastIndexOf('.');
        String stem = (dot > 0) ? name.substring(0, dot) : name;
        String suffix = (dot > 0) ? name.substring(dot) : ("." + ext);

        for (int n = 1; n < 10000; n++) {
            File numbered = new File(parent, stem + " (" + n + ")" + suffix);
            if (!numbered.exists()) {
                return numbered;
            }
        }
        return new File(parent, stem + "_" + System.currentTimeMillis() + suffix);
    }

    private static boolean hasMediaExtension(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mp4")
                || lower.endsWith(".mkv")
                || lower.endsWith(".webm")
                || lower.endsWith(".m4a")
                || lower.endsWith(".mp3")
                || lower.endsWith(".3gp");
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }
}
