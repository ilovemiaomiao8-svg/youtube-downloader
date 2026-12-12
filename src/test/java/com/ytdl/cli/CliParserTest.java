package com.ytdl.cli;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CliParserTest {

    @Test
    public void testParseFullDirectCommand() {
        CliOptions opts = CliParser.parse(new String[]{
                "https://youtu.be/aBcDeFgHiJk",
                "-q", "1080p",
                "-o", "D:\\Videos",
                "-t", "6",
                "--proxy=http://127.0.0.1:7897",
                "--overwrite",
                "--verbose"
        });
        assertEquals("https://youtu.be/aBcDeFgHiJk", opts.getUrl());
        assertEquals("1080p", opts.getQuality());
        assertEquals("D:\\Videos", opts.getOutputPath());
        assertEquals(6, opts.getThreads());
        assertEquals("http://127.0.0.1:7897", opts.getProxy());
        assertTrue(opts.isOverwrite());
        assertTrue(opts.isVerbose());
    }

    @Test
    public void testParseFormatAndInteractiveDefaults() {
        CliOptions empty = CliParser.parse(new String[0]);
        assertNull(empty.getUrl());
        assertEquals("best", empty.getQuality());
        assertEquals(4, empty.getThreads());

        CliOptions fmt = CliParser.parse(new String[]{"-F", "-f", "137+140", "aBcDeFgHiJk"});
        assertTrue(fmt.isListFormats());
        assertEquals("137+140", fmt.getFormatSpec());
        assertEquals("aBcDeFgHiJk", fmt.getUrl());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectUnknownOption() {
        CliParser.parse(new String[]{"--unknown-flag"});
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectOutOfRangeThreads() {
        CliParser.parse(new String[]{"-t", "99", "aBcDeFgHiJk"});
    }

    @Test
    public void testParseBtAndSearchFlags() {
        CliOptions search = CliParser.parse(new String[]{"-s", "ubuntu 24.04"});
        assertEquals("ubuntu 24.04", search.getSearchQuery());

        CliOptions bt = CliParser.parse(new String[]{
                "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
                "--files", "0,2-3",
                "--seed",
                "--seed-ratio", "1.5",
                "--bt-max-down", "5M",
                "--bt-max-up", "256K",
                "--bt-proxy", "socks5://127.0.0.1:7897",
                "--bt-port", "51413",
                "--no-dht"
        });
        assertEquals("0,2-3", bt.getBtFiles());
        assertTrue(bt.isBtSeed());
        assertEquals(1.5, bt.getBtSeedRatio(), 0.001);
        assertEquals(5120, bt.getBtMaxDownKBps());
        assertEquals(256, bt.getBtMaxUpKBps());
        assertEquals("socks5://127.0.0.1:7897", bt.getBtProxy());
        assertEquals(51413, bt.getBtPort());
        assertTrue(bt.isBtNoDht());
    }

    @Test
    public void testParseDirectDownloadFlags() {
        String sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        CliOptions direct = CliParser.parse(new String[]{
                "https://example.com/archive.zip",
                "-H", "Authorization: Bearer token123",
                "--header=X-Custom: val1",
                "--referer", "https://example.com/page",
                "--user-agent=MyAgent/2.0",
                "--direct",
                "--no-resume",
                "--limit-rate", "5M",
                "--checksum", "sha256:" + sha,
                "--force",
                "--auto-bt",
                "--block-private-net"
        });
        assertEquals("https://example.com/archive.zip", direct.getUrl());
        assertEquals("Bearer token123", direct.getCustomHeaders().get("Authorization"));
        assertEquals("val1", direct.getCustomHeaders().get("X-Custom"));
        assertEquals("https://example.com/page", direct.getCustomHeaders().get("Referer"));
        assertEquals("MyAgent/2.0", direct.getCustomHeaders().get("User-Agent"));
        assertTrue(direct.isDirect());
        assertFalse(direct.isResume());
        assertEquals(5L * 1024L * 1024L, direct.getLimitRateBytesPerSec());
        assertEquals("sha256:" + sha, direct.getChecksum());
        assertTrue(direct.isOverwrite());
        assertTrue(direct.isAutoBt());
        assertTrue(direct.isBlockPrivateNet());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectInvalidHeaderInjection() {
        CliParser.parse(new String[]{"-H", "X-Test: val\r\nEvil: 1", "https://example.com/a.bin"});
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectInvalidChecksumFormat() {
        CliParser.parse(new String[]{"--checksum", "sha256:nothex", "https://example.com/a.bin"});
    }

    @Test
    public void testParseNasStagingFlag() {
        CliOptions spaceForm = CliParser.parse(new String[]{
                "https://example.com/movie.mkv",
                "--nas-staging", "D:\\FastStaging"
        });
        assertEquals("D:\\FastStaging", spaceForm.getNasStagingDir());

        CliOptions eqForm = CliParser.parse(new String[]{
                "https://example.com/movie.mkv",
                "--nas-staging=E:/nvme_stage"
        });
        assertEquals("E:/nvme_stage", eqForm.getNasStagingDir());
    }

    @Test
    public void testParseFullSynologyNasFlags() {
        CliOptions upload = CliParser.parse(new String[]{
                "https://example.com/video.mp4",
                "--nas-upload=/video/2026",
                "--nas-delete-local",
                "--nas-host", "192.168.1.10:5001",
                "--nas-user", "admin",
                "--nas-protocol=dsm",
                "--nas-otp", "123456",
                "--nas-trust-cert=AA:BB:CC",
                "--nas-password-stdin"
        });
        assertTrue(upload.isNasUpload());
        assertEquals("/video/2026", upload.getNasRemoteDir());
        assertTrue(upload.isNasDeleteLocal());
        assertEquals("192.168.1.10:5001", upload.getNasHost());
        assertEquals("admin", upload.getNasUser());
        assertEquals("DSM_API", upload.getNasProtocol());
        assertEquals("123456", upload.getNasOtp());
        assertEquals("AA:BB:CC", upload.getNasTrustCert());
        assertTrue(upload.isNasPasswordStdin());

        CliOptions listDefault = CliParser.parse(new String[]{"--nas-list", "--nas-protocol", "webdav"});
        assertTrue(listDefault.isNasList());
        assertEquals("/", listDefault.getNasListPath());
        assertEquals("WEBDAV", listDefault.getNasProtocol());
        assertTrue(listDefault.hasStandaloneNasCommand());

        CliOptions listDir = CliParser.parse(new String[]{"--nas-list", "/downloads/movies"});
        assertEquals("/downloads/movies", listDir.getNasListPath());

        CliOptions pull = CliParser.parse(new String[]{"--nas-pull", "/downloads/iso.bin", "-o", "D:\\Out"});
        assertEquals("/downloads/iso.bin", pull.getNasPullPath());
        assertEquals("D:\\Out", pull.getOutputPath());
        assertTrue(pull.hasStandaloneNasCommand());

        CliOptions taskCtrl = CliParser.parse(new String[]{
                "--nas-tasks",
                "--nas-task-pause", "dbid_1",
                "--nas-task-resume=dbid_2",
                "--nas-task-delete", "dbid_3",
                "--nas-test",
                "--nas-http"
        });
        assertTrue(taskCtrl.isNasTasks());
        assertEquals("dbid_1", taskCtrl.getNasTaskPauseId());
        assertEquals("dbid_2", taskCtrl.getNasTaskResumeId());
        assertEquals("dbid_3", taskCtrl.getNasTaskDeleteId());
        assertTrue(taskCtrl.isNasTest());
        assertTrue(taskCtrl.isNasInsecureHttp());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectPlaintextNasPasswordFlag() {
        CliParser.parse(new String[]{"--nas-test", "--nas-password", "secret"});
    }
}
