package com.ytdl.media;

import com.ytdl.net.HttpHelper;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Pure-Java subtitle, Bilibili danmaku (XML &amp; styled ASS), and cover thumbnail utility.
 * Enforces XXE-safe XML parsing and lane-based collision avoidance for scrolling danmaku.
 */
public final class SubtitleAndDanmakuService {

    private static final int PLAY_RES_X = 1920;
    private static final int PLAY_RES_Y = 1080;
    private static final int DEFAULT_FONT_SIZE = 42;
    private static final int SCROLL_LANES = 14;
    private static final double SCROLL_DURATION_SEC = 10.0;
    private static final double FIXED_DURATION_SEC = 4.0;

    private SubtitleAndDanmakuService() {
    }

    /**
     * Converts YouTube timedtext XML ({@code <transcript><text start="..." dur="...">...</text></transcript>})
     * into standard SubRip ({@code .srt}) format.
     */
    public static String convertTimedTextXmlToSrt(String xml) throws IOException {
        if (xml == null || xml.trim().isEmpty()) {
            return "";
        }
        Document doc = parseXmlSafely(xml);
        NodeList nodes = doc.getElementsByTagName("text");
        StringBuilder srt = new StringBuilder();
        int idx = 1;
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            double start = parseDouble(el.getAttribute("start"), -1.0);
            double dur = parseDouble(el.getAttribute("dur"), 2.0);
            if (start < 0.0) {
                continue;
            }
            String text = decodeHtmlEntities(el.getTextContent()).trim();
            if (text.isEmpty()) {
                continue;
            }
            double end = start + Math.max(0.2, dur);
            srt.append(idx++).append('\n')
                    .append(formatSrtTime(start)).append(" --> ").append(formatSrtTime(end)).append('\n')
                    .append(text).append("\n\n");
        }
        return srt.toString();
    }

    /**
     * Converts Bilibili comment XML ({@code <i><d p="time,mode,size,color,...">text</d></i>})
     * into an Advanced SubStation Alpha ({@code .ass}) subtitle script with collision-avoiding lanes.
     */
    public static String convertBilibiliXmlToAss(String xml, String videoTitle) throws IOException {
        if (xml == null || xml.trim().isEmpty()) {
            return "";
        }
        Document doc = parseXmlSafely(xml);
        NodeList nodes = doc.getElementsByTagName("d");
        List<DanmakuItem> items = new ArrayList<>(nodes.getLength());

        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            String pAttr = el.getAttribute("p");
            String text = el.getTextContent();
            if (pAttr == null || pAttr.isEmpty() || text == null || text.trim().isEmpty()) {
                continue;
            }
            String[] parts = pAttr.split(",");
            if (parts.length < 4) {
                continue;
            }
            double timeSec = parseDouble(parts[0], -1.0);
            int mode = parseInt(parts[1], 1);
            int colorRgb = parseInt(parts[3], 0xFFFFFF);
            if (timeSec < 0.0) {
                continue;
            }
            // Only standard scrolling (1-3), bottom (4), top (5)
            if (mode < 1 || mode > 5) {
                continue;
            }
            items.add(new DanmakuItem(timeSec, mode, colorRgb, sanitizeAssText(text.trim())));
        }

        Collections.sort(items, Comparator.comparingDouble(a -> a.timeSec));

        StringBuilder ass = new StringBuilder();
        ass.append("[Script Info]\n");
        ass.append("Title: ").append(videoTitle != null ? videoTitle.replace('\n', ' ') : "Danmaku").append('\n');
        ass.append("ScriptType: v4.00+\n");
        ass.append("PlayResX: ").append(PLAY_RES_X).append('\n');
        ass.append("PlayResY: ").append(PLAY_RES_Y).append('\n');
        ass.append("WrapStyle: 2\n");
        ass.append("ScaledBorderAndShadow: yes\n\n");

        ass.append("[V4+ Styles]\n");
        ass.append("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n");
        ass.append("Style: Danmaku,Microsoft YaHei,").append(DEFAULT_FONT_SIZE)
                .append(",&H26FFFFFF,&H00FFFFFF,&H40000000,&H00000000,1,0,0,0,100,100,0,0,1,2,0,7,0,0,0,1\n\n");

        ass.append("[Events]\n");
        ass.append("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n");

        double[] scrollLaneFreeAt = new double[SCROLL_LANES];
        double[] topLaneFreeAt = new double[8];
        double[] bottomLaneFreeAt = new double[8];
        int rowHeight = DEFAULT_FONT_SIZE + 8;

        for (DanmakuItem d : items) {
            String colorTag = formatAssColorTag(d.colorRgb);
            if (d.mode == 5) {
                // Top fixed
                int lane = allocateLane(topLaneFreeAt, d.timeSec);
                topLaneFreeAt[lane] = d.timeSec + FIXED_DURATION_SEC;
                int y = 24 + lane * rowHeight;
                ass.append("Dialogue: 1,")
                        .append(formatAssTime(d.timeSec)).append(',')
                        .append(formatAssTime(d.timeSec + FIXED_DURATION_SEC))
                        .append(",Danmaku,,0,0,0,,{\\an8\\pos(").append(PLAY_RES_X / 2).append(',').append(y).append(')')
                        .append(colorTag).append('}').append(d.text).append('\n');
            } else if (d.mode == 4) {
                // Bottom fixed
                int lane = allocateLane(bottomLaneFreeAt, d.timeSec);
                bottomLaneFreeAt[lane] = d.timeSec + FIXED_DURATION_SEC;
                int y = PLAY_RES_Y - 30 - lane * rowHeight;
                ass.append("Dialogue: 1,")
                        .append(formatAssTime(d.timeSec)).append(',')
                        .append(formatAssTime(d.timeSec + FIXED_DURATION_SEC))
                        .append(",Danmaku,,0,0,0,,{\\an2\\pos(").append(PLAY_RES_X / 2).append(',').append(y).append(')')
                        .append(colorTag).append('}').append(d.text).append('\n');
            } else {
                // Right-to-left scrolling
                int lane = allocateLane(scrollLaneFreeAt, d.timeSec);
                int estWidth = Math.max(120, d.text.length() * (DEFAULT_FONT_SIZE - 4));
                scrollLaneFreeAt[lane] = d.timeSec + Math.min(4.0, (estWidth / (double) PLAY_RES_X) * SCROLL_DURATION_SEC + 0.6);
                int y = 24 + lane * rowHeight;
                int startX = PLAY_RES_X + 20;
                int endX = -estWidth - 20;
                ass.append("Dialogue: 0,")
                        .append(formatAssTime(d.timeSec)).append(',')
                        .append(formatAssTime(d.timeSec + SCROLL_DURATION_SEC))
                        .append(",Danmaku,,0,0,0,,{\\move(").append(startX).append(',').append(y)
                        .append(',').append(endX).append(',').append(y).append(')')
                        .append(colorTag).append('}').append(d.text).append('\n');
            }
        }
        return ass.toString();
    }

    /**
     * Fetches Bilibili raw deflate-compressed danmaku XML for a given {@code cid}
     * and writes both {@code .xml} and converted {@code .ass} alongside {@code videoFile}.
     */
    public static Path downloadBilibiliDanmaku(HttpHelper http,
                                               long cid,
                                               String cookieHeader,
                                               Path videoFile,
                                               String title) throws IOException {
        if (http == null || cid <= 0 || videoFile == null) {
            return null;
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Referer", "https://www.bilibili.com/");
        if (cookieHeader != null && !cookieHeader.isEmpty()) {
            headers.put("Cookie", cookieHeader);
        }
        String url = "https://comment.bilibili.com/" + cid + ".xml";
        String xml;
        try (HttpHelper.OpenedConnection opened = http.openRequest("GET", url, headers)) {
            if (opened.getStatusCode() < 200 || opened.getStatusCode() >= 300) {
                return null;
            }
            byte[] raw = readAllBytes(opened.getConnection().getInputStream());
            xml = decodePossiblyDeflatedXml(raw, opened.getConnection().getContentEncoding());
        }
        if (xml == null || !xml.contains("<d ")) {
            return null;
        }

        String baseName = stripExtension(videoFile.getFileName().toString());
        Path parent = videoFile.getParent();
        Path xmlPath = parent.resolve(baseName + ".danmaku.xml");
        Path assPath = parent.resolve(baseName + ".ass");
        Files.write(xmlPath, xml.getBytes(StandardCharsets.UTF_8));
        String ass = convertBilibiliXmlToAss(xml, title);
        Files.write(assPath, ass.getBytes(StandardCharsets.UTF_8));
        return assPath;
    }

    /**
     * Downloads a YouTube timedtext subtitle URL and writes a standard {@code .srt} file
     * alongside {@code videoFile}.
     */
    public static Path downloadYouTubeSubtitleAsSrt(HttpHelper http,
                                                    String timedTextUrl,
                                                    String langCode,
                                                    Path videoFile) throws IOException {
        if (http == null || timedTextUrl == null || timedTextUrl.trim().isEmpty() || videoFile == null) {
            return null;
        }
        HttpHelper.HttpResponse resp = http.get(timedTextUrl, null);
        if (resp.getStatusCode() < 200 || resp.getStatusCode() >= 300) {
            return null;
        }
        String srt = convertTimedTextXmlToSrt(resp.getBody());
        if (srt.trim().isEmpty()) {
            return null;
        }
        String baseName = stripExtension(videoFile.getFileName().toString());
        String safeLang = (langCode != null && !langCode.trim().isEmpty())
                ? langCode.trim().replaceAll("[^a-zA-Z0-9_-]", "") : "sub";
        Path srtPath = videoFile.getParent().resolve(baseName + "." + safeLang + ".srt");
        Files.write(srtPath, srt.getBytes(StandardCharsets.UTF_8));
        return srtPath;
    }

    private static int allocateLane(double[] freeAt, double now) {
        int best = 0;
        double earliest = Double.MAX_VALUE;
        for (int i = 0; i < freeAt.length; i++) {
            if (freeAt[i] <= now) {
                return i;
            }
            if (freeAt[i] < earliest) {
                earliest = freeAt[i];
                best = i;
            }
        }
        return best;
    }

    private static String formatAssColorTag(int rgb) {
        if ((rgb & 0xFFFFFF) == 0xFFFFFF) {
            return "";
        }
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        // ASS uses BGR byte order (&HBBGGRR&)
        return String.format(Locale.ROOT, "\\c&H%02X%02X%02X&", b, g, r);
    }

    static String formatSrtTime(double seconds) {
        long totalMs = Math.max(0L, Math.round(seconds * 1000.0));
        long hrs = totalMs / 3_600_000L;
        long mins = (totalMs % 3_600_000L) / 60_000L;
        long secs = (totalMs % 60_000L) / 1000L;
        long ms = totalMs % 1000L;
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", hrs, mins, secs, ms);
    }

    static String formatAssTime(double seconds) {
        long totalCs = Math.max(0L, Math.round(seconds * 100.0));
        long hrs = totalCs / 360_000L;
        long mins = (totalCs % 360_000L) / 6_000L;
        long secs = (totalCs % 6_000L) / 100L;
        long cs = totalCs % 100L;
        return String.format(Locale.ROOT, "%d:%02d:%02d.%02d", hrs, mins, secs, cs);
    }

    private static Document parseXmlSafely(String xml) throws IOException {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            dbf.setExpandEntityReferences(false);
            DocumentBuilder builder = dbf.newDocumentBuilder();
            return builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IOException("Failed to parse XML subtitle/danmaku: " + e.getMessage(), e);
        }
    }

    private static String decodePossiblyDeflatedXml(byte[] raw, String contentEncoding) throws IOException {
        if (raw == null || raw.length == 0) {
            return "";
        }
        String asUtf8 = new String(raw, StandardCharsets.UTF_8);
        if (asUtf8.trim().startsWith("<")) {
            return asUtf8;
        }
        // Bilibili comment.bilibili.com often returns raw deflate (nowrap=true)
        try (InflaterInputStream iis = new InflaterInputStream(
                new ByteArrayInputStream(raw), new Inflater(true))) {
            return new String(readAllBytes(iis), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            try (InflaterInputStream iis = new InflaterInputStream(
                    new ByteArrayInputStream(raw), new Inflater(false))) {
                return new String(readAllBytes(iis), StandardCharsets.UTF_8);
            }
        }
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String sanitizeAssText(String s) {
        return s.replace("\\", "\\\\")
                .replace("{", "(")
                .replace("}", ")")
                .replace("\r", "")
                .replace("\n", "\\N");
    }

    private static String decodeHtmlEntities(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'");
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static double parseDouble(String s, double def) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static final class DanmakuItem {
        final double timeSec;
        final int mode;
        final int colorRgb;
        final String text;

        DanmakuItem(double timeSec, int mode, int colorRgb, String text) {
            this.timeSec = timeSec;
            this.mode = mode;
            this.colorRgb = colorRgb;
            this.text = text;
        }
    }
}
