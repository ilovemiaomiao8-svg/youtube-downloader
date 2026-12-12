package com.ytdl.nas.dsm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.ytdl.Main;
import com.ytdl.gui.DownloadTask;
import com.ytdl.gui.DownloadTaskManager;
import com.ytdl.gui.GuiConfig;
import com.ytdl.gui.TaskStore;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasFileService;
import com.ytdl.nas.security.NasSecretStore;
import com.ytdl.nas.staging.NasStagingPipeline;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class DownloadStationAndEngineIntegrationTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private HttpServer nasServer;
    private HttpServer originServer;
    private NasSecretStore secretStore;
    private NasConfig nasConfig;

    private byte[] originPayload;
    private byte[] nasRemotePayload;

    private final Map<String, byte[]> uploadedToNas = new ConcurrentHashMap<String, byte[]>();
    private final AtomicReference<String> lastDsDestination = new AtomicReference<String>("");
    private final AtomicReference<String> lastDsUrlParam = new AtomicReference<String>("");
    private final AtomicReference<String> lastDsListAdditional = new AtomicReference<String>("");
    private final AtomicReference<String> taskStatus = new AtomicReference<String>("downloading");
    private final AtomicBoolean taskDeleted = new AtomicBoolean(false);
    private final AtomicReference<byte[]> lastUploadedTorrent = new AtomicReference<byte[]>(new byte[0]);

    @Before
    public void setUp() throws Exception {
        secretStore = new NasSecretStore(tempFolder.getRoot().toPath().resolve("m3.key"), false);
        originPayload = new byte[256 * 1024];
        new Random(301L).nextBytes(originPayload);
        nasRemotePayload = new byte[256 * 1024];
        new Random(402L).nextBytes(nasRemotePayload);

        // 1. Origin HTTP file server (simulates public CDN direct download)
        originServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        originServer.createContext("/release/app.bin", exchange -> serveRangeBytes(exchange, originPayload));
        originServer.start();

        // 2. Mock Synology DSM 7 server (Auth + FileStation + DownloadStation2)
        nasServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        nasServer.createContext("/webapi/query.cgi", exchange -> {
            String json = "{\"success\":true,\"data\":{"
                    + "\"SYNO.API.Auth\":{\"path\":\"entry.cgi\",\"minVersion\":1,\"maxVersion\":7},"
                    + "\"SYNO.FileStation.List\":{\"path\":\"entry.cgi\",\"minVersion\":1,\"maxVersion\":2},"
                    + "\"SYNO.FileStation.Upload\":{\"path\":\"upload.cgi\",\"minVersion\":2,\"maxVersion\":3},"
                    + "\"SYNO.FileStation.Download\":{\"path\":\"entry.cgi\",\"minVersion\":1,\"maxVersion\":2},"
                    + "\"SYNO.DownloadStation2.Task\":{\"path\":\"entry.cgi\",\"minVersion\":1,\"maxVersion\":2},"
                    + "\"SYNO.DownloadStation.Task\":{\"path\":\"DownloadStation/task.cgi\",\"minVersion\":1,\"maxVersion\":3}"
                    + "}}";
            sendJson(exchange, 200, json);
        });

        nasServer.createContext("/webapi/entry.cgi", exchange -> {
            Map<String, String> params = new LinkedHashMap<String, String>();
            params.putAll(parseForm(exchange.getRequestURI().getRawQuery()));
            byte[] reqBody = readAll(exchange.getRequestBody());
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            boolean isMultipart = contentType != null && contentType.toLowerCase().contains("multipart/form-data");
            if (!isMultipart && "POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                params.putAll(parseForm(new String(reqBody, StandardCharsets.UTF_8)));
            }

            String api = params.get("api");
            String method = params.get("method");

            if ("SYNO.API.Auth".equals(api) && "login".equals(method)) {
                sendJson(exchange, 200, "{\"success\":true,\"data\":{\"sid\":\"sid-m3\",\"synotoken\":\"tok-m3\"}}");
            } else if ("SYNO.FileStation.List".equals(api)) {
                sendJson(exchange, 200, "{\"success\":true,\"data\":{\"shares\":[{\"name\":\"downloads\",\"path\":\"/downloads\",\"isdir\":true}],\"files\":[]}}");
            } else if ("SYNO.FileStation.Download".equals(api) && "download".equals(method)) {
                serveRangeBytes(exchange, nasRemotePayload);
            } else if ("SYNO.DownloadStation2.Task".equals(api) && "create".equals(method)) {
                if (isMultipart) {
                    String boundary = contentType.substring(contentType.indexOf("boundary=") + 9).trim();
                    lastUploadedTorrent.set(extractMultipartBytes(reqBody, "application/x-bittorrent\r\n\r\n", boundary));
                    String rawStr = new String(reqBody, StandardCharsets.UTF_8);
                    int idx = rawStr.indexOf("name=\"destination\"\r\n\r\n");
                    if (idx >= 0) {
                        int valStart = idx + "name=\"destination\"\r\n\r\n".length();
                        int valEnd = rawStr.indexOf("\r\n", valStart);
                        lastDsDestination.set(rawStr.substring(valStart, valEnd));
                    }
                } else {
                    lastDsDestination.set(params.getOrDefault("destination", ""));
                    lastDsUrlParam.set(params.getOrDefault("url", ""));
                }
                sendJson(exchange, 200, "{\"success\":true,\"data\":{\"task_id\":[\"dbid_99\"]}}");
            } else {
                sendJson(exchange, 404, "{\"success\":false,\"error\":{\"code\":102}}");
            }
        });

        nasServer.createContext("/webapi/DownloadStation/task.cgi", exchange -> {
            Map<String, String> params = new LinkedHashMap<String, String>();
            params.putAll(parseForm(exchange.getRequestURI().getRawQuery()));
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                params.putAll(parseForm(new String(readAll(exchange.getRequestBody()), StandardCharsets.UTF_8)));
            }
            String method = params.get("method");
            if ("list".equals(method)) {
                lastDsListAdditional.set(params.getOrDefault("additional", ""));
                if (taskDeleted.get()) {
                    sendJson(exchange, 200, "{\"success\":true,\"data\":{\"total\":0,\"offset\":0,\"tasks\":[]}}");
                } else {
                    sendJson(exchange, 200, "{\"success\":true,\"data\":{\"total\":1,\"offset\":0,\"tasks\":[{"
                            + "\"id\":\"dbid_42\",\"title\":\"Ubuntu-24.04.iso\",\"type\":\"bt\","
                            + "\"status\":\"" + taskStatus.get() + "\",\"size\":1000000,"
                            + "\"additional\":{\"detail\":{\"destination\":\"downloads/iso\",\"uri\":\"magnet:?xt=urn:btih:abc\"},"
                            + "\"transfer\":{\"size_downloaded\":500000,\"speed_download\":204800}}"
                            + "}]}}");
                }
            } else if ("pause".equals(method)) {
                taskStatus.set("paused");
                sendJson(exchange, 200, "{\"success\":true,\"data\":[{\"id\":\"dbid_42\",\"error\":0}]}");
            } else if ("resume".equals(method)) {
                taskStatus.set("downloading");
                sendJson(exchange, 200, "{\"success\":true,\"data\":[{\"id\":\"dbid_42\",\"error\":0}]}");
            } else if ("delete".equals(method)) {
                taskDeleted.set(true);
                sendJson(exchange, 200, "{\"success\":true,\"data\":[{\"id\":\"dbid_42\",\"error\":0}]}");
            } else {
                sendJson(exchange, 400, "{\"success\":false,\"error\":{\"code\":103}}");
            }
        });

        nasServer.createContext("/webapi/upload.cgi", exchange -> {
            byte[] rawBody = readAll(exchange.getRequestBody());
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            String boundary = contentType.substring(contentType.indexOf("boundary=") + 9).trim();
            String rawStr = new String(rawBody, StandardCharsets.ISO_8859_1);
            String filename = extractFilename(rawStr);
            byte[] fileData = extractMultipartBytes(rawBody, "application/octet-stream\r\n\r\n", boundary);
            uploadedToNas.put(filename, fileData);
            sendJson(exchange, 200, "{\"success\":true,\"data\":{\"blSkip\":false}}");
        });
        nasServer.start();

        nasConfig = new NasConfig();
        nasConfig.setEnabled(true);
        nasConfig.setProtocol(NasConfig.NasProtocol.DSM_API);
        nasConfig.setHost("127.0.0.1");
        nasConfig.setPort(nasServer.getAddress().getPort());
        nasConfig.setUseHttps(false);
        nasConfig.setUsername("admin");
        nasConfig.setEncryptedSecret(secretStore.encrypt("pass123"));
        nasConfig.setDefaultRemoteDir("/downloads/movies");
        nasConfig.setStagingMode(NasConfig.StagingMode.DISABLED);
    }

    @After
    public void tearDown() {
        if (nasServer != null) {
            nasServer.stop(0);
        }
        if (originServer != null) {
            originServer.stop(0);
        }
    }

    @Test
    public void testDownloadStationPushUrlTorrentListPauseResumeDelete() throws Exception {
        NasFileService service = new NasFileService(secretStore);

        // Smart routing: YouTube/Bilibili should prefer local download + upload
        assertTrue(SynologyDownloadStationClient.shouldPreferLocalDownloadThenUpload(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
        assertTrue(SynologyDownloadStationClient.shouldPreferLocalDownloadThenUpload(
                "https://www.bilibili.com/video/BV1xx411c7mD"));
        assertFalse(SynologyDownloadStationClient.shouldPreferLocalDownloadThenUpload(
                "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"));

        // 1. Push Magnet URL -> destination MUST strip leading slash
        service.pushUrlToDownloadStation(nasConfig, null,
                "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567", "/downloads/movies");
        assertEquals("\"downloads/movies\"", lastDsDestination.get());
        assertTrue(lastDsUrlParam.get().contains("magnet:?xt=urn:btih:"));

        // 2. Push local .torrent file
        byte[] fakeTorrent = "d8:announce15:http://test/ann4:infod4:name4:testee".getBytes(StandardCharsets.UTF_8);
        Path torrentFile = tempFolder.getRoot().toPath().resolve("sample.torrent");
        Files.write(torrentFile, fakeTorrent);
        service.pushTorrentToDownloadStation(nasConfig, null, torrentFile, "/downloads/bt");
        assertEquals("\"downloads/bt\"", lastDsDestination.get());
        assertArrayEquals(fakeTorrent, lastUploadedTorrent.get());

        // 3. List tasks -> MUST query detail,transfer ONLY (never 'file')
        List<SynologyDownloadTask> tasks = service.listRemoteTasks(nasConfig, null);
        assertEquals("detail,transfer", lastDsListAdditional.get());
        assertFalse(lastDsListAdditional.get().contains("file"));
        assertEquals(1, tasks.size());
        SynologyDownloadTask t = tasks.get(0);
        assertEquals("dbid_42", t.getId());
        assertEquals("downloading", t.getStatus());
        assertEquals(0.5, t.getProgressFraction(), 0.001);
        assertEquals("/downloads/iso", t.getDestination());

        // 4. Pause -> Resume -> Delete
        service.pauseRemoteTask(nasConfig, null, "dbid_42");
        assertEquals("paused", service.listRemoteTasks(nasConfig, null).get(0).getStatus());

        service.resumeRemoteTask(nasConfig, null, "dbid_42");
        assertEquals("downloading", service.listRemoteTasks(nasConfig, null).get(0).getStatus());

        service.deleteRemoteTask(nasConfig, null, "dbid_42", false);
        assertTrue(service.listRemoteTasks(nasConfig, null).isEmpty());
    }

    @Test
    public void testTaskManagerAutoUploadDeleteLocalAndNasPullAndStandaloneUpload() throws Exception {
        File localOutDir = tempFolder.newFolder("local-out");
        File storeFile = new File(tempFolder.getRoot(), "m3_tasks.json");

        GuiConfig cfg = new GuiConfig();
        cfg.setProxyMode(GuiConfig.ProxyMode.DIRECT);
        cfg.setThreads(2);
        cfg.setMaxConcurrentTasks(1);
        cfg.setOutputDir(localOutDir.getAbsolutePath());
        cfg.setNas(nasConfig);
        cfg.getNas().setAutoUploadAfterDownload(true);
        cfg.getNas().setDeleteLocalAfterUpload(true);

        NasFileService nasService = new NasFileService(secretStore);
        DownloadTaskManager manager = new DownloadTaskManager(
                cfg, new TaskStore(storeFile), new NasStagingPipeline(), nasService);

        try {
            // Part A: Direct download -> automatic NAS upload -> verified local file deletion
            CountDownLatch autoLatch = new CountDownLatch(1);
            AtomicBoolean autoFailed = new AtomicBoolean(false);
            manager.addListener(new DownloadTaskManager.TaskListener() {
                @Override
                public void onTaskListChanged() {
                }

                @Override
                public void onTaskUpdated(DownloadTask task) {
                    if ("app.bin".equals(task.getTitle())) {
                        if (task.getStatus() == DownloadTask.Status.COMPLETED) {
                            autoLatch.countDown();
                        } else if (task.getStatus() == DownloadTask.Status.FAILED) {
                            autoFailed.set(true);
                            autoLatch.countDown();
                        }
                    }
                }

                @Override
                public void onLog(String message) {
                }
            });

            String originUrl = "http://127.0.0.1:" + originServer.getAddress().getPort() + "/release/app.bin";
            DownloadTask directTask = manager.enqueueDirect(
                    originUrl, null, "app.bin", null, null, localOutDir.getAbsolutePath());
            assertTrue("Auto-upload direct task timed out", autoLatch.await(15, TimeUnit.SECONDS));
            assertFalse("Auto-upload failed: " + directTask.getErrorMessage(), autoFailed.get());
            assertTrue("Task must be marked nasRemoteUploaded", directTask.isNasRemoteUploaded());
            assertNotNull("Uploaded file missing on mock NAS", uploadedToNas.get("app.bin"));
            assertArrayEquals(originPayload, uploadedToNas.get("app.bin"));
            assertFalse("Local copy must be deleted after verified NAS upload",
                    new File(localOutDir, "app.bin").exists());

            // Part B: NAS_PULL multi-threaded Range download + TaskStore credential stripping
            CountDownLatch pullLatch = new CountDownLatch(1);
            AtomicBoolean pullFailed = new AtomicBoolean(false);
            manager.addListener(new DownloadTaskManager.TaskListener() {
                @Override
                public void onTaskListChanged() {
                }

                @Override
                public void onTaskUpdated(DownloadTask task) {
                    if (task.isNasPullTask()) {
                        if (task.getStatus() == DownloadTask.Status.COMPLETED) {
                            pullLatch.countDown();
                        } else if (task.getStatus() == DownloadTask.Status.FAILED) {
                            pullFailed.set(true);
                            pullLatch.countDown();
                        }
                    }
                }

                @Override
                public void onLog(String message) {
                }
            });

            DownloadTask pullTask = manager.enqueueNasPull("/downloads/nas_movie.bin", localOutDir.getAbsolutePath());
            assertTrue("NAS_PULL timed out", pullLatch.await(15, TimeUnit.SECONDS));
            assertFalse("NAS_PULL failed: " + pullTask.getErrorMessage(), pullFailed.get());
            File pulledFile = new File(localOutDir, "nas_movie.bin");
            assertTrue(pulledFile.isFile());
            assertArrayEquals(nasRemotePayload, Files.readAllBytes(pulledFile.toPath()));

            // Verify TaskStore persisted JSON contains NO raw _sid or X-SYNO-TOKEN credentials
            String persistedJson = new String(Files.readAllBytes(storeFile.toPath()), StandardCharsets.UTF_8);
            assertFalse("TaskStore must never persist sid tokens", persistedJson.contains("sid-m3"));
            assertFalse("TaskStore must never persist X-SYNO-TOKEN", persistedJson.contains("tok-m3"));

            // Part C: Standalone NAS_UPLOAD preserving local file (deleteLocal=false)
            File extraLocal = new File(localOutDir, "manual_upload.bin");
            Files.write(extraLocal.toPath(), "manual-nas-upload-data".getBytes(StandardCharsets.UTF_8));
            CountDownLatch upLatch = new CountDownLatch(1);
            manager.addListener(new DownloadTaskManager.TaskListener() {
                @Override
                public void onTaskListChanged() {
                }

                @Override
                public void onTaskUpdated(DownloadTask task) {
                    if (task.isNasUploadTask() && (task.getStatus() == DownloadTask.Status.COMPLETED
                            || task.getStatus() == DownloadTask.Status.FAILED)) {
                        upLatch.countDown();
                    }
                }

                @Override
                public void onLog(String message) {
                }
            });
            DownloadTask upTask = manager.enqueueNasUpload(extraLocal, "/downloads/movies", false);
            assertTrue("Standalone NAS_UPLOAD timed out", upLatch.await(15, TimeUnit.SECONDS));
            assertEquals(DownloadTask.Status.COMPLETED, upTask.getStatus());
            assertTrue(upTask.isNasRemoteUploaded());
            assertTrue("Local file must remain when deleteLocal=false", extraLocal.exists());
            assertArrayEquals("manual-nas-upload-data".getBytes(StandardCharsets.UTF_8),
                    uploadedToNas.get("manual_upload.bin"));
        } finally {
            manager.shutdown();
        }
    }

    @Test
    public void testCliNasPushListTasksAndPullEndToEnd() throws Exception {
        String hostPort = "127.0.0.1:" + nasServer.getAddress().getPort();
        File pullOutDir = tempFolder.newFolder("cli-pull-out");
        InputStream origIn = System.in;
        try {
            // 1. --nas-push rejects YouTube URL with exit code 2 (guides to --nas-upload)
            int ytCode = Main.run(new String[]{
                    "--nas-push", "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                    "--nas-host", hostPort, "--nas-http", "--nas-user", "admin"
            });
            assertEquals(2, ytCode);

            // 2. --nas-push Magnet URI succeeds with --nas-password-stdin
            System.setIn(new ByteArrayInputStream("pass123\n".getBytes(StandardCharsets.UTF_8)));
            int magnetCode = Main.run(new String[]{
                    "--nas-push", "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
                    "--nas-host", hostPort, "--nas-http", "--nas-user", "admin",
                    "--nas-password-stdin", "--nas-dir", "/downloads/cli"
            });
            assertEquals(0, magnetCode);
            assertEquals("\"downloads/cli\"", lastDsDestination.get());

            // 3. --nas-list and --nas-tasks succeed
            System.setIn(new ByteArrayInputStream("pass123\n".getBytes(StandardCharsets.UTF_8)));
            assertEquals(0, Main.run(new String[]{
                    "--nas-list", "/",
                    "--nas-host", hostPort, "--nas-http", "--nas-user", "admin", "--nas-password-stdin"
            }));

            System.setIn(new ByteArrayInputStream("pass123\n".getBytes(StandardCharsets.UTF_8)));
            assertEquals(0, Main.run(new String[]{
                    "--nas-tasks",
                    "--nas-host", hostPort, "--nas-http", "--nas-user", "admin", "--nas-password-stdin"
            }));

            // 4. --nas-pull downloads remote file byte-for-byte via multi-threaded Range engine
            System.setIn(new ByteArrayInputStream("pass123\n".getBytes(StandardCharsets.UTF_8)));
            int pullCode = Main.run(new String[]{
                    "--nas-pull", "/downloads/nas_movie.bin",
                    "-o", pullOutDir.getAbsolutePath(),
                    "--nas-host", hostPort, "--nas-http", "--nas-user", "admin", "--nas-password-stdin"
            });
            assertEquals(0, pullCode);
            File pulled = new File(pullOutDir, "nas_movie.bin");
            assertTrue(pulled.isFile());
            assertArrayEquals(nasRemotePayload, Files.readAllBytes(pulled.toPath()));
        } finally {
            System.setIn(origIn);
        }
    }

    private static void serveRangeBytes(HttpExchange exchange, byte[] data) throws IOException {
        exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.getResponseHeaders().set("ETag", "\"etag-m3\"");
        if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Content-Length", String.valueOf(data.length));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            return;
        }
        String range = exchange.getRequestHeaders().getFirst("Range");
        if (range != null && range.startsWith("bytes=")) {
            String[] parts = range.substring(6).split("-");
            int start = Integer.parseInt(parts[0]);
            int end = (parts.length > 1 && !parts[1].isEmpty())
                    ? Math.min(Integer.parseInt(parts[1]), data.length - 1)
                    : data.length - 1;
            int len = end - start + 1;
            exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + data.length);
            exchange.sendResponseHeaders(206, len);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(data, start, len);
            }
        } else {
            exchange.sendResponseHeaders(200, data.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(data);
            }
        }
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static Map<String, String> parseForm(String raw) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (raw == null || raw.isEmpty()) {
            return map;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    map.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8.name()),
                            URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name()));
                } catch (Exception ignored) {
                }
            }
        }
        return map;
    }

    private static String extractFilename(String rawMultipart) {
        int idx = rawMultipart.indexOf("filename=\"");
        if (idx < 0) {
            return "unknown";
        }
        int start = idx + "filename=\"".length();
        int end = rawMultipart.indexOf('"', start);
        return end > start ? rawMultipart.substring(start, end) : "unknown";
    }

    private static byte[] extractMultipartBytes(byte[] rawBody, String markerStr, String boundary) {
        byte[] marker = markerStr.getBytes(StandardCharsets.ISO_8859_1);
        byte[] endMarker = ("\r\n--" + boundary + "--").getBytes(StandardCharsets.ISO_8859_1);
        int start = indexOf(rawBody, marker, 0);
        if (start < 0) {
            return new byte[0];
        }
        start += marker.length;
        int end = indexOf(rawBody, endMarker, start);
        return end >= start ? Arrays.copyOfRange(rawBody, start, end) : new byte[0];
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        outer:
        for (int i = from; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
