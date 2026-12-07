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
}
