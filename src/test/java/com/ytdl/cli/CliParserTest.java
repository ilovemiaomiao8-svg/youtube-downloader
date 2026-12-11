package com.ytdl.cli;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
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
}
