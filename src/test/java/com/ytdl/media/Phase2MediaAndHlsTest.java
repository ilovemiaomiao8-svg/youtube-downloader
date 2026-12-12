package com.ytdl.media;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.HlsDownloader;
import com.ytdl.download.HlsPlaylistParser;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.InputClassifier;
import com.ytdl.net.ProxyConfig;
import com.ytdl.tools.ExternalToolsManager;
import com.ytdl.tools.YtDlpFallbackRunner;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end and unit tests for Phase 2 features:
 * playlists (Bilibili multi-P/bangumi + YouTube), subtitles/danmaku conversion,
 * AES-128 encrypted HLS (.m3u8) downloading, and external tool management / yt-dlp parsing.
 */
public class Phase2MediaAndHlsTest {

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
    public void testPlaylistParsingBilibiliAndYouTube() {
        JsonObject biliUgc = JsonParser.parseString("{"
                + "\"code\":0,\"data\":{"
                + "\"bvid\":\"BV1xx411c7mD\",\"title\":\"Java Course\",\"owner\":{\"name\":\"Teacher\"},"
                + "\"pages\":["
                + "{\"page\":1,\"part\":\"Intro\",\"duration\":120},"
                + "{\"page\":2,\"part\":\"Streams\",\"duration\":340}"
                + "]}}").getAsJsonObject();
        PlaylistInfo ugc = PlaylistExtractor.parseBilibiliUgcPlaylist(biliUgc);
        assertNotNull(ugc);
        assertEquals(2, ugc.getEntries().size());
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD?p=2", ugc.getEntries().get(1).getUrl());
        assertEquals("Streams", ugc.getEntries().get(1).getTitle());

        JsonObject bangumi = JsonParser.parseString("{"
                + "\"code\":0,\"result\":{"
                + "\"season_id\":12345,\"season_title\":\"Test Anime\","
                + "\"episodes\":["
                + "{\"id\":1001,\"title\":\"1\",\"long_title\":\"Pilot\",\"duration\":1440000},"
                + "{\"id\":1002,\"title\":\"2\",\"long_title\":\"Journey\",\"duration\":1450000}"
                + "]}}").getAsJsonObject();
        PlaylistInfo bgm = PlaylistExtractor.parseBilibiliBangumiPlaylist(bangumi);
        assertNotNull(bgm);
        assertEquals(2, bgm.getEntries().size());
        assertEquals("https://www.bilibili.com/bangumi/play/ep1002", bgm.getEntries().get(1).getUrl());
        assertEquals(1450L, bgm.getEntries().get(1).getDurationSeconds());

        assertEquals("PL1234567890",
                PlaylistExtractor.extractYouTubePlaylistId("https://www.youtube.com/playlist?list=PL1234567890"));
        assertNull(PlaylistExtractor.extractYouTubePlaylistId("https://www.youtube.com/watch?v=abc&list=RD12345678"));

        String fakeYtHtml = "<html><script>var ytInitialData = {"
                + "\"metadata\":{\"playlistMetadataRenderer\":{\"title\":\"Demo Mix\"}},"
                + "\"contents\":[{\"playlistVideoRenderer\":{\"videoId\":\"vid00000001\",\"title\":{\"simpleText\":\"Ep One\"},\"lengthSeconds\":\"95\"}},"
                + "{\"playlistVideoRenderer\":{\"videoId\":\"vid00000002\",\"title\":{\"runs\":[{\"text\":\"Ep Two\"}]},\"lengthSeconds\":\"210\"}}]"
                + "};</script></html>";
        PlaylistInfo yt = PlaylistExtractor.parseYouTubePlaylistHtml(fakeYtHtml, "PL1234567890");
        assertNotNull(yt);
        assertEquals("Demo Mix", yt.getTitle());
        assertEquals(2, yt.getEntries().size());
        assertEquals("https://www.youtube.com/watch?v=vid00000002", yt.getEntries().get(1).getUrl());
    }

    @Test
    public void testSubtitleSrtAndBilibiliDanmakuAssConversion() throws Exception {
        String ytXml = "<transcript>"
                + "<text start=\"1.5\" dur=\"2.25\">Hello &amp; welcome!</text>"
                + "<text start=\"65.0\" dur=\"3.0\">Second line</text>"
                + "</transcript>";
        String srt = SubtitleAndDanmakuService.convertTimedTextXmlToSrt(ytXml);
        assertTrue(srt.contains("00:00:01,500 --> 00:00:03,750"));
        assertTrue(srt.contains("Hello & welcome!"));
        assertTrue(srt.contains("00:01:05,000 --> 00:01:08,000"));

        String biliXml = "<i>"
                + "<d p=\"12.5,1,25,16711680,0,0,0,1\">Red scroll</d>"
                + "<d p=\"15.0,5,25,16777215,0,0,0,2\">Top {notice}</d>"
                + "<d p=\"18.0,4,25,65280,0,0,0,3\">Bottom green</d>"
                + "</i>";
        String ass = SubtitleAndDanmakuService.convertBilibiliXmlToAss(biliXml, "Demo Video");
        assertTrue(ass.contains("[V4+ Styles]"));
        assertTrue(ass.contains("\\move("));
        assertTrue(ass.contains("\\c&H0000FF&")); // RGB FF0000 -> ASS BGR 0000FF
        assertTrue(ass.contains("Top (notice)")); // sanitized braces
        assertTrue(ass.contains("\\an2\\pos("));
    }

    @Test
    public void testHlsMasterAndAes128EncryptedDownloadEndToEnd() throws Exception {
        byte[] aesKey = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        byte[] seg0Plain = "SEGMENT-ZERO-PAYLOAD-1234567890".getBytes(StandardCharsets.UTF_8);
        byte[] seg1Plain = "SEGMENT-ONE-PAYLOAD-ABCDEFGHIJK".getBytes(StandardCharsets.UTF_8);
        byte[] seg2Plain = "SEGMENT-TWO-PAYLOAD-ZZZZZZZZZZZ".getBytes(StandardCharsets.UTF_8);

        byte[] seg0Enc = aes128CbcEncrypt(seg0Plain, aesKey, 10L);
        byte[] seg1Enc = aes128CbcEncrypt(seg1Plain, aesKey, 11L);
        byte[] seg2Enc = aes128CbcEncrypt(seg2Plain, aesKey, 12L);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hls/master.m3u8", ex -> {
            String master = "#EXTM3U\n"
                    + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nlow.m3u8\n"
                    + "#EXT-X-STREAM-INF:BANDWIDTH=3200000,RESOLUTION=1920x1080\nhigh/index.m3u8\n";
            respond(ex, 200, master.getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/hls/high/index.m3u8", ex -> {
            String media = "#EXTM3U\n"
                    + "#EXT-X-VERSION:3\n"
                    + "#EXT-X-MEDIA-SEQUENCE:10\n"
                    + "#EXT-X-KEY:METHOD=AES-128,URI=\"/hls/enc.key\"\n"
                    + "#EXTINF:4.0,\nseg0.ts\n"
                    + "#EXTINF:4.0,\nseg1.ts\n"
                    + "#EXTINF:4.0,\nseg2.ts\n"
                    + "#EXT-X-ENDLIST\n";
            respond(ex, 200, media.getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/hls/enc.key", ex -> respond(ex, 200, aesKey));
        server.createContext("/hls/high/seg0.ts", ex -> respond(ex, 200, seg0Enc));
        server.createContext("/hls/high/seg1.ts", ex -> respond(ex, 200, seg1Enc));
        server.createContext("/hls/high/seg2.ts", ex -> respond(ex, 200, seg2Enc));
        server.start();

        String masterUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/hls/master.m3u8";
        assertEquals(InputClassifier.InputType.HLS_STREAM, InputClassifier.classify(masterUrl).getType());

        HlsDownloader downloader = new HlsDownloader(new HttpHelper(ProxyConfig.direct(), 3000, 3000));
        Path outFile = tempFolder.getRoot().toPath().resolve("stream_out.ts");
        downloader.download(masterUrl, outFile, null, 3, DownloadControl.NONE, null);

        byte[] expected = new byte[seg0Plain.length + seg1Plain.length + seg2Plain.length];
        System.arraycopy(seg0Plain, 0, expected, 0, seg0Plain.length);
        System.arraycopy(seg1Plain, 0, expected, seg0Plain.length, seg1Plain.length);
        System.arraycopy(seg2Plain, 0, expected, seg0Plain.length + seg1Plain.length, seg2Plain.length);

        assertArrayEquals(expected, Files.readAllBytes(outFile));
    }

    @Test
    public void testExternalToolsAndYtDlpParsing() throws Exception {
        assertTrue(InputClassifier.isExternalMediaSiteUrl("https://x.com/user/status/123456"));
        assertTrue(InputClassifier.isExternalMediaSiteUrl("https://www.tiktok.com/@demo/video/999"));
        assertFalse(InputClassifier.isExternalMediaSiteUrl("https://example.com/archive.zip"));

        assertEquals("ba/b", YtDlpFallbackRunner.mapQualityToFormatSelector("audio"));
        assertTrue(YtDlpFallbackRunner.mapQualityToFormatSelector("1080p").contains("height<=1080"));

        YtDlpFallbackRunner.ParsedProgress pp = YtDlpFallbackRunner.parseProgressLine(
                "[download]  50.0% of  100.00MiB at    8.50MiB/s ETA 00:06");
        assertNotNull(pp);
        assertEquals(50.0, pp.percent, 0.01);
        assertEquals(100L * 1024L * 1024L, pp.totalBytes);
        assertEquals(50L * 1024L * 1024L, pp.downloadedBytes);

        // Verify managed FFmpeg ZIP extraction via mock HTTP server
        Path fakeZip = tempFolder.newFile("fake-ffmpeg.zip").toPath();
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(fakeZip))) {
            zos.putNextEntry(new ZipEntry("ffmpeg-build/bin/ffmpeg.exe"));
            zos.write("FAKE-FFMPEG-BINARY".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        byte[] zipBytes = Files.readAllBytes(fakeZip);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ffmpeg.zip", ex -> respond(ex, 200, zipBytes));
        server.start();

        Path toolsDir = tempFolder.newFolder("tools").toPath();
        ExternalToolsManager mgr = new ExternalToolsManager(toolsDir, new HttpHelper(ProxyConfig.direct(), 3000, 3000));
        Path installed = mgr.installOrUpdateFfmpegFromZip(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/ffmpeg.zip", null);
        assertTrue(Files.isRegularFile(installed));
        assertEquals("FAKE-FFMPEG-BINARY", new String(Files.readAllBytes(installed), StandardCharsets.UTF_8));
    }

    private static byte[] aes128CbcEncrypt(byte[] plain, byte[] key, long seq) throws Exception {
        byte[] iv = ByteBuffer.allocate(16).putLong(0L).putLong(seq).array();
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return c.doFinal(plain);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, int code, byte[] body) throws java.io.IOException {
        ex.sendResponseHeaders(code, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }
}
