package com.ytdl.nas;

import com.ytdl.nas.security.NasSecretStore;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Triggers automatic library refresh webhooks on Emby, Jellyfin, or Plex media servers
 * after completed downloads are delivered to a Synology NAS.
 */
public final class MediaLibraryNotifier {

    public enum ServerType {
        NONE,
        JELLYFIN,
        EMBY,
        PLEX
    }

    private final HttpHelper http;
    private final NasSecretStore secretStore;

    public MediaLibraryNotifier(NasSecretStore secretStore) {
        this(new HttpHelper(ProxyConfig.direct(), 8_000, 10_000), secretStore);
    }

    public MediaLibraryNotifier(HttpHelper http, NasSecretStore secretStore) {
        this.http = http != null ? http : new HttpHelper(ProxyConfig.direct(), 8_000, 10_000);
        this.secretStore = secretStore != null ? secretStore : new NasSecretStore();
    }

    /**
     * Triggers a library scan using the media server settings inside {@code config}.
     * Returns {@code false} if media server refresh is disabled ({@link ServerType#NONE}).
     */
    public boolean triggerRefresh(NasConfig config, String explicitTokenOverride) throws IOException {
        if (config == null || config.getMediaServerType() == ServerType.NONE) {
            return false;
        }
        String baseUrl = normalizeBaseUrl(config.getMediaServerUrl());
        if (baseUrl.isEmpty()) {
            throw new IOException("Media server URL is not configured");
        }
        String token = (explicitTokenOverride != null && !explicitTokenOverride.trim().isEmpty())
                ? explicitTokenOverride.trim()
                : decryptToken(config.getEncryptedMediaServerToken());
        if (token.isEmpty()) {
            throw new IOException("Media server API key / token is missing");
        }

        ServerType type = config.getMediaServerType();
        if (type == ServerType.JELLYFIN || type == ServerType.EMBY) {
            String endpoint = baseUrl + "/Library/Refresh";
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Emby-Token", token);
            HttpHelper.HttpResponse resp = http.postJson(endpoint, "{}", headers);
            if (resp.getStatusCode() < 200 || resp.getStatusCode() >= 300) {
                throw new IOException(type.name() + " library refresh failed (HTTP " + resp.getStatusCode() + ")");
            }
            return true;
        }
        if (type == ServerType.PLEX) {
            String section = (config.getPlexSectionId() != null && !config.getPlexSectionId().trim().isEmpty())
                    ? config.getPlexSectionId().trim() : "all";
            String endpoint = baseUrl + "/library/sections/" + section + "/refresh";
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Plex-Token", token);
            HttpHelper.HttpResponse resp = http.get(endpoint, headers);
            if (resp.getStatusCode() < 200 || resp.getStatusCode() >= 300) {
                throw new IOException("Plex library refresh failed (HTTP " + resp.getStatusCode() + ")");
            }
            return true;
        }
        return false;
    }

    private String decryptToken(String encrypted) throws IOException {
        if (encrypted == null || encrypted.trim().isEmpty()) {
            return "";
        }
        if (NasSecretStore.isEncryptedEnvelope(encrypted)) {
            return secretStore.decrypt(encrypted);
        }
        return "";
    }

    public static String normalizeBaseUrl(String raw) throws IOException {
        if (raw == null || raw.trim().isEmpty()) {
            return "";
        }
        String s = raw.trim();
        if (!s.toLowerCase(Locale.ROOT).startsWith("http://")
                && !s.toLowerCase(Locale.ROOT).startsWith("https://")) {
            s = "http://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(s);
        } catch (Exception e) {
            throw new IOException("Invalid media server URL: " + raw, e);
        }
        if (uri.getHost() == null || uri.getHost().trim().isEmpty()) {
            throw new IOException("Media server URL missing host: " + raw);
        }
        return s;
    }
}
