package com.ytdl.bt.search;

import com.ytdl.net.HttpHelper;

import java.io.IOException;
import java.util.List;

/**
 * Pluggable public BitTorrent search provider.
 */
public interface TorrentSearchProvider {

    String getName();

    List<TorrentSearchResult> search(String query, String category, int limit, HttpHelper http) throws IOException;
}
