package com.ytdl.update;

import com.sun.net.httpserver.HttpServer;
import com.ytdl.gui.GuiConfig;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for semantic version comparison, GitHub Releases JSON parsing,
 * portable asset selection, host validation, and GuiConfig auto-update persistence.
 */
public class UpdateCheckerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private HttpServer server;
    private String baseUrl;
    private volatile int responseStatus = 200;
    private volatile String responseBody = "{}";
    private volatile String webRedirectTarget = null;
    private volatile int webStatus = 200;
    private String webUrl;

    @Before
    public void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/releases/latest", exchange -> {
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
            exchange.sendResponseHeaders(responseStatus, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        // Simulates github.com/<owner>/<repo>/releases/latest (302 -> /releases/tag/<tag>)
        server.createContext("/web/releases/latest", exchange -> {
            if (webRedirectTarget != null) {
                exchange.getResponseHeaders().set("Location", webRedirectTarget);
                exchange.sendResponseHeaders(302, -1);
            } else {
                exchange.sendResponseHeaders(webStatus, -1);
            }
            exchange.close();
        });
        server.createContext("/web/releases", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        baseUrl = origin + "/releases/latest";
        webUrl = origin + "/web/releases/latest";
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void testSemanticVersionComparison() {
        assertTrue(UpdateChecker.compareVersions("1.2.0", "1.1.0") > 0);
        assertTrue(UpdateChecker.compareVersions("v1.10.0", "1.2.9") > 0);
        assertTrue(UpdateChecker.compareVersions("2.0.0", "1.99.99") > 0);
        assertEquals(0, UpdateChecker.compareVersions("v1.1.0", "1.1.0"));
        assertEquals(0, UpdateChecker.compareVersions("1.1", "1.1.0"));
        assertTrue(UpdateChecker.compareVersions("1.1.0", "1.2.0") < 0);
        assertTrue(UpdateChecker.compareVersions("1.2.0", "1.2.0-beta.1") > 0);
        assertTrue(UpdateChecker.compareVersions("1.2.0-rc.2", "1.2.0-rc.1") > 0);
        assertTrue(UpdateChecker.compareVersions("1.2.0-beta.1", "1.2.0") < 0);
    }

    @Test
    public void testDetectsNewerReleaseAndSelectsPortableZipAsset() throws Exception {
        String fakeSha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        responseStatus = 200;
        responseBody = "{"
                + "\"tag_name\": \"v1.2.0\","
                + "\"name\": \"Download Studio v1.2.0\","
                + "\"draft\": false,"
                + "\"prerelease\": false,"
                + "\"published_at\": \"2026-12-15T10:30:00Z\","
                + "\"html_url\": \"https://github.com/ilovemiaomiao8-svg/youtube-downloader/releases/tag/v1.2.0\","
                + "\"body\": \"- Added portable release\\n- Added auto-update check\","
                + "\"assets\": ["
                + "  {\"name\": \"DownloadStudio-1.2.0-windows-portable.zip.sha256\", \"size\": 96, \"browser_download_url\": \"https://github.com/ilovemiaomiao8-svg/youtube-downloader/releases/download/v1.2.0/DownloadStudio-1.2.0-windows-portable.zip.sha256\"},"
                + "  {\"name\": \"youtube-downloader-1.2.0.jar\", \"size\": 45000000, \"browser_download_url\": \"https://github.com/ilovemiaomiao8-svg/youtube-downloader/releases/download/v1.2.0/youtube-downloader-1.2.0.jar\"},"
                + "  {\"name\": \"DownloadStudio-1.2.0-windows-portable.zip\", \"size\": 72000000, \"digest\": \"sha256:" + fakeSha + "\", \"browser_download_url\": \"https://github.com/ilovemiaomiao8-svg/youtube-downloader/releases/download/v1.2.0/DownloadStudio-1.2.0-windows-portable.zip\"}"
                + "]"
                + "}";

        HttpHelper http = new HttpHelper(ProxyConfig.direct(), 3000, 3000);
        UpdateChecker checker = new UpdateChecker(http, baseUrl, true);
        UpdateInfo info = checker.checkLatest("1.1.0");

        assertTrue(info.isUpdateAvailable());
        assertFalse(info.isNoReleasePublished());
        assertEquals("1.1.0", info.getCurrentVersion());
        assertEquals("1.2.0", info.getLatestVersion());
        assertEquals("v1.2.0", info.getReleaseTag());
        assertEquals("2026-12-15", info.getPublishedAt());
        assertTrue(info.hasDirectAssetDownload());
        assertTrue(info.getReleaseNotes().contains("Added portable release"));
        // On Windows it must prioritize the portable ZIP and skip .sha256 sidecars
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            assertEquals("DownloadStudio-1.2.0-windows-portable.zip", info.getAssetName());
            assertEquals(72000000L, info.getAssetSizeBytes());
            assertEquals("sha256:" + fakeSha, info.getAssetSha256());
        }
    }

    @Test
    public void testAlreadyUpToDateAndNoRelease404() throws Exception {
        responseStatus = 200;
        responseBody = "{\"tag_name\": \"v1.1.0\", \"draft\": false, \"prerelease\": false, \"html_url\": \"https://github.com/ilovemiaomiao8-svg/youtube-downloader/releases/tag/v1.1.0\"}";
        HttpHelper http = new HttpHelper(ProxyConfig.direct(), 3000, 3000);
        UpdateChecker checker = new UpdateChecker(http, baseUrl, true);

        UpdateInfo same = checker.checkLatest("1.1.0");
        assertFalse(same.isUpdateAvailable());
        assertFalse(same.isNoReleasePublished());
        assertEquals("1.1.0", same.getLatestVersion());

        responseStatus = 404;
        responseBody = "{\"message\": \"Not Found\"}";
        UpdateInfo noRelease = checker.checkLatest("1.1.0");
        assertFalse(noRelease.isUpdateAvailable());
        assertTrue(noRelease.isNoReleasePublished());
        assertEquals(UpdateChecker.RELEASES_PAGE_URL, noRelease.getReleasePageUrl());
    }

    @Test
    public void testRejectsUntrustedAssetHostAndHandlesRateLimit() throws Exception {
        responseStatus = 200;
        responseBody = "{"
                + "\"tag_name\": \"v2.0.0\","
                + "\"draft\": false,"
                + "\"prerelease\": false,"
                + "\"html_url\": \"https://evil.example.com/fake\","
                + "\"assets\": ["
                + "  {\"name\": \"DownloadStudio-2.0.0-windows-portable.zip\", \"size\": 1234, \"browser_download_url\": \"https://evil.example.com/malware.zip\"}"
                + "]"
                + "}";
        HttpHelper http = new HttpHelper(ProxyConfig.direct(), 3000, 3000);
        UpdateChecker checker = new UpdateChecker(http, baseUrl, true);

        UpdateInfo info = checker.checkLatest("1.1.0");
        assertTrue(info.isUpdateAvailable());
        assertFalse("Untrusted download host must be stripped", info.hasDirectAssetDownload());
        assertEquals(UpdateChecker.RELEASES_PAGE_URL, info.getReleasePageUrl());

        // Rate limited AND web fallback broken -> error still surfaces the 403
        responseStatus = 403;
        responseBody = "{\"message\": \"API rate limit exceeded\"}";
        webRedirectTarget = null;
        webStatus = 500;
        UpdateChecker fallbackChecker = new UpdateChecker(http, baseUrl, webUrl, false);
        try {
            fallbackChecker.checkLatest("1.1.0");
            fail("Expected IOException on HTTP 403 rate limit with failing fallback");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("403"));
        }
    }

    @Test
    public void testRateLimitFallsBackToWebRedirect() throws Exception {
        responseStatus = 403;
        responseBody = "{\"message\": \"API rate limit exceeded\"}";
        HttpHelper http = new HttpHelper(ProxyConfig.direct(), 3000, 3000);
        UpdateChecker checker = new UpdateChecker(http, baseUrl, webUrl, false);

        webRedirectTarget = "/web/releases/tag/v1.3.0";
        UpdateInfo info = checker.checkLatest("1.2.0");
        assertTrue(info.isUpdateAvailable());
        assertFalse(info.isNoReleasePublished());
        assertEquals("1.3.0", info.getLatestVersion());
        assertEquals("v1.3.0", info.getReleaseTag());
        assertFalse("Web fallback cannot offer a direct asset", info.hasDirectAssetDownload());

        webRedirectTarget = "/web/releases/tag/v1.2.0";
        assertFalse(checker.checkLatest("1.2.0").isUpdateAvailable());

        // No release published: /releases/latest redirects to /releases
        webRedirectTarget = "/web/releases";
        UpdateInfo none = checker.checkLatest("1.2.0");
        assertFalse(none.isUpdateAvailable());
        assertTrue(none.isNoReleasePublished());
    }

    @Test
    public void testExtractTagFromReleaseUrl() {
        assertEquals("v1.2.0", UpdateChecker.extractTagFromReleaseUrl(
                "https://github.com/o/r/releases/tag/v1.2.0"));
        assertEquals("v1.2.0+b1", UpdateChecker.extractTagFromReleaseUrl(
                "https://github.com/o/r/releases/tag/v1.2.0%2Bb1"));
        assertEquals("", UpdateChecker.extractTagFromReleaseUrl("https://github.com/o/r/releases"));
        assertEquals("", UpdateChecker.extractTagFromReleaseUrl(null));
    }

    @Test
    public void testGuiConfigAutoUpdateDefaultAndPersistence() throws Exception {
        // Legacy JSON missing autoCheckUpdates must default to true
        File legacyFile = new File(tempFolder.getRoot(), "legacy_gui_config.json");
        Files.write(legacyFile.toPath(), "{\"threads\": 6}".getBytes(StandardCharsets.UTF_8));
        GuiConfig legacyLoaded = GuiConfig.loadFromFile(legacyFile);
        assertTrue("Legacy configs must default autoCheckUpdates to true", legacyLoaded.isAutoCheckUpdates());
        assertEquals("", legacyLoaded.getSkippedUpdateVersion());

        // Round-trip persistence
        File cfgFile = new File(tempFolder.getRoot(), "update_gui_config.json");
        GuiConfig cfg = new GuiConfig();
        assertTrue(cfg.isAutoCheckUpdates());
        cfg.setAutoCheckUpdates(false);
        cfg.setSkippedUpdateVersion("1.2.0");
        cfg.saveToFile(cfgFile);

        GuiConfig reloaded = GuiConfig.loadFromFile(cfgFile);
        assertFalse(reloaded.isAutoCheckUpdates());
        assertEquals("1.2.0", reloaded.getSkippedUpdateVersion());
    }
}
