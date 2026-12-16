package com.ytdl.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.cli.CliParser;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks GitHub Releases for newer versions of the application using {@link HttpHelper},
 * automatically inheriting the user's configured proxy mode.
 */
public final class UpdateChecker {

    public static final String REPO_OWNER = "ilovemiaomiao8-svg";
    public static final String REPO_NAME = "youtube-downloader";
    public static final String RELEASES_PAGE_URL =
            "https://github.com/" + REPO_OWNER + "/" + REPO_NAME + "/releases";
    public static final String DEFAULT_LATEST_API_URL =
            "https://api.github.com/repos/" + REPO_OWNER + "/" + REPO_NAME + "/releases/latest";
    /**
     * Non-API web endpoint that 302-redirects to {@code /releases/tag/<tag>}; not subject to the
     * 60 req/h unauthenticated REST API rate limit, so it is used as a fallback on HTTP 403/429.
     */
    public static final String DEFAULT_LATEST_WEB_URL = RELEASES_PAGE_URL + "/latest";
    private static final Pattern RELEASE_TAG_PATH_PATTERN = Pattern.compile("/releases/tag/([^/?#]+)/?$");

    private static final int CONNECT_TIMEOUT_MS = 8_000;
    private static final int READ_TIMEOUT_MS = 10_000;
    private static final Pattern VERSION_CORE_PATTERN = Pattern.compile("^v?(\\d+(?:\\.\\d+)*)(?:-([A-Za-z0-9.-]+))?(?:\\+.*)?$");
    private static final Pattern SHA256_DIGEST_PATTERN = Pattern.compile("(?i)^sha256:([0-9a-f]{64})$");

    private final HttpHelper http;
    private final String latestApiUrl;
    private final String latestWebUrl;
    private final boolean enforceTrustedGithubDownloadHost;

    public UpdateChecker(ProxyConfig proxyConfig) {
        this(new HttpHelper(proxyConfig, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS), DEFAULT_LATEST_API_URL, true);
    }

    public UpdateChecker(HttpHelper http) {
        this(http, DEFAULT_LATEST_API_URL, true);
    }

    /**
     * Package/test constructor allowing custom API endpoints (such as local mock HTTP servers).
     */
    public UpdateChecker(HttpHelper http, String latestApiUrl, boolean enforceTrustedGithubDownloadHost) {
        this(http, latestApiUrl, DEFAULT_LATEST_WEB_URL, enforceTrustedGithubDownloadHost);
    }

    /**
     * Package/test constructor allowing custom API and web-fallback endpoints.
     */
    public UpdateChecker(HttpHelper http,
                         String latestApiUrl,
                         String latestWebUrl,
                         boolean enforceTrustedGithubDownloadHost) {
        this.latestWebUrl = (latestWebUrl != null && !latestWebUrl.trim().isEmpty())
                ? latestWebUrl.trim() : DEFAULT_LATEST_WEB_URL;
        this.http = http != null ? http : new HttpHelper(ProxyConfig.direct(), CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        this.latestApiUrl = (latestApiUrl != null && !latestApiUrl.trim().isEmpty())
                ? latestApiUrl.trim() : DEFAULT_LATEST_API_URL;
        this.enforceTrustedGithubDownloadHost = enforceTrustedGithubDownloadHost;
    }

    /**
     * Queries GitHub Releases for the latest stable release and compares it against {@code CliParser.APP_VERSION}.
     */
    public UpdateInfo checkLatest() throws IOException {
        return checkLatest(CliParser.APP_VERSION);
    }

    /**
     * Queries GitHub Releases for the latest stable release and compares it against {@code currentVersion}.
     */
    public UpdateInfo checkLatest(String currentVersion) throws IOException {
        String safeCurrent = normalizeVersion(currentVersion);
        if (safeCurrent.isEmpty()) {
            safeCurrent = CliParser.APP_VERSION;
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/vnd.github+json");
        headers.put("X-GitHub-Api-Version", "2022-11-28");
        headers.put("User-Agent", REPO_NAME + "/" + safeCurrent);

        HttpHelper.HttpResponse resp = http.get(latestApiUrl, headers);
        int code = resp.getStatusCode();

        // 404 on /releases/latest means the repository has no published Release yet
        if (code == 404) {
            return UpdateInfo.builder()
                    .currentVersion(safeCurrent)
                    .latestVersion(safeCurrent)
                    .releasePageUrl(RELEASES_PAGE_URL)
                    .updateAvailable(false)
                    .noReleasePublished(true)
                    .build();
        }
        if (code == 403 || code == 429) {
            // REST API rate-limited: fall back to the web redirect, which has no such quota
            try {
                return checkViaWebRedirect(safeCurrent);
            } catch (IOException fallbackError) {
                throw new IOException("GitHub API rate limit reached (HTTP " + code
                        + "); web fallback also failed: " + fallbackError.getMessage(), fallbackError);
            }
        }
        if (code < 200 || code >= 300) {
            throw new IOException("Update check failed with HTTP " + code);
        }

        return parseReleaseJson(resp.getBody(), safeCurrent, enforceTrustedGithubDownloadHost);
    }

    /**
     * Determines the latest release tag by following {@code github.com/<owner>/<repo>/releases/latest},
     * which redirects to {@code /releases/tag/<tag>} (or to {@code /releases} when nothing is published).
     * Only version info is available this way, so no direct asset download is offered; the user is
     * pointed to the release page instead.
     */
    UpdateInfo checkViaWebRedirect(String safeCurrent) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "text/html");
        headers.put("User-Agent", REPO_NAME + "/" + safeCurrent);

        String finalUrl;
        int status;
        try (HttpHelper.OpenedConnection opened = http.openRequest("HEAD", latestWebUrl, headers)) {
            finalUrl = opened.getFinalUrl();
            status = opened.getStatusCode();
        }
        if (status == 404) {
            throw new IOException("Release page not found (HTTP 404)");
        }
        if (status < 200 || status >= 300) {
            throw new IOException("Release page returned HTTP " + status);
        }
        if (enforceTrustedGithubDownloadHost && !isTrustedReleaseUrl(finalUrl)) {
            throw new IOException("Release page redirected to untrusted host: " + finalUrl);
        }

        String tag = extractTagFromReleaseUrl(finalUrl);
        if (tag.isEmpty()) {
            // /releases/latest redirects to /releases when no Release has been published yet
            return UpdateInfo.builder()
                    .currentVersion(safeCurrent)
                    .latestVersion(safeCurrent)
                    .releasePageUrl(RELEASES_PAGE_URL)
                    .updateAvailable(false)
                    .noReleasePublished(true)
                    .build();
        }
        String latestVersion = normalizeVersion(tag);
        if (latestVersion.isEmpty()) {
            throw new IOException("Could not determine latest version from " + finalUrl);
        }
        // /releases/latest never points at drafts or pre-releases
        boolean newer = compareVersions(latestVersion, safeCurrent) > 0;
        return UpdateInfo.builder()
                .currentVersion(safeCurrent)
                .latestVersion(latestVersion)
                .releaseTag(tag)
                .releaseName(tag)
                .releasePageUrl(enforceTrustedGithubDownloadHost ? finalUrl : RELEASES_PAGE_URL)
                .updateAvailable(newer)
                .noReleasePublished(false)
                .build();
    }

    static String extractTagFromReleaseUrl(String url) {
        if (url == null) {
            return "";
        }
        String path;
        try {
            path = URI.create(url.trim()).getRawPath();
        } catch (Exception e) {
            return "";
        }
        if (path == null) {
            return "";
        }
        Matcher m = RELEASE_TAG_PATH_PATTERN.matcher(path);
        if (!m.find()) {
            return "";
        }
        try {
            return URLDecoder.decode(m.group(1).replace("+", "%2B"), "UTF-8").trim();
        } catch (Exception e) {
            return m.group(1).trim();
        }
    }

    static UpdateInfo parseReleaseJson(String jsonBody,
                                       String currentVersion,
                                       boolean enforceTrustedHost) throws IOException {
        if (jsonBody == null || jsonBody.trim().isEmpty()) {
            throw new IOException("Empty update response from GitHub API");
        }
        JsonObject root;
        try {
            JsonElement el = JsonParser.parseString(jsonBody);
            if (!el.isJsonObject()) {
                throw new IOException("Invalid JSON object in GitHub release response");
            }
            root = el.getAsJsonObject();
        } catch (Exception e) {
            throw new IOException("Failed to parse GitHub release metadata: " + e.getMessage(), e);
        }

        String tag = getString(root, "tag_name");
        String latestVersion = normalizeVersion(tag);
        if (latestVersion.isEmpty()) {
            throw new IOException("GitHub release metadata missing tag_name");
        }

        boolean draft = getBoolean(root, "draft");
        boolean prerelease = getBoolean(root, "prerelease");
        String releaseName = getString(root, "name");
        if (releaseName.isEmpty()) {
            releaseName = tag;
        }
        String releaseNotes = getString(root, "body");
        String htmlUrl = getString(root, "html_url");
        if (htmlUrl.isEmpty() || (enforceTrustedHost && !isTrustedReleaseUrl(htmlUrl))) {
            htmlUrl = RELEASES_PAGE_URL;
        }
        String publishedAt = formatPublishedDate(getString(root, "published_at"));

        SelectedAsset asset = selectBestPortableAsset(root.getAsJsonArray("assets"), enforceTrustedHost);
        boolean newer = !draft && !prerelease && compareVersions(latestVersion, currentVersion) > 0;

        UpdateInfo.Builder builder = UpdateInfo.builder()
                .currentVersion(normalizeVersion(currentVersion))
                .latestVersion(latestVersion)
                .releaseTag(tag)
                .releaseName(releaseName)
                .releaseNotes(releaseNotes)
                .releasePageUrl(htmlUrl)
                .publishedAt(publishedAt)
                .updateAvailable(newer)
                .noReleasePublished(false);

        if (asset != null) {
            builder.assetName(asset.name)
                    .assetDownloadUrl(asset.downloadUrl)
                    .assetSizeBytes(asset.sizeBytes)
                    .assetSha256(asset.sha256);
        }
        return builder.build();
    }

    /**
     * Normalizes a version string by trimming whitespace and stripping a leading {@code v}/{@code V}.
     */
    public static String normalizeVersion(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        return s;
    }

    /**
     * Compares two semantic version strings (e.g. {@code "1.2.0"} vs {@code "1.10.0"},
     * {@code "1.2.0-beta.1"} vs {@code "1.2.0"}).
     *
     * @return positive if {@code v1 > v2}, negative if {@code v1 < v2}, or {@code 0} if equal.
     */
    public static int compareVersions(String v1, String v2) {
        ParsedVersion p1 = parseVersion(v1);
        ParsedVersion p2 = parseVersion(v2);
        if (p1 == null && p2 == null) {
            return normalizeVersion(v1).compareToIgnoreCase(normalizeVersion(v2));
        }
        if (p1 == null) {
            return -1;
        }
        if (p2 == null) {
            return 1;
        }

        int maxLen = Math.max(p1.parts.length, p2.parts.length);
        for (int i = 0; i < maxLen; i++) {
            int n1 = i < p1.parts.length ? p1.parts[i] : 0;
            int n2 = i < p2.parts.length ? p2.parts[i] : 0;
            if (n1 != n2) {
                return Integer.compare(n1, n2);
            }
        }

        // Stable release (no pre-release suffix) is newer than a pre-release of the same core version
        boolean pre1 = p1.preRelease != null && !p1.preRelease.isEmpty();
        boolean pre2 = p2.preRelease != null && !p2.preRelease.isEmpty();
        if (!pre1 && !pre2) {
            return 0;
        }
        if (!pre1) {
            return 1;
        }
        if (!pre2) {
            return -1;
        }
        return comparePreRelease(p1.preRelease, p2.preRelease);
    }

    private static int comparePreRelease(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int max = Math.max(pa.length, pb.length);
        for (int i = 0; i < max; i++) {
            if (i >= pa.length) {
                return -1;
            }
            if (i >= pb.length) {
                return 1;
            }
            boolean numA = pa[i].matches("\\d+");
            boolean numB = pb[i].matches("\\d+");
            if (numA && numB) {
                int cmp = Integer.compare(Integer.parseInt(pa[i]), Integer.parseInt(pb[i]));
                if (cmp != 0) {
                    return cmp;
                }
            } else {
                int cmp = pa[i].compareToIgnoreCase(pb[i]);
                if (cmp != 0) {
                    return cmp;
                }
            }
        }
        return 0;
    }

    private static ParsedVersion parseVersion(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        Matcher m = VERSION_CORE_PATTERN.matcher(raw.trim());
        if (!m.matches()) {
            return null;
        }
        String[] segs = m.group(1).split("\\.");
        int[] nums = new int[segs.length];
        for (int i = 0; i < segs.length; i++) {
            try {
                nums[i] = Integer.parseInt(segs[i]);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return new ParsedVersion(nums, m.group(2));
    }

    private static SelectedAsset selectBestPortableAsset(JsonArray assets, boolean enforceTrustedHost) {
        return selectBestPortableAssetForPlatform(
                assets,
                enforceTrustedHost,
                System.getProperty("os.name", ""),
                System.getProperty("os.arch", ""));
    }

    static SelectedAsset selectBestPortableAssetForPlatform(JsonArray assets,
                                                            boolean enforceTrustedHost,
                                                            String osName,
                                                            String osArch) {
        if (assets == null || assets.size() == 0) {
            return null;
        }
        SelectedAsset best = null;
        int bestScore = -1;

        for (JsonElement el : assets) {
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            String name = getString(obj, "name");
            String url = getString(obj, "browser_download_url");
            if (name.isEmpty() || url.isEmpty()) {
                continue;
            }
            if (enforceTrustedHost && !isTrustedDownloadUrl(url)) {
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            // Skip checksum / signature sidecar files as primary download targets
            if (lower.endsWith(".sha256") || lower.endsWith(".sha512")
                    || lower.endsWith(".md5") || lower.endsWith(".sig") || lower.endsWith(".asc")) {
                continue;
            }

            int score = scoreAsset(lower, osName, osArch);
            if (score > bestScore) {
                bestScore = score;
                long size = obj.has("size") && obj.get("size").isJsonPrimitive()
                        ? obj.get("size").getAsLong() : 0L;
                String sha256 = extractSha256Digest(getString(obj, "digest"));
                best = new SelectedAsset(name, url, size, sha256);
            }
        }
        return best;
    }

    /**
     * Scores a GitHub Release asset filename for the given OS name and CPU architecture.
     * Ensures Windows, macOS (arm64/x64), and Linux (x64/arm64) never select another OS's binary.
     */
    public static int scoreAsset(String lowerName, String osName, String osArch) {
        if (lowerName == null || lowerName.isEmpty()) {
            return -1;
        }
        String os = osName != null ? osName.toLowerCase(Locale.ROOT) : "";
        String arch = osArch != null ? osArch.toLowerCase(Locale.ROOT) : "";
        boolean isWindows = os.contains("win");
        boolean isMac = os.contains("mac") || os.contains("darwin");
        boolean isLinux = !isWindows && !isMac;
        boolean isArm64 = arch.contains("aarch64") || arch.contains("arm64");

        boolean mentionsWin = lowerName.contains("win");
        boolean mentionsMac = lowerName.contains("mac") || lowerName.contains("darwin") || lowerName.contains("osx");
        boolean mentionsLinux = lowerName.contains("linux");
        boolean mentionsArm = lowerName.contains("arm64") || lowerName.contains("aarch64");
        boolean mentionsX64 = lowerName.contains("x64") || lowerName.contains("x86_64") || lowerName.contains("amd64");
        boolean isPortable = lowerName.contains("portable");

        if (isWindows) {
            if (mentionsMac || mentionsLinux) {
                return -1;
            }
            if (isPortable && mentionsWin && lowerName.endsWith(".zip")) {
                return 100;
            }
            if (isPortable && lowerName.endsWith(".zip")) {
                return 90;
            }
            if (mentionsWin && lowerName.endsWith(".zip")) {
                return 80;
            }
            if (lowerName.endsWith(".zip")) {
                return 70;
            }
            if (lowerName.endsWith(".exe") || lowerName.endsWith(".msi")) {
                return 60;
            }
            if (lowerName.endsWith(".jar")) {
                return 40;
            }
            return 10;
        }

        if (isMac) {
            if (mentionsWin || mentionsLinux) {
                return -1;
            }
            if (mentionsMac && (lowerName.endsWith(".zip") || lowerName.endsWith(".dmg"))) {
                if (isArm64 && mentionsArm) {
                    return 110;
                }
                if (!isArm64 && mentionsX64) {
                    return 110;
                }
                if (!mentionsArm && !mentionsX64) {
                    return 95;
                }
                // Wrong CPU architecture on macOS (e.g. x64 binary on Apple Silicon or vice versa)
                return 55;
            }
            if (lowerName.endsWith(".jar")) {
                return 80;
            }
            return 10;
        }

        // Linux / BSD
        if (isLinux) {
            if (mentionsWin || mentionsMac) {
                return -1;
            }
            if (mentionsLinux && (lowerName.endsWith(".tar.gz") || lowerName.endsWith(".tgz") || lowerName.endsWith(".zip"))) {
                if (isArm64 && mentionsArm) {
                    return 110;
                }
                if (!isArm64 && mentionsX64) {
                    return 110;
                }
                if (!mentionsArm && !mentionsX64) {
                    return 95;
                }
                return 55;
            }
            if (lowerName.endsWith(".jar")) {
                return 80;
            }
            if (lowerName.endsWith(".tar.gz") || lowerName.endsWith(".zip")) {
                return 60;
            }
        }
        return 10;
    }

    static boolean isTrustedReleaseUrl(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            String host = uri.getHost();
            return host != null && host.equalsIgnoreCase("github.com");
        } catch (Exception e) {
            return false;
        }
    }

    static boolean isTrustedDownloadUrl(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            String host = uri.getHost();
            if (host == null) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            return lower.equals("github.com")
                    || lower.endsWith(".githubusercontent.com");
        } catch (Exception e) {
            return false;
        }
    }

    private static String extractSha256Digest(String rawDigest) {
        if (rawDigest == null || rawDigest.trim().isEmpty()) {
            return "";
        }
        Matcher m = SHA256_DIGEST_PATTERN.matcher(rawDigest.trim());
        if (m.matches()) {
            return "sha256:" + m.group(1).toLowerCase(Locale.ROOT);
        }
        return "";
    }

    private static String formatPublishedDate(String iso) {
        if (iso == null || iso.trim().isEmpty()) {
            return "";
        }
        int tIdx = iso.indexOf('T');
        return tIdx > 0 ? iso.substring(0, tIdx) : iso.trim();
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        try {
            return obj.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean getBoolean(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return false;
        }
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception e) {
            return false;
        }
    }

    private static final class ParsedVersion {
        final int[] parts;
        final String preRelease;

        ParsedVersion(int[] parts, String preRelease) {
            this.parts = parts;
            this.preRelease = preRelease;
        }
    }

    private static final class SelectedAsset {
        final String name;
        final String downloadUrl;
        final long sizeBytes;
        final String sha256;

        SelectedAsset(String name, String downloadUrl, long sizeBytes, String sha256) {
            this.name = name;
            this.downloadUrl = downloadUrl;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
        }
    }
}
