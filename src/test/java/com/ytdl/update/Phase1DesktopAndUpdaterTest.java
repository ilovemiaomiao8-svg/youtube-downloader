package com.ytdl.update;

import com.sun.net.httpserver.HttpServer;
import com.ytdl.gui.ClipboardWatcher;
import com.ytdl.gui.GuiConfig;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.InputClassifier;
import com.ytdl.net.ProxyConfig;
import com.ytdl.util.PowerActionManager;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit and integration tests for Phase 1 features:
 * post-queue power commands, clipboard link filtering, portable self-updater
 * (download, SHA-256 verification, Zip-Slip protection, script generation), and GuiConfig fields.
 */
public class Phase1DesktopAndUpdaterTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private HttpServer server;

    @After
    public void tearDown() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    @Test
    public void testPowerActionCommandsPerOs() {
        assertTrue(PowerActionManager.buildCommand(PowerActionManager.PostQueueAction.NONE, "Windows 11").isEmpty());
        List<String> winShut = PowerActionManager.buildCommand(PowerActionManager.PostQueueAction.SHUTDOWN, "Windows 11");
        assertEquals("shutdown.exe", winShut.get(0));
        assertTrue(winShut.contains("/s"));

        List<String> winSleep = PowerActionManager.buildCommand(PowerActionManager.PostQueueAction.SLEEP, "Windows 11");
        assertEquals("powershell.exe", winSleep.get(0));
        assertTrue(winSleep.get(winSleep.size() - 1).contains("SetSuspendState"));

        List<String> macSleep = PowerActionManager.buildCommand(PowerActionManager.PostQueueAction.SLEEP, "Mac OS X");
        assertEquals("pmset", macSleep.get(0));

        List<String> linuxShut = PowerActionManager.buildCommand(PowerActionManager.PostQueueAction.SHUTDOWN, "Linux");
        assertEquals("systemctl", linuxShut.get(0));
        assertEquals("poweroff", linuxShut.get(1));
    }

    @Test
    public void testClipboardWatcherLinkFiltering() {
        assertEquals(InputClassifier.InputType.YOUTUBE,
                ClipboardWatcher.detectDownloadableCandidate("https://www.youtube.com/watch?v=dQw4w9WgXcQ").getType());
        assertEquals(InputClassifier.InputType.BILIBILI,
                ClipboardWatcher.detectDownloadableCandidate("https://www.bilibili.com/video/BV1xx411c7mD").getType());
        assertEquals(InputClassifier.InputType.BITTORRENT,
                ClipboardWatcher.detectDownloadableCandidate(
                        "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567").getType());
        assertEquals(InputClassifier.InputType.DIRECT_HTTP,
                ClipboardWatcher.detectDownloadableCandidate("https://example.com/releases/app-1.2.0.zip").getType());
        assertEquals(InputClassifier.InputType.DIRECT_HTTP,
                ClipboardWatcher.detectDownloadableCandidate("https://cdn.example.com/live/master.m3u8?token=abc").getType());
        assertEquals(InputClassifier.InputType.DIRECT_HTTP,
                ClipboardWatcher.detectDownloadableCandidate(
                        "https://bucket.s3.amazonaws.com/id?response-content-disposition=attachment%3Bfilename%3Da.bin").getType());

        // Ordinary web pages and prose must be ignored to avoid toast spam
        assertNull(ClipboardWatcher.detectDownloadableCandidate("https://github.com/ilovemiaomiao8-svg/youtube-downloader"));
        assertNull(ClipboardWatcher.detectDownloadableCandidate("https://www.google.com/"));
        assertNull(ClipboardWatcher.detectDownloadableCandidate("Check out https://example.com/file.zip today"));
        assertNull(ClipboardWatcher.detectDownloadableCandidate("line1\nhttps://example.com/file.zip"));
        assertNull(ClipboardWatcher.detectDownloadableCandidate(""));
    }

    @Test
    public void testPortableSelfUpdaterDownloadVerifyStageAndScript() throws Exception {
        // Prepare a fake existing portable install directory
        Path fakeInstallDir = tempFolder.newFolder("DownloadStudio").toPath();
        Files.createDirectories(fakeInstallDir.resolve("app"));
        Files.write(fakeInstallDir.resolve(PortableSelfUpdater.WINDOWS_LAUNCHER_EXE), "old-exe".getBytes(StandardCharsets.UTF_8));
        assertTrue(PortableSelfUpdater.isValidPortableRoot(fakeInstallDir));

        // Build a valid portable update ZIP in memory
        byte[] zipBytes = buildSamplePortableZip("new-exe-v1.2.0", "new-jar-bytes");
        String sha256Hex = sha256Hex(zipBytes);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/release/DownloadStudio-1.2.0-windows-portable.zip", exchange -> {
            exchange.sendResponseHeaders(200, zipBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(zipBytes);
            }
        });
        server.createContext("/release/DownloadStudio-1.2.0-windows-portable.zip.sha256", exchange -> {
            byte[] body = (sha256Hex + "  DownloadStudio-1.2.0-windows-portable.zip\n").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();

        String zipUrl = "http://127.0.0.1:" + server.getAddress().getPort()
                + "/release/DownloadStudio-1.2.0-windows-portable.zip";
        UpdateInfo info = UpdateInfo.builder()
                .currentVersion("1.1.0")
                .latestVersion("1.2.0")
                .assetName("DownloadStudio-1.2.0-windows-portable.zip")
                .assetDownloadUrl(zipUrl)
                .assetSizeBytes(zipBytes.length)
                .updateAvailable(true)
                .build();

        PortableSelfUpdater updater = new PortableSelfUpdater(new HttpHelper(ProxyConfig.direct(), 3000, 3000));
        PortableSelfUpdater.PreparedUpdate prepared = updater.downloadAndStage(
                info, fakeInstallDir, null, new AtomicBoolean(false));

        assertNotNull(prepared);
        assertTrue(Files.isRegularFile(prepared.getPayloadRoot().resolve(PortableSelfUpdater.WINDOWS_LAUNCHER_EXE)));
        assertTrue(Files.isRegularFile(prepared.getScriptFile()));

        String script = new String(Files.readAllBytes(prepared.getScriptFile()), StandardCharsets.UTF_8);
        assertTrue(script.contains(fakeInstallDir.toAbsolutePath().normalize().toString()));
        assertTrue(script.contains(PortableSelfUpdater.WINDOWS_LAUNCHER_EXE));
        assertTrue(script.contains("Start-Process"));

        // Verify tampered SHA-256 digest is strictly rejected
        UpdateInfo badChecksumInfo = UpdateInfo.builder()
                .currentVersion("1.1.0")
                .latestVersion("1.2.0")
                .assetName("DownloadStudio-1.2.0-windows-portable.zip")
                .assetDownloadUrl(zipUrl)
                .assetSha256("sha256:0000000000000000000000000000000000000000000000000000000000000000")
                .updateAvailable(true)
                .build();
        try {
            updater.downloadAndStage(badChecksumInfo, fakeInstallDir, null, new AtomicBoolean(false));
            fail("Expected checksum mismatch exception");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().toLowerCase(Locale.ROOT).contains("checksum")
                    || expected.getMessage().toLowerCase(Locale.ROOT).contains("mismatch"));
        }
    }

    @Test
    public void testExtractZipSafelyBlocksZipSlip() throws Exception {
        Path maliciousZip = tempFolder.newFile("zipslip.zip").toPath();
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(maliciousZip))) {
            zos.putNextEntry(new ZipEntry("../../escape.txt"));
            zos.write("evil".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        Path targetDir = tempFolder.newFolder("extract-target").toPath();
        try {
            PortableSelfUpdater.extractZipSafely(maliciousZip, targetDir);
            fail("Expected Zip-Slip IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Blocked unsafe ZIP entry"));
        }
    }

    @Test
    public void testGuiConfigPhase1DefaultsAndRoundTrip() throws Exception {
        File legacyFile = new File(tempFolder.getRoot(), "legacy_p1_config.json");
        Files.write(legacyFile.toPath(), "{\"threads\": 4}".getBytes(StandardCharsets.UTF_8));
        GuiConfig legacy = GuiConfig.loadFromFile(legacyFile);
        assertTrue(legacy.isMinimizeToTrayOnClose());
        assertTrue(legacy.isDesktopNotificationsEnabled());
        assertFalse(legacy.isClipboardMonitorEnabled());

        File cfgFile = new File(tempFolder.getRoot(), "p1_config.json");
        GuiConfig cfg = new GuiConfig();
        cfg.setMinimizeToTrayOnClose(false);
        cfg.setDesktopNotificationsEnabled(false);
        cfg.setClipboardMonitorEnabled(true);
        cfg.saveToFile(cfgFile);

        GuiConfig reloaded = GuiConfig.loadFromFile(cfgFile);
        assertFalse(reloaded.isMinimizeToTrayOnClose());
        assertFalse(reloaded.isDesktopNotificationsEnabled());
        assertTrue(reloaded.isClipboardMonitorEnabled());
    }

    private static byte[] buildSamplePortableZip(String exeContent, String jarContent) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry("DownloadStudio/"));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("DownloadStudio/" + PortableSelfUpdater.WINDOWS_LAUNCHER_EXE));
            zos.write(exeContent.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("DownloadStudio/app/youtube-downloader-1.2.0.jar"));
            zos.write(jarContent.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(data);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : hash) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
