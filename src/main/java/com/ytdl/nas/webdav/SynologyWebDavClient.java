package com.ytdl.nas.webdav;

import com.ytdl.download.DownloadCancelledException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.download.TokenBucketRateLimiter;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasDownloadSpec;
import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.NasTransferProgressListener;
import com.ytdl.nas.SynologyPathUtil;
import com.ytdl.nas.dsm.SynologyFileStationClient;
import com.ytdl.nas.security.NasHttpFactory;
import com.ytdl.nas.security.NasSecretStore;
import com.ytdl.nas.security.NasTlsException;
import com.ytdl.nas.security.NasTlsManager;
import com.ytdl.util.FilenameSanitizer;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Zero-dependency Synology WebDAV Server client built on JDK 21 {@link HttpClient} (locked to
 * {@code HTTP_1_1}, {@code Redirect.NEVER}, isolated proxy, and TOFU TLS).
 * <ul>
 *   <li>{@code PROPFIND} directory listing with strict XXE-hardened DOM XML parsing</li>
 *   <li>{@code MKCOL} recursive directory creation</li>
 *   <li>Fixed-length streaming {@code PUT} upload (128 KB chunks, zero heap buffering, rate-limit
 *       &amp; cancel-aware)</li>
 *   <li>{@code Range GET} download spec compatible with {@code DirectFileService}</li>
 * </ul>
 */
public final class SynologyWebDavClient {

    private static final String DAV_NS = "DAV:";
    private static final int STREAM_CHUNK_BYTES = 128 * 1024; // 128 KB
    private static final long PROGRESS_THROTTLE_MS = 50L;

    private static final String PROPFIND_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                    + "<D:propfind xmlns:D=\"DAV:\">"
                    + "<D:prop>"
                    + "<D:displayname/>"
                    + "<D:resourcetype/>"
                    + "<D:getcontentlength/>"
                    + "<D:getlastmodified/>"
                    + "<D:getetag/>"
                    + "<D:getcontenttype/>"
                    + "</D:prop>"
                    + "</D:propfind>";

    private static final String[] COMPOUND_EXTENSIONS = {
            ".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tar.lz4", ".user.js", ".d.ts"
    };

    private final NasSecretStore secretStore;

    public SynologyWebDavClient() {
        this(new NasSecretStore());
    }

    public SynologyWebDavClient(NasSecretStore secretStore) {
        this.secretStore = secretStore != null ? secretStore : new NasSecretStore();
    }

    /**
     * Tests connectivity and authentication against Synology WebDAV Server using {@code PROPFIND Depth: 0}.
     */
    public void testConnection(NasConfig config, String passwordOverride) throws IOException {
        HttpClient client = NasHttpFactory.createWebDavHttpClient(config, NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS);
        URI target = buildTargetUri(config, "/", true);
        HttpRequest req = HttpRequest.newBuilder(target)
                .timeout(Duration.ofMillis(NasHttpFactory.DEFAULT_API_READ_TIMEOUT_MS))
                .header("Authorization", buildBasicAuthHeader(config, passwordOverride))
                .header("Depth", "0")
                .header("Content-Type", "application/xml; charset=utf-8")
                .method("PROPFIND", HttpRequest.BodyPublishers.ofString(PROPFIND_BODY, StandardCharsets.UTF_8))
                .build();

        HttpResponse<byte[]> resp = sendWrapped(client, req);
        int status = resp.statusCode();
        if (status == 401 || status == 403) {
            throw new IOException("WebDAV 认证失败 (HTTP " + status
                    + ")。提示：群晖 WebDAV 不支持开启 2FA 的账号直接登录，请改用 DSM API 协议或在群晖新建非 2FA 子账号。");
        }
        if (status != 207 && (status < 200 || status >= 300)) {
            throw new IOException("WebDAV 连接测试失败 (HTTP " + status + ")");
        }
        // Validate XML is safe and parseable (also blocks XXE)
        parseMultiStatusXml(resp.body(), config.getWebdavBasePath(), "/");
    }

    /**
     * Lists files and folders in {@code remoteDir} via {@code PROPFIND Depth: 1}.
     */
    public List<NasRemoteEntry> listDirectory(NasConfig config,
                                              String passwordOverride,
                                              String remoteDir) throws IOException {
        String normDir = SynologyPathUtil.toFileStationPath(remoteDir);
        HttpClient client = NasHttpFactory.createWebDavHttpClient(config, NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS);
        URI target = buildTargetUri(config, normDir, true);
        HttpRequest req = HttpRequest.newBuilder(target)
                .timeout(Duration.ofMillis(NasHttpFactory.DEFAULT_API_READ_TIMEOUT_MS))
                .header("Authorization", buildBasicAuthHeader(config, passwordOverride))
                .header("Depth", "1")
                .header("Content-Type", "application/xml; charset=utf-8")
                .method("PROPFIND", HttpRequest.BodyPublishers.ofString(PROPFIND_BODY, StandardCharsets.UTF_8))
                .build();

        HttpResponse<byte[]> resp = sendWrapped(client, req);
        int status = resp.statusCode();
        if (status == 401 || status == 403) {
            throw new IOException("WebDAV 权限不足或认证失败 (HTTP " + status + ")");
        }
        if (status == 404) {
            throw new IOException("WebDAV 远端目录不存在: " + normDir);
        }
        if (status != 207 && (status < 200 || status >= 300)) {
            throw new IOException("WebDAV PROPFIND 失败 (HTTP " + status + ")");
        }
        return parseMultiStatusXml(resp.body(), config.getWebdavBasePath(), normDir);
    }

    /**
     * Creates a remote WebDAV directory via {@code MKCOL}, optionally creating missing parent segments.
     */
    public void createDirectory(NasConfig config,
                                String passwordOverride,
                                String remoteDir,
                                boolean createParents) throws IOException {
        String normDir = SynologyPathUtil.toFileStationPath(remoteDir);
        if ("/".equals(normDir)) {
            return;
        }
        HttpClient client = NasHttpFactory.createWebDavHttpClient(config, NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS);
        String authHeader = buildBasicAuthHeader(config, passwordOverride);

        if (createParents) {
            String[] segments = normDir.substring(1).split("/");
            StringBuilder acc = new StringBuilder();
            for (String seg : segments) {
                if (seg.isEmpty()) {
                    continue;
                }
                acc.append('/').append(seg);
                mkcolSingle(client, config, authHeader, acc.toString(), true);
            }
        } else {
            mkcolSingle(client, config, authHeader, normDir, false);
        }
    }

    private void mkcolSingle(HttpClient client,
                             NasConfig config,
                             String authHeader,
                             String dirPath,
                             boolean ignoreAlreadyExists) throws IOException {
        URI target = buildTargetUri(config, dirPath, true);
        HttpRequest req = HttpRequest.newBuilder(target)
                .timeout(Duration.ofMillis(NasHttpFactory.DEFAULT_API_READ_TIMEOUT_MS))
                .header("Authorization", authHeader)
                .method("MKCOL", HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<byte[]> resp = sendWrapped(client, req);
        int status = resp.statusCode();
        if (status == 201 || status == 200 || status == 204) {
            return;
        }
        if (ignoreAlreadyExists && (status == 405 || status == 301 || status == 409)) {
            return;
        }
        throw new IOException("WebDAV MKCOL failed for " + dirPath + " (HTTP " + status + ")");
    }

    /**
     * Uploads a local file via fixed-length streaming HTTP {@code PUT} (128 KB chunks, zero heap
     * buffering). Supports {@code OVERWRITE}, {@code SKIP}, and {@code AUTO_RENAME}.
     */
    public SynologyFileStationClient.UploadResult uploadFile(NasConfig config,
                                                             String passwordOverride,
                                                             Path localFile,
                                                             String remoteDir,
                                                             String remoteFileName,
                                                             NasConfig.RemoteConflictPolicy conflictPolicy,
                                                             DownloadControl control,
                                                             NasTransferProgressListener progressListener) throws IOException {
        if (localFile == null || !Files.isRegularFile(localFile)) {
            throw new IOException("Local file does not exist: " + localFile);
        }
        String normDir = SynologyPathUtil.toFileStationPath(remoteDir);
        NasConfig.RemoteConflictPolicy policy = conflictPolicy != null
                ? conflictPolicy
                : (config != null ? config.getConflictPolicy() : NasConfig.RemoteConflictPolicy.AUTO_RENAME);

        String baseName = (remoteFileName != null && !remoteFileName.trim().isEmpty())
                ? remoteFileName.trim() : localFile.getFileName().toString();
        int byteLimit = (config != null && config.isSynologyEncryptedMode())
                ? FilenameSanitizer.MAX_SYNOLOGY_ECRYPTFS_BYTES
                : FilenameSanitizer.MAX_UTF8_COMPONENT_BYTES;
        String safeName = FilenameSanitizer.sanitizePreservingExtension(baseName, null, "file", false, byteLimit);
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;

        // Ensure remote parent directory exists
        if (!"/".equals(normDir)) {
            createDirectory(config, passwordOverride, normDir, true);
        }

        // Resolve conflict policy
        String resolvedName = safeName;
        if (policy != NasConfig.RemoteConflictPolicy.OVERWRITE) {
            Set<String> existing = listNamesBestEffort(config, passwordOverride, normDir);
            if (policy == NasConfig.RemoteConflictPolicy.SKIP) {
                if (existing.contains(safeName.toLowerCase(Locale.ROOT))) {
                    return new SynologyFileStationClient.UploadResult(
                            SynologyPathUtil.joinPath(normDir, safeName), 0L, true);
                }
            } else {
                resolvedName = pickNonConflictingName(safeName, existing);
            }
        }

        String remotePath = SynologyPathUtil.joinPath(normDir, resolvedName);
        long fileSize = Files.size(localFile);
        TokenBucketRateLimiter rateLimiter = (config != null && config.getUploadRateLimitKBps() > 0)
                ? new TokenBucketRateLimiter(config.getUploadRateLimitKBps() * 1024L)
                : null;

        HttpClient client = NasHttpFactory.createWebDavHttpClient(config, NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS);
        URI target = buildTargetUri(config, remotePath, false);
        String authHeader = buildBasicAuthHeader(config, passwordOverride);

        ExecutorService streamExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "ytdl-webdav-put-stream");
            t.setDaemon(true);
            return t;
        });

        try {
            FileStreamingPublisher publisher = new FileStreamingPublisher(
                    localFile, fileSize, rateLimiter, ctrl, progressListener, streamExec);
            HttpRequest.BodyPublisher bodyPublisher = (fileSize == 0L)
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.fromPublisher(publisher, fileSize);

            HttpRequest req = HttpRequest.newBuilder(target)
                    .timeout(Duration.ofMillis(NasHttpFactory.DEFAULT_UPLOAD_READ_TIMEOUT_MS))
                    .header("Authorization", authHeader)
                    .header("Content-Type", "application/octet-stream")
                    .PUT(bodyPublisher)
                    .build();

            HttpResponse<byte[]> resp = sendWrapped(client, req);
            if (ctrl.isCancelled()) {
                throw new DownloadCancelledException("WebDAV upload cancelled");
            }
            if (ctrl.isPaused()) {
                throw new DownloadPausedException("WebDAV upload paused");
            }
            int status = resp.statusCode();
            if (status < 200 || status >= 300) {
                throw new IOException("WebDAV PUT failed for " + remotePath + " (HTTP " + status + ")");
            }
            if (progressListener != null) {
                progressListener.onProgress(fileSize, fileSize, publisher.getLastSpeedBps());
            }
            return new SynologyFileStationClient.UploadResult(remotePath, fileSize, false);
        } finally {
            streamExec.shutdownNow();
        }
    }

    /**
     * Builds a {@link NasDownloadSpec} for WebDAV {@code Range GET} compatible with {@code DirectFileService}.
     */
    public NasDownloadSpec buildDownloadSpec(NasConfig config,
                                             String passwordOverride,
                                             String remoteFilePath) throws IOException {
        String normPath = SynologyPathUtil.toFileStationPath(remoteFilePath);
        if ("/".equals(normPath)) {
            throw new IOException("Cannot download root directory '/'");
        }
        URI target = buildTargetUri(config, normPath, false);
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Authorization", buildBasicAuthHeader(config, passwordOverride));
        return new NasDownloadSpec(target.toString(), headers, SynologyPathUtil.fileName(normPath), normPath, false);
    }

    /**
     * XXE-hardened WebDAV {@code 207 Multi-Status} XML parser. Exposed package-private for direct
     * XXE security testing.
     */
    static List<NasRemoteEntry> parseMultiStatusXml(byte[] xmlBytes,
                                                    String webdavBasePath,
                                                    String requestedDir) throws IOException {
        if (xmlBytes == null || xmlBytes.length == 0) {
            return Collections.emptyList();
        }
        Document doc = parseXmlSafely(xmlBytes);
        String normBase = SynologyPathUtil.toFileStationPath(webdavBasePath);
        String normRequested = SynologyPathUtil.toFileStationPath(requestedDir);

        NodeList responses = doc.getElementsByTagNameNS(DAV_NS, "response");
        if (responses.getLength() == 0) {
            responses = doc.getElementsByTagName("response");
        }

        List<NasRemoteEntry> result = new ArrayList<NasRemoteEntry>();
        for (int i = 0; i < responses.getLength(); i++) {
            Node node = responses.item(i);
            if (!(node instanceof Element)) {
                continue;
            }
            Element respEl = (Element) node;
            String rawHref = getFirstChildText(respEl, "href");
            if (rawHref.isEmpty()) {
                continue;
            }
            String decodedPath = extractNormalizedPathFromHref(rawHref, normBase);
            if (decodedPath.equals(normRequested)) {
                continue; // Skip self directory entry returned by PROPFIND Depth: 1
            }

            Element propEl = findOkPropElement(respEl);
            boolean isDir = hasCollectionResourceType(propEl) || rawHref.endsWith("/");
            String displayName = propEl != null ? getFirstChildText(propEl, "displayname") : "";
            String name = !displayName.isEmpty() ? displayName : SynologyPathUtil.fileName(decodedPath);
            if (name.isEmpty() || FilenameSanitizer.isSynologySystemEntry(name)) {
                continue;
            }

            long size = parseLongSafe(propEl != null ? getFirstChildText(propEl, "getcontentlength") : "");
            long mtimeMs = parseHttpDateSafe(propEl != null ? getFirstChildText(propEl, "getlastmodified") : "");
            String etag = propEl != null ? getFirstChildText(propEl, "getetag") : "";
            String contentType = propEl != null ? getFirstChildText(propEl, "getcontenttype") : "";

            result.add(new NasRemoteEntry(
                    name, decodedPath, isDir, "/".equals(normRequested) && isDir,
                    size, mtimeMs, etag, contentType));
        }
        return result;
    }

    static Document parseXmlSafely(byte[] xmlBytes) throws IOException {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            dbf.setExpandEntityReferences(false);
            dbf.setXIncludeAware(false);
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");

            DocumentBuilder builder = dbf.newDocumentBuilder();
            return builder.parse(new ByteArrayInputStream(xmlBytes));
        } catch (Exception e) {
            throw new IOException("Failed to parse WebDAV XML response (possible malformed or unsafe XML): "
                    + e.getMessage(), e);
        }
    }

    private static String extractNormalizedPathFromHref(String rawHref, String normBasePath) {
        String pathPart = rawHref.trim();
        try {
            if (pathPart.startsWith("http://") || pathPart.startsWith("https://")) {
                URI u = URI.create(pathPart);
                pathPart = u.getRawPath() != null ? u.getRawPath() : "/";
            }
        } catch (Exception ignored) {
        }
        String decoded = SynologyPathUtil.toFileStationPath(SynologyPathUtil.decodePath(pathPart));
        if (!"/".equals(normBasePath)) {
            if (decoded.equals(normBasePath)) {
                return "/";
            }
            if (decoded.startsWith(normBasePath + "/")) {
                return decoded.substring(normBasePath.length());
            }
        }
        return decoded;
    }

    private static Element findOkPropElement(Element respEl) {
        NodeList propstats = respEl.getElementsByTagNameNS(DAV_NS, "propstat");
        if (propstats.getLength() == 0) {
            propstats = respEl.getElementsByTagName("propstat");
        }
        Element fallback = null;
        for (int i = 0; i < propstats.getLength(); i++) {
            Node ps = propstats.item(i);
            if (!(ps instanceof Element)) {
                continue;
            }
            Element psEl = (Element) ps;
            Element prop = getFirstChildElement(psEl, "prop");
            if (prop == null) {
                continue;
            }
            if (fallback == null) {
                fallback = prop;
            }
            String status = getFirstChildText(psEl, "status");
            if (status.contains(" 200 ")) {
                return prop;
            }
        }
        return fallback;
    }

    private static boolean hasCollectionResourceType(Element propEl) {
        if (propEl == null) {
            return false;
        }
        Element rt = getFirstChildElement(propEl, "resourcetype");
        if (rt == null) {
            return false;
        }
        return getFirstChildElement(rt, "collection") != null;
    }

    private static Element getFirstChildElement(Element parent, String localName) {
        NodeList nl = parent.getElementsByTagNameNS(DAV_NS, localName);
        if (nl.getLength() > 0 && nl.item(0) instanceof Element) {
            return (Element) nl.item(0);
        }
        nl = parent.getElementsByTagName(localName);
        if (nl.getLength() > 0 && nl.item(0) instanceof Element) {
            return (Element) nl.item(0);
        }
        // Fallback for arbitrary namespace prefixes
        Node child = parent.getFirstChild();
        while (child != null) {
            if (child instanceof Element && localName.equals(child.getLocalName())) {
                return (Element) child;
            }
            child = child.getNextSibling();
        }
        return null;
    }

    private static String getFirstChildText(Element parent, String localName) {
        Element el = getFirstChildElement(parent, localName);
        return (el != null && el.getTextContent() != null) ? el.getTextContent().trim() : "";
    }

    private static long parseLongSafe(String raw) {
        if (raw == null || raw.isEmpty()) {
            return 0L;
        }
        try {
            return Math.max(0L, Long.parseLong(raw.trim()));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static long parseHttpDateSafe(String raw) {
        if (raw == null || raw.isEmpty()) {
            return 0L;
        }
        try {
            return ZonedDateTime.parse(raw.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private URI buildTargetUri(NasConfig config, String remotePath, boolean trailingSlash) throws IOException {
        URI base = NasHttpFactory.buildWebDavBaseUri(config);
        String encodedPath = SynologyPathUtil.toEncodedWebDavPath(
                config != null ? config.getWebdavBasePath() : "/",
                remotePath,
                trailingSlash);
        return URI.create(base.toString() + encodedPath);
    }

    private String buildBasicAuthHeader(NasConfig config, String passwordOverride) throws IOException {
        String user = config != null && config.getUsername() != null ? config.getUsername().trim() : "";
        String password = resolveWebDavPassword(config, passwordOverride);
        String token = Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        return "Basic " + token;
    }

    private String resolveWebDavPassword(NasConfig config, String passwordOverride) throws IOException {
        if (passwordOverride != null && !passwordOverride.isEmpty()) {
            return passwordOverride;
        }
        String envPwd = System.getenv("YTDL_NAS_PASSWORD");
        if (envPwd != null && !envPwd.isEmpty()) {
            return envPwd;
        }
        if (config != null) {
            if (config.getEncryptedWebdavSecret() != null && !config.getEncryptedWebdavSecret().trim().isEmpty()) {
                return secretStore.decrypt(config.getEncryptedWebdavSecret());
            }
            if (config.getEncryptedSecret() != null && !config.getEncryptedSecret().trim().isEmpty()) {
                return secretStore.decrypt(config.getEncryptedSecret());
            }
        }
        return "";
    }

    private Set<String> listNamesBestEffort(NasConfig config, String passwordOverride, String remoteDir) {
        Set<String> names = new HashSet<String>();
        try {
            for (NasRemoteEntry e : listDirectory(config, passwordOverride, remoteDir)) {
                if (e.getName() != null) {
                    names.add(e.getName().toLowerCase(Locale.ROOT));
                }
            }
        } catch (IOException ignored) {
        }
        return names;
    }

    private static String pickNonConflictingName(String fileName, Set<String> existingLowerNames) {
        if (existingLowerNames == null || !existingLowerNames.contains(fileName.toLowerCase(Locale.ROOT))) {
            return fileName;
        }
        String ext = extractExtension(fileName);
        String stem = fileName.substring(0, fileName.length() - ext.length());
        for (int i = 1; i <= 9999; i++) {
            String candidate = stem + " (" + i + ")" + ext;
            if (!existingLowerNames.contains(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
        return stem + "_" + System.currentTimeMillis() + ext;
    }

    private static String extractExtension(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ce : COMPOUND_EXTENSIONS) {
            if (lower.endsWith(ce) && name.length() > ce.length()) {
                return name.substring(name.length() - ce.length());
            }
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            return name.substring(dot);
        }
        return "";
    }

    private static HttpResponse<byte[]> sendWrapped(HttpClient client, HttpRequest req) throws IOException {
        try {
            return client.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("WebDAV request interrupted", ie);
        } catch (IOException e) {
            NasTlsException tls = NasTlsManager.unwrapTlsException(e);
            if (tls != null) {
                throw tls;
            }
            throw e;
        }
    }

    /**
     * Demand-driven Reactive Streams publisher that streams a local file in 128 KB chunks with
     * zero full-file heap buffering, honoring {@link DownloadControl} and {@link TokenBucketRateLimiter}.
     */
    private static final class FileStreamingPublisher implements Flow.Publisher<ByteBuffer> {
        private final Path file;
        private final long totalBytes;
        private final TokenBucketRateLimiter rateLimiter;
        private final DownloadControl control;
        private final NasTransferProgressListener listener;
        private final ExecutorService executor;
        private volatile double lastSpeedBps;

        FileStreamingPublisher(Path file,
                               long totalBytes,
                               TokenBucketRateLimiter rateLimiter,
                               DownloadControl control,
                               NasTransferProgressListener listener,
                               ExecutorService executor) {
            this.file = file;
            this.totalBytes = totalBytes;
            this.rateLimiter = rateLimiter;
            this.control = control;
            this.listener = listener;
            this.executor = executor;
        }

        double getLastSpeedBps() {
            return lastSpeedBps;
        }

        @Override
        public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
            subscriber.onSubscribe(new FileSubscription(subscriber));
        }

        private final class FileSubscription implements Flow.Subscription {
            private final Flow.Subscriber<? super ByteBuffer> subscriber;
            private final AtomicBoolean cancelled = new AtomicBoolean(false);
            private final AtomicBoolean finished = new AtomicBoolean(false);
            private final AtomicBoolean draining = new AtomicBoolean(false);
            private final AtomicLong demand = new AtomicLong(0L);
            private InputStream inputStream;
            private long sentBytes = 0L;
            private long lastProgressMs = 0L;
            private long lastTickBytes = 0L;
            private long lastTickMs = System.currentTimeMillis();

            FileSubscription(Flow.Subscriber<? super ByteBuffer> subscriber) {
                this.subscriber = subscriber;
            }

            @Override
            public void request(long n) {
                if (n <= 0L) {
                    fail(new IllegalArgumentException("Demand must be positive"));
                    return;
                }
                if (cancelled.get() || finished.get()) {
                    return;
                }
                demand.accumulateAndGet(n, (curr, add) -> {
                    long sum = curr + add;
                    return sum < 0L ? Long.MAX_VALUE : sum;
                });
                scheduleDrain();
            }

            @Override
            public void cancel() {
                cancelled.set(true);
                closeQuietly();
            }

            private void scheduleDrain() {
                if (draining.compareAndSet(false, true)) {
                    executor.execute(this::drain);
                }
            }

            private void drain() {
                try {
                    if (inputStream == null && !cancelled.get() && !finished.get()) {
                        inputStream = Files.newInputStream(file);
                    }
                    while (!cancelled.get() && !finished.get() && demand.get() > 0L) {
                        if (control != null && control.isCancelled()) {
                            fail(new DownloadCancelledException("WebDAV upload cancelled"));
                            return;
                        }
                        if (control != null && control.isPaused()) {
                            fail(new DownloadPausedException("WebDAV upload paused"));
                            return;
                        }
                        byte[] buf = new byte[STREAM_CHUNK_BYTES];
                        int read = inputStream.read(buf);
                        if (read == -1) {
                            finished.set(true);
                            closeQuietly();
                            subscriber.onComplete();
                            return;
                        }
                        if (rateLimiter != null) {
                            rateLimiter.acquire(read, control);
                        }
                        demand.decrementAndGet();
                        sentBytes += read;
                        subscriber.onNext(ByteBuffer.wrap(buf, 0, read));

                        if (listener != null) {
                            long now = System.currentTimeMillis();
                            if (now - lastProgressMs >= PROGRESS_THROTTLE_MS || sentBytes >= totalBytes) {
                                long dt = Math.max(1L, now - lastTickMs);
                                double inst = ((sentBytes - lastTickBytes) * 1000.0) / dt;
                                lastSpeedBps = lastSpeedBps <= 0.0 ? inst : (0.3 * inst + 0.7 * lastSpeedBps);
                                lastTickBytes = sentBytes;
                                lastTickMs = now;
                                lastProgressMs = now;
                                listener.onProgress(sentBytes, totalBytes, lastSpeedBps);
                            }
                        }
                    }
                } catch (Throwable t) {
                    fail(t);
                } finally {
                    draining.set(false);
                    if (!cancelled.get() && !finished.get() && demand.get() > 0L) {
                        scheduleDrain();
                    }
                }
            }

            private void fail(Throwable t) {
                if (finished.compareAndSet(false, true)) {
                    closeQuietly();
                    subscriber.onError(t);
                }
            }

            private void closeQuietly() {
                InputStream is = inputStream;
                inputStream = null;
                if (is != null) {
                    try {
                        is.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }
}
