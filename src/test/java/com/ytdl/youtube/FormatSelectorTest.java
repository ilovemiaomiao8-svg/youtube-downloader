package com.ytdl.youtube;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FormatSelectorTest {

    private VideoInfo buildSampleVideo(boolean includeProgressive) {
        StreamFormat prog360 = StreamFormat.builder()
                .itag(18).url("https://example.com/18").mimeType("video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"")
                .width(640).height(360).fps(30).qualityLabel("360p").bitrate(500000).progressive(true).build();
        StreamFormat avc720 = StreamFormat.builder()
                .itag(136).url("https://example.com/136").mimeType("video/mp4; codecs=\"avc1.4D401F\"")
                .width(1280).height(720).fps(30).qualityLabel("720p").bitrate(1500000).progressive(false).build();
        StreamFormat avc1080 = StreamFormat.builder()
                .itag(137).url("https://example.com/137").mimeType("video/mp4; codecs=\"avc1.640028\"")
                .width(1920).height(1080).fps(30).qualityLabel("1080p").bitrate(3500000).progressive(false).build();
        StreamFormat vp92160 = StreamFormat.builder()
                .itag(313).url("https://example.com/313").mimeType("video/webm; codecs=\"vp9\"")
                .width(3840).height(2160).fps(30).qualityLabel("2160p").bitrate(14000000).progressive(false).build();
        StreamFormat aac140 = StreamFormat.builder()
                .itag(140).url("https://example.com/140").mimeType("audio/mp4; codecs=\"mp4a.40.2\"")
                .bitrate(130000).audioChannels(2).progressive(false).build();
        StreamFormat opus251 = StreamFormat.builder()
                .itag(251).url("https://example.com/251").mimeType("audio/webm; codecs=\"opus\"")
                .bitrate(160000).audioChannels(2).progressive(false).build();

        if (includeProgressive) {
            return new VideoInfo("aBcDeFgHiJk", "Test", "Author", "ch", 200, 1000, false, "ANDROID",
                    Arrays.asList(prog360, vp92160, avc1080, avc720, opus251, aac140));
        }
        return new VideoInfo("demo_Id-123", "NoProg", "Author", "ch", 200, 1000, false, "ANDROID",
                Arrays.asList(avc720, aac140));
    }

    @Test
    public void testBestWithoutFfmpegSelectsPureJava1080p() {
        FormatSelector.DownloadPlan plan = FormatSelector.select(buildSampleVideo(true), null, "best", false);
        assertTrue(plan.isMuxed());
        assertFalse(plan.isRequiresFfmpeg());
        assertEquals(137, plan.getVideoStream().getItag());
        assertEquals(140, plan.getAudioStream().getItag());
        assertEquals("mp4", plan.getOutputExtension());
    }

    @Test
    public void testBestWithFfmpegSelects4kVp9() {
        FormatSelector.DownloadPlan plan = FormatSelector.select(buildSampleVideo(true), null, "best", true);
        assertTrue(plan.isMuxed());
        assertTrue(plan.isRequiresFfmpeg());
        assertEquals(313, plan.getVideoStream().getItag());
        assertEquals("mkv", plan.getOutputExtension());
    }

    @Test
    public void testAudioAndProgressivePresets() {
        FormatSelector.DownloadPlan audio = FormatSelector.select(buildSampleVideo(true), null, "audio", false);
        assertFalse(audio.isMuxed());
        assertEquals(140, audio.getPrimaryStream().getItag());
        assertEquals("m4a", audio.getOutputExtension());

        FormatSelector.DownloadPlan prog = FormatSelector.select(buildSampleVideo(true), null, "progressive", false);
        assertFalse(prog.isMuxed());
        assertEquals(18, prog.getPrimaryStream().getItag());

        // When no progressive stream exists, falls back cleanly to muxed
        FormatSelector.DownloadPlan fallback = FormatSelector.select(buildSampleVideo(false), null, "progressive", false);
        assertTrue(fallback.isMuxed());
        assertEquals(136, fallback.getVideoStream().getItag());
    }

    @Test
    public void testExplicitFormatSpec() {
        FormatSelector.DownloadPlan plan = FormatSelector.select(buildSampleVideo(true), "136+140", "best", false);
        assertTrue(plan.isMuxed());
        assertFalse(plan.isRequiresFfmpeg());
        assertEquals(136, plan.getVideoStream().getItag());
        assertEquals(140, plan.getAudioStream().getItag());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testExplicitVp9CombinationRejectedWithoutFfmpeg() {
        FormatSelector.select(buildSampleVideo(true), "313+251", "best", false);
    }
}
