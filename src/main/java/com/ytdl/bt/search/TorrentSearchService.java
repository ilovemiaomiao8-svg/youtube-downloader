package com.ytdl.bt.search;

import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Parallel multi-source BitTorrent search aggregator with deduplication, sorting,
 * and resilient per-provider status reporting (routing requests through the global proxy).
 */
public final class TorrentSearchService {

    public enum SortOrder {
        SEEDERS("做种数优先"),
        SIZE_DESC("体积从大到小"),
        SIZE_ASC("体积从小到大"),
        RECENT("最新发布优先");

        private final String displayName;

        SortOrder(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    private static final int PROVIDER_CONNECT_TIMEOUT_MS = 7000;
    private static final int PROVIDER_READ_TIMEOUT_MS = 10000;
    private static final int TOTAL_WAIT_SECONDS = 12;

    private final List<TorrentSearchProvider> providers;
    private final HttpHelper httpHelper;

    public TorrentSearchService(ProxyConfig proxyConfig) {
        this(defaultProviders(), new HttpHelper(proxyConfig, PROVIDER_CONNECT_TIMEOUT_MS, PROVIDER_READ_TIMEOUT_MS));
    }

    public TorrentSearchService(List<TorrentSearchProvider> providers, HttpHelper httpHelper) {
        this.providers = providers != null
                ? new ArrayList<TorrentSearchProvider>(providers)
                : defaultProviders();
        this.httpHelper = httpHelper != null
                ? httpHelper
                : new HttpHelper(ProxyConfig.direct(), PROVIDER_CONNECT_TIMEOUT_MS, PROVIDER_READ_TIMEOUT_MS);
    }

    public static List<TorrentSearchProvider> defaultProviders() {
        return Arrays.<TorrentSearchProvider>asList(
                new ApibaySearchProvider(),
                new NyaaSearchProvider(),
                new SolidTorrentsSearchProvider(),
                new YtsSearchProvider()
        );
    }

    public SearchResponse search(String query, String category, SortOrder sortOrder, int perProviderLimit) {
        if (query == null || query.trim().isEmpty()) {
            return new SearchResponse(Collections.<TorrentSearchResult>emptyList(), Collections.<String, String>emptyMap());
        }
        String trimmed = query.trim();
        int limit = perProviderLimit > 0 ? perProviderLimit : 25;

        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, providers.size()), r -> {
            Thread t = new Thread(r, "ytdl-bt-search");
            t.setDaemon(true);
            return t;
        });

        Map<String, Future<List<TorrentSearchResult>>> futures = new LinkedHashMap<String, Future<List<TorrentSearchResult>>>();
        for (final TorrentSearchProvider provider : providers) {
            futures.put(provider.getName(), pool.submit(new Callable<List<TorrentSearchResult>>() {
                @Override
                public List<TorrentSearchResult> call() throws Exception {
                    return provider.search(trimmed, category, limit, httpHelper);
                }
            }));
        }

        Map<String, TorrentSearchResult> dedupByHash = new LinkedHashMap<String, TorrentSearchResult>();
        List<TorrentSearchResult> noHashResults = new ArrayList<TorrentSearchResult>();
        Map<String, String> providerStatuses = new LinkedHashMap<String, String>();

        long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(TOTAL_WAIT_SECONDS);
        for (Map.Entry<String, Future<List<TorrentSearchResult>>> entry : futures.entrySet()) {
            String name = entry.getKey();
            long remainingMs = Math.max(100L, TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime()));
            try {
                List<TorrentSearchResult> list = entry.getValue().get(remainingMs, TimeUnit.MILLISECONDS);
                int count = list != null ? list.size() : 0;
                providerStatuses.put(name, count + " 条");
                if (list != null) {
                    for (TorrentSearchResult r : list) {
                        if (r == null || r.getTitle().isEmpty()) {
                            continue;
                        }
                        if (r.getInfoHash().isEmpty()) {
                            noHashResults.add(r);
                        } else {
                            String key = r.getInfoHash().toLowerCase(Locale.ROOT);
                            TorrentSearchResult prev = dedupByHash.get(key);
                            if (prev == null || r.getSeeders() > prev.getSeeders()) {
                                dedupByHash.put(key, r);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                entry.getValue().cancel(true);
                String reason = e.getCause() != null && e.getCause().getMessage() != null
                        ? e.getCause().getMessage()
                        : e.getClass().getSimpleName();
                if (reason.length() > 28) {
                    reason = reason.substring(0, 25) + "...";
                }
                providerStatuses.put(name, "不可达 (" + reason + ")");
            }
        }
        pool.shutdownNow();

        List<TorrentSearchResult> merged = new ArrayList<TorrentSearchResult>(dedupByHash.values());
        merged.addAll(noHashResults);
        sortResults(merged, sortOrder != null ? sortOrder : SortOrder.SEEDERS);
        return new SearchResponse(merged, providerStatuses);
    }

    public static void sortResults(List<TorrentSearchResult> results, SortOrder sortOrder) {
        Comparator<TorrentSearchResult> cmp;
        switch (sortOrder) {
            case SIZE_DESC:
                cmp = Comparator.comparingLong(TorrentSearchResult::getSizeBytes).reversed()
                        .thenComparing(Comparator.comparingInt(TorrentSearchResult::getSeeders).reversed());
                break;
            case SIZE_ASC:
                cmp = Comparator.comparingLong(TorrentSearchResult::getSizeBytes)
                        .thenComparing(Comparator.comparingInt(TorrentSearchResult::getSeeders).reversed());
                break;
            case RECENT:
                cmp = Comparator.comparing(TorrentSearchResult::getPublishedDate).reversed()
                        .thenComparing(Comparator.comparingInt(TorrentSearchResult::getSeeders).reversed());
                break;
            case SEEDERS:
            default:
                cmp = Comparator.comparingInt(TorrentSearchResult::getSeeders).reversed()
                        .thenComparing(Comparator.comparingInt(TorrentSearchResult::getLeechers).reversed());
                break;
        }
        results.sort(cmp);
    }

    public static final class SearchResponse {
        private final List<TorrentSearchResult> results;
        private final Map<String, String> providerStatuses;

        public SearchResponse(List<TorrentSearchResult> results, Map<String, String> providerStatuses) {
            this.results = Collections.unmodifiableList(new ArrayList<TorrentSearchResult>(results));
            this.providerStatuses = Collections.unmodifiableMap(new LinkedHashMap<String, String>(providerStatuses));
        }

        public List<TorrentSearchResult> getResults() {
            return results;
        }

        public Map<String, String> getProviderStatuses() {
            return providerStatuses;
        }
    }
}
