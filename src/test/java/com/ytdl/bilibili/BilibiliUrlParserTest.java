package com.ytdl.bilibili;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BilibiliUrlParserTest {

    @Test
    public void testStandardBvAndAvUrls() {
        BilibiliUrlParser.ParsedTarget bv = BilibiliUrlParser.parse("https://www.bilibili.com/video/BV1xx411c7mD");
        assertEquals(BilibiliUrlParser.TargetType.BV, bv.getType());
        assertEquals("BV1xx411c7mD", bv.getId());
        assertEquals(1, bv.getPage());

        BilibiliUrlParser.ParsedTarget bvPart = BilibiliUrlParser.parse(
                "https://www.bilibili.com/video/BV1xx411c7mD/?p=3&spm_id_from=333.999");
        assertEquals(BilibiliUrlParser.TargetType.BV, bvPart.getType());
        assertEquals("BV1xx411c7mD", bvPart.getId());
        assertEquals(3, bvPart.getPage());

        BilibiliUrlParser.ParsedTarget mobileBv = BilibiliUrlParser.parse("https://m.bilibili.com/video/BV1xx411c7mD?p=2");
        assertEquals(BilibiliUrlParser.TargetType.BV, mobileBv.getType());
        assertEquals("BV1xx411c7mD", mobileBv.getId());
        assertEquals(2, mobileBv.getPage());

        BilibiliUrlParser.ParsedTarget noScheme = BilibiliUrlParser.parse("bilibili.com/video/BV1xx411c7mD");
        assertEquals(BilibiliUrlParser.TargetType.BV, noScheme.getType());
        assertEquals("BV1xx411c7mD", noScheme.getId());

        BilibiliUrlParser.ParsedTarget av = BilibiliUrlParser.parse("https://www.bilibili.com/video/av170001?p=4");
        assertEquals(BilibiliUrlParser.TargetType.AV, av.getType());
        assertEquals("170001", av.getId());
        assertEquals(4, av.getPage());
        assertEquals("av170001", av.getDisplayId());
    }

    @Test
    public void testBareIdsShortLinksAndBangumi() {
        BilibiliUrlParser.ParsedTarget bareBv = BilibiliUrlParser.parse("BV1xx411c7mD");
        assertEquals(BilibiliUrlParser.TargetType.BV, bareBv.getType());
        assertEquals("BV1xx411c7mD", bareBv.getId());

        BilibiliUrlParser.ParsedTarget bareAv = BilibiliUrlParser.parse("AV170001");
        assertEquals(BilibiliUrlParser.TargetType.AV, bareAv.getType());
        assertEquals("170001", bareAv.getId());

        BilibiliUrlParser.ParsedTarget b23Direct = BilibiliUrlParser.parse("https://b23.tv/BV1xx411c7mD");
        assertEquals(BilibiliUrlParser.TargetType.BV, b23Direct.getType());
        assertEquals("BV1xx411c7mD", b23Direct.getId());

        BilibiliUrlParser.ParsedTarget b23Short = BilibiliUrlParser.parse("https://b23.tv/AbCdEf1");
        assertEquals(BilibiliUrlParser.TargetType.SHORT_URL, b23Short.getType());
        assertEquals("https://b23.tv/AbCdEf1", b23Short.getSourceUrl());

        BilibiliUrlParser.ParsedTarget ep = BilibiliUrlParser.parse("https://www.bilibili.com/bangumi/play/ep123456");
        assertEquals(BilibiliUrlParser.TargetType.EP, ep.getType());
        assertEquals("123456", ep.getId());

        BilibiliUrlParser.ParsedTarget ss = BilibiliUrlParser.parse("https://www.bilibili.com/bangumi/play/ss98765");
        assertEquals(BilibiliUrlParser.TargetType.SS, ss.getType());
        assertEquals("98765", ss.getId());

        BilibiliUrlParser.ParsedTarget queryBvid = BilibiliUrlParser.parse(
                "https://www.bilibili.com/list/watchlater?bvid=BV1xx411c7mD&p=2");
        assertEquals(BilibiliUrlParser.TargetType.BV, queryBvid.getType());
        assertEquals("BV1xx411c7mD", queryBvid.getId());
        assertEquals(2, queryBvid.getPage());

        BilibiliUrlParser.ParsedTarget quoted = BilibiliUrlParser.parse("\uFEFF\"https://www.bilibili.com/video/BV1xx411c7mD\"\u200B");
        assertEquals("BV1xx411c7mD", quoted.getId());
    }

    @Test
    public void testPlatformDetectionDoesNotCollideWithYouTube() {
        assertTrue(BilibiliUrlParser.isBilibiliInput("https://www.bilibili.com/video/BV1xx411c7mD"));
        assertTrue(BilibiliUrlParser.isBilibiliInput("https://b23.tv/abc123"));
        assertTrue(BilibiliUrlParser.isBilibiliInput("BV1xx411c7mD"));
        assertTrue(BilibiliUrlParser.isBilibiliInput("av170001"));

        assertFalse(BilibiliUrlParser.isBilibiliInput("https://www.youtube.com/watch?v=aBcDeFgHiJk"));
        assertFalse(BilibiliUrlParser.isBilibiliInput("https://youtu.be/aBcDeFgHiJk"));
        assertFalse(BilibiliUrlParser.isBilibiliInput("aBcDeFgHiJk"));
        assertFalse(BilibiliUrlParser.isBilibiliInput("testVideo01"));
        assertFalse(BilibiliUrlParser.isBilibiliInput("   "));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectNonBilibiliDomain() {
        BilibiliUrlParser.parse("https://www.youtube.com/watch?v=aBcDeFgHiJk");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectBilibiliNonVideoPage() {
        BilibiliUrlParser.parse("https://www.bilibili.com/v/popular/all");
    }
}
