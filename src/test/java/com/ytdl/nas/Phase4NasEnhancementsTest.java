package com.ytdl.nas;

import com.sun.net.httpserver.HttpServer;
import com.ytdl.gui.GuiConfig;
import com.ytdl.nas.dsm.SynologyApiRegistry;
import com.ytdl.nas.dsm.SynologyAuthClient;
import com.ytdl.nas.dsm.SynologyFileStationClient;
import com.ytdl.nas.security.NasLogSanitizer;
import com.ytdl.nas.security.NasSecretStore;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit and mock-server integration tests for Phase 4 Synology NAS enhancements:
 * multi-NAS profiles, extension-based routing rules, Emby/Jellyfin/Plex library refresh,
 * and DSM shared-folder volume capacity reporting.
 */
public class Phase4NasEnhancementsTest {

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
    public void testMultiNasProfileUpsertSwitchDeleteAndPersistence() throws Exception {
        GuiConfig cfg = new GuiConfig();
        NasConfig home = new NasConfig();
        home.setProfileName("Home NAS");
        home.setEnabled(true);
        home.setHost("192.168.1.10");
        home.setDefaultRemoteDir("/video");
        cfg.upsertNasProfile(home);

        NasConfig office = new NasConfig();
        office.setProfileName("Office NAS");
        office.setEnabled(true);
        office.setHost("192.168.2.20");
        office.setDefaultRemoteDir("/team");
        cfg.upsertNasProfile(office);

        assertEquals(2, cfg.getNasProfiles().size());
        assertTrue(cfg.switchNasProfile("Office NAS"));
        assertEquals("192.168.2.20", cfg.getNas().getHost());
        assertEquals("/team", cfg.getNas().getDefaultRemoteDir());

        File cfgFile = new File(tempFolder.getRoot(), "multi_nas.json");
        cfg.saveToFile(cfgFile);
        GuiConfig reloaded = GuiConfig.loadFromFile(cfgFile);
        assertEquals(2, reloaded.getNasProfiles().size());
        assertEquals("Office NAS", reloaded.getNas().getProfileName());
        assertTrue(reloaded.switchNasProfile("Home NAS"));
        assertEquals("192.168.1.10", reloaded.getNas().getHost());
        assertTrue(reloaded.deleteNasProfile("Office NAS"));
        assertEquals(1, reloaded.getNasProfiles().size());
    }

    @Test
    public void testSmartFileTypeRoutingRules() throws Exception {
        String raw = "# comment\nmp4,mkv,webm=/video\nmp3,flac=/music\niso,zip=/downloads";
        List<NasRoutingRule> rules = NasRoutingRule.parseRulesText(raw);
        assertEquals(3, rules.size());
        assertTrue(NasRoutingRule.formatRulesText(rules).contains("mp4,mkv,webm=/video"));

        File movie = tempFolder.newFile("demo.mkv");
        File song = tempFolder.newFile("track.FLAC");
        File unknown = tempFolder.newFile("notes.txt");
        File dir = tempFolder.newFolder("some_dir");

        assertEquals("/video", NasRoutingRule.resolveDestinationDir(movie, rules, "/default"));
        assertEquals("/music", NasRoutingRule.resolveDestinationDir(song, rules, "/default"));
        assertEquals("/default", NasRoutingRule.resolveDestinationDir(unknown, rules, "/default"));
        assertEquals("/default", NasRoutingRule.resolveDestinationDir(dir, rules, "/default"));
    }

    @Test
    public void testMediaLibraryNotifierJellyfinAndPlexWithEncryptedToken() throws Exception {
        AtomicReference<String> receivedEmbyToken = new AtomicReference<>();
        AtomicReference<String> receivedPlexToken = new AtomicReference<>();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/Library/Refresh", ex -> {
            receivedEmbyToken.set(ex.getRequestHeaders().getFirst("X-Emby-Token"));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        server.createContext("/library/sections/all/refresh", ex -> {
            receivedPlexToken.set(ex.getRequestHeaders().getFirst("X-Plex-Token"));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();

        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        NasSecretStore store = new NasSecretStore(tempFolder.getRoot().toPath().resolve("media.key"), false);
        MediaLibraryNotifier notifier = new MediaLibraryNotifier(new HttpHelper(ProxyConfig.direct(), 3000, 3000), store);

        NasConfig jfCfg = new NasConfig();
        jfCfg.setMediaServerType(MediaLibraryNotifier.ServerType.JELLYFIN);
        jfCfg.setMediaServerUrl(baseUrl);
        jfCfg.setEncryptedMediaServerToken(store.encrypt("jf-secret-key-123"));
        assertTrue(notifier.triggerRefresh(jfCfg, null));
        assertEquals("jf-secret-key-123", receivedEmbyToken.get());

        NasConfig plexCfg = new NasConfig();
        plexCfg.setMediaServerType(MediaLibraryNotifier.ServerType.PLEX);
        plexCfg.setMediaServerUrl(baseUrl);
        plexCfg.setEncryptedMediaServerToken(store.encrypt("plex-secret-tok-999"));
        assertTrue(notifier.triggerRefresh(plexCfg, null));
        assertEquals("plex-secret-tok-999", receivedPlexToken.get());

        // Verify sanitizer redacts media tokens
        String sanitized = NasLogSanitizer.sanitize(
                "X-Emby-Token: secret1\nX-Plex-Token: secret2\n{\"encryptedMediaServerToken\":\"enc3\"}");
        assertFalse(sanitized.contains("secret1"));
        assertFalse(sanitized.contains("secret2"));
        assertFalse(sanitized.contains("enc3"));
    }

    @Test
    public void testSynologyVolumeCapacityQuery() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webapi/query.cgi", ex -> {
            String json = "{\"success\":true,\"data\":{"
                    + "\"SYNO.API.Auth\":{\"path\":\"entry.cgi\",\"minVersion\":3,\"maxVersion\":7},"
                    + "\"SYNO.FileStation.List\":{\"path\":\"entry.cgi\",\"minVersion\":1,\"maxVersion\":2}"
                    + "}}";
            respondJson(ex, json);
        });
        server.createContext("/webapi/entry.cgi", ex -> {
            String query = ex.getRequestURI().getRawQuery();
            if (query != null && query.contains("SYNO.FileStation.List")) {
                String json = "{\"success\":true,\"data\":{\"shares\":["
                        + "{\"path\":\"/video\",\"name\":\"video\",\"additional\":{\"volume_status\":{\"freespace\":500000000000,\"totalspace\":4000000000000,\"readonly\":false}}},"
                        + "{\"path\":\"/downloads\",\"name\":\"downloads\",\"additional\":{\"volume_status\":{\"freespace\":5000000000,\"totalspace\":1000000000000,\"readonly\":false}}}"
                        + "]}}";
                respondJson(ex, json);
            } else {
                String json = "{\"success\":true,\"data\":{\"sid\":\"mock_sid_vol\"}}";
                respondJson(ex, json);
            }
        });
        server.start();

        NasSecretStore store = new NasSecretStore(tempFolder.getRoot().toPath().resolve("vol.key"), false);
        NasConfig cfg = new NasConfig();
        cfg.setEnabled(true);
        cfg.setHost("127.0.0.1");
        cfg.setPort(server.getAddress().getPort());
        cfg.setUseHttps(false);
        cfg.setUsername("nasuser");
        cfg.setEncryptedSecret(store.encrypt("pass123"));
        cfg.setDefaultRemoteDir("/video");

        SynologyAuthClient auth = new SynologyAuthClient(new SynologyApiRegistry(), store);
        SynologyFileStationClient fs = new SynologyFileStationClient(auth);
        List<NasVolumeInfo> volumes = fs.listShareVolumes(cfg, null);
        assertEquals(2, volumes.size());

        NasVolumeInfo videoVol = volumes.get(0);
        assertEquals("/video", videoVol.getSharePath());
        assertEquals(500_000_000_000L, videoVol.getFreeBytes());
        assertFalse(videoVol.isLowSpace());

        NasVolumeInfo dlVol = volumes.get(1);
        assertEquals("/downloads", dlVol.getSharePath());
        assertTrue(dlVol.isLowSpace());

        NasFileService service = new NasFileService(store);
        NasVolumeInfo matched = service.queryVolumeInfoForPath(cfg, null, "/video/movies");
        assertNotNull(matched);
        assertEquals("/video", matched.getSharePath());
    }

    private static void respondJson(com.sun.net.httpserver.HttpExchange ex, String json) throws java.io.IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
