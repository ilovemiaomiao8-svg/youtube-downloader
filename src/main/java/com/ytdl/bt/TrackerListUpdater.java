package com.ytdl.bt;

import com.ytdl.nas.security.SecureFilePermissions;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Fetches, validates, deduplicates, and caches public BitTorrent tracker lists from configurable
 * mirrors into {@code ~/.ytdl/bt_trackers_cache.txt} (respecting the application's proxy).
 */
public final class TrackerListUpdater {

    public static final long AUTO_REFRESH_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L; // 7 days
    public static final int MAX_CACHED_TRACKERS = 200;

    public static final List<String> DEFAULT_TRACKER_LIST_URLS = Collections.unmodifiableList(Arrays.asList(
            "https://cf.trackerslist.com/best.txt",
            "https://raw.githubusercontent.com/ngosang/trackerslist/master/trackers_best.txt",
            "https://cdn.jsdelivr.net/gh/ngosang/trackerslist@master/trackers_best.txt"
    ));

    public static final String DEFAULT_TRACKER_URLS_TEXT = String.join("\n", DEFAULT_TRACKER_LIST_URLS);

    public static final class UpdateResult {
        private final List<String> trackers;
        private final String sourceUrl;
        private final long updatedAtEpochMs;

        public UpdateResult(List<String> trackers, String sourceUrl, long updatedAtEpochMs) {
            this.trackers = trackers != null
                    ? Collections.unmodifiableList(new ArrayList<String>(trackers))
                    : Collections.<String>emptyList();
            this.sourceUrl = sourceUrl != null ? sourceUrl : "";
            this.updatedAtEpochMs = updatedAtEpochMs;
        }

        public List<String> getTrackers() {
            return trackers;
        }

        public String getSourceUrl() {
            return sourceUrl;
        }

        public long getUpdatedAtEpochMs() {
            return updatedAtEpochMs;
        }
    }

    private final HttpHelper http;

    public TrackerListUpdater(ProxyConfig proxyConfig) {
        this(new HttpHelper(proxyConfig != null ? proxyConfig : ProxyConfig.direct(), 10000, 15000));
    }

    public TrackerListUpdater(HttpHelper http) {
        this.http = http != null ? http : new HttpHelper(ProxyConfig.direct(), 10000, 15000);
    }

    public static Path getDefaultCacheFile() {
        String home = System.getProperty("user.home", ".");
        return new File(new File(home, ".ytdl"), "bt_trackers_cache.txt").toPath();
    }

    public static boolean isRefreshDue(long lastUpdatedEpochMs, long nowEpochMs) {
        return lastUpdatedEpochMs <= 0L || (nowEpochMs - lastUpdatedEpochMs) >= AUTO_REFRESH_INTERVAL_MS;
    }

    public static List<String> parseSourceUrls(String rawUrlsText) {
        String text = (rawUrlsText == null || rawUrlsText.trim().isEmpty())
                ? DEFAULT_TRACKER_URLS_TEXT : rawUrlsText;
        Set<String> urls = new LinkedHashSet<String>();
        for (String line : text.split("[\\r\\n,;]+")) {
            String u = line.trim();
            if (u.startsWith("http://") || u.startsWith("https://")) {
                urls.add(u);
            }
        }
        return urls.isEmpty()
                ? new ArrayList<String>(DEFAULT_TRACKER_LIST_URLS)
                : new ArrayList<String>(urls);
    }

    /**
     * Parses a raw tracker list body, filtering comments/invalid URIs and deduplicating results.
     */
    public static List<String> parseTrackerList(String rawBody) {
        if (rawBody == null || rawBody.trim().isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> valid = new LinkedHashSet<String>();
        for (String rawLine : rawBody.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (isValidTrackerUri(line)) {
                valid.add(line);
                if (valid.size() >= MAX_CACHED_TRACKERS) {
                    break;
                }
            }
        }
        return new ArrayList<String>(valid);
    }

    public static boolean isValidTrackerUri(String candidate) {
        if (candidate == null || candidate.length() > 512) {
            return false;
        }
        String lower = candidate.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("udp://") && !lower.startsWith("http://") && !lower.startsWith("https://")) {
            return false;
        }
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return false;
            }
        }
        try {
            URI uri = URI.create(candidate);
            return uri.getHost() != null && !uri.getHost().trim().isEmpty();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Fetches trackers from the first reachable mirror in {@code sourceUrls} and atomically
     * persists them to {@code cacheFile}.
     */
    public UpdateResult updateFromUrls(List<String> sourceUrls, Path cacheFile) throws IOException {
        List<String> mirrors = (sourceUrls == null || sourceUrls.isEmpty())
                ? DEFAULT_TRACKER_LIST_URLS : sourceUrls;
        IOException lastError = null;
        for (String url : mirrors) {
            if (url == null || url.trim().isEmpty()) {
                continue;
            }
            try {
                HttpHelper.HttpResponse resp = http.get(url.trim(), Collections.<String, String>emptyMap());
                if (resp.getStatusCode() < 200 || resp.getStatusCode() >= 300) {
                    lastError = new IOException("HTTP " + resp.getStatusCode() + " from " + url);
                    continue;
                }
                List<String> parsed = parseTrackerList(resp.getBody());
                if (parsed.isEmpty()) {
                    lastError = new IOException("Empty or invalid tracker list from " + url);
                    continue;
                }
                if (cacheFile != null) {
                    saveCachedTrackers(cacheFile, parsed);
                }
                return new UpdateResult(parsed, url.trim(), System.currentTimeMillis());
            } catch (IOException ex) {
                lastError = ex;
            }
        }
        if (lastError != null) {
            throw lastError;
        }
        throw new IOException("No tracker list sources configured");
    }

    public UpdateResult updateDefaultCache(String rawUrlsText) throws IOException {
        return updateFromUrls(parseSourceUrls(rawUrlsText), getDefaultCacheFile());
    }

    public static void saveCachedTrackers(Path cacheFile, List<String> trackers) throws IOException {
        if (cacheFile == null) {
            return;
        }
        Path parent = cacheFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("# Cached public BT trackers managed by YTDL Studio\n");
        if (trackers != null) {
            for (String t : trackers) {
                if (isValidTrackerUri(t)) {
                    sb.append(t).append('\n');
                }
            }
        }
        Path tmp = cacheFile.resolveSibling(cacheFile.getFileName().toString() + ".tmp");
        Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
        SecureFilePermissions.restrictToOwnerOnly(tmp);
        try {
            Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING);
        }
        SecureFilePermissions.restrictToOwnerOnly(cacheFile);
    }

    public static List<String> loadDefaultCachedTrackers() {
        return loadCachedTrackers(getDefaultCacheFile());
    }

    public static List<String> loadCachedTrackers(Path cacheFile) {
        if (cacheFile == null || !Files.isRegularFile(cacheFile)) {
            return Collections.emptyList();
        }
        try {
            String raw = new String(Files.readAllBytes(cacheFile), StandardCharsets.UTF_8);
            return parseTrackerList(raw);
        } catch (IOException ignored) {
            return Collections.emptyList();
        }
    }
}
