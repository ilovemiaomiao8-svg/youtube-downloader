package com.ytdl.nas.dsm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.security.NasHttpFactory;
import com.ytdl.nas.security.NasSecretStore;
import com.ytdl.nas.security.NasTlsException;
import com.ytdl.nas.security.NasTlsManager;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Synology DSM authentication & session lifecycle client ({@code SYNO.API.Auth}).
 * <ul>
 *   <li>Auto-negotiates {@code SYNO.API.Auth} version {@code v7 → v6 → v3} via {@link SynologyApiRegistry}.</li>
 *   <li>Strictly sends credentials via {@code POST application/x-www-form-urlencoded} (never in URL query).</li>
 *   <li>Requests {@code format=sid&enable_syno_token=yes} and propagates {@code X-SYNO-TOKEN}.</li>
 *   <li>Supports 2FA OTP + trusted device token ({@code did}), extracted from {@code data.did},
 *       {@code data.device_id}, or {@code Set-Cookie: did=...}.</li>
 *   <li>Enforces strict <b>Error 407 circuit breaker</b>: authentication errors
 *       ({@code 400/401/402/404/407/408/409}) fail immediately with zero automatic retry.</li>
 *   <li>Provides {@link #executeWithSessionRetry} to silently refresh expired sessions
 *       ({@code 106/107/119}) at most once per call.</li>
 * </ul>
 */
public final class SynologyAuthClient {

    @FunctionalInterface
    public interface AuthenticatedCall<T> {
        T execute(SynologySession session) throws IOException;
    }

    private final SynologyApiRegistry registry;
    private final NasSecretStore secretStore;
    private final Object sessionLock = new Object();

    private volatile SynologySession activeSession;
    private volatile String activeSessionKey = "";

    public SynologyAuthClient(SynologyApiRegistry registry, NasSecretStore secretStore) {
        this.registry = registry != null ? registry : new SynologyApiRegistry();
        this.secretStore = secretStore != null ? secretStore : new NasSecretStore();
    }

    public SynologyApiRegistry getRegistry() {
        return registry;
    }

    public SynologySession getActiveSession() {
        return activeSession;
    }

    public void invalidateSession() {
        synchronized (sessionLock) {
            activeSession = null;
            activeSessionKey = "";
        }
    }

    /**
     * Ensures a live in-memory session exists for {@code config}, logging in lazily if needed
     * using credentials decrypted from {@code config} (or {@code explicitPasswordOverride} if supplied).
     */
    public SynologySession ensureSession(NasConfig config,
                                         String explicitPasswordOverride,
                                         String otpCode) throws IOException {
        String key = buildSessionKey(config);
        SynologySession existing = activeSession;
        if (existing != null && key.equals(activeSessionKey)) {
            return existing;
        }
        synchronized (sessionLock) {
            existing = activeSession;
            if (existing != null && key.equals(activeSessionKey)) {
                return existing;
            }
            String password = resolvePassword(config, explicitPasswordOverride);
            String savedDid = decryptOptional(config != null ? config.getEncryptedDeviceToken() : null);
            SynologySession created = login(config, password, otpCode, savedDid);
            activeSession = created;
            activeSessionKey = key;
            // Persist newly issued 2FA trusted device token if caller gave OTP
            if (config != null && created.hasDeviceId()
                    && !created.getDeviceId().equals(savedDid)) {
                try {
                    config.setEncryptedDeviceToken(secretStore.encrypt(created.getDeviceId()));
                } catch (IOException ignored) {
                }
            }
            return created;
        }
    }

    /**
     * Performs an explicit {@code SYNO.API.Auth} login via HTTP POST form-urlencoded.
     */
    public SynologySession login(NasConfig config,
                                 String password,
                                 String otpCode,
                                 String savedDeviceId) throws IOException {
        if (config == null || config.getHost() == null || config.getHost().trim().isEmpty()) {
            throw new IOException("NAS host is not configured");
        }
        String account = config.getUsername() != null ? config.getUsername().trim() : "";
        if (account.isEmpty()) {
            throw new IOException("NAS username is not configured");
        }
        if (password == null || password.isEmpty()) {
            throw new IOException("NAS password is not configured");
        }

        registry.discover(config);
        int version = registry.negotiateVersion(SynologyApiRegistry.API_AUTH, 7, 6, 3);
        URI endpoint = registry.buildApiEndpointUri(config, SynologyApiRegistry.API_AUTH);

        Map<String, String> form = new LinkedHashMap<String, String>();
        form.put("api", SynologyApiRegistry.API_AUTH);
        form.put("version", String.valueOf(version));
        form.put("method", "login");
        form.put("account", account);
        form.put("passwd", password);
        form.put("format", "sid");
        form.put("enable_syno_token", "yes");

        String trimmedOtp = otpCode != null ? otpCode.trim() : "";
        String trimmedDid = savedDeviceId != null ? savedDeviceId.trim() : "";
        String deviceName = (config.getDeviceName() != null && !config.getDeviceName().trim().isEmpty())
                ? config.getDeviceName().trim() : "ytdl-desktop";

        if (!trimmedOtp.isEmpty()) {
            form.put("otp_code", trimmedOtp);
            form.put("enable_device_token", "yes");
            form.put("device_name", deviceName);
        } else if (!trimmedDid.isEmpty() && version >= 6) {
            form.put("device_id", trimmedDid);
            form.put("device_name", deviceName);
        }

        byte[] payload = encodeForm(form).getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");

        HttpURLConnection conn = null;
        try {
            conn = NasHttpFactory.openConnection(
                    endpoint, "POST", config,
                    NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS,
                    NasHttpFactory.DEFAULT_API_READ_TIMEOUT_MS,
                    headers);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
                os.flush();
            }

            int status = conn.getResponseCode();
            String body = SynologyApiRegistry.readResponseUtf8(conn, status);
            if (status < 200 || status >= 300) {
                throw new IOException("SYNO.API.Auth login HTTP " + status + ": "
                        + SynologyApiRegistry.truncate(body, 200));
            }

            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            boolean success = root.has("success") && root.get("success").getAsBoolean();
            if (!success) {
                int code = SynologyApiRegistry.extractErrorCode(root);
                // Strictly throw immediately — NO auto retry on 400/401/402/403/404/406/407/408/409
                throw new SynologyApiException(code, SynologyApiRegistry.API_AUTH, "login", null);
            }

            JsonObject data = root.has("data") && root.get("data").isJsonObject()
                    ? root.getAsJsonObject("data") : new JsonObject();
            String sid = getStringField(data, "sid");
            if (sid.isEmpty()) {
                throw new IOException("SYNO.API.Auth login succeeded without returning a session sid");
            }
            String synoToken = getStringField(data, "synotoken");
            if (synoToken.isEmpty()) {
                synoToken = getStringField(data, "syno_token");
            }

            // Priority: data.did -> data.device_id -> Set-Cookie(did) -> previously saved did
            String did = getStringField(data, "did");
            if (did.isEmpty()) {
                did = getStringField(data, "device_id");
            }
            if (did.isEmpty()) {
                did = extractCookieValue(conn, "did");
            }
            if (did.isEmpty()) {
                did = trimmedDid;
            }

            SynologySession session = new SynologySession(account, sid, synoToken, did, version);
            synchronized (sessionLock) {
                this.activeSession = session;
                this.activeSessionKey = buildSessionKey(config);
            }
            return session;
        } catch (IOException e) {
            NasTlsException tls = NasTlsManager.unwrapTlsException(e);
            if (tls != null) {
                throw tls;
            }
            throw e;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * Best-effort DSM session logout.
     */
    public void logout(NasConfig config) {
        SynologySession session;
        synchronized (sessionLock) {
            session = activeSession;
            activeSession = null;
            activeSessionKey = "";
        }
        if (config == null || session == null || session.getSid().isEmpty()) {
            return;
        }
        HttpURLConnection conn = null;
        try {
            if (!registry.hasApi(SynologyApiRegistry.API_AUTH)) {
                return;
            }
            int version = registry.negotiateVersion(SynologyApiRegistry.API_AUTH, 7, 6, 3);
            URI endpoint = registry.buildApiEndpointUri(config, SynologyApiRegistry.API_AUTH);
            Map<String, String> form = new LinkedHashMap<String, String>();
            form.put("api", SynologyApiRegistry.API_AUTH);
            form.put("version", String.valueOf(version));
            form.put("method", "logout");
            form.put("_sid", session.getSid());
            byte[] payload = encodeForm(form).getBytes(StandardCharsets.UTF_8);

            Map<String, String> headers = new LinkedHashMap<String, String>();
            headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            if (session.hasSynoToken()) {
                headers.put("X-SYNO-TOKEN", session.getSynoToken());
            }

            conn = NasHttpFactory.openConnection(endpoint, "POST", config, 5_000, 5_000, headers);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            conn.getResponseCode();
        } catch (Exception ignored) {
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * Executes an authenticated DSM API operation. If the server reports session expiration
     * ({@code 106/107/119}), performs at most ONE silent re-login and replays the operation.
     * Auth hard-failures ({@code 400/401/402/403/404/406/407/408/409}) are NEVER retried.
     */
    public <T> T executeWithSessionRetry(NasConfig config,
                                         String explicitPasswordOverride,
                                         AuthenticatedCall<T> call) throws IOException {
        SynologySession session = ensureSession(config, explicitPasswordOverride, null);
        try {
            return call.execute(session);
        } catch (SynologyApiException e) {
            if (!e.isSessionExpired()) {
                throw e;
            }
            // Single silent re-login retry
            invalidateSession();
            SynologySession refreshed = ensureSession(config, explicitPasswordOverride, null);
            return call.execute(refreshed);
        }
    }

    /**
     * Helper for authenticated DSM GET/POST form API calls that returns the parsed {@code data}
     * JSON object, automatically attaching {@code _sid}, {@code X-SYNO-TOKEN}, and {@code SynoToken}.
     */
    public JsonObject invokeDsmJsonApi(NasConfig config,
                                       SynologySession session,
                                       String apiName,
                                       int version,
                                       String method,
                                       Map<String, String> extraParams,
                                       boolean usePost) throws IOException {
        URI endpoint = registry.buildApiEndpointUri(config, apiName);
        Map<String, String> params = new LinkedHashMap<String, String>();
        params.put("api", apiName);
        params.put("version", String.valueOf(version));
        params.put("method", method);
        if (extraParams != null) {
            params.putAll(extraParams);
        }
        if (session != null && !session.getSid().isEmpty()) {
            params.put("_sid", session.getSid());
            if (session.hasSynoToken()) {
                params.put("SynoToken", session.getSynoToken());
            }
        }

        Map<String, String> headers = new LinkedHashMap<String, String>();
        if (session != null && session.hasSynoToken()) {
            headers.put("X-SYNO-TOKEN", session.getSynoToken());
        }

        HttpURLConnection conn = null;
        try {
            if (usePost) {
                headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                byte[] bodyBytes = encodeForm(params).getBytes(StandardCharsets.UTF_8);
                conn = NasHttpFactory.openConnection(
                        endpoint, "POST", config,
                        NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS,
                        NasHttpFactory.DEFAULT_API_READ_TIMEOUT_MS,
                        headers);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bodyBytes.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bodyBytes);
                    os.flush();
                }
            } else {
                URI fullUri = URI.create(endpoint.toString() + "?" + encodeForm(params));
                conn = NasHttpFactory.openConnection(
                        fullUri, "GET", config,
                        NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS,
                        NasHttpFactory.DEFAULT_API_READ_TIMEOUT_MS,
                        headers);
            }

            int status = conn.getResponseCode();
            String responseBody = SynologyApiRegistry.readResponseUtf8(conn, status);
            if (status < 200 || status >= 300) {
                throw new IOException(apiName + "." + method + " HTTP " + status + ": "
                        + SynologyApiRegistry.truncate(responseBody, 200));
            }
            return parseDsmResponseData(responseBody, apiName, method);
        } catch (IOException e) {
            NasTlsException tls = NasTlsManager.unwrapTlsException(e);
            if (tls != null) {
                throw tls;
            }
            throw e;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    public static JsonObject parseDsmResponseData(String body, String apiName, String method) throws IOException {
        JsonObject root;
        try {
            root = JsonParser.parseString(body).getAsJsonObject();
        } catch (Exception e) {
            throw new IOException(apiName + "." + method + " returned non-JSON response: "
                    + SynologyApiRegistry.truncate(body, 200), e);
        }
        boolean success = root.has("success") && root.get("success").getAsBoolean();
        if (!success) {
            int code = SynologyApiRegistry.extractErrorCode(root);
            throw new SynologyApiException(code, apiName, method, null);
        }
        return (root.has("data") && root.get("data").isJsonObject())
                ? root.getAsJsonObject("data") : new JsonObject();
    }

    public String resolvePassword(NasConfig config, String explicitPasswordOverride) throws IOException {
        if (explicitPasswordOverride != null && !explicitPasswordOverride.isEmpty()) {
            return explicitPasswordOverride;
        }
        String envPwd = System.getenv("YTDL_NAS_PASSWORD");
        if (envPwd != null && !envPwd.isEmpty()) {
            return envPwd;
        }
        if (config != null && config.getEncryptedSecret() != null && !config.getEncryptedSecret().trim().isEmpty()) {
            return secretStore.decrypt(config.getEncryptedSecret());
        }
        return "";
    }

    private String decryptOptional(String envelope) {
        if (envelope == null || envelope.trim().isEmpty()) {
            return "";
        }
        try {
            return secretStore.decrypt(envelope);
        } catch (IOException ignored) {
            return "";
        }
    }

    private static String buildSessionKey(NasConfig config) {
        if (config == null) {
            return "";
        }
        return (config.isUseHttps() ? "https://" : "http://")
                + (config.getHost() != null ? config.getHost().trim().toLowerCase(Locale.ROOT) : "")
                + ":" + config.getPort()
                + "|" + (config.getUsername() != null ? config.getUsername().trim() : "");
    }

    static String encodeForm(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                continue;
            }
            if (!first) {
                sb.append('&');
            }
            first = false;
            try {
                sb.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8.name()));
                sb.append('=');
                sb.append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8.name()));
            } catch (Exception ignored) {
            }
        }
        return sb.toString();
    }

    private static String getStringField(JsonObject obj, String name) {
        if (obj == null || !obj.has(name) || obj.get(name).isJsonNull()) {
            return "";
        }
        return obj.get(name).getAsString().trim();
    }

    private static String extractCookieValue(HttpURLConnection conn, String cookieName) {
        Map<String, List<String>> hdrs = conn.getHeaderFields();
        if (hdrs == null) {
            return "";
        }
        for (Map.Entry<String, List<String>> e : hdrs.entrySet()) {
            if (e.getKey() == null || !"Set-Cookie".equalsIgnoreCase(e.getKey()) || e.getValue() == null) {
                continue;
            }
            for (String rawCookie : e.getValue()) {
                if (rawCookie == null) {
                    continue;
                }
                int semi = rawCookie.indexOf(';');
                String pair = semi >= 0 ? rawCookie.substring(0, semi) : rawCookie;
                int eq = pair.indexOf('=');
                if (eq > 0 && cookieName.equals(pair.substring(0, eq).trim())) {
                    return pair.substring(eq + 1).trim();
                }
            }
        }
        return "";
    }
}
