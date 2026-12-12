package com.ytdl.nas.security;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.SynologyPathUtil;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclFileAttributeView;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class NasSecurityAndConfigTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testAesGcmSecretStoreRoundTripTamperAndAclHardening() throws Exception {
        Path keyFile = tempFolder.getRoot().toPath().resolve("nas.key");
        NasSecretStore store = new NasSecretStore(keyFile, false);

        String secret = "Syno!Pass#2026_中文密码";
        String envelope = store.encrypt(secret);
        assertTrue("Must use aesgcm:v1 prefix", envelope.startsWith(NasSecretStore.PREFIX_AESGCM_V1));
        assertTrue(NasSecretStore.isEncryptedEnvelope(envelope));
        assertFalse("Ciphertext must not leak plaintext", envelope.contains("Syno!Pass"));
        assertEquals(secret, store.decrypt(envelope));

        // Ensure key file exists and ACL is restricted to owner only on Windows NTFS
        assertTrue(Files.isRegularFile(keyFile));
        AclFileAttributeView aclView = Files.getFileAttributeView(keyFile, AclFileAttributeView.class);
        if (aclView != null) {
            List<AclEntry> entries = aclView.getAcl();
            assertEquals("NTFS ACL should only contain the owner principal", 1, entries.size());
            assertEquals(aclView.getOwner(), entries.get(0).principal());
        }

        // Tampered ciphertext must fail authentication tag verification
        String tampered = envelope.substring(0, envelope.length() - 2) + "AA";
        try {
            store.decrypt(tampered);
            fail("Expected IOException on tampered GCM envelope");
        } catch (IOException expected) {
            // Expected
        }
    }

    @Test
    public void testDpapiSecretStoreOnWindows() throws Exception {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            return;
        }
        Path keyFile = tempFolder.getRoot().toPath().resolve("fallback.key");
        NasSecretStore store = new NasSecretStore(keyFile, true);
        String secret = "WinDpapiSecret_98765!";
        String envelope = store.encrypt(secret);
        assertTrue("Expected dpapi:v1 or aesgcm:v1 envelope", NasSecretStore.isEncryptedEnvelope(envelope));
        assertEquals(secret, store.decrypt(envelope));
    }

    @Test
    public void testLogSanitizerAndQuickConnectDetection() {
        String raw = "POST /webapi/auth.cgi?account=admin&passwd=SuperSecret123&_sid=AbCdEf123&did=DevTok99&otp_code=654321\n"
                + "Authorization: Basic YWRtaW46c2VjcmV0\n"
                + "X-SYNO-TOKEN: tok_xyz\n"
                + "{\"sid\":\"secretSid\",\"synotoken\":\"tok123\"}";
        String clean = NasLogSanitizer.sanitize(raw);
        assertFalse(clean.contains("SuperSecret123"));
        assertFalse(clean.contains("AbCdEf123"));
        assertFalse(clean.contains("DevTok99"));
        assertFalse(clean.contains("654321"));
        assertFalse(clean.contains("YWRtaW46c2VjcmV0"));
        assertFalse(clean.contains("tok_xyz"));
        assertFalse(clean.contains("secretSid"));
        assertFalse(clean.contains("tok123"));

        assertTrue(NasLogSanitizer.isQuickConnectHost("mybox.quickconnect.to"));
        assertTrue(NasLogSanitizer.isQuickConnectHost("mybox.quickconnect.cn"));
        assertFalse(NasLogSanitizer.isQuickConnectHost("192.168.1.10"));
        assertFalse(NasLogSanitizer.isQuickConnectHost("nas.tailnet.ts.net"));
    }

    @Test
    public void testSynologyPathUtilNormalizationAndTraversalBlocking() {
        assertEquals("/", SynologyPathUtil.toFileStationPath(""));
        assertEquals("/", SynologyPathUtil.toFileStationPath("/"));
        assertEquals("/downloads/movies", SynologyPathUtil.toFileStationPath("downloads\\movies/"));
        assertEquals("/downloads/movies", SynologyPathUtil.toFileStationPath("//downloads///movies/"));
        assertEquals("downloads/movies", SynologyPathUtil.toDownloadStationDestination("/downloads/movies/"));
        assertEquals("", SynologyPathUtil.toDownloadStationDestination("/"));
        assertEquals("/downloads/sub/test.mkv", SynologyPathUtil.joinPath("/downloads", "sub/test.mkv"));
        assertEquals("/downloads", SynologyPathUtil.parentPath("/downloads/movies"));
        assertEquals("movie.mkv", SynologyPathUtil.fileName("/downloads/movie.mkv"));

        String dav = SynologyPathUtil.toEncodedWebDavPath("/dav", "/My Videos/第1集 4K+HDR.mkv", false);
        assertEquals("/dav/My%20Videos/%E7%AC%AC1%E9%9B%86%204K%2BHDR.mkv", dav);
        assertEquals("/dav/My Videos/第1集 4K+HDR.mkv", SynologyPathUtil.decodePath(dav));

        try {
            SynologyPathUtil.toFileStationPath("/downloads/../../etc/passwd");
            fail("Expected traversal exception");
        } catch (IllegalArgumentException expected) {
            // Expected
        }
    }

    @Test
    public void testNasHttpFactoryProxyAndPrivateNetIsolation() throws Exception {
        NasConfig cfg = new NasConfig();
        cfg.setHost("192.168.1.50");
        cfg.setPort(5000);
        cfg.setUseHttps(false);
        cfg.setNasProxyUrl(""); // empty -> must bypass global proxy

        ProxyConfig proxy = NasHttpFactory.resolveNasProxy(cfg);
        assertTrue("NAS must default to DIRECT proxy bypass", proxy.isDirect());

        HttpHelper pullHelper = NasHttpFactory.createPullHttpHelper(cfg, 5000, 5000);
        assertFalse("NAS pull helper must NEVER block private/LAN networks", pullHelper.isBlockPrivateNet());
        assertTrue(pullHelper.getProxyConfig().isDirect());

        // Optional explicit NAS proxy still works when configured
        cfg.setNasProxyUrl("http://127.0.0.1:8888");
        assertFalse(NasHttpFactory.resolveNasProxy(cfg).isDirect());
    }

    @Test
    public void testTofuTlsRejectsFirstUseAcceptsPinnedAndBlocksChangedCert() throws Exception {
        // Generate an ephemeral self-signed PKCS12 keystore using the current JVM's keytool
        File ksFile = new File(tempFolder.getRoot(), "nas-selfsigned.p12");
        char[] ksPass = "changeit".toCharArray();
        String keytool = new File(System.getProperty("java.home"), "bin/keytool"
                + (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? ".exe" : ""))
                .getAbsolutePath();
        Process proc = new ProcessBuilder(
                keytool, "-genkeypair",
                "-alias", "synology",
                "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "30",
                "-dname", "CN=synology.local, O=Synology Inc",
                "-storetype", "PKCS12",
                "-keystore", ksFile.getAbsolutePath(),
                "-storepass", "changeit",
                "-keypass", "changeit")
                .redirectErrorStream(true)
                .start();
        assertEquals("keytool failed to generate test keystore", 0, proc.waitFor());

        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (FileInputStream fis = new FileInputStream(ksFile)) {
            ks.load(fis, ksPass);
        }
        X509Certificate serverCert = (X509Certificate) ks.getCertificate("synology");
        String actualFp = NasTlsManager.computeSha256Fingerprint(serverCert);

        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, ksPass);
        SSLContext serverSsl = SSLContext.getInstance("TLS");
        serverSsl.init(kmf.getKeyManagers(), null, null);

        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverSsl));
        server.createContext("/ping", exchange -> {
            byte[] resp = "pong".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            URI pingUri = URI.create("https://127.0.0.1:" + port + "/ping");

            // 1. First connection without pinned fingerprint -> MUST fail with NasTlsException(changed=false)
            NasConfig unpinned = new NasConfig();
            unpinned.setHost("127.0.0.1");
            unpinned.setPort(port);
            unpinned.setUseHttps(true);
            unpinned.setTrustedCertSha256("");
            try {
                HttpURLConnection c1 = NasHttpFactory.openConnection(pingUri, "GET", unpinned, 5000, 5000, null);
                c1.getResponseCode();
                fail("Unpinned self-signed cert must be rejected");
            } catch (IOException e) {
                NasTlsException tls = NasTlsManager.unwrapTlsException(e);
                assertNotNull("Must unwrap NasTlsException, got: " + e, tls);
                assertFalse("First-time untrusted cert should have fingerprintChanged=false", tls.isFingerprintChanged());
                assertEquals(actualFp, tls.getSha256Fingerprint());
            }

            // 2. Connection with matching pinned SHA-256 -> MUST succeed even over LAN IP 127.0.0.1
            NasConfig pinned = new NasConfig();
            pinned.setHost("127.0.0.1");
            pinned.setPort(port);
            pinned.setUseHttps(true);
            pinned.setTrustedCertSha256(actualFp);
            HttpURLConnection c2 = NasHttpFactory.openConnection(pingUri, "GET", pinned, 5000, 5000, null);
            try {
                assertEquals(200, c2.getResponseCode());
            } finally {
                c2.disconnect();
            }

            // 3. Connection with DIFFERENT pinned SHA-256 -> MUST fail with NasTlsException(changed=true)
            NasConfig wrongPin = new NasConfig();
            wrongPin.setHost("127.0.0.1");
            wrongPin.setPort(port);
            wrongPin.setUseHttps(true);
            wrongPin.setTrustedCertSha256("00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:"
                    + "00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF");
            try {
                HttpURLConnection c3 = NasHttpFactory.openConnection(pingUri, "GET", wrongPin, 5000, 5000, null);
                c3.getResponseCode();
                fail("Changed certificate must be rejected");
            } catch (IOException e) {
                NasTlsException tls = NasTlsManager.unwrapTlsException(e);
                assertNotNull("Must unwrap NasTlsException on mismatch", tls);
                assertTrue("Mismatched cert must flag fingerprintChanged=true", tls.isFingerprintChanged());
                assertEquals(actualFp, tls.getSha256Fingerprint());
            }
        } finally {
            server.stop(0);
        }
    }
}
