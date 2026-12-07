package com.ytdl.bilibili;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.youtube.FormatSelector;
import com.ytdl.youtube.StreamFormat;
import com.ytdl.youtube.VideoInfo;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class BilibiliClientTest {

    @Test
    public void testParseDashFormatsAndSelection() {
        String sampleJson = "{"
                + "\"dash\": {"
                + "  \"video\": ["
                + "    {"
                + "      \"id\": 120, \"codecid\": 12, \"codecs\": \"hev1.1.6.L150.90\","
                + "      \"mimeType\": \"video/mp4\", \"width\": 3840, \"height\": 2160,"
                + "      \"frameRate\": \"30.000\", \"bandwidth\": 12000000,"
                + "      \"baseUrl\": \"https://upos-sz-mirrorcos.bilivideo.com/4k_hevc.m4s\","
                + "      \"backupUrl\": [\"https://upos-sz-mirrorali.bilivideo.com/4k_hevc.m4s\"]"
                + "    },"
                + "    {"
                + "      \"id\": 80, \"codecid\": 7, \"codecs\": \"avc1.640032\","
                + "      \"mimeType\": \"video/mp4\", \"width\": 1920, \"height\": 1080,"
                + "      \"frameRate\": \"30000/1001\", \"bandwidth\": 3500000,"
                + "      \"baseUrl\": \"https://xy111x222.mcdn.bilivideo.cn/1080p_avc.m4s\","
                + "      \"backupUrl\": [\"https://upos-sz-mirrorhw.bilivideo.com/1080p_avc.m4s\"]"
                + "    },"
                + "    {"
                + "      \"id\": 80, \"codecid\": 13, \"codecs\": \"av01.0.08M.08\","
                + "      \"mimeType\": \"video/mp4\", \"width\": 1920, \"height\": 1080,"
                + "      \"frameRate\": \"60\", \"bandwidth\": 2400000,"
                + "      \"baseUrl\": \"https://upos-sz-mirrorhw.bilivideo.com/1080p_av1.m4s\""
                + "    }"
                + "  ],"
                + "  \"audio\": ["
                + "    {"
                + "      \"id\": 30280, \"codecs\": \"mp4a.40.2\", \"mimeType\": \"audio/mp4\","
                + "      \"bandwidth\": 192000,"
                + "      \"baseUrl\": \"https://upos-sz-mirrorhw.bilivideo.com/audio_192.m4s\""
                + "    },"
                + "    {"
                + "      \"id\": 30216, \"codecs\": \"mp4a.40.2\", \"mimeType\": \"audio/mp4\","
                + "      \"bandwidth\": 64000,"
                + "      \"baseUrl\": \"https://upos-sz-mirrorhw.bilivideo.com/audio_64.m4s\""
                + "    }"
                + "  ]"
                + "}"
                + "}";

        JsonObject playData = JsonParser.parseString(sampleJson).getAsJsonObject();
        String referer = "https://www.bilibili.com/video/BV1xx411c7mD/";
        List<StreamFormat> formats = BilibiliClient.parsePlayDataFormats(playData, referer, 120);
        assertEquals(5, formats.size());

        VideoInfo info = new VideoInfo("BV1xx411c7mD", "Test Bilibili Video", "UP", "1001", 120, 50000,
                false, "BILIBILI_WEB", formats);

        // Verify unique itags per codec
        StreamFormat avc1080 = info.findByItag(80);
        StreamFormat hevc4k = info.findByItag(1120);
        StreamFormat av11080 = info.findByItag(2080);
        StreamFormat aac192 = info.findByItag(30280);

        assertNotNull(avc1080);
        assertNotNull(hevc4k);
        assertNotNull(av11080);
        assertNotNull(aac192);

        // Verify official UPOS CDN was prioritized ahead of mcdn PCDN
        assertEquals("https://upos-sz-mirrorhw.bilivideo.com/1080p_avc.m4s", avc1080.getUrl());
        assertEquals(1, avc1080.getBackupUrls().size());
        assertEquals("https://xy111x222.mcdn.bilivideo.cn/1080p_avc.m4s", avc1080.getBackupUrls().get(0));

        // Verify Referer/Origin headers attached for Bilibili CDN anti-hotlink check
        assertEquals(referer, avc1080.getRequestHeaders().get("Referer"));
        assertEquals("https://www.bilibili.com", avc1080.getRequestHeaders().get("Origin"));
        assertEquals(30, avc1080.getFps());
        assertEquals("HEVC", hevc4k.getShortCodecLabel());
        assertEquals("AV1", av11080.getShortCodecLabel());
        assertEquals("H.264", avc1080.getShortCodecLabel());

        // Without ffmpeg: selects 1080p H.264 + 192k AAC pure-Java mux
        FormatSelector.DownloadPlan pureJavaPlan = FormatSelector.select(info, null, "best", false);
        assertTrue(pureJavaPlan.isMuxed());
        assertFalse(pureJavaPlan.isRequiresFfmpeg());
        assertEquals(80, pureJavaPlan.getVideoStream().getItag());
        assertEquals(30280, pureJavaPlan.getAudioStream().getItag());
        assertEquals("mp4", pureJavaPlan.getOutputExtension());

        // With ffmpeg: selects 4K HEVC + 192k AAC
        FormatSelector.DownloadPlan ffmpegPlan = FormatSelector.select(info, null, "best", true);
        assertTrue(ffmpegPlan.isMuxed());
        assertTrue(ffmpegPlan.isRequiresFfmpeg());
        assertEquals(1120, ffmpegPlan.getVideoStream().getItag());
        assertEquals("mp4", ffmpegPlan.getOutputExtension());

        // Audio-only preset selects highest bitrate AAC (30280)
        FormatSelector.DownloadPlan audioPlan = FormatSelector.select(info, null, "audio", false);
        assertFalse(audioPlan.isMuxed());
        assertEquals(30280, audioPlan.getPrimaryStream().getItag());
        assertEquals("m4a", audioPlan.getOutputExtension());
    }

    @Test
    public void testParseFrameRateHelper() {
        assertEquals(30, BilibiliClient.parseFrameRate("30.000"));
        assertEquals(30, BilibiliClient.parseFrameRate("30000/1001"));
        assertEquals(60, BilibiliClient.parseFrameRate("60000/1001"));
        assertEquals(24, BilibiliClient.parseFrameRate("16000/672"));
        assertEquals(0, BilibiliClient.parseFrameRate(""));
    }

    @Test
    public void testAssessQualityLimitsForGuestExpiredAndNonVip() {
        String playJson = "{"
                + "\"accept_quality\": [120, 116, 112, 80, 64, 32, 16],"
                + "\"dash\": {"
                + "  \"video\": [{"
                + "    \"id\": 64, \"codecid\": 7, \"codecs\": \"avc1.640028\","
                + "    \"mimeType\": \"video/mp4\", \"width\": 1280, \"height\": 720,"
                + "    \"bandwidth\": 1500000,"
                + "    \"baseUrl\": \"https://upos-sz-mirrorhw.bilivideo.com/720p.m4s\""
                + "  }]"
                + "}"
                + "}";
        JsonObject playData = JsonParser.parseString(playJson).getAsJsonObject();
        List<StreamFormat> formats = BilibiliClient.parsePlayDataFormats(playData, "https://www.bilibili.com/", 60);

        // 1. Not logged in: recommends QR login
        BilibiliClient.QualityAssessment guest = BilibiliClient.assessQualityLimits(
                playData, formats, false, false, false, null);
        assertTrue(guest.loginRecommended);
        assertNotNull(guest.notice);
        assertTrue(guest.notice.contains("720P"));
        assertTrue(guest.notice.contains("4K"));

        // 2. Expired saved session: recommends re-login with expired notice
        BilibiliClient.QualityAssessment expired = BilibiliClient.assessQualityLimits(
                playData, formats, false, false, true, null);
        assertTrue(expired.loginRecommended);
        assertNotNull(expired.notice);
        assertTrue(expired.notice.contains("expired"));

        // 3. Logged in (non-VIP): informs about VIP requirement without prompting QR login again
        BilibiliClient.QualityAssessment nonVip = BilibiliClient.assessQualityLimits(
                playData, formats, true, false, false, "alice");
        assertFalse(nonVip.loginRecommended);
        assertNotNull(nonVip.notice);
        assertTrue(nonVip.notice.contains("alice"));
        assertTrue(nonVip.notice.contains("VIP"));

        // 4. Already obtained max quality (4K = qn 120): no notice
        String fullJson = "{"
                + "\"accept_quality\": [120, 80, 64],"
                + "\"dash\": {"
                + "  \"video\": [{"
                + "    \"id\": 120, \"codecid\": 12, \"codecs\": \"hev1.1.6.L150.90\","
                + "    \"mimeType\": \"video/mp4\", \"width\": 3840, \"height\": 2160,"
                + "    \"bandwidth\": 12000000,"
                + "    \"baseUrl\": \"https://upos-sz-mirrorhw.bilivideo.com/4k.m4s\""
                + "  }]"
                + "}"
                + "}";
        JsonObject fullData = JsonParser.parseString(fullJson).getAsJsonObject();
        List<StreamFormat> fullFormats = BilibiliClient.parsePlayDataFormats(fullData, "https://www.bilibili.com/", 60);
        BilibiliClient.QualityAssessment full = BilibiliClient.assessQualityLimits(
                fullData, fullFormats, true, true, false, "vipuser");
        assertFalse(full.loginRecommended);
        assertEquals(null, full.notice);
    }

    @Test
    public void testParseDurlProgressiveFallback() {
        String durlJson = "{"
                + "\"quality\": 64,"
                + "\"format\": \"mp4720\","
                + "\"durl\": [{"
                + "  \"size\": 10485760,"
                + "  \"length\": 60000,"
                + "  \"url\": \"https://upos-sz-mirrorcos.bilivideo.com/prog720.mp4\""
                + "}]"
                + "}";
        JsonObject playData = JsonParser.parseString(durlJson).getAsJsonObject();
        List<StreamFormat> formats = BilibiliClient.parsePlayDataFormats(playData, "https://www.bilibili.com/", 60);
        assertEquals(1, formats.size());
        StreamFormat prog = formats.get(0);
        assertTrue(prog.isProgressive());
        assertEquals(564, prog.getItag());
        assertEquals(720, prog.getHeight());
        assertEquals(10485760L, prog.getContentLength());
    }
}
