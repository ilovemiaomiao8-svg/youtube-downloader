package com.ytdl.net;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CookieLoaderTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testGenericRfc6265Matching() throws IOException {
        long future = (System.currentTimeMillis() / 1000L) + 3600L;
        long past = (System.currentTimeMillis() / 1000L) - 3600L;

        String content = String.join("\n",
                "# Netscape HTTP Cookie File",
                ".example.com\tTRUE\t/\tFALSE\t" + future + "\tsite_id\trootVal",
                "#HttpOnly_files.example.com\tFALSE\t/dl\tTRUE\t" + future + "\ttoken\tsecretHttps",
                "files.example.com\tFALSE\t/dl/v2\tFALSE\t" + future + "\tsite_id\tmoreSpecificVal",
                "files.example.com\tFALSE\t/dl\tFALSE\t" + past + "\texpired\toldVal",
                "other.org\tFALSE\t/\tFALSE\t" + future + "\tforeign\tnoLeak",
                "127.0.0.1\tTRUE\t/\tFALSE\t0\tlocal_sess\tsess123"
        );
        File file = tempFolder.newFile("cookies.txt");
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));

        // HTTPS request to /dl/v2/app.zip: gets more specific site_id, HttpOnly Secure token, excludes expired & foreign
        String httpsHeader = CookieLoader.loadCookieHeader(file.toPath(), URI.create("https://files.example.com/dl/v2/app.zip"));
        assertEquals("site_id=moreSpecificVal; token=secretHttps", httpsHeader);

        // HTTP request to /dl/v2/app.zip: Secure cookie "token" must be excluded
        String httpHeader = CookieLoader.loadCookieHeader(file.toPath(), URI.create("http://files.example.com/dl/v2/app.zip"));
        assertEquals("site_id=moreSpecificVal", httpHeader);

        // Path boundary check: /dl2 must NOT match cookie path /dl
        String otherPath = CookieLoader.loadCookieHeader(file.toPath(), URI.create("https://files.example.com/dl2/app.zip"));
        assertEquals("site_id=rootVal", otherPath);

        // Subdomain match on another host under .example.com
        String subHost = CookieLoader.loadCookieHeader(file.toPath(), URI.create("https://cdn.example.com/file.bin"));
        assertEquals("site_id=rootVal", subHost);

        // Exact IP match works, foreign host does not
        String ipCookie = CookieLoader.loadCookieHeader(file.toPath(), URI.create("http://127.0.0.1:8080/test"));
        assertEquals("local_sess=sess123", ipCookie);
        assertNull(CookieLoader.loadCookieHeader(file.toPath(), URI.create("https://unmatched.net/")));
    }

    @Test
    public void testLegacyYouTubeAndBilibiliLoadersStillWork() throws IOException {
        long future = (System.currentTimeMillis() / 1000L) + 3600L;
        String content = String.join("\n",
                ".youtube.com\tTRUE\t/\tTRUE\t" + future + "\tSID\tyt123",
                ".bilibili.com\tTRUE\t/\tFALSE\t" + future + "\tSESSDATA\tbili456"
        );
        File file = tempFolder.newFile("legacy_cookies.txt");
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));

        assertEquals("SID=yt123", CookieLoader.loadYouTubeCookieHeader(file));
        assertEquals("SESSDATA=bili456", CookieLoader.loadBilibiliCookieHeader(file));
        assertTrue(CookieLoader.pathMatches("/dl/a", "/dl"));
    }
}
