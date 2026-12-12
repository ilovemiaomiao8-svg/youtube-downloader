package com.ytdl.update;

import com.ytdl.download.ChecksumVerifier;
import com.ytdl.download.DownloadControl;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Seamless self-updater for the Windows jpackage portable distribution ({@code DownloadStudio.exe}).
 * <p>
 * Flow:
 * <ol>
 *   <li>Detects whether the current process is running from a portable app-image root.</li>
 *   <li>Downloads the release portable ZIP via {@link HttpHelper} (respecting proxy settings).</li>
 *   <li>Verifies SHA-256 against GitHub's asset digest or accompanying {@code .sha256} sidecar.</li>
 *   <li>Safely extracts the archive (with Zip-Slip protection) into a temporary staging folder.</li>
 *   <li>Spawns a detached PowerShell updater script that waits for this PID to exit, overlays the
 *       new files while preserving {@code downloads/} and {@code ~/.ytdl/}, relaunches
 *       {@code DownloadStudio.exe}, and deletes its own temporary staging artifacts.</li>
 * </ol>
 */
public final class PortableSelfUpdater {

    public static final String WINDOWS_LAUNCHER_EXE = "DownloadStudio.exe";
    private static final Pattern HEX64_PATTERN = Pattern.compile("(?i)\\b([0-9a-f]{64})\\b");
    private static final int BUFFER_SIZE = 64 * 1024;

    public interface ProgressCallback {
        void onProgress(String stageKey, long downloadedBytes, long totalBytes);
    }

    private final HttpHelper http;

    public PortableSelfUpdater(ProxyConfig proxyConfig) {
        this(new HttpHelper(proxyConfig, 15_000, 30_000));
    }

    public PortableSelfUpdater(HttpHelper http) {
        this.http = http != null ? http : new HttpHelper(ProxyConfig.direct(), 15_000, 30_000);
    }

    /**
     * Detects the current portable installation root directory (containing {@code DownloadStudio.exe}
     * and {@code app/}), or returns {@code null} when running from Maven / standalone Fat JAR / non-Windows.
     */
    public static Path detectPortableInstallDir() {
        if (!isWindowsOs()) {
            return null;
        }
        String appPath = System.getProperty("jpackage.app-path");
        if (appPath != null && !appPath.trim().isEmpty()) {
            Path p = Paths.get(appPath.trim()).toAbsolutePath().normalize();
            Path dir = Files.isDirectory(p) ? p : p.getParent();
            if (isValidPortableRoot(dir)) {
                return dir;
            }
        }
        try {
            Path codeLoc = Paths.get(
                    PortableSelfUpdater.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toAbsolutePath().normalize();
            Path parent = codeLoc.getParent();
            if (parent != null && "app".equalsIgnoreCase(String.valueOf(parent.getFileName()))) {
                Path candidateRoot = parent.getParent();
                if (isValidPortableRoot(candidateRoot)) {
                    return candidateRoot;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static boolean isPortableInstallation() {
        return detectPortableInstallDir() != null;
    }

    public static boolean isValidPortableRoot(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return false;
        }
        return Files.isRegularFile(dir.resolve(WINDOWS_LAUNCHER_EXE))
                && Files.isDirectory(dir.resolve("app"));
    }

    /**
     * Downloads, verifies, extracts, and prepares an update staging directory ready to apply on exit.
     */
    public PreparedUpdate downloadAndStage(UpdateInfo info,
                                           Path installDir,
                                           ProgressCallback callback,
                                           AtomicBoolean cancelled) throws IOException {
        if (info == null || !info.hasDirectAssetDownload()) {
            throw new IOException("No portable download URL available for this release");
        }
        if (!isValidPortableRoot(installDir)) {
            throw new IOException("Target directory is not a valid portable installation: " + installDir);
        }

        String runId = UUID.randomUUID().toString().substring(0, 8);
        Path stagingBase = Paths.get(System.getProperty("java.io.tmpdir", "."))
                .toAbsolutePath().normalize()
                .resolve("ytdl-self-update-" + runId);
        Files.createDirectories(stagingBase);

        Path zipFile = stagingBase.resolve("update.zip");
        Path extractDir = stagingBase.resolve("extracted");

        try {
            // 1. Download portable ZIP
            downloadToFile(info.getAssetDownloadUrl(), zipFile, info.getAssetSizeBytes(), callback, cancelled);
            checkCancelled(cancelled);

            // 2. Verify SHA-256 checksum (inline GitHub digest or .sha256 sidecar)
            if (callback != null) {
                callback.onProgress("verifying", 0L, 0L);
            }
            String expectedSha256 = resolveExpectedSha256(info);
            if (!expectedSha256.isEmpty()) {
                ChecksumVerifier.verifyFile(zipFile, "sha256:" + expectedSha256, DownloadControl.NONE);
            }
            checkCancelled(cancelled);

            // 3. Extract ZIP with Zip-Slip protection
            if (callback != null) {
                callback.onProgress("extracting", 0L, 0L);
            }
            extractZipSafely(zipFile, extractDir);
            Path payloadRoot = locateExtractedPortableRoot(extractDir);
            if (payloadRoot == null) {
                throw new IOException("Downloaded archive does not contain " + WINDOWS_LAUNCHER_EXE);
            }
            checkCancelled(cancelled);

            // 4. Generate detached PowerShell overlay & relaunch script
            Path scriptFile = stagingBase.resolve("apply-update.ps1");
            long currentPid = ProcessHandle.current().pid();
            String scriptContent = buildWindowsUpdaterScript(
                    currentPid, payloadRoot, installDir, stagingBase, WINDOWS_LAUNCHER_EXE);
            Files.write(scriptFile, scriptContent.getBytes(StandardCharsets.UTF_8));

            return new PreparedUpdate(stagingBase, payloadRoot, installDir, scriptFile);
        } catch (IOException | RuntimeException e) {
            deleteRecursivelyQuietly(stagingBase);
            throw e;
        }
    }

    /**
     * Launches the detached PowerShell updater script so the caller can immediately exit the application.
     */
    public void launchUpdaterScript(PreparedUpdate prepared) throws IOException {
        if (prepared == null || !Files.isRegularFile(prepared.scriptFile)) {
            throw new IOException("Prepared update script is missing");
        }
        new ProcessBuilder(
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy", "Bypass",
                "-WindowStyle", "Hidden",
                "-File", prepared.scriptFile.toAbsolutePath().toString())
                .start();
    }

    private void downloadToFile(String url,
                                Path targetFile,
                                long fallbackTotalBytes,
                                ProgressCallback callback,
                                AtomicBoolean cancelled) throws IOException {
        try (HttpHelper.OpenedConnection opened = http.openRequest("GET", url, null)) {
            HttpURLConnection conn = opened.getConnection();
            int code = opened.getStatusCode();
            if (code < 200 || code >= 300) {
                throw new IOException("Failed to download portable update (HTTP " + code + ")");
            }
            long total = conn.getContentLengthLong();
            if (total <= 0L) {
                total = fallbackTotalBytes;
            }
            long downloaded = 0L;
            byte[] buf = new byte[BUFFER_SIZE];
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 OutputStream out = Files.newOutputStream(targetFile)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    checkCancelled(cancelled);
                    out.write(buf, 0, n);
                    downloaded += n;
                    if (callback != null) {
                        callback.onProgress("downloading", downloaded, total);
                    }
                }
            }
        }
    }

    private String resolveExpectedSha256(UpdateInfo info) {
        String direct = parseSha256Hex(info.getAssetSha256());
        if (!direct.isEmpty()) {
            return direct;
        }
        String sidecarUrl = info.getAssetDownloadUrl() + ".sha256";
        try {
            HttpHelper.HttpResponse resp = http.get(sidecarUrl, null);
            if (resp.getStatusCode() >= 200 && resp.getStatusCode() < 300) {
                return parseSha256Hex(resp.getBody());
            }
        } catch (IOException ignored) {
        }
        return "";
    }

    static String parseSha256Hex(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "";
        }
        Matcher m = HEX64_PATTERN.matcher(raw.trim());
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "";
    }

    /**
     * Extracts a ZIP archive into {@code targetDir} while strictly blocking Zip-Slip path traversal.
     */
    static void extractZipSafely(Path zipFile, Path targetDir) throws IOException {
        Path normalizedRoot = targetDir.toAbsolutePath().normalize();
        Files.createDirectories(normalizedRoot);
        byte[] buf = new byte[BUFFER_SIZE];

        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zipFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String entryName = entry.getName().replace('\\', '/');
                Path resolved = normalizedRoot.resolve(entryName).normalize();
                if (!resolved.startsWith(normalizedRoot)) {
                    throw new IOException("Blocked unsafe ZIP entry outside target directory: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(resolved);
                } else {
                    Path parent = resolved.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    try (OutputStream out = Files.newOutputStream(resolved)) {
                        int n;
                        while ((n = zis.read(buf)) != -1) {
                            out.write(buf, 0, n);
                        }
                    }
                }
                zis.closeEntry();
            }
        }
    }

    /**
     * Locates the portable root directory inside the extracted archive (either directly at root
     * or inside a single top-level folder such as {@code DownloadStudio/}).
     */
    static Path locateExtractedPortableRoot(Path extractDir) throws IOException {
        if (isValidPortableRoot(extractDir)) {
            return extractDir;
        }
        if (!Files.isDirectory(extractDir)) {
            return null;
        }
        try (java.util.stream.Stream<Path> children = Files.list(extractDir)) {
            for (Path child : (Iterable<Path>) children::iterator) {
                if (isValidPortableRoot(child)) {
                    return child;
                }
            }
        }
        return null;
    }

    static String buildWindowsUpdaterScript(long pid,
                                            Path sourceRoot,
                                            Path targetRoot,
                                            Path stagingBase,
                                            String launcherExe) {
        String src = escapePsSingleQuote(sourceRoot.toAbsolutePath().normalize().toString());
        String dst = escapePsSingleQuote(targetRoot.toAbsolutePath().normalize().toString());
        String stage = escapePsSingleQuote(stagingBase.toAbsolutePath().normalize().toString());
        String exe = escapePsSingleQuote(launcherExe);

        return "$ErrorActionPreference = 'SilentlyContinue'\n"
                + "$pidToWait = " + pid + "\n"
                + "$srcDir = '" + src + "'\n"
                + "$dstDir = '" + dst + "'\n"
                + "$stageDir = '" + stage + "'\n"
                + "$launcher = Join-Path $dstDir '" + exe + "'\n"
                + "for ($i = 0; $i -lt 40; $i++) {\n"
                + "    if (-not (Get-Process -Id $pidToWait -ErrorAction SilentlyContinue)) { break }\n"
                + "    Start-Sleep -Milliseconds 500\n"
                + "}\n"
                + "Start-Sleep -Milliseconds 400\n"
                + "foreach ($item in @('app', 'runtime', '" + exe + "', 'ytdl-cli.exe', 'README-PORTABLE.txt')) {\n"
                + "    $srcItem = Join-Path $srcDir $item\n"
                + "    $dstItem = Join-Path $dstDir $item\n"
                + "    if (Test-Path $srcItem) {\n"
                + "        if (Test-Path $dstItem) {\n"
                + "            Remove-Item -LiteralPath $dstItem -Recurse -Force -ErrorAction SilentlyContinue\n"
                + "        }\n"
                + "        Copy-Item -LiteralPath $srcItem -Destination $dstItem -Recurse -Force\n"
                + "    }\n"
                + "}\n"
                + "if (Test-Path $launcher) {\n"
                + "    Start-Process -FilePath $launcher\n"
                + "}\n"
                + "Start-Sleep -Seconds 2\n"
                + "Remove-Item -LiteralPath $stageDir -Recurse -Force -ErrorAction SilentlyContinue\n";
    }

    private static String escapePsSingleQuote(String s) {
        return s.replace("'", "''");
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws IOException {
        if (cancelled != null && cancelled.get()) {
            throw new IOException("Update cancelled by user");
        }
    }

    private static void deleteRecursivelyQuietly(Path dir) {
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

    private static boolean isWindowsOs() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    public static final class PreparedUpdate {
        private final Path stagingBase;
        private final Path payloadRoot;
        private final Path installDir;
        private final Path scriptFile;

        PreparedUpdate(Path stagingBase, Path payloadRoot, Path installDir, Path scriptFile) {
            this.stagingBase = stagingBase;
            this.payloadRoot = payloadRoot;
            this.installDir = installDir;
            this.scriptFile = scriptFile;
        }

        public Path getStagingBase() {
            return stagingBase;
        }

        public Path getPayloadRoot() {
            return payloadRoot;
        }

        public Path getInstallDir() {
            return installDir;
        }

        public Path getScriptFile() {
            return scriptFile;
        }
    }
}
