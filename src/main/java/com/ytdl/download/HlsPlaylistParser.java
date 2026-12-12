package com.ytdl.download;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java HLS ({@code .m3u8}) Master &amp; Media playlist parser supporting RFC 8216
 * variant selection, {@code #EXT-X-KEY} (AES-128), {@code #EXT-X-MAP} init segments,
 * and relative URI resolution.
 */
public final class HlsPlaylistParser {

    private static final Pattern ATTR_PATTERN = Pattern.compile("([A-Z0-9-]+)=(?:\"([^\"]*)\"|([^,]*))");

    private HlsPlaylistParser() {
    }

    public static final class VariantStream {
        private final String url;
        private final long bandwidth;
        private final String resolution;
        private final String codecs;

        public VariantStream(String url, long bandwidth, String resolution, String codecs) {
            this.url = url;
            this.bandwidth = Math.max(0L, bandwidth);
            this.resolution = resolution != null ? resolution : "";
            this.codecs = codecs != null ? codecs : "";
        }

        public String getUrl() {
            return url;
        }

        public long getBandwidth() {
            return bandwidth;
        }

        public String getResolution() {
            return resolution;
        }

        public String getCodecs() {
            return codecs;
        }
    }

    public static final class EncryptionKey {
        private final String method;
        private final String keyUrl;
        private final byte[] explicitIv;

        public EncryptionKey(String method, String keyUrl, byte[] explicitIv) {
            this.method = method != null ? method.toUpperCase(Locale.ROOT) : "NONE";
            this.keyUrl = keyUrl != null ? keyUrl : "";
            this.explicitIv = explicitIv;
        }

        public String getMethod() {
            return method;
        }

        public String getKeyUrl() {
            return keyUrl;
        }

        public byte[] getExplicitIv() {
            return explicitIv;
        }

        public boolean isAes128() {
            return "AES-128".equals(method) && !keyUrl.isEmpty();
        }
    }

    public static final class MediaSegment {
        private final long sequenceNumber;
        private final String url;
        private final double durationSeconds;
        private final EncryptionKey key;

        public MediaSegment(long sequenceNumber, String url, double durationSeconds, EncryptionKey key) {
            this.sequenceNumber = sequenceNumber;
            this.url = url;
            this.durationSeconds = Math.max(0.0, durationSeconds);
            this.key = key;
        }

        public long getSequenceNumber() {
            return sequenceNumber;
        }

        public String getUrl() {
            return url;
        }

        public double getDurationSeconds() {
            return durationSeconds;
        }

        public EncryptionKey getKey() {
            return key;
        }
    }

    public static final class ParsedPlaylist {
        private final boolean master;
        private final List<VariantStream> variants;
        private final String initMapUrl;
        private final List<MediaSegment> segments;
        private final double totalDurationSeconds;

        public ParsedPlaylist(boolean master,
                              List<VariantStream> variants,
                              String initMapUrl,
                              List<MediaSegment> segments,
                              double totalDurationSeconds) {
            this.master = master;
            this.variants = variants != null
                    ? Collections.unmodifiableList(new ArrayList<>(variants))
                    : Collections.emptyList();
            this.initMapUrl = initMapUrl != null ? initMapUrl : "";
            this.segments = segments != null
                    ? Collections.unmodifiableList(new ArrayList<>(segments))
                    : Collections.emptyList();
            this.totalDurationSeconds = Math.max(0.0, totalDurationSeconds);
        }

        public boolean isMaster() {
            return master;
        }

        public List<VariantStream> getVariants() {
            return variants;
        }

        public VariantStream getBestVariant() {
            if (variants.isEmpty()) {
                return null;
            }
            return Collections.max(variants, Comparator.comparingLong(VariantStream::getBandwidth));
        }

        public String getInitMapUrl() {
            return initMapUrl;
        }

        public List<MediaSegment> getSegments() {
            return segments;
        }

        public double getTotalDurationSeconds() {
            return totalDurationSeconds;
        }
    }

    public static ParsedPlaylist parse(String playlistText, String baseUrl) throws IOException {
        if (playlistText == null || !playlistText.contains("#EXTM3U")) {
            throw new IOException("Not a valid HLS M3U8 playlist (missing #EXTM3U header)");
        }
        URI baseUri = URI.create(baseUrl);
        String[] lines = playlistText.split("\\r?\\n");

        boolean isMaster = false;
        for (String line : lines) {
            if (line.trim().startsWith("#EXT-X-STREAM-INF:")) {
                isMaster = true;
                break;
            }
        }

        if (isMaster) {
            List<VariantStream> variants = new ArrayList<>();
            Map<String, String> pendingAttrs = null;
            for (String rawLine : lines) {
                String line = rawLine.trim();
                if (line.isEmpty()) {
                    continue;
                }
                if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    pendingAttrs = parseAttributes(line.substring("#EXT-X-STREAM-INF:".length()));
                } else if (!line.startsWith("#") && pendingAttrs != null) {
                    String resolvedUrl = resolveUri(baseUri, line);
                    long bw = parseLong(pendingAttrs.get("BANDWIDTH"), 0L);
                    variants.add(new VariantStream(
                            resolvedUrl, bw, pendingAttrs.get("RESOLUTION"), pendingAttrs.get("CODECS")));
                    pendingAttrs = null;
                }
            }
            if (variants.isEmpty()) {
                throw new IOException("Master M3U8 playlist contained no stream variants");
            }
            return new ParsedPlaylist(true, variants, "", Collections.emptyList(), 0.0);
        }

        long mediaSequence = 0L;
        EncryptionKey currentKey = null;
        String initMapUrl = "";
        double pendingDuration = -1.0;
        double totalDuration = 0.0;
        List<MediaSegment> segments = new ArrayList<>();

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                mediaSequence = parseLong(line.substring("#EXT-X-MEDIA-SEQUENCE:".length()), 0L);
            } else if (line.startsWith("#EXT-X-KEY:")) {
                Map<String, String> attrs = parseAttributes(line.substring("#EXT-X-KEY:".length()));
                String method = attrs.getOrDefault("METHOD", "NONE").toUpperCase(Locale.ROOT);
                if ("NONE".equals(method)) {
                    currentKey = null;
                } else if ("AES-128".equals(method)) {
                    String uri = attrs.get("URI");
                    if (uri == null || uri.isEmpty()) {
                        throw new IOException("AES-128 EXT-X-KEY missing URI attribute");
                    }
                    String keyUrl = resolveUri(baseUri, uri);
                    byte[] iv = parseHexIv(attrs.get("IV"));
                    currentKey = new EncryptionKey(method, keyUrl, iv);
                } else {
                    throw new IOException("Unsupported HLS encryption method: " + method);
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                Map<String, String> attrs = parseAttributes(line.substring("#EXT-X-MAP:".length()));
                String uri = attrs.get("URI");
                if (uri != null && !uri.isEmpty()) {
                    initMapUrl = resolveUri(baseUri, uri);
                }
            } else if (line.startsWith("#EXTINF:")) {
                String rest = line.substring("#EXTINF:".length());
                int comma = rest.indexOf(',');
                String durStr = comma >= 0 ? rest.substring(0, comma) : rest;
                pendingDuration = parseDouble(durStr, 0.0);
            } else if (!line.startsWith("#")) {
                String segUrl = resolveUri(baseUri, line);
                double segDur = pendingDuration >= 0.0 ? pendingDuration : 0.0;
                segments.add(new MediaSegment(mediaSequence + segments.size(), segUrl, segDur, currentKey));
                totalDuration += segDur;
                pendingDuration = -1.0;
            }
        }

        if (segments.isEmpty()) {
            throw new IOException("Media M3U8 playlist contained no downloadable segments");
        }
        return new ParsedPlaylist(false, Collections.emptyList(), initMapUrl, segments, totalDuration);
    }

    private static Map<String, String> parseAttributes(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        Matcher m = ATTR_PATTERN.matcher(raw);
        while (m.find()) {
            String key = m.group(1).toUpperCase(Locale.ROOT);
            String val = m.group(2) != null ? m.group(2) : m.group(3);
            map.put(key, val != null ? val.trim() : "");
        }
        return map;
    }

    private static String resolveUri(URI baseUri, String ref) {
        if (ref.startsWith("http://") || ref.startsWith("https://")) {
            return ref;
        }
        return baseUri.resolve(ref).toString();
    }

    static byte[] parseHexIv(String rawIv) throws IOException {
        if (rawIv == null || rawIv.trim().isEmpty()) {
            return null;
        }
        String hex = rawIv.trim();
        if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        }
        while (hex.length() < 32) {
            hex = "0" + hex;
        }
        if (hex.length() != 32) {
            throw new IOException("Invalid AES-128 IV length in M3U8: " + rawIv);
        }
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static long parseLong(String s, long def) {
        if (s == null) {
            return def;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double parseDouble(String s, double def) {
        if (s == null) {
            return def;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
