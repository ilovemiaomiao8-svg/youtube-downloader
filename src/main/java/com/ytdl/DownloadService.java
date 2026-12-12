package com.ytdl;

import com.ytdl.bilibili.BilibiliClient;
import com.ytdl.bilibili.BilibiliQrLogin;
import com.ytdl.bilibili.BilibiliSessionStore;
import com.ytdl.bilibili.BilibiliUrlParser;
import com.ytdl.cli.FormatTablePrinter;
import com.ytdl.cli.ProgressBar;
import com.ytdl.download.ChunkedDownloader;
import com.ytdl.download.DownloadCancelledException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.download.ProgressListener;
import com.ytdl.mux.FfmpegMuxer;
import com.ytdl.mux.MediaMuxer;
import com.ytdl.mux.PureJavaMp4Muxer;
import com.ytdl.net.CookieLoader;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;
import com.ytdl.tools.ExternalToolsManager;
import com.ytdl.util.FilenameSanitizer;
import com.ytdl.util.FormatUtils;
import com.ytdl.youtube.FormatSelector;
import com.ytdl.youtube.InnerTubeClient;
import com.ytdl.youtube.StreamFormat;
import com.ytdl.youtube.UrlParser;
import com.ytdl.youtube.VideoInfo;

import java.io.BufferedReader;
import java.io.Console;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Coordinates metadata fetching, format selection, chunked downloading, and media muxing.
 */
public final class DownloadService {

    private final ProxyConfig proxyConfig;
    private final HttpHelper http;
    private final InnerTubeClient innerTubeClient;
    private final BilibiliClient bilibiliClient;
    private final ChunkedDownloader downloader;
    private final String ffmpegExecutable;
    private final boolean verbose;
    private final PrintStream out;
    private final boolean explicitCookiesProvided;
    private boolean usingCachedBilibiliSession;

    public DownloadService(ProxyConfig proxyConfig,
                           String cookiesPath,
                           String ffmpegPath,
                           int threads,
                           boolean verbose,
                           PrintStream out) throws IOException {
        this.proxyConfig = proxyConfig;
        this.http = new HttpHelper(proxyConfig);
        this.explicitCookiesProvided = (cookiesPath != null && !cookiesPath.trim().isEmpty());
        String youtubeCookieHeader = explicitCookiesProvided
                ? CookieLoader.loadYouTubeCookieHeader(new File(cookiesPath))
                : null;
        String bilibiliCookieHeader;
        if (explicitCookiesProvided) {
            bilibiliCookieHeader = CookieLoader.loadBilibiliCookieHeader(new File(cookiesPath));
            this.usingCachedBilibiliSession = false;
        } else {
            bilibiliCookieHeader = BilibiliSessionStore.loadSavedCookieHeader();
            this.usingCachedBilibiliSession = (bilibiliCookieHeader != null);
        }
        this.innerTubeClient = new InnerTubeClient(http, youtubeCookieHeader, verbose);
        this.bilibiliClient = new BilibiliClient(http, bilibiliCookieHeader, verbose);
        this.downloader = new ChunkedDownloader(http, threads);
        java.nio.file.Path resolvedFfmpeg = ExternalToolsManager.resolveFfmpegExecutable(ffmpegPath);
        this.ffmpegExecutable = resolvedFfmpeg != null
                ? resolvedFfmpeg.toString()
                : FfmpegMuxer.detectFfmpeg(ffmpegPath);
        this.verbose = verbose;
        this.out = out != null ? out : System.out;
    }

    public ProxyConfig getProxyConfig() {
        return proxyConfig;
    }

    public HttpHelper getHttpHelper() {
        return http;
    }

    public boolean isFfmpegAvailable() {
        return ffmpegExecutable != null;
    }

    public String getFfmpegExecutable() {
        return ffmpegExecutable;
    }

    public boolean isBilibiliLoggedIn() {
        return usingCachedBilibiliSession || explicitCookiesProvided;
    }

    public String loginBilibiliForGui(BilibiliQrLogin.GuiQrCallback callback) throws IOException {
        String newCookieHeader = new BilibiliQrLogin(http, out).loginForGui(callback);
        bilibiliClient.updateCookieHeader(newCookieHeader);
        usingCachedBilibiliSession = true;
        return newCookieHeader;
    }

    public void clearBilibiliSession() {
        BilibiliSessionStore.clearSavedCookies();
        bilibiliClient.updateCookieHeader(null);
        usingCachedBilibiliSession = false;
    }

    /**
     * Fetches metadata for GUI callers without prompting on stdin/console.
     */
    public VideoInfo fetchInfoWithoutPrompt(String urlOrId) throws IOException {
        if (BilibiliUrlParser.isBilibiliInput(urlOrId)) {
            BilibiliUrlParser.ParsedTarget target = BilibiliUrlParser.parse(urlOrId);
            out.println("Fetching Bilibili video metadata (" + target.getDisplayId() + ")...");
            VideoInfo info = bilibiliClient.fetchVideoInfo(urlOrId);
            if (usingCachedBilibiliSession && bilibiliClient.isSessionExpired()) {
                BilibiliSessionStore.clearSavedCookies();
                usingCachedBilibiliSession = false;
            }
            return info;
        }
        String videoId = UrlParser.extractVideoId(urlOrId);
        out.println("Fetching video metadata (ID: " + videoId + ")...");
        return innerTubeClient.fetchVideoInfo(videoId);
    }

    public VideoInfo fetchInfo(String urlOrId) throws IOException {
        return fetchInfo(urlOrId, null);
    }

    public VideoInfo fetchInfo(String urlOrId, BufferedReader interactiveReader) throws IOException {
        if (BilibiliUrlParser.isBilibiliInput(urlOrId)) {
            BilibiliUrlParser.ParsedTarget target = BilibiliUrlParser.parse(urlOrId);
            out.println("Fetching Bilibili video metadata (" + target.getDisplayId() + ")...");
            if (verbose) {
                out.println("[DEBUG] Proxy  : " + proxyConfig.getSourceDescription());
                out.println("[DEBUG] FFmpeg : " + (isFfmpegAvailable() ? "available (" + ffmpegExecutable + ")" : "not installed (using pure-Java MP4 muxer)"));
                if (usingCachedBilibiliSession) {
                    out.println("[DEBUG] Session: loaded saved Bilibili cookies from " + BilibiliSessionStore.getDefaultCookieFile().getAbsolutePath());
                }
            }

            VideoInfo info = bilibiliClient.fetchVideoInfo(urlOrId);
            if (usingCachedBilibiliSession && bilibiliClient.isSessionExpired()) {
                BilibiliSessionStore.clearSavedCookies();
                usingCachedBilibiliSession = false;
            }

            if (info.getQualityNotice() != null) {
                out.println("[Notice] " + info.getQualityNotice());
            }

            if (info.isLoginRecommended() && !explicitCookiesProvided) {
                info = maybePromptBilibiliQrLogin(urlOrId, info, interactiveReader);
            }
            return info;
        }

        String videoId = UrlParser.extractVideoId(urlOrId);
        out.println("Fetching video metadata (ID: " + videoId + ")...");
        if (verbose) {
            out.println("[DEBUG] Proxy  : " + proxyConfig.getSourceDescription());
            out.println("[DEBUG] FFmpeg : " + (isFfmpegAvailable() ? "available (" + ffmpegExecutable + ")" : "not installed (using pure-Java MP4 muxer)"));
        }
        return innerTubeClient.fetchVideoInfo(videoId);
    }

    private VideoInfo maybePromptBilibiliQrLogin(String urlOrId,
                                                 VideoInfo currentInfo,
                                                 BufferedReader interactiveReader) throws IOException {
        Console console = (interactiveReader == null) ? System.console() : null;
        if (interactiveReader == null && console == null) {
            out.println("[Tip] Run interactively in a terminal to scan a Bilibili QR code once (login is auto-saved), or pass --cookies <file>.");
            return currentInfo;
        }

        out.print("Log in to Bilibili via QR code now to unlock higher quality? [y/N]: ");
        out.flush();

        String answer;
        try {
            answer = (interactiveReader != null) ? interactiveReader.readLine() : console.readLine();
        } catch (IOException e) {
            return currentInfo;
        }
        if (answer == null) {
            return currentInfo;
        }
        String trimmed = answer.trim().toLowerCase(Locale.ROOT);
        if (!"y".equals(trimmed) && !"yes".equals(trimmed)) {
            return currentInfo;
        }

        try {
            String newCookieHeader = new BilibiliQrLogin(http, out).loginAndSave();
            bilibiliClient.updateCookieHeader(newCookieHeader);
            usingCachedBilibiliSession = true;
            out.println("Refreshing Bilibili streams with your logged-in account...");
            VideoInfo refreshed = bilibiliClient.fetchVideoInfo(urlOrId);
            if (refreshed.getQualityNotice() != null) {
                out.println("[Notice] " + refreshed.getQualityNotice());
            }
            return refreshed;
        } catch (IOException e) {
            out.println("[Warning] Bilibili QR login did not complete (" + e.getMessage()
                    + "). Continuing with currently available quality.");
            return currentInfo;
        }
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
     * Downloads with full pause/resume checkpointing and custom progress/stage callbacks (used by the GUI).
     * When {@code explicitTargetFile} is provided, downloads directly to that path so paused tasks resume
     * into the exact same destination without auto-numbering.
     */
    public File downloadResumable(VideoInfo info,
                                  File explicitTargetFile,
                                  String outputDir,
                                  String formatSpec,
                                  String quality,
                                  boolean overwrite,
                                  ProgressListener listener,
                                  DownloadControl control,
                                  Consumer<String> stageCallback) throws IOException {
        FormatSelector.DownloadPlan plan = FormatSelector.select(
                info, formatSpec, quality, isFfmpegAvailable());

        File targetFile = (explicitTargetFile != null)
                ? explicitTargetFile
                : resolveOutputFile(info, outputDir, plan.getOutputExtension(), overwrite);

        ProgressListener cb = listener != null ? listener : ProgressListener.NOOP;
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;

        if (!plan.isMuxed()) {
            notifyStage(stageCallback, "下载中");
            downloader.download(plan.getPrimaryStream(), targetFile, "Download", cb, ctrl, true);
        } else {
            downloadAndMuxResumable(plan, targetFile, cb, ctrl, stageCallback);
        }
        return targetFile;
    }

    private void downloadAndMuxResumable(FormatSelector.DownloadPlan plan,
                                         File targetFile,
                                         ProgressListener listener,
                                         DownloadControl control,
                                         Consumer<String> stageCallback) throws IOException {
        File parentDir = targetFile.getAbsoluteFile().getParentFile();
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            throw new IOException("Failed to create output directory: " + parentDir.getAbsolutePath());
        }

        String resumeKey = shortHash(targetFile.getAbsolutePath());
        File tempVideo = new File(parentDir, ".ytdl_resume_" + resumeKey + "_video." + plan.getVideoStream().getFileExtension());
        File tempAudio = new File(parentDir, ".ytdl_resume_" + resumeKey + "_audio." + plan.getAudioStream().getFileExtension());

        try {
            if (!tempVideo.isFile() || tempVideo.length() == 0) {
                notifyStage(stageCallback, "下载视频流");
                downloader.download(plan.getVideoStream(), tempVideo, "Video", listener, control, true);
            } else {
                out.println("[Resume] Video stream already completed, skipping to audio stream.");
            }

            if (!tempAudio.isFile() || tempAudio.length() == 0) {
                notifyStage(stageCallback, "下载音频流");
                downloader.download(plan.getAudioStream(), tempAudio, "Audio", listener, control, true);
            } else {
                out.println("[Resume] Audio stream already completed, skipping to muxing.");
            }

            if (control.isCancelled()) {
                throw new DownloadCancelledException();
            }
            if (control.isPaused()) {
                throw new DownloadPausedException();
            }

            MediaMuxer muxer = plan.isRequiresFfmpeg()
                    ? new FfmpegMuxer(ffmpegExecutable)
                    : new PureJavaMp4Muxer();

            notifyStage(stageCallback, "合并音视频 (" + muxer.getName() + ")");
            out.println("[Mux] Merging video and audio with " + muxer.getName() + "...");
            muxer.mux(tempVideo, tempAudio, targetFile);

            deleteQuietly(tempVideo);
            deleteQuietly(tempAudio);
            ChunkedDownloader.cleanupResumeFiles(tempVideo);
            ChunkedDownloader.cleanupResumeFiles(tempAudio);
        } catch (DownloadCancelledException e) {
            deleteQuietly(tempVideo);
            deleteQuietly(tempAudio);
            ChunkedDownloader.cleanupResumeFiles(tempVideo);
            ChunkedDownloader.cleanupResumeFiles(tempAudio);
            throw e;
        }
    }

    /**
     * Cleans up any leftover resumable temp/partial files associated with a target output path.
     */
    public static void cleanupResumableArtifacts(File targetFile) {
        if (targetFile == null) {
            return;
        }
        ChunkedDownloader.cleanupResumeFiles(targetFile);
        File parentDir = targetFile.getAbsoluteFile().getParentFile();
        if (parentDir != null && parentDir.isDirectory()) {
            String prefix = ".ytdl_resume_" + shortHash(targetFile.getAbsolutePath()) + "_";
            File[] files = parentDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.getName().startsWith(prefix)) {
                        deleteQuietly(f);
                    }
                }
            }
        }
    }

    private static void notifyStage(Consumer<String> stageCallback, String stage) {
        if (stageCallback != null) {
            stageCallback.accept(stage);
        }
    }

    private static String shortHash(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format(Locale.US, "%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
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
