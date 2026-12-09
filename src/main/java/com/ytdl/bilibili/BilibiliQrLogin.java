package com.ytdl.bilibili;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.ytdl.net.HttpHelper;

import javax.imageio.ImageIO;
import java.awt.Desktop;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Implements Bilibili's official Web Passport QR code login flow
 * (/x/passport-login/web/qrcode/generate + /qrcode/poll).
 * Renders the QR code both in the terminal and as a crisp temporary PNG image
 * (auto-opened on desktop OSes for effortless scanning), then persists the resulting
 * session cookies to ~/.ytdl/bilibili_cookies.txt.
 */
public final class BilibiliQrLogin {

    private static final String GENERATE_ENDPOINT =
            "https://passport.bilibili.com/x/passport-login/web/qrcode/generate";
    private static final String POLL_ENDPOINT =
            "https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=";

    private static final int POLL_INTERVAL_MS = 2000;
    private static final int MAX_WAIT_SECONDS = 180;
    private static final int PNG_MODULE_SIZE = 8;
    private static final int PNG_QUIET_ZONE = 4;

    private final HttpHelper http;
    private final PrintStream out;

    public BilibiliQrLogin(HttpHelper http, PrintStream out) {
        this.http = http;
        this.out = out != null ? out : System.out;
    }

    /**
     * Callback interface for GUI-driven Bilibili QR code login.
     */
    public interface GuiQrCallback {
        void onQrReady(BufferedImage qrImage, String loginUrl);

        void onStatusChange(String statusMessage);

        boolean isCancelled();
    }

    /**
     * Runs the QR code login flow for GUI callers: renders an in-memory BufferedImage,
     * notifies status updates, and saves cookies on confirmation.
     */
    public String loginForGui(GuiQrCallback callback) throws IOException {
        QrSession qr = generateQrCode();
        BitMatrix matrix = encodeQrMatrix(qr.url);
        BufferedImage image = renderQrImage(matrix);
        if (callback != null) {
            callback.onQrReady(image, qr.url);
            callback.onStatusChange("请使用哔哩哔哩 App 扫描上方二维码");
        }
        LoginCookies result = pollUntilCompleteForGui(qr.qrcodeKey, callback);
        BilibiliSessionStore.saveCookies(result.cookies, result.expiryEpochSeconds);
        if (callback != null) {
            callback.onStatusChange("登录成功！Cookie 已自动保存");
        }
        return BilibiliSessionStore.toCookieHeader(result.cookies);
    }

    private LoginCookies pollUntilCompleteForGui(String qrcodeKey, GuiQrCallback callback) throws IOException {
        long deadlineMs = System.currentTimeMillis() + (MAX_WAIT_SECONDS * 1000L);
        boolean scannedNotified = false;

        while (System.currentTimeMillis() < deadlineMs) {
            if (callback != null && callback.isCancelled()) {
                throw new IOException("QR login cancelled");
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("QR login cancelled", e);
            }
            if (callback != null && callback.isCancelled()) {
                throw new IOException("QR login cancelled");
            }

            HttpHelper.HttpResponse resp = http.get(POLL_ENDPOINT + qrcodeKey, buildHeaders());
            if (resp.getStatusCode() != 200) {
                continue;
            }
            JsonObject root = parseJsonObject(resp.getBody());
            JsonObject data = getObject(root, "data");
            if (data == null) {
                continue;
            }

            int pollCode = getInt(data, "code", -1);
            if (pollCode == 86101) {
                continue;
            }
            if (pollCode == 86090) {
                if (!scannedNotified) {
                    if (callback != null) {
                        callback.onStatusChange("已扫码！请在哔哩哔哩 App 上点击「确认登录」");
                    }
                    scannedNotified = true;
                }
                continue;
            }
            if (pollCode == 86038) {
                throw new IOException("二维码已过期，请点击刷新重试");
            }
            if (pollCode == 0) {
                String callbackUrl = getString(data, "url");
                LoginCookies cookies = extractCookies(resp.getSetCookies(), callbackUrl);
                if (!cookies.cookies.containsKey("SESSDATA")) {
                    throw new IOException("登录已确认，但未获取到 SESSDATA Cookie");
                }
                return cookies;
            }

            String msg = getString(data, "message");
            throw new IOException("扫码登录失败 (code=" + pollCode + "): "
                    + (msg != null ? msg : "未知错误"));
        }

        throw new IOException("扫码超时（" + MAX_WAIT_SECONDS + " 秒），请重试");
    }

    public static BufferedImage renderQrImage(BitMatrix matrix) {
        int w = matrix.getWidth();
        int h = matrix.getHeight();
        int imgW = (w + PNG_QUIET_ZONE * 2) * PNG_MODULE_SIZE;
        int imgH = (h + PNG_QUIET_ZONE * 2) * PNG_MODULE_SIZE;

        BufferedImage image = new BufferedImage(imgW, imgH, BufferedImage.TYPE_INT_RGB);
        int white = 0xFFFFFF;
        int black = 0x000000;

        for (int py = 0; py < imgH; py++) {
            for (int px = 0; px < imgW; px++) {
                int mx = (px / PNG_MODULE_SIZE) - PNG_QUIET_ZONE;
                int my = (py / PNG_MODULE_SIZE) - PNG_QUIET_ZONE;
                boolean dark = (mx >= 0 && mx < w && my >= 0 && my < h) && matrix.get(mx, my);
                image.setRGB(px, py, dark ? black : white);
            }
        }
        return image;
    }

    /**
     * Runs the interactive QR code login flow, saves cookies to {@link BilibiliSessionStore},
     * and returns the resulting HTTP Cookie header string.
     */
    public String loginAndSave() throws IOException {
        QrSession qr = generateQrCode();
        File qrImageFile = null;
        try {
            BitMatrix matrix = encodeQrMatrix(qr.url);

            out.println();
            out.println("========================================================================");
            out.println("  Bilibili QR Code Login (Scan with Bilibili Mobile App)");
            out.println("========================================================================");
            printTerminalQr(matrix);

            qrImageFile = saveAndOpenQrPng(matrix);
            if (qrImageFile != null) {
                out.println("QR Image : " + qrImageFile.getAbsolutePath());
            }
            out.println("Login URL: " + qr.url);
            out.println("Waiting for scan in Bilibili app (expires in ~3 minutes; press Ctrl+C to cancel)...");

            LoginCookies result = pollUntilComplete(qr.qrcodeKey);
            File savedFile = BilibiliSessionStore.saveCookies(result.cookies, result.expiryEpochSeconds);
            out.println("Bilibili login successful! Session saved to: " + savedFile.getAbsolutePath());
            out.println();
            return BilibiliSessionStore.toCookieHeader(result.cookies);
        } finally {
            if (qrImageFile != null && qrImageFile.exists()) {
                qrImageFile.delete();
            }
        }
    }

    private QrSession generateQrCode() throws IOException {
        HttpHelper.HttpResponse resp = http.get(GENERATE_ENDPOINT, buildHeaders());
        if (resp.getStatusCode() != 200) {
            throw new IOException("Failed to generate Bilibili QR code (HTTP " + resp.getStatusCode() + ")");
        }
        JsonObject root = parseJsonObject(resp.getBody());
        int code = getInt(root, "code", -1);
        if (code != 0) {
            throw new IOException("Bilibili QR generate API error (code=" + code + "): " + getString(root, "message"));
        }
        JsonObject data = getObject(root, "data");
        String url = getString(data, "url");
        String qrcodeKey = getString(data, "qrcode_key");
        if (url == null || url.isEmpty() || qrcodeKey == null || qrcodeKey.isEmpty()) {
            throw new IOException("Bilibili QR generate API returned incomplete data");
        }
        return new QrSession(url, qrcodeKey);
    }

    private LoginCookies pollUntilComplete(String qrcodeKey) throws IOException {
        long deadlineMs = System.currentTimeMillis() + (MAX_WAIT_SECONDS * 1000L);
        boolean scannedPrinted = false;

        while (System.currentTimeMillis() < deadlineMs) {
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("QR login cancelled", e);
            }

            HttpHelper.HttpResponse resp = http.get(POLL_ENDPOINT + qrcodeKey, buildHeaders());
            if (resp.getStatusCode() != 200) {
                continue;
            }
            JsonObject root = parseJsonObject(resp.getBody());
            JsonObject data = getObject(root, "data");
            if (data == null) {
                continue;
            }

            int pollCode = getInt(data, "code", -1);
            if (pollCode == 86101) {
                // Waiting for scan
                continue;
            }
            if (pollCode == 86090) {
                if (!scannedPrinted) {
                    out.println("QR code scanned! Please tap 'Confirm Login' in your Bilibili app...");
                    scannedPrinted = true;
                }
                continue;
            }
            if (pollCode == 86038) {
                throw new IOException("QR code expired before login was confirmed. Please try again.");
            }
            if (pollCode == 0) {
                String callbackUrl = getString(data, "url");
                LoginCookies cookies = extractCookies(resp.getSetCookies(), callbackUrl);
                if (!cookies.cookies.containsKey("SESSDATA")) {
                    throw new IOException("Login confirmed, but Bilibili did not return SESSDATA cookie.");
                }
                return cookies;
            }

            String msg = getString(data, "message");
            throw new IOException("Bilibili QR login failed (code=" + pollCode + "): "
                    + (msg != null ? msg : "Unknown error"));
        }

        throw new IOException("Bilibili QR login timed out after " + MAX_WAIT_SECONDS + " seconds.");
    }

    /**
     * Extracts login cookies from both HTTP Set-Cookie headers and the cross-domain callback URL query string.
     * Package-private for unit testing.
     */
    static LoginCookies extractCookies(List<String> setCookies, String callbackUrl) {
        Map<String, String> cookies = new LinkedHashMap<String, String>();
        long expiry = -1L;

        // 1. Extract from Set-Cookie response headers
        if (setCookies != null) {
            for (String header : setCookies) {
                if (header == null || header.trim().isEmpty()) {
                    continue;
                }
                String[] attrs = header.split(";");
                if (attrs.length == 0) {
                    continue;
                }
                String firstPair = attrs[0].trim();
                int eq = firstPair.indexOf('=');
                if (eq > 0) {
                    String name = firstPair.substring(0, eq).trim();
                    String val = firstPair.substring(eq + 1).trim();
                    if (!name.isEmpty() && !val.isEmpty()) {
                        cookies.put(name, val);
                    }
                }
                for (int i = 1; i < attrs.length; i++) {
                    String attr = attrs[i].trim();
                    int attrEq = attr.indexOf('=');
                    if (attrEq > 0) {
                        String attrName = attr.substring(0, attrEq).trim().toLowerCase(Locale.ROOT);
                        String attrVal = attr.substring(attrEq + 1).trim();
                        if ("max-age".equals(attrName)) {
                            try {
                                long maxAge = Long.parseLong(attrVal);
                                if (maxAge > 0) {
                                    expiry = System.currentTimeMillis() / 1000L + maxAge;
                                }
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }
            }
        }

        // 2. Supplement/fallback from callback URL query parameters (DedeUserID, SESSDATA, bili_jct, Expires)
        if (callbackUrl != null && !callbackUrl.trim().isEmpty()) {
            try {
                URI uri = URI.create(callbackUrl.trim());
                String rawQuery = uri.getRawQuery();
                if (rawQuery != null && !rawQuery.isEmpty()) {
                    String[] pairs = rawQuery.split("&");
                    for (String pair : pairs) {
                        int eq = pair.indexOf('=');
                        if (eq <= 0) {
                            continue;
                        }
                        String key = urlDecode(pair.substring(0, eq));
                        String val = urlDecode(pair.substring(eq + 1));
                        if ("SESSDATA".equals(key)
                                || "bili_jct".equals(key)
                                || "DedeUserID".equals(key)
                                || "DedeUserID__ckMd5".equals(key)
                                || "sid".equals(key)) {
                            if (!cookies.containsKey(key) && val != null && !val.isEmpty()) {
                                cookies.put(key, val);
                            }
                        } else if ("Expires".equalsIgnoreCase(key) && expiry <= 0) {
                            try {
                                long parsedExp = Long.parseLong(val.trim());
                                if (parsedExp > 1000000000L) {
                                    expiry = parsedExp;
                                }
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }
            } catch (IllegalArgumentException ignored) {
            }
        }

        return new LoginCookies(cookies, expiry);
    }

    static BitMatrix encodeQrMatrix(String content) throws IOException {
        Map<EncodeHintType, Object> hints = new EnumMap<EncodeHintType, Object>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.L);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 1);
        try {
            return new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints);
        } catch (WriterException e) {
            throw new IOException("Failed to generate QR code matrix: " + e.getMessage(), e);
        }
    }

    /**
     * Renders the QR code matrix in the console.
     * Uses compact UTF-8 half-block characters when UTF-8 output is active, or pure-ASCII on legacy code pages.
     */
    private void printTerminalQr(BitMatrix matrix) {
        if (isUtf8Console()) {
            out.print(renderUtf8HalfBlockQr(matrix));
        } else {
            out.print(renderAsciiQr(matrix));
        }
        out.flush();
    }

    static String renderUtf8HalfBlockQr(BitMatrix matrix) {
        // Inverted for dark terminal backgrounds: light modules render bright blocks, dark modules render space
        int w = matrix.getWidth();
        int h = matrix.getHeight();
        StringBuilder sb = new StringBuilder();
        for (int y = 0; y < h; y += 2) {
            sb.append("  ");
            for (int x = 0; x < w; x++) {
                boolean topDark = matrix.get(x, y);
                boolean botDark = (y + 1 < h) && matrix.get(x, y + 1);
                if (!topDark && !botDark) {
                    sb.append('\u2588'); // full block (both light)
                } else if (!topDark) {
                    sb.append('\u2580'); // upper half light
                } else if (!botDark) {
                    sb.append('\u2584'); // lower half light
                } else {
                    sb.append(' ');      // both dark
                }
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    static String renderAsciiQr(BitMatrix matrix) {
        int w = matrix.getWidth();
        int h = matrix.getHeight();
        StringBuilder sb = new StringBuilder();
        for (int y = 0; y < h; y++) {
            sb.append("  ");
            for (int x = 0; x < w; x++) {
                sb.append(matrix.get(x, y) ? "  " : "##");
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static boolean isUtf8Console() {
        String charsetName = Charset.defaultCharset().name();
        return "UTF-8".equalsIgnoreCase(charsetName) || "UTF8".equalsIgnoreCase(charsetName);
    }

    private File saveAndOpenQrPng(BitMatrix matrix) {
        try {
            int w = matrix.getWidth();
            int h = matrix.getHeight();
            int imgW = (w + PNG_QUIET_ZONE * 2) * PNG_MODULE_SIZE;
            int imgH = (h + PNG_QUIET_ZONE * 2) * PNG_MODULE_SIZE;

            BufferedImage image = new BufferedImage(imgW, imgH, BufferedImage.TYPE_INT_RGB);
            int white = 0xFFFFFF;
            int black = 0x000000;

            for (int py = 0; py < imgH; py++) {
                for (int px = 0; px < imgW; px++) {
                    int mx = (px / PNG_MODULE_SIZE) - PNG_QUIET_ZONE;
                    int my = (py / PNG_MODULE_SIZE) - PNG_QUIET_ZONE;
                    boolean dark = (mx >= 0 && mx < w && my >= 0 && my < h) && matrix.get(mx, my);
                    image.setRGB(px, py, dark ? black : white);
                }
            }

            File tempPng = new File(System.getProperty("java.io.tmpdir"),
                    "ytdl_bilibili_login_qr_" + System.currentTimeMillis() + ".png");
            ImageIO.write(image, "png", tempPng);
            tempPng.deleteOnExit();

            // Best-effort auto-open QR PNG in default image viewer so scanning works even on small terminals
            tryOpenImageFile(tempPng);
            return tempPng;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void tryOpenImageFile(File file) {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop desktop = Desktop.getDesktop();
                if (desktop.isSupported(Desktop.Action.OPEN)) {
                    desktop.open(file);
                }
            }
        } catch (Throwable ignored) {
            // Headless or restricted desktop environment; terminal QR + file path are still shown
        }
    }

    private static Map<String, String> buildHeaders() {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("User-Agent", BilibiliClient.DESKTOP_USER_AGENT);
        headers.put("Referer", "https://www.bilibili.com/");
        headers.put("Origin", "https://www.bilibili.com");
        return headers;
    }

    private static JsonObject parseJsonObject(String body) throws IOException {
        try {
            JsonElement el = JsonParser.parseString(body);
            if (!el.isJsonObject()) {
                throw new IOException("Expected JSON object from Bilibili Passport API");
            }
            return el.getAsJsonObject();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to parse Bilibili Passport API JSON: " + e.getMessage(), e);
        }
    }

    private static JsonObject getObject(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonObject()) {
            return null;
        }
        return obj.getAsJsonObject(key);
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        return obj.get(key).getAsString();
    }

    private static int getInt(JsonObject obj, String key, int defaultValue) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return defaultValue;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private static String urlDecode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return value;
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    private static final class QrSession {
        final String url;
        final String qrcodeKey;

        QrSession(String url, String qrcodeKey) {
            this.url = url;
            this.qrcodeKey = qrcodeKey;
        }
    }

    static final class LoginCookies {
        final Map<String, String> cookies;
        final long expiryEpochSeconds;

        LoginCookies(Map<String, String> cookies, long expiryEpochSeconds) {
            this.cookies = cookies;
            this.expiryEpochSeconds = expiryEpochSeconds;
        }
    }
}
