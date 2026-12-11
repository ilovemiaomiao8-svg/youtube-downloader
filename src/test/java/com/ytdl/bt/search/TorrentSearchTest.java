package com.ytdl.bt.search;

import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;
import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TorrentSearchTest {

    @Test
    public void parsesApibayJsonAndFiltersEmptyDummyRow() {
        String json = "["
                + "{\"id\":\"101\",\"name\":\"Ubuntu 24.04 Desktop\",\"info_hash\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\","
                + "\"leechers\":\"40\",\"seeders\":\"320\",\"size\":\"5368709120\",\"added\":\"1713916800\",\"category\":\"301\"},"
                + "{\"id\":\"0\",\"name\":\"No results returned\",\"info_hash\":\"0000000000000000000000000000000000000000\","
                + "\"leechers\":\"0\",\"seeders\":\"0\",\"size\":\"0\",\"added\":\"0\",\"category\":\"0\"}"
                + "]";
        List<TorrentSearchResult> results = ApibaySearchProvider.parseResponse(json, 10);
        assertEquals(1, results.size());
        TorrentSearchResult r = results.get(0);
        assertEquals("Ubuntu 24.04 Desktop", r.getTitle());
        assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", r.getInfoHash());
        assertEquals(320, r.getSeeders());
        assertEquals(40, r.getLeechers());
        assertEquals(5368709120L, r.getSizeBytes());
        assertEquals("软件", r.getCategory());
        assertTrue(r.getMagnetUri().startsWith("magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"));
    }

    @Test
    public void parsesNyaaRssFeed() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<rss xmlns:nyaa=\"https://nyaa.si/xmlns/nyaa\" version=\"2.0\"><channel>"
                + "<item>"
                + "<title>[SubGroup] Sample Anime - 01 [1080p].mkv</title>"
                + "<pubDate>Fri, 10 May 2024 12:00:00 -0000</pubDate>"
                + "<nyaa:seeders>150</nyaa:seeders>"
                + "<nyaa:leechers>25</nyaa:leechers>"
                + "<nyaa:infoHash>bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb</nyaa:infoHash>"
                + "<nyaa:category>Anime - English-translated</nyaa:category>"
                + "<nyaa:size>1.5 GiB</nyaa:size>"
                + "</item></channel></rss>";
        List<TorrentSearchResult> results = NyaaSearchProvider.parseRss(xml, 10);
        assertEquals(1, results.size());
        TorrentSearchResult r = results.get(0);
        assertEquals("[SubGroup] Sample Anime - 01 [1080p].mkv", r.getTitle());
        assertEquals(150, r.getSeeders());
        assertEquals(25, r.getLeechers());
        assertEquals(1610612736L, r.getSizeBytes());
        assertEquals("2024-05-10", r.getPublishedDate());
        assertEquals("Nyaa", r.getSource());
    }

    @Test
    public void parsesSolidTorrentsAndYtsResponses() {
        String solidJson = "{\"results\":[{\"title\":\"Debian 12 ISO\",\"infohash\":\"cccccccccccccccccccccccccccccccccccccccc\","
                + "\"size\":650117120,\"swarm\":{\"seeders\":88,\"leechers\":4},\"category\":\"Software\",\"imported\":\"2024-06-01T10:00:00Z\"}]}";
        List<TorrentSearchResult> solid = SolidTorrentsSearchProvider.parseResponse(solidJson, 10);
        assertEquals(1, solid.size());
        assertEquals(88, solid.get(0).getSeeders());
        assertEquals("2024-06-01", solid.get(0).getPublishedDate());

        String ytsJson = "{\"data\":{\"movies\":[{\"title_long\":\"Big Buck Bunny (2008)\",\"torrents\":["
                + "{\"hash\":\"DDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDD\",\"quality\":\"1080p\",\"type\":\"web\","
                + "\"seeds\":95,\"peers\":12,\"size_bytes\":900000000,\"date_uploaded\":\"2023-08-15 11:22:33\"}"
                + "]}]}}";
        List<TorrentSearchResult> yts = YtsSearchProvider.parseResponse(ytsJson, 10);
        assertEquals(1, yts.size());
        assertEquals("Big Buck Bunny (2008) [1080p web]", yts.get(0).getTitle());
        assertEquals(95, yts.get(0).getSeeders());
        assertEquals("2023-08-15", yts.get(0).getPublishedDate());
    }

    @Test
    public void aggregatesDeduplicatesSortsAndHandlesProviderFailures() {
        TorrentSearchProvider p1 = new TorrentSearchProvider() {
            @Override
            public String getName() {
                return "SourceA";
            }

            @Override
            public List<TorrentSearchResult> search(String query, String category, int limit, HttpHelper http) {
                return Arrays.asList(
                        new TorrentSearchResult("Item 1", "1111111111111111111111111111111111111111", null, 500, 10, 2, "视频", "2024-01-01", "SourceA"),
                        new TorrentSearchResult("Item 2", "2222222222222222222222222222222222222222", null, 2000, 50, 5, "视频", "2024-02-01", "SourceA")
                );
            }
        };
        TorrentSearchProvider p2 = new TorrentSearchProvider() {
            @Override
            public String getName() {
                return "SourceB";
            }

            @Override
            public List<TorrentSearchResult> search(String query, String category, int limit, HttpHelper http) {
                // Duplicate hash with higher seeders should win deduplication
                return Collections.singletonList(
                        new TorrentSearchResult("Item 1 HD", "1111111111111111111111111111111111111111", null, 500, 99, 8, "视频", "2024-01-01", "SourceB")
                );
            }
        };
        TorrentSearchProvider failing = new TorrentSearchProvider() {
            @Override
            public String getName() {
                return "BrokenSource";
            }

            @Override
            public List<TorrentSearchResult> search(String query, String category, int limit, HttpHelper http) throws IOException {
                throw new IOException("Connection refused");
            }
        };

        TorrentSearchService svc = new TorrentSearchService(
                Arrays.asList(p1, p2, failing),
                new HttpHelper(ProxyConfig.direct())
        );

        TorrentSearchService.SearchResponse resp = svc.search("test", "ALL", TorrentSearchService.SortOrder.SEEDERS, 10);
        assertEquals(2, resp.getResults().size());
        // Item 1 (99 seeders from SourceB) should rank first!
        assertEquals("Item 1 HD", resp.getResults().get(0).getTitle());
        assertEquals(99, resp.getResults().get(0).getSeeders());
        assertEquals("Item 2", resp.getResults().get(1).getTitle());
        assertEquals("2 条", resp.getProviderStatuses().get("SourceA"));
        assertEquals("1 条", resp.getProviderStatuses().get("SourceB"));
        assertTrue(resp.getProviderStatuses().get("BrokenSource").startsWith("不可达"));
    }
}
