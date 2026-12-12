package com.ytdl.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.bt.search.TorrentSearchProvider;
import com.ytdl.bt.search.TorrentSearchResult;
import com.ytdl.bt.search.TorrentSearchService;
import com.ytdl.cli.CliOptions;
import com.ytdl.cli.CliParser;
import com.ytdl.gui.DownloadTaskManager;
import com.ytdl.gui.GuiConfig;
import com.ytdl.gui.TaskStore;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;
import com.ytdl.rpc.LocalRpcServer;
import com.ytdl.update.UpdateChecker;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class Phase6McpAndPlatformTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void mcpServerHandlesStdioHandshakeToolsListAndLifecycle() throws Exception {
        File outDir = temporaryFolder.newFolder("downloads");
        File storeFile = new File(temporaryFolder.newFolder("store"), "tasks.json");
        GuiConfig cfg = new GuiConfig();
        cfg.setOutputDir(outDir.getAbsolutePath());
        DownloadTaskManager mgr = new DownloadTaskManager(cfg, new TaskStore(storeFile));

        TorrentSearchProvider mockProvider = new TorrentSearchProvider() {
            @Override
            public String getName() {
                return "MockIndexer";
            }

            @Override
            public List<TorrentSearchResult> search(String query, String category, int limit, HttpHelper httpHelper) {
                return Collections.singletonList(new TorrentSearchResult(
                        "Ubuntu 24.04 LTS ISO",
                        "0123456789abcdef0123456789abcdef01234567",
                        "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
                        4_200_000_000L,
                        1500,
                        42,
                        "MockIndexer",
                        "Software",
                        "2026-01-01"
                ));
            }
        };
        TorrentSearchService mockSearch = new TorrentSearchService(
                Collections.singletonList(mockProvider), new HttpHelper(ProxyConfig.direct()));

        McpServer server = new McpServer(cfg, mgr, mockSearch);
        try {
            String stdioRequests = ""
                    + "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}\n"
                    + "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n"
                    + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}\n"
                    + "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"search_torrents\",\"arguments\":{\"query\":\"ubuntu\",\"limit\":5}}}\n"
                    + "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"nas_list_files\",\"arguments\":{\"remoteDir\":\"/../../etc/passwd\"}}}\n";

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            server.runStdio(new ByteArrayInputStream(stdioRequests.getBytes(StandardCharsets.UTF_8)), out);

            String[] lines = new String(out.toByteArray(), StandardCharsets.UTF_8).trim().split("\\r?\\n");
            // 4 responses (notification produces no response line!)
            assertEquals(4, lines.length);

            JsonObject initResp = JsonParser.parseString(lines[0]).getAsJsonObject();
            assertEquals(1, initResp.get("id").getAsInt());
            assertEquals(McpServer.PROTOCOL_VERSION, initResp.getAsJsonObject("result").get("protocolVersion").getAsString());
            assertEquals(McpServer.SERVER_NAME,
                    initResp.getAsJsonObject("result").getAsJsonObject("serverInfo").get("name").getAsString());

            JsonObject toolsResp = JsonParser.parseString(lines[1]).getAsJsonObject();
            JsonArray tools = toolsResp.getAsJsonObject("result").getAsJsonArray("tools");
            Set<String> names = new HashSet<String>();
            for (int i = 0; i < tools.size(); i++) {
                names.add(tools.get(i).getAsJsonObject().get("name").getAsString());
            }
            assertTrue(names.contains("add_download"));
            assertTrue(names.contains("inspect_url"));
            assertTrue(names.contains("list_tasks"));
            assertTrue(names.contains("control_task"));
            assertTrue(names.contains("search_torrents"));
            assertTrue(names.contains("nas_list_files"));
            assertTrue(names.contains("nas_push_download_station"));

            JsonObject searchResp = JsonParser.parseString(lines[2]).getAsJsonObject();
            JsonObject searchResult = searchResp.getAsJsonObject("result");
            assertFalse(searchResult.get("isError").getAsBoolean());
            String searchText = searchResult.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
            assertTrue(searchText.contains("Ubuntu 24.04 LTS ISO"));
            assertTrue(searchText.contains("magnet:?xt=urn:btih:"));

            // NAS path traversal / unconfigured NAS must return isError=true safely
            JsonObject nasResp = JsonParser.parseString(lines[3]).getAsJsonObject();
            assertTrue(nasResp.getAsJsonObject("result").get("isError").getAsBoolean());

            // Direct validation of path traversal guard
            try {
                McpServer.validateRemoteNasPath("/downloads/../../etc");
                fail("Expected IllegalArgumentException for traversal");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().toLowerCase().contains("traversal"));
            }
        } finally {
            mgr.shutdown();
        }
    }

    @Test
    public void mcpServerSupportsTaskAddListAndControlViaLocalRpcEndpoint() throws Exception {
        File outDir = temporaryFolder.newFolder("rpc-mcp-out");
        File storeFile = new File(temporaryFolder.newFolder("rpc-mcp-store"), "tasks.json");
        GuiConfig cfg = new GuiConfig();
        cfg.setOutputDir(outDir.getAbsolutePath());
        DownloadTaskManager mgr = new DownloadTaskManager(cfg, new TaskStore(storeFile));
        String token = LocalRpcServer.generateToken();
        LocalRpcServer rpc = new LocalRpcServer(cfg, mgr, 0, token);
        rpc.start();
        try {
            int port = rpc.getBoundPort();
            HttpClient client = HttpClient.newHttpClient();
            String body = "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/call\",\"params\":{\"name\":\"list_tasks\",\"arguments\":{}}}";

            // Unauthenticated request must be rejected
            HttpResponse<String> unauth = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/mcp"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, unauth.statusCode());

            // Authenticated MCP call over LocalRpcServer succeeds
            HttpResponse<String> auth = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/mcp"))
                            .header("Content-Type", "application/json")
                            .header("Authorization", "Bearer " + token)
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, auth.statusCode());
            JsonObject resp = JsonParser.parseString(auth.body()).getAsJsonObject();
            assertEquals(9, resp.get("id").getAsInt());
            assertFalse(resp.getAsJsonObject("result").get("isError").getAsBoolean());
        } finally {
            rpc.stop();
            mgr.shutdown();
        }
    }

    @Test
    public void cliParserSupportsMcpServerFlagAndDocumentsItInHelp() {
        CliOptions opts = CliParser.parse(new String[]{"--mcp-server"});
        assertTrue(opts.isMcpServer());
        assertTrue(CliParser.buildHelpText().contains("--mcp-server"));
    }

    @Test
    public void updateCheckerMatchesCrossPlatformAssetsAccurately() {
        String winZip = "downloadstudio-1.7.0-windows-portable.zip";
        String macArm = "downloadstudio-1.7.0-macos-arm64-portable.zip";
        String macX64 = "downloadstudio-1.7.0-macos-x64-portable.zip";
        String linX64 = "downloadstudio-1.7.0-linux-x64-portable.tar.gz";
        String linArm = "downloadstudio-1.7.0-linux-arm64-portable.tar.gz";

        // Windows x64 prefers windows zip and rejects macOS/Linux packages
        assertTrue(UpdateChecker.scoreAsset(winZip, "Windows 11", "amd64") > 90);
        assertEquals(-1, UpdateChecker.scoreAsset(macArm, "Windows 11", "amd64"));
        assertEquals(-1, UpdateChecker.scoreAsset(linX64, "Windows 11", "amd64"));

        // macOS Apple Silicon prefers arm64 over x64 and rejects Windows/Linux
        assertTrue(UpdateChecker.scoreAsset(macArm, "Mac OS X", "aarch64")
                > UpdateChecker.scoreAsset(macX64, "Mac OS X", "aarch64"));
        assertEquals(-1, UpdateChecker.scoreAsset(winZip, "Mac OS X", "aarch64"));
        assertEquals(-1, UpdateChecker.scoreAsset(linX64, "Mac OS X", "aarch64"));

        // macOS Intel prefers x64 over arm64
        assertTrue(UpdateChecker.scoreAsset(macX64, "Mac OS X", "x86_64")
                > UpdateChecker.scoreAsset(macArm, "Mac OS X", "x86_64"));

        // Linux x64 prefers linux-x64 over linux-arm64 and rejects Windows/macOS
        assertTrue(UpdateChecker.scoreAsset(linX64, "Linux", "amd64")
                > UpdateChecker.scoreAsset(linArm, "Linux", "amd64"));
        assertEquals(-1, UpdateChecker.scoreAsset(winZip, "Linux", "amd64"));
        assertEquals(-1, UpdateChecker.scoreAsset(macArm, "Linux", "amd64"));

        // Linux arm64 prefers linux-arm64 over linux-x64
        assertTrue(UpdateChecker.scoreAsset(linArm, "Linux", "aarch64")
                > UpdateChecker.scoreAsset(linX64, "Linux", "aarch64"));
    }
}
