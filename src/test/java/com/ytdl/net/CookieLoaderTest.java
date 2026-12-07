package com.ytdl.net;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class CookieLoaderTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testLoadsYouTubeAndBilibiliCookiesSeparately() throws IOException {
        File cookieFile = tempFolder.newFile("cookies.txt");
        String content = ""
                + "# Netscape HTTP Cookie File\n"
                + ".youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\tyt_secret\n"
                + "#HttpOnly_.bilibili.com\tTRUE\t/\tTRUE\t0\tSESSDATA\tbili_session_123\n"
                + ".bilibili.com\tTRUE\t/\tFALSE\t0\tbuvid3\tABC-123\n"
                + ".example.com\tTRUE\t/\tFALSE\t0\tOTHER\tignored\n";
        Files.write(cookieFile.toPath(), content.getBytes(StandardCharsets.UTF_8));

        String yt = CookieLoader.loadYouTubeCookieHeader(cookieFile);
        assertEquals("SAPISID=yt_secret", yt);

        String bili = CookieLoader.loadBilibiliCookieHeader(cookieFile);
        assertNotNull(bili);
        assertTrue(bili.contains("SESSDATA=bili_session_123"));
        assertTrue(bili.contains("buvid3=ABC-123"));
    }
}
