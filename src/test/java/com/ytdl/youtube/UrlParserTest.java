package com.ytdl.youtube;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class UrlParserTest {

    @Test
    public void testStandardWatchUrls() {
        assertEquals("aBcDeFgHiJk", UrlParser.extractVideoId("https://www.youtube.com/watch?v=aBcDeFgHiJk"));
        assertEquals("12345678901", UrlParser.extractVideoId("https://www.youtube.com/watch?v=12345678901&t=42s&list=PL123"));
        assertEquals("12345678901", UrlParser.extractVideoId("https://m.youtube.com/watch?feature=share&v=12345678901"));
        assertEquals("12345678901", UrlParser.extractVideoId("https://music.youtube.com/watch?v=12345678901"));
        assertEquals("aBcDeFgHiJk", UrlParser.extractVideoId("youtube.com/watch?v=aBcDeFgHiJk"));
    }

    @Test
    public void testShortEmbedShortsLiveUrls() {
        assertEquals("aBcDeFgHiJk", UrlParser.extractVideoId("https://youtu.be/aBcDeFgHiJk?si=abc123"));
        assertEquals("aBcDeFgHiJk", UrlParser.extractVideoId("youtu.be/aBcDeFgHiJk"));
        assertEquals("12345678901", UrlParser.extractVideoId("https://www.youtube.com/shorts/12345678901"));
        assertEquals("demo_Id-123", UrlParser.extractVideoId("https://www.youtube.com/embed/demo_Id-123?autoplay=1"));
        assertEquals("demo_Id-123", UrlParser.extractVideoId("https://www.youtube-nocookie.com/embed/demo_Id-123"));
        assertEquals("testVideo01", UrlParser.extractVideoId("https://www.youtube.com/live/testVideo01?feature=share"));
        assertEquals("aBcDeFgHiJk", UrlParser.extractVideoId("\"https://www.youtube.com/watch?v=aBcDeFgHiJk\""));
        assertEquals("aBcDeFgHiJk", UrlParser.extractVideoId("\uFEFFhttps://www.youtube.com/watch?v=aBcDeFgHiJk\u200B"));
    }

    @Test
    public void testBareVideoIdAndAttributionLink() {
        assertEquals("testVideo01", UrlParser.extractVideoId("testVideo01"));
        assertEquals("aBcDeFgHiJk", UrlParser.extractVideoId(
                "https://www.youtube.com/attribution_link?a=abc&u=%2Fwatch%3Fv%3DaBcDeFgHiJk%26feature%3Dshare"));
        assertTrue(UrlParser.isValidVideoId("testVideo01"));
        assertFalse(UrlParser.isValidVideoId("short"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectNonYouTubeDomain() {
        UrlParser.extractVideoId("https://www.example.com/video/12345");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectMissingVideoId() {
        UrlParser.extractVideoId("https://www.youtube.com/results?search_query=java");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectBlankInput() {
        UrlParser.extractVideoId("   ");
    }
}
