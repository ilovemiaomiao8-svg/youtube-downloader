package com.ytdl.bilibili;

import com.google.zxing.common.BitMatrix;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class BilibiliAuthTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testSessionStoreSaveLoadAndClear() throws IOException {
        File file = new File(tempFolder.getRoot(), "bilibili_cookies.txt");
        Map<String, String> cookies = new LinkedHashMap<String, String>();
        cookies.put("SESSDATA", "test_sess_abc%2C123");
        cookies.put("bili_jct", "csrf_token_xyz");
        cookies.put("DedeUserID", "12345678");

        long futureExpiry = System.currentTimeMillis() / 1000L + 86400L;
        BilibiliSessionStore.saveCookies(file, cookies, futureExpiry);
        assertTrue(file.isFile());

        String loaded = BilibiliSessionStore.loadSavedCookieHeader(file);
        assertNotNull(loaded);
        assertTrue(BilibiliSessionStore.hasSessData(loaded));
        assertTrue(loaded.contains("SESSDATA=test_sess_abc%2C123"));
        assertTrue(loaded.contains("bili_jct=csrf_token_xyz"));
        assertTrue(loaded.contains("DedeUserID=12345678"));

        BilibiliSessionStore.clearSavedCookies(file);
        assertFalse(file.exists());
        assertNull(BilibiliSessionStore.loadSavedCookieHeader(file));
    }

    @Test
    public void testQrExtractCookiesFromSetCookieAndCallbackUrl() {
        BilibiliQrLogin.LoginCookies fromHeaders = BilibiliQrLogin.extractCookies(
                Arrays.asList(
                        "SESSDATA=hdr_sess_999; Domain=.bilibili.com; Path=/; Max-Age=15552000; HttpOnly",
                        "bili_jct=hdr_jct_888; Domain=.bilibili.com; Path=/"
                ),
                "https://passport.biligame.com/x/passport-login/web/crossDomain?DedeUserID=42&SESSDATA=url_sess&Expires=1999999999"
        );
        // Header values take precedence, callback URL supplements missing keys
        assertEquals("hdr_sess_999", fromHeaders.cookies.get("SESSDATA"));
        assertEquals("hdr_jct_888", fromHeaders.cookies.get("bili_jct"));
        assertEquals("42", fromHeaders.cookies.get("DedeUserID"));
        assertTrue(fromHeaders.expiryEpochSeconds > System.currentTimeMillis() / 1000L);

        // Fallback when Set-Cookie is empty
        BilibiliQrLogin.LoginCookies fromUrlOnly = BilibiliQrLogin.extractCookies(
                Collections.<String>emptyList(),
                "https://passport.biligame.com/x/passport-login/web/crossDomain?DedeUserID=77&SESSDATA=url%2Csess&bili_jct=urljct&Expires=1999999999"
        );
        assertEquals("url,sess", fromUrlOnly.cookies.get("SESSDATA"));
        assertEquals("urljct", fromUrlOnly.cookies.get("bili_jct"));
        assertEquals("77", fromUrlOnly.cookies.get("DedeUserID"));
        assertEquals(1999999999L, fromUrlOnly.expiryEpochSeconds);
    }

    @Test
    public void testQrCodeMatrixAndRenderers() throws IOException {
        BitMatrix matrix = BilibiliQrLogin.encodeQrMatrix(
                "https://passport.bilibili.com/h5-app/passport/login/scan?navhide=1&qrcode_key=testkey123");
        assertTrue(matrix.getWidth() >= 21);
        assertEquals(matrix.getWidth(), matrix.getHeight());

        String utf8 = BilibiliQrLogin.renderUtf8HalfBlockQr(matrix);
        assertTrue(utf8.contains("\u2588"));
        assertTrue(utf8.contains("\u2580") || utf8.contains("\u2584"));

        String ascii = BilibiliQrLogin.renderAsciiQr(matrix);
        assertTrue(ascii.contains("##"));
        assertTrue(ascii.contains("  "));
    }
}
