package com.ytdl.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Probes direct HTTP/HTTPS URLs using a GET Range: bytes=0-0 primary strategy with HEAD fallback,
 * extracting verified range capability, total length, validators, server digest, and filename
 * per RFC 9110, RFC 6266, RFC 8187, and RFC 9530.
 */
public final class DirectFileProbe {

    private static final Pattern CONTENT_RANGE_PARTIAL =
            Pattern.compile("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTENT_RANGE_UNSATISFIED =
            Pattern.compile("^bytes\\s+\\*/(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern RFC2047_WORD =
            Pattern.compile("=\\?([^?]+)\\?([bBqQ])\\?([^?]+)\\?=");
    private static final Pattern REPR_DIGEST_ENTRY =
            Pattern.compile("([a-zA-Z0-9-]+)\\s*=\\s*:([A-Za-z0-9+/=]+):");
    private static final DateTimeFormatter FALLBACK_TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private static final Map<String, String> MIME_TO_EXT = buildMimeToExtMap();

    private final HttpHelper http;

    public DirectFileProbe(HttpHelper http) {
        if (http == null) {
            throw new IllegalArgumentException("HttpHelper cannot be null");
        }
        this.http = http;
    }

    /**
     * Probes a direct file URL using HttpHelper's configured cookie file (if any).
     */
    public DirectFileMetadata probe(String url, Map<String, String> headers) throws IOException {
        return probe(url, headers, null);
    }

    /**
     * Probes a direct file URL using GET Range: bytes=0-0 (with Accept-Encoding: identity) first,
     * falling back to HEAD when the server rejects Range probing (405/501/non-empty 416).
     */
    public DirectFileMetadata probe(String url, Map<String, String> headers, Path cookieFile) throws IOException {
        Map<String, String> rangeHeaders = new LinkedHashMap<String, String>();
        if (headers != null) {
            rangeHeaders.putAll(headers);
        }
        rangeHeaders.put("Range", "bytes=0-0");
        rangeHeaders.put("Accept-Encoding", "identity");

        boolean shouldFallbackToHead = false;
        String lastResolvedUrl = url;

        try (HttpHelper.OpenedConnection opened = http.openRequest("GET", url, rangeHeaders, cookieFile)) {
            HttpURLConnection conn = opened.getConnection();
            int status = opened.getStatusCode();
            lastResolvedUrl = opened.getFinalUrl();

            if (status == 206) {
                ContentRangeInfo cr = parseContentRange(conn.getHeaderField("Content-Range"));
                String encoding = normalizeContentEncoding(conn.getContentEncoding());
                boolean encoded = isNonIdentityEncoding(encoding);

                long totalLength = -1L;
                boolean supportsRange = false;
                if (cr != null && !cr.unsatisfied && cr.totalLength > 0 && !encoded) {
                    totalLength = cr.totalLength;
                    supportsRange = true;
                } else if (cr != null && !cr.unsatisfied && cr.totalLength >= 0 && encoded) {
                    // Server compressed response despite identity request; force single stream
                    totalLength = -1L;
                    supportsRange = false;
                }
                drainTinyBodyQuietly(conn, 64);
                return buildMetadata(url, lastResolvedUrl, status, totalLength, supportsRange, conn);
            }

            if (status == 200) {
                String encoding = normalizeContentEncoding(conn.getContentEncoding());
                long contentLength = isNonIdentityEncoding(encoding) ? -1L : conn.getContentLengthLong();
                // Disconnect without downloading the full response body during metadata probe
                return buildMetadata(url, lastResolvedUrl, status, contentLength, false, conn);
            }

            if (status == 416) {
                String contentRange = conn.getHeaderField("Content-Range");
                HttpHelper.drainErrorStreamSnippet(conn);
                ContentRangeInfo cr = parseContentRange(contentRange);
                if (cr != null && cr.unsatisfied && cr.totalLength == 0L) {
                    // Exact 0-byte empty file confirmed by Content-Range: bytes */0
                    return buildMetadata(url, lastResolvedUrl, status, 0L, false, conn);
                }
                shouldFallbackToHead = true;
            } else if (status == 405 || status == 501) {
                HttpHelper.drainErrorStreamSnippet(conn);
                shouldFallbackToHead = true;
            } else if (status >= 400) {
                String snippet = HttpHelper.drainErrorStreamSnippet(conn);
                throw new HttpStatusException(status, lastResolvedUrl, conn.getHeaderFields(), snippet);
            } else {
                // Unexpected 2xx/3xx; degrade gracefully via HEAD
                shouldFallbackToHead = true;
            }
        }

        if (!shouldFallbackToHead) {
            return buildFallbackMetadata(url, lastResolvedUrl);
        }

        // Fallback: HEAD without Range header
        Map<String, String> headHeaders = new LinkedHashMap<String, String>();
        if (headers != null) {
            headHeaders.putAll(headers);
        }
        headHeaders.remove("Range");
        headHeaders.put("Accept-Encoding", "identity");

        try (HttpHelper.OpenedConnection head = http.openRequest("HEAD", url, headHeaders, cookieFile)) {
            HttpURLConnection conn = head.getConnection();
            int status = head.getStatusCode();
            String finalUrl = head.getFinalUrl();

            if (status >= 200 && status < 300) {
                String encoding = normalizeContentEncoding(conn.getContentEncoding());
                long contentLength = isNonIdentityEncoding(encoding) ? -1L : conn.getContentLengthLong();
                // Range probe failed earlier, so stay conservative and disable multi-chunk Range
                return buildMetadata(url, finalUrl, status, contentLength, false, conn);
            }
            if (status == 405 || status == 501) {
                HttpHelper.drainErrorStreamSnippet(conn);
                return buildFallbackMetadata(url, finalUrl);
            }
            String snippet = HttpHelper.drainErrorStreamSnippet(conn);
            throw new HttpStatusException(status, finalUrl, conn.getHeaderFields(), snippet);
        }
    }

    private DirectFileMetadata buildMetadata(String sourceUrl,
                                             String finalUrl,
                                             int statusCode,
                                             long contentLength,
                                             boolean supportsRange,
                                             HttpURLConnection conn) {
        String rawDisposition = conn.getHeaderField("Content-Disposition");
        String rawContentType = conn.getHeaderField("Content-Type");
        String normalizedMime = normalizeMimeType(rawContentType);
        String encoding = normalizeContentEncoding(conn.getContentEncoding());
        String etag = conn.getHeaderField("ETag");
        String lastModified = conn.getHeaderField("Last-Modified");
        String serverDate = conn.getHeaderField("Date");
        String reprDigest = conn.getHeaderField("Repr-Digest");
        String contentMd5 = conn.getHeaderField("Content-MD5");

        ContentDispositionInfo cd = parseContentDisposition(rawDisposition);
        FilenameCandidate candidate = resolveSuggestedFilename(cd, finalUrl, normalizedMime);

        boolean htmlWarning = isHtmlMime(normalizedMime) && (cd == null || !cd.attachment);
        boolean torrentContent = "application/x-bittorrent".equals(normalizedMime)
                || (candidate.filename != null && candidate.filename.toLowerCase(Locale.ROOT).endsWith(".torrent"));

        return DirectFileMetadata.builder(sourceUrl)
                .finalUrl(finalUrl)
                .contentLength(contentLength)
                .supportsRange(supportsRange)
                .suggestedFilename(candidate.filename, candidate.source)
                .contentDisposition(rawDisposition)
                .contentType(normalizedMime, rawContentType)
                .contentEncoding(encoding)
                .etag(etag)
                .lastModified(lastModified)
                .serverDate(serverDate)
                .serverDigest(parseServerDigest(reprDigest, contentMd5))
                .htmlWarning(htmlWarning)
                .torrentContent(torrentContent)
                .probeStatusCode(statusCode)
                .build();
    }

    private DirectFileMetadata buildFallbackMetadata(String sourceUrl, String finalUrl) {
        FilenameCandidate candidate = resolveSuggestedFilename(null, finalUrl, null);
        boolean torrentContent = candidate.filename != null
                && candidate.filename.toLowerCase(Locale.ROOT).endsWith(".torrent");
        return DirectFileMetadata.builder(sourceUrl)
                .finalUrl(finalUrl)
                .contentLength(-1L)
                .supportsRange(false)
                .suggestedFilename(candidate.filename, candidate.source)
                .torrentContent(torrentContent)
                .probeStatusCode(0)
                .build();
    }

    private static FilenameCandidate resolveSuggestedFilename(ContentDispositionInfo cd,
                                                              String finalUrl,
                                                              String normalizedMime) {
        String filename = null;
        DirectFileMetadata.FilenameSource source = DirectFileMetadata.FilenameSource.FALLBACK;

        if (cd != null && cd.filename != null && !cd.filename.trim().isEmpty()) {
            filename = cd.filename.trim();
            source = cd.fromExtendedParam
                    ? DirectFileMetadata.FilenameSource.CONTENT_DISPOSITION_STAR
                    : DirectFileMetadata.FilenameSource.CONTENT_DISPOSITION;
        } else {
            UrlFilenameCandidate urlCand = extractFilenameCandidateFromUrl(finalUrl);
            if (urlCand != null && urlCand.filename != null && !urlCand.filename.trim().isEmpty()) {
                filename = urlCand.filename.trim();
                source = urlCand.source;
            }
        }

        if (filename == null || filename.isEmpty()) {
            filename = "download_" + LocalDateTime.now().format(FALLBACK_TS);
            source = DirectFileMetadata.FilenameSource.FALLBACK;
        }

        // Append MIME-inferred extension only when the resolved filename lacks an extension
        if (!hasExtension(filename)) {
            String ext = extensionForMimeType(normalizedMime);
            if (ext != null && !ext.isEmpty()) {
                filename = filename + ext;
            }
        }
        return new FilenameCandidate(filename, source);
    }

    /**
     * Parses RFC 6266 / RFC 8187 Content-Disposition headers.
     * Prioritizes filename* over filename per RFC 6266 §4.3, and handles quoted strings,
     * RFC 2047 encoded words, single-pass percent-encoding, and ISO-8859-1 UTF-8 mojibake.
     */
    public static ContentDispositionInfo parseContentDisposition(String header) {
        if (header == null || header.trim().isEmpty()) {
            return null;
        }
        String trimmed = header.trim();
        String dispositionType = "";
        int firstSemi = findUnquotedChar(trimmed, ';', 0);
        if (firstSemi >= 0) {
            dispositionType = trimmed.substring(0, firstSemi).trim().toLowerCase(Locale.ROOT);
        } else {
            dispositionType = trimmed.toLowerCase(Locale.ROOT);
        }
        boolean isAttachment = "attachment".equals(dispositionType);

        String extendedFilename = null;
        String basicFilename = null;

        int pos = firstSemi >= 0 ? firstSemi + 1 : trimmed.length();
        while (pos < trimmed.length()) {
            int nextSemi = findUnquotedChar(trimmed, ';', pos);
            String param = (nextSemi >= 0 ? trimmed.substring(pos, nextSemi) : trimmed.substring(pos)).trim();
            pos = nextSemi >= 0 ? nextSemi + 1 : trimmed.length();
            if (param.isEmpty()) {
                continue;
            }
            int eq = param.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = param.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String rawVal = param.substring(eq + 1).trim();

            if ("filename*".equals(key)) {
                String decoded = decodeRfc8187Value(unquoteParamValue(rawVal));
                if (decoded != null && !decoded.trim().isEmpty()) {
                    extendedFilename = decoded.trim();
                }
            } else if ("filename".equals(key)) {
                String unquoted = unquoteParamValue(rawVal);
                String decoded = decodeLegacyFilename(unquoted);
                if (decoded != null && !decoded.trim().isEmpty()) {
                    basicFilename = decoded.trim();
                }
            }
        }

        if (extendedFilename != null) {
            return new ContentDispositionInfo(dispositionType, isAttachment, extendedFilename, true);
        }
        if (basicFilename != null) {
            return new ContentDispositionInfo(dispositionType, isAttachment, basicFilename, false);
        }
        return new ContentDispositionInfo(dispositionType, isAttachment, null, false);
    }

    /**
     * Extracts a suggested filename from the URL path or common download query parameters
     * (response-content-disposition, filename, attname, file), preserving literal '+' signs.
     */
    public static String extractFilenameFromUrl(String urlStr) {
        UrlFilenameCandidate cand = extractFilenameCandidateFromUrl(urlStr);
        return cand != null ? cand.filename : null;
    }

    private static UrlFilenameCandidate extractFilenameCandidateFromUrl(String urlStr) {
        if (urlStr == null || urlStr.trim().isEmpty()) {
            return null;
        }
        String withoutFrag = urlStr.trim();
        int hash = withoutFrag.indexOf('#');
        if (hash >= 0) {
            withoutFrag = withoutFrag.substring(0, hash);
        }
        String query = null;
        String pathPart = withoutFrag;
        int q = withoutFrag.indexOf('?');
        if (q >= 0) {
            query = withoutFrag.substring(q + 1);
            pathPart = withoutFrag.substring(0, q);
        }

        // 1. Explicit response-content-disposition query parameter (common on S3/OSS presigned URLs)
        Map<String, String> queryParams = parseQueryParams(query);
        String rcd = queryParams.get("response-content-disposition");
        if (rcd != null && !rcd.isEmpty()) {
            ContentDispositionInfo cd = parseContentDisposition(rcd);
            if (cd != null && cd.filename != null && !cd.filename.trim().isEmpty()) {
                return new UrlFilenameCandidate(cd.filename.trim(), DirectFileMetadata.FilenameSource.URL_QUERY);
            }
        }

        // 2. Last non-empty path segment (strip scheme://host first)
        String pathSegment = extractLastPathSegment(pathPart);
        String decodedPathName = pathSegment != null ? percentDecodeUtf8PreservingPlus(pathSegment) : null;
        if (decodedPathName != null) {
            decodedPathName = decodedPathName.trim();
        }
        if (decodedPathName != null && !decodedPathName.isEmpty() && hasExtension(decodedPathName)) {
            return new UrlFilenameCandidate(decodedPathName, DirectFileMetadata.FilenameSource.URL_PATH);
        }

        // 3. Common download query parameters when path looks like a dynamic endpoint (/download, /getfile)
        String[] queryKeys = {"filename", "attname", "file", "name"};
        for (String key : queryKeys) {
            String val = queryParams.get(key);
            if (val != null && !val.trim().isEmpty()) {
                return new UrlFilenameCandidate(val.trim(), DirectFileMetadata.FilenameSource.URL_QUERY);
            }
        }

        // 4. Return extensionless path segment if available (MIME may append an extension later)
        if (decodedPathName != null && !decodedPathName.isEmpty()) {
            return new UrlFilenameCandidate(decodedPathName, DirectFileMetadata.FilenameSource.URL_PATH);
        }
        return null;
    }

    /**
     * Parses Content-Range headers for both 206 Partial Content ("bytes 0-0/1234" or "bytes 0-0/*")
     * and 416 Range Not Satisfiable ("bytes *\/0" or "bytes *\/1234").
     */
    public static ContentRangeInfo parseContentRange(String header) {
        if (header == null || header.trim().isEmpty()) {
            return null;
        }
        String trimmed = header.trim();
        Matcher partial = CONTENT_RANGE_PARTIAL.matcher(trimmed);
        if (partial.matches()) {
            try {
                long start = Long.parseLong(partial.group(1));
                long end = Long.parseLong(partial.group(2));
                String totalGroup = partial.group(3);
                long total = "*".equals(totalGroup) ? -1L : Long.parseLong(totalGroup);
                if (start < 0 || end < start) {
                    return null;
                }
                return new ContentRangeInfo(start, end, total, false);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        Matcher unsatisfied = CONTENT_RANGE_UNSATISFIED.matcher(trimmed);
        if (unsatisfied.matches()) {
            try {
                long total = Long.parseLong(unsatisfied.group(1));
                return new ContentRangeInfo(-1L, -1L, total, true);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /**
     * Parses RFC 9530 Repr-Digest or legacy Content-MD5 into normalized "algo:hex" format
     * (e.g. "sha256:abcd..." or "md5:1234..."), preferring sha-256 over sha-1 and md5.
     */
    public static String parseServerDigest(String reprDigestHeader, String contentMd5Header) {
        if (reprDigestHeader != null && !reprDigestHeader.trim().isEmpty()) {
            Map<String, String> found = new HashMap<String, String>();
            Matcher m = REPR_DIGEST_ENTRY.matcher(reprDigestHeader);
            while (m.find()) {
                String algo = m.group(1).toLowerCase(Locale.ROOT);
                String b64 = m.group(2);
                String hex = decodeBase64ToHex(b64);
                if (hex != null) {
                    found.put(algo, hex);
                }
            }
            if (found.containsKey("sha-256")) {
                return "sha256:" + found.get("sha-256");
            }
            if (found.containsKey("sha-1")) {
                return "sha1:" + found.get("sha-1");
            }
            if (found.containsKey("md5")) {
                return "md5:" + found.get("md5");
            }
        }
        if (contentMd5Header != null && !contentMd5Header.trim().isEmpty()) {
            String hex = decodeBase64ToHex(contentMd5Header.trim());
            if (hex != null && hex.length() == 32) {
                return "md5:" + hex;
            }
        }
        return null;
    }

    /**
     * Maps a normalized MIME type to a standard file extension (including leading dot),
     * returning null for generic binary streams (application/octet-stream) or unknown types.
     */
    public static String extensionForMimeType(String mimeType) {
        if (mimeType == null || mimeType.trim().isEmpty()) {
            return null;
        }
        String normalized = normalizeMimeType(mimeType);
        return normalized != null ? MIME_TO_EXT.get(normalized) : null;
    }

    private static String normalizeMimeType(String rawContentType) {
        if (rawContentType == null || rawContentType.trim().isEmpty()) {
            return null;
        }
        String part = rawContentType.trim();
        int semi = part.indexOf(';');
        if (semi >= 0) {
            part = part.substring(0, semi);
        }
        part = part.trim().toLowerCase(Locale.ROOT);
        return part.isEmpty() ? null : part;
    }

    private static String normalizeContentEncoding(String rawEncoding) {
        if (rawEncoding == null || rawEncoding.trim().isEmpty()) {
            return null;
        }
        return rawEncoding.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isNonIdentityEncoding(String normalizedEncoding) {
        return normalizedEncoding != null
                && !normalizedEncoding.isEmpty()
                && !"identity".equals(normalizedEncoding);
    }

    private static boolean isHtmlMime(String normalizedMime) {
        return "text/html".equals(normalizedMime) || "application/xhtml+xml".equals(normalizedMime);
    }

    private static void drainTinyBodyQuietly(HttpURLConnection conn, int maxBytes) {
        try {
            InputStream in = conn.getInputStream();
            if (in != null) {
                try (InputStream stream = in) {
                    byte[] buf = new byte[Math.max(16, maxBytes)];
                    int read = 0;
                    int n;
                    while (read < maxBytes && (n = stream.read(buf, 0, Math.min(buf.length, maxBytes - read))) != -1) {
                        read += n;
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static int findUnquotedChar(String s, char target, int fromIndex) {
        boolean inQuotes = false;
        boolean escaped = false;
        for (int i = fromIndex; i < s.length(); i++) {
            char c = s.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\' && inQuotes) {
                escaped = true;
                continue;
            }
            if (c == '"') {
                inQuotes = !inQuotes;
                continue;
            }
            if (!inQuotes && c == target) {
                return i;
            }
        }
        return -1;
    }

    private static String unquoteParamValue(String val) {
        if (val == null) {
            return "";
        }
        String trimmed = val.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            String inner = trimmed.substring(1, trimmed.length() - 1);
            StringBuilder sb = new StringBuilder(inner.length());
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (c == '\\' && i + 1 < inner.length()) {
                    sb.append(inner.charAt(++i));
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
        return trimmed;
    }

    private static String decodeRfc8187Value(String extValue) {
        if (extValue == null || extValue.isEmpty()) {
            return null;
        }
        int firstQuote = extValue.indexOf('\'');
        if (firstQuote < 0) {
            return percentDecodePreservingPlus(extValue, StandardCharsets.UTF_8);
        }
        int secondQuote = extValue.indexOf('\'', firstQuote + 1);
        if (secondQuote < 0) {
            return percentDecodePreservingPlus(extValue, StandardCharsets.UTF_8);
        }
        String charsetName = extValue.substring(0, firstQuote).trim();
        String encodedPart = extValue.substring(secondQuote + 1);
        Charset charset = StandardCharsets.UTF_8;
        if (!charsetName.isEmpty()) {
            try {
                charset = Charset.forName(charsetName);
            } catch (Exception ignored) {
                charset = StandardCharsets.UTF_8;
            }
        }
        return percentDecodePreservingPlus(encodedPart, charset);
    }

    private static String decodeLegacyFilename(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String current = raw;
        if (current.contains("=?")) {
            current = decodeRfc2047(current);
        }
        if (containsPercentEscape(current)) {
            current = percentDecodeUtf8PreservingPlus(current);
        } else {
            current = recoverIso88591Utf8Mojibake(current);
        }
        return current;
    }

    private static String decodeRfc2047(String input) {
        Matcher m = RFC2047_WORD.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String charsetName = m.group(1);
            String encoding = m.group(2).toUpperCase(Locale.ROOT);
            String encodedText = m.group(3);
            Charset cs = StandardCharsets.UTF_8;
            try {
                cs = Charset.forName(charsetName);
            } catch (Exception ignored) {
            }
            String replacement = m.group(0);
            try {
                if ("B".equals(encoding)) {
                    byte[] decoded = Base64.getDecoder().decode(encodedText);
                    replacement = new String(decoded, cs);
                } else if ("Q".equals(encoding)) {
                    replacement = decodeQuotedPrintableWord(encodedText, cs);
                }
            } catch (Exception ignored) {
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String decodeQuotedPrintableWord(String text, Charset cs) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '_') {
                baos.write(' ');
            } else if (c == '=' && i + 2 < text.length()) {
                int hi = hexDigit(text.charAt(i + 1));
                int lo = hexDigit(text.charAt(i + 2));
                if (hi >= 0 && lo >= 0) {
                    baos.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
                baos.write(c);
            } else {
                baos.write(c & 0xFF);
            }
        }
        return new String(baos.toByteArray(), cs);
    }

    private static String recoverIso88591Utf8Mojibake(String s) {
        boolean hasHighLatin1 = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c > 0xFF) {
                return s; // Already decoded Unicode
            }
            if (c >= 0x80) {
                hasHighLatin1 = true;
            }
        }
        if (!hasHighLatin1) {
            return s;
        }
        byte[] rawBytes = s.getBytes(StandardCharsets.ISO_8859_1);
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(rawBytes)).toString();
        } catch (CharacterCodingException e) {
            return s;
        }
    }

    private static boolean containsPercentEscape(String s) {
        for (int i = 0; i + 2 < s.length(); i++) {
            if (s.charAt(i) == '%' && hexDigit(s.charAt(i + 1)) >= 0 && hexDigit(s.charAt(i + 2)) >= 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Single-pass RFC 3986 percent decoder using UTF-8 that strictly preserves literal '+' characters.
     */
    public static String percentDecodeUtf8PreservingPlus(String s) {
        return percentDecodePreservingPlus(s, StandardCharsets.UTF_8);
    }

    private static String percentDecodePreservingPlus(String s, Charset charset) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = hexDigit(s.charAt(i + 1));
                int lo = hexDigit(s.charAt(i + 2));
                if (hi >= 0 && lo >= 0) {
                    baos.write((hi << 4) | lo);
                    i += 3;
                    continue;
                }
            }
            int cp = s.codePointAt(i);
            int charCount = Character.charCount(cp);
            byte[] encoded = new String(Character.toChars(cp)).getBytes(charset);
            baos.write(encoded, 0, encoded.length);
            i += charCount;
        }
        return new String(baos.toByteArray(), charset);
    }

    private static String extractLastPathSegment(String pathPart) {
        String p = pathPart;
        int schemeIdx = p.indexOf("://");
        if (schemeIdx >= 0) {
            int firstSlash = p.indexOf('/', schemeIdx + 3);
            if (firstSlash < 0) {
                return null; // Only scheme://host without path
            }
            p = p.substring(firstSlash);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        if (p.isEmpty()) {
            return null;
        }
        int lastSlash = p.lastIndexOf('/');
        String seg = lastSlash >= 0 ? p.substring(lastSlash + 1) : p;
        return seg.isEmpty() ? null : seg;
    }

    private static Map<String, String> parseQueryParams(String query) {
        if (query == null || query.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> result = new LinkedHashMap<String, String>();
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = percentDecodeUtf8PreservingPlus(pair.substring(0, eq)).trim().toLowerCase(Locale.ROOT);
                String v = percentDecodeUtf8PreservingPlus(pair.substring(eq + 1)).trim();
                if (!k.isEmpty() && !result.containsKey(k)) {
                    result.put(k, v);
                }
            }
        }
        return result;
    }

    private static boolean hasExtension(String filename) {
        int lastDot = filename.lastIndexOf('.');
        if (lastDot <= 0 || lastDot >= filename.length() - 1) {
            return false;
        }
        int extLen = filename.length() - lastDot - 1;
        if (extLen > 12) {
            return false;
        }
        for (int i = lastDot + 1; i < filename.length(); i++) {
            char c = filename.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String decodeBase64ToHex(String b64) {
        try {
            byte[] decoded = Base64.getDecoder().decode(b64);
            StringBuilder hex = new StringBuilder(decoded.length * 2);
            for (byte b : decoded) {
                int v = b & 0xFF;
                if (v < 16) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(v));
            }
            return hex.toString();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    private static Map<String, String> buildMimeToExtMap() {
        Map<String, String> m = new HashMap<String, String>();
        // Archives & packages
        m.put("application/zip", ".zip");
        m.put("application/x-zip-compressed", ".zip");
        m.put("application/x-7z-compressed", ".7z");
        m.put("application/vnd.rar", ".rar");
        m.put("application/x-rar-compressed", ".rar");
        m.put("application/gzip", ".gz");
        m.put("application/x-gzip", ".gz");
        m.put("application/x-tar", ".tar");
        m.put("application/x-bzip2", ".bz2");
        m.put("application/x-xz", ".xz");
        m.put("application/zstd", ".zst");
        // Installers & disk images
        m.put("application/x-iso9660-image", ".iso");
        m.put("application/x-msdownload", ".exe");
        m.put("application/vnd.microsoft.portable-executable", ".exe");
        m.put("application/x-msi", ".msi");
        m.put("application/x-apple-diskimage", ".dmg");
        m.put("application/vnd.android.package-archive", ".apk");
        m.put("application/vnd.debian.binary-package", ".deb");
        m.put("application/x-rpm", ".rpm");
        m.put("application/java-archive", ".jar");
        // Documents & data
        m.put("application/pdf", ".pdf");
        m.put("application/msword", ".doc");
        m.put("application/vnd.openxmlformats-officedocument.wordprocessingml.document", ".docx");
        m.put("application/vnd.ms-excel", ".xls");
        m.put("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", ".xlsx");
        m.put("application/vnd.ms-powerpoint", ".ppt");
        m.put("application/vnd.openxmlformats-officedocument.presentationml.presentation", ".pptx");
        m.put("application/epub+zip", ".epub");
        m.put("application/json", ".json");
        m.put("application/xml", ".xml");
        m.put("text/xml", ".xml");
        m.put("text/plain", ".txt");
        m.put("text/csv", ".csv");
        m.put("text/markdown", ".md");
        m.put("text/html", ".html");
        m.put("application/xhtml+xml", ".xhtml");
        m.put("text/css", ".css");
        m.put("text/javascript", ".js");
        m.put("application/javascript", ".js");
        m.put("application/wasm", ".wasm");
        // BitTorrent
        m.put("application/x-bittorrent", ".torrent");
        // Video
        m.put("video/mp4", ".mp4");
        m.put("video/x-matroska", ".mkv");
        m.put("video/webm", ".webm");
        m.put("video/quicktime", ".mov");
        m.put("video/x-msvideo", ".avi");
        m.put("video/x-flv", ".flv");
        m.put("video/mp2t", ".ts");
        // Audio
        m.put("audio/mpeg", ".mp3");
        m.put("audio/mp4", ".m4a");
        m.put("audio/aac", ".aac");
        m.put("audio/flac", ".flac");
        m.put("audio/ogg", ".ogg");
        m.put("audio/opus", ".opus");
        m.put("audio/wav", ".wav");
        m.put("audio/x-wav", ".wav");
        m.put("audio/webm", ".weba");
        // Images
        m.put("image/jpeg", ".jpg");
        m.put("image/png", ".png");
        m.put("image/gif", ".gif");
        m.put("image/webp", ".webp");
        m.put("image/avif", ".avif");
        m.put("image/svg+xml", ".svg");
        m.put("image/bmp", ".bmp");
        m.put("image/x-icon", ".ico");
        m.put("image/vnd.microsoft.icon", ".ico");
        m.put("image/tiff", ".tiff");
        // Fonts
        m.put("font/ttf", ".ttf");
        m.put("font/otf", ".otf");
        m.put("font/woff", ".woff");
        m.put("font/woff2", ".woff2");
        return Collections.unmodifiableMap(m);
    }

    public static final class ContentDispositionInfo {
        private final String dispositionType;
        private final boolean attachment;
        private final String filename;
        private final boolean fromExtendedParam;

        public ContentDispositionInfo(String dispositionType,
                                      boolean attachment,
                                      String filename,
                                      boolean fromExtendedParam) {
            this.dispositionType = dispositionType;
            this.attachment = attachment;
            this.filename = filename;
            this.fromExtendedParam = fromExtendedParam;
        }

        public String getDispositionType() {
            return dispositionType;
        }

        public boolean isAttachment() {
            return attachment;
        }

        public String getFilename() {
            return filename;
        }

        public boolean isFromExtendedParam() {
            return fromExtendedParam;
        }
    }

    public static final class ContentRangeInfo {
        private final long start;
        private final long end;
        private final long totalLength;
        private final boolean unsatisfied;

        public ContentRangeInfo(long start, long end, long totalLength, boolean unsatisfied) {
            this.start = start;
            this.end = end;
            this.totalLength = totalLength;
            this.unsatisfied = unsatisfied;
        }

        public long getStart() {
            return start;
        }

        public long getEnd() {
            return end;
        }

        public long getTotalLength() {
            return totalLength;
        }

        public boolean isUnsatisfied() {
            return unsatisfied;
        }
    }

    private static final class FilenameCandidate {
        final String filename;
        final DirectFileMetadata.FilenameSource source;

        FilenameCandidate(String filename, DirectFileMetadata.FilenameSource source) {
            this.filename = filename;
            this.source = source;
        }
    }

    private static final class UrlFilenameCandidate {
        final String filename;
        final DirectFileMetadata.FilenameSource source;

        UrlFilenameCandidate(String filename, DirectFileMetadata.FilenameSource source) {
            this.filename = filename;
            this.source = source;
        }
    }
}
