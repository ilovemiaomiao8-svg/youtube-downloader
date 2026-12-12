package com.ytdl.bt;

import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class BtInputParserTest {

    private static final String SAMPLE_HEX = "0123456789abcdef0123456789abcdef01234567";
    private static final String SAMPLE_BASE32 = "AERUKZ4JVH6X4AJERUKZ4JVH6X4AJERK";

    @Test
    public void recognizesMagnetUriWithDisplayName() {
        String magnet = "magnet:?xt=urn:btih:" + SAMPLE_HEX + "&dn=Ubuntu+24.04+LTS";
        assertTrue(BtInputParser.isBtInput(magnet));
        BtInputParser.ParsedBtInput parsed = BtInputParser.parse(magnet);
        assertEquals(BtInputParser.InputType.MAGNET, parsed.getType());
        assertEquals(SAMPLE_HEX, parsed.getInfoHash());
        assertEquals("Ubuntu 24.04 LTS", parsed.getDisplayName());
    }

    @Test
    public void recognizesBareHexAndBase32InfoHash() {
        BtInputParser.ParsedBtInput hexParsed = BtInputParser.parse(SAMPLE_HEX.toUpperCase());
        assertEquals(BtInputParser.InputType.INFO_HASH, hexParsed.getType());
        assertEquals(SAMPLE_HEX, hexParsed.getInfoHash());
        assertEquals("magnet:?xt=urn:btih:" + SAMPLE_HEX, hexParsed.getNormalizedInput());

        BtInputParser.ParsedBtInput b32Parsed = BtInputParser.parse(SAMPLE_BASE32);
        assertEquals(BtInputParser.InputType.INFO_HASH, b32Parsed.getType());
        assertNotNull(b32Parsed.getInfoHash());
        assertEquals(40, b32Parsed.getInfoHash().length());
        assertTrue(b32Parsed.getNormalizedInput().startsWith("magnet:?xt=urn:btih:"));
    }

    @Test
    public void recognizesLocalAndRemoteTorrents() {
        BtInputParser.ParsedBtInput local = BtInputParser.parse("\"C:\\Downloads\\ubuntu-24.04.torrent\"");
        assertEquals(BtInputParser.InputType.LOCAL_TORRENT, local.getType());
        assertEquals("ubuntu-24.04", local.getDisplayName());

        BtInputParser.ParsedBtInput remote = BtInputParser.parse("https://releases.ubuntu.com/24.04/ubuntu.iso.torrent");
        assertEquals(BtInputParser.InputType.REMOTE_TORRENT, remote.getType());
        assertEquals("ubuntu.iso", remote.getDisplayName());
    }

    @Test
    public void rejectsNonBtVideoUrls() {
        assertFalse(BtInputParser.isBtInput("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
        assertFalse(BtInputParser.isBtInput("https://www.bilibili.com/video/BV1xx411c7mD"));
        assertFalse(BtInputParser.isBtInput("BV1xx411c7mD"));
        assertFalse(BtInputParser.isBtInput("dQw4w9WgXcQ"));
        assertFalse(BtInputParser.isBtInput("https://example.com/download?ref=ubuntu.torrent"));
    }

    @Test
    public void parsesFileSelectionSpecs() {
        Set<Integer> sel = BtInputParser.parseFileSelectionSpec("0, 2-4, 7", 10);
        assertEquals(new LinkedHashSet<Integer>(Arrays.asList(0, 2, 3, 4, 7)), sel);
        assertEquals("0,2,3,4,7", BtInputParser.formatFileSelectionSpec(sel));
        assertTrue(BtInputParser.parseFileSelectionSpec("all", 10).isEmpty());
        assertTrue(BtInputParser.parseFileSelectionSpec("", 10).isEmpty());
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsOutOfBoundsFileIndex() {
        BtInputParser.parseFileSelectionSpec("0,12", 5);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsReversedRange() {
        BtInputParser.parseFileSelectionSpec("4-2", 10);
    }
}
