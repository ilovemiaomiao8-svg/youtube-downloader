package com.ytdl.bt.search;

import com.ytdl.net.HttpHelper;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.StringReader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Public torrent search provider querying the Nyaa.si RSS feed (strong for anime, CJK media, and subtitles).
 */
public final class NyaaSearchProvider implements TorrentSearchProvider {

    private static final DateTimeFormatter OUT_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    @Override
    public String getName() {
        return "Nyaa";
    }

    @Override
    public List<TorrentSearchResult> search(String query, String category, int limit, HttpHelper http)
            throws IOException {
        if ("SOFTWARE".equalsIgnoreCase(category)) {
            return Collections.emptyList();
        }
        String encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8);
        String catCode = mapCategory(category);
        String url = "https://nyaa.si/?page=rss&q=" + encoded + "&c=" + catCode + "&s=seeders&o=desc";
        HttpHelper.HttpResponse resp = http.get(url, Collections.singletonMap("User-Agent", "Mozilla/5.0"));
        if (resp.getStatusCode() != 200) {
            throw new IOException("HTTP " + resp.getStatusCode());
        }
        return parseRss(resp.getBody(), limit);
    }

    public static List<TorrentSearchResult> parseRss(String xmlBody, int limit) throws IOException {
        List<TorrentSearchResult> results = new ArrayList<TorrentSearchResult>();
        if (xmlBody == null || xmlBody.trim().isEmpty()) {
            return results;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new StringReader(xmlBody)));

            NodeList items = doc.getElementsByTagName("item");
            for (int i = 0; i < items.getLength(); i++) {
                Node node = items.item(i);
                if (!(node instanceof Element)) {
                    continue;
                }
                Element item = (Element) node;
                String title = childText(item, "title");
                String infoHash = childText(item, "infoHash");
                if (infoHash.isEmpty() || title.isEmpty()) {
                    continue;
                }
                int seeders = parseInt(childText(item, "seeders"));
                int leechers = parseInt(childText(item, "leechers"));
                long size = TorrentSearchResult.parseHumanSize(childText(item, "size"));
                String cat = childText(item, "category");
                String date = parseRfc1123Date(childText(item, "pubDate"));

                results.add(new TorrentSearchResult(
                        title, infoHash, null, size, seeders, leechers,
                        cat.isEmpty() ? "动漫" : cat, date, "Nyaa"));
                if (limit > 0 && results.size() >= limit) {
                    break;
                }
            }
        } catch (Exception e) {
            throw new IOException("解析 Nyaa RSS 失败: " + e.getMessage(), e);
        }
        return results;
    }

    private static String mapCategory(String category) {
        if (category == null) {
            return "0_0";
        }
        switch (category.toUpperCase(Locale.ROOT)) {
            case "ANIME":
                return "1_0";
            case "AUDIO":
                return "2_0";
            case "VIDEO":
                return "4_0";
            default:
                return "0_0";
        }
    }

    private static String childText(Element parent, String localName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE) {
                String ln = n.getLocalName() != null ? n.getLocalName() : n.getNodeName();
                int colon = ln.indexOf(':');
                if (colon >= 0) {
                    ln = ln.substring(colon + 1);
                }
                if (localName.equalsIgnoreCase(ln)) {
                    return n.getTextContent() != null ? n.getTextContent().trim() : "";
                }
            }
        }
        return "";
    }

    private static String parseRfc1123Date(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        try {
            return OUT_DATE.format(ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME));
        } catch (Exception e) {
            return raw.length() >= 10 ? raw.substring(0, 10) : raw;
        }
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }
}
