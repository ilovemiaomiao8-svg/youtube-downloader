package com.ytdl.tools;

import com.ytdl.download.ChecksumVerifier;
import com.ytdl.download.DownloadControl;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Manages optional external helper binaries ({@code yt-dlp} and {@code ffmpeg}) stored under
 * {@code ~/.ytdl/tools/}, providing one-click installation/updates with proxy support and
 * SHA-256 verification while keeping the app's pure-Java zero-dependency default intact.
 */
public final class ExternalToolsManager {

    public static final String YTDLP_WIN_URL =
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe";
    public static final String YTDLP_UNIX_URL =
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp";
    public static final String YTDLP_SHA256_SUMS_URL =
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/SHA2-256SUMS";
    public static final String FFMPEG_WIN_ZIP_URL =
            "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip";

    private static final Pattern FFMPEG_VERSION_PATTERN = Pattern.compile("ffmpeg version\\s+([^\\s]+)");

    public interface ProgressCallback {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    private final Path toolsDir;
    private final HttpHelper http;

    public ExternalToolsManager(ProxyConfig proxyConfig) {
        this(getDefaultToolsDir(), new HttpHelper(proxyConfig, 15_000, 30_000));
    }

    public ExternalToolsManager(Path toolsDir, HttpHelper http) {
        this.toolsDir = toolsDir != null ? toolsDir : getDefaultToolsDir();
        this.http = http != null ? http : new HttpHelper(ProxyConfig.direct(), 15_000, 30_000);
    }

    public static Path getDefaultToolsDir() {
        String home = System.getProperty("user.home", ".");
        return Paths.get(home, ".ytdl", "tools").toAbsolutePath().normalize();
    }

    public Path getToolsDir() {
        return toolsDir;
    }

    public static Path getManagedYtDlpPath() {
        return getDefaultToolsDir().resolve(isWindowsOs() ? "yt-dlp.exe" : "yt-dlp");
    }

    public static Path getManagedFfmpegPath() {
        return getDefaultToolsDir().resolve(isWindowsOs() ? "ffmpeg.exe" : "ffmpeg");
    }

    /**
     * Resolves an available {@code yt-dlp} executable (managed {@code ~/.ytdl/tools/} first, then PATH).
     */
    public static Path resolveYtDlpExecutable() {
        Path managed = getManagedYtDlpPath();
        if (Files.isRegularFile(managed)) {
            return managed;
        }
        return findInPath(isWindowsOs() ? "yt-dlp.exe" : "yt-dlp");
    }

    /**
     * Resolves an available {@code ffmpeg} executable (explicit user path → managed tools → PATH).
     */
    public static Path resolveFfmpegExecutable(String configuredCustomPath) {
        if (configuredCustomPath != null && !configuredCustomPath.trim().isEmpty()) {
            Path custom = Paths.get(configuredCustomPath.trim());
            if (Files.isRegularFile(custom)) {
                return custom.toAbsolutePath().normalize();
            }
        }
        Path managed = getManagedFfmpegPath();
        if (Files.isRegularFile(managed)) {
            return managed;
        }
        return findInPath(isWindowsOs() ? "ffmpeg.exe" : "ffmpeg");
    }

    public static String queryYtDlpVersion(Path ytDlpExe) {
        if (ytDlpExe == null || !Files.isRegularFile(ytDlpExe)) {
            return null;
        }
        String firstLine = runAndReadFirstLine(ytDlpExe.toString(), "--version");
        return (firstLine != null && !firstLine.trim().isEmpty()) ? firstLine.trim() : null;
    }

    public static String queryFfmpegVersion(Path ffmpegExe) {
        if (ffmpegExe == null || !Files.isRegularFile(ffmpegExe)) {
            return null;
        }
        String firstLine = runAndReadFirstLine(ffmpegExe.toString(), "-version");
        if (firstLine == null) {
            return null;
        }
        Matcher m = FFMPEG_VERSION_PATTERN.matcher(firstLine);
        return m.find() ? m.group(1) : firstLine.trim();
    }

    /**
     * Downloads or updates {@code yt-dlp} into {@code toolsDir} with optional SHA-256 verification.
     */
    public Path installOrUpdateYtDlp(ProgressCallback callback) throws IOException {
        boolean win = isWindowsOs();
        String binaryName = win ? "yt-dlp.exe" : "yt-dlp";
        String downloadUrl = win ? YTDLP_WIN_URL : YTDLP_UNIX_URL;
        return installOrUpdateYtDlpFrom(downloadUrl, YTDLP_SHA256_SUMS_URL, binaryName, callback);
    }

    public Path installOrUpdateYtDlpFrom(String downloadUrl,
                                         String sha256SumsUrl,
                                         String binaryName,
                                         ProgressCallback callback) throws IOException {
        Files.createDirectories(toolsDir);
        Path target = toolsDir.resolve(binaryName);
        Path tmp = toolsDir.resolve(binaryName + ".tmp");
        try {
            downloadFile(downloadUrl, tmp, callback);
            String expectedSha = fetchExpectedSha256FromSums(sha256SumsUrl, binaryName);
            if (!expectedSha.isEmpty()) {
                ChecksumVerifier.verifyFile(tmp, "sha256:" + expectedSha, DownloadControl.NONE);
            }
            tmp.toFile().setExecutable(true, true);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            target.toFile().setExecutable(true, true);
            return target;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Downloads or updates {@code ffmpeg.exe} (Windows static build) into {@code toolsDir}.
     */
    public Path installOrUpdateFfmpegWindows(ProgressCallback callback) throws IOException {
        return installOrUpdateFfmpegFromZip(FFMPEG_WIN_ZIP_URL, callback);
    }

    public Path installOrUpdateFfmpegFromZip(String zipUrl, ProgressCallback callback) throws IOException {
        Files.createDirectories(toolsDir);
        Path zipTmp = toolsDir.resolve("ffmpeg-download.zip.tmp");
        Path exeTmp = toolsDir.resolve("ffmpeg.exe.tmp");
        Path target = toolsDir.resolve("ffmpeg.exe");
        try {
            downloadFile(zipUrl, zipTmp, callback);
            boolean extracted = extractNamedFileFromZip(zipTmp, "ffmpeg.exe", exeTmp);
            if (!extracted) {
                throw new IOException("Downloaded FFmpeg archive did not contain ffmpeg.exe");
            }
            exeTmp.toFile().setExecutable(true, true);
            Files.move(exeTmp, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } finally {
            Files.deleteIfExists(zipTmp);
            Files.deleteIfExists(exeTmp);
        }
    }

    static boolean extractNamedFileFromZip(Path zipFile, String targetFileName, Path destination) throws IOException {
        byte[] buf = new byte[64 * 1024];
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zipFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    String norm = entry.getName().replace('\\', '/');
                    int slash = norm.lastIndexOf('/');
                    String baseName = slash >= 0 ? norm.substring(slash + 1) : norm;
                    if (baseName.equalsIgnoreCase(targetFileName)) {
                        try (OutputStream out = Files.newOutputStream(destination)) {
                            int n;
                            while ((n = zis.read(buf)) != -1) {
                                out.write(buf, 0, n);
                            }
                        }
                        return true;
                    }
                }
                zis.closeEntry();
            }
        }
        return false;
    }

    static String parseSha256ForFilename(String sumsBody, String targetName) {
        if (sumsBody == null || targetName == null) {
            return "";
        }
        for (String line : sumsBody.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] parts = trimmed.split("\\s+");
            if (parts.length >= 2) {
                String hash = parts[0].trim();
                String file = parts[parts.length - 1].trim();
                if (file.startsWith("*")) {
                    file = file.substring(1);
                }
                if (file.equalsIgnoreCase(targetName) && hash.matches("(?i)[0-9a-f]{64}")) {
                    return hash.toLowerCase(Locale.ROOT);
                }
            }
        }
        return "";
    }

    private String fetchExpectedSha256FromSums(String sumsUrl, String binaryName) {
        if (sumsUrl == null || sumsUrl.trim().isEmpty()) {
            return "";
        }
        try {
            HttpHelper.HttpResponse resp = http.get(sumsUrl, null);
            if (resp.getStatusCode() >= 200 && resp.getStatusCode() < 300) {
                return parseSha256ForFilename(resp.getBody(), binaryName);
            }
        } catch (IOException ignored) {
        }
        return "";
    }

    private void downloadFile(String url, Path target, ProgressCallback callback) throws IOException {
        try (HttpHelper.OpenedConnection opened = http.openRequest("GET", url, null)) {
            int code = opened.getStatusCode();
            if (code < 200 || code >= 300) {
                throw new IOException("Tool download failed (HTTP " + code + "): " + url);
            }
            HttpURLConnection conn = opened.getConnection();
            long total = conn.getContentLengthLong();
            long downloaded = 0L;
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 OutputStream out = Files.newOutputStream(target)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    downloaded += n;
                    if (callback != null) {
                        callback.onProgress(downloaded, total);
                    }
                }
            }
        }
    }

    private static Path findInPath(String exeName) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isEmpty()) {
            return null;
        }
        for (String dir : pathEnv.split(Pattern.quote(File.pathSeparator))) {
            if (dir == null || dir.trim().isEmpty()) {
                continue;
            }
            Path candidate = Paths.get(dir.trim(), exeName);
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private static String runAndReadFirstLine(String exe, String arg) {
        Process proc = null;
        try {
            proc = new ProcessBuilder(exe, arg).redirectErrorStream(true).start();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String first = br.readLine();
                proc.waitFor(5, TimeUnit.SECONDS);
                return first;
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (proc != null) {
                proc.destroyForcibly();
            }
        }
    }

    private static boolean isWindowsOs() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
