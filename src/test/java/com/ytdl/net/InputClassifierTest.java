package com.ytdl.net;

import com.ytdl.net.InputClassifier.InputType;
import com.ytdl.net.InputClassifier.Result;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class InputClassifierTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void classifiesYouTubeAndBilibiliAndExcludesMediaCdns() {
        assertEquals(InputType.YOUTUBE, InputClassifier.classify("https://www.youtube.com/watch?v=dQw4w9WgXcQ").getType());
        assertEquals(InputType.YOUTUBE, InputClassifier.classify("https://youtu.be/dQw4w9WgXcQ").getType());
        assertEquals(InputType.YOUTUBE, InputClassifier.classify("youtube.com/shorts/dQw4w9WgXcQ").getType());
        assertEquals(InputType.YOUTUBE, InputClassifier.classify("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ").getType());
        assertEquals(InputType.YOUTUBE, InputClassifier.classify("dQw4w9WgXcQ").getType());

        assertEquals(InputType.BILIBILI, InputClassifier.classify("https://www.bilibili.com/video/BV1xx411c7mD").getType());
        assertEquals(InputType.BILIBILI, InputClassifier.classify("https://b23.tv/abc123").getType());
        assertEquals(InputType.BILIBILI, InputClassifier.classify("BV1xx411c7mD").getType());
        assertEquals(InputType.BILIBILI, InputClassifier.classify("av170001").getType());

        // Media CDN hosts must route to DIRECT_HTTP, never to site extractors
        assertEquals(InputType.DIRECT_HTTP,
                InputClassifier.classify("https://rr1---sn-abc.googlevideo.com/videoplayback?id=123").getType());
        assertEquals(InputType.DIRECT_HTTP,
                InputClassifier.classify("https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/a.m4s").getType());
    }

    @Test
    public void classifiesBitTorrentAndDoesNotMisclassifyTorrentInQuery() {
        assertEquals(InputType.BITTORRENT,
                InputClassifier.classify("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567").getType());
        assertEquals(InputType.BITTORRENT,
                InputClassifier.classify("0123456789abcdef0123456789abcdef01234567").getType());
        assertEquals(InputType.BITTORRENT,
                InputClassifier.classify("https://releases.ubuntu.com/24.04/ubuntu.iso.torrent").getType());
        assertEquals(InputType.BITTORRENT,
                InputClassifier.classify("C:\\Downloads\\ubuntu.torrent").getType());

        // Query string mentioning .torrent must route to DIRECT_HTTP, not BITTORRENT
        assertEquals(InputType.DIRECT_HTTP,
                InputClassifier.classify("https://example.com/download?file=ubuntu.iso&ref=a.torrent").getType());
    }

    @Test
    public void classifiesDirectHttpVariantsAndSchemelessUrls() {
        assertEquals(InputType.DIRECT_HTTP,
                InputClassifier.classify("https://github.com/org/repo/releases/download/v1.0/app.zip").getType());
        assertEquals(InputType.DIRECT_HTTP,
                InputClassifier.classify("http://127.0.0.1:8080/files/data.bin").getType());
        assertEquals(InputType.DIRECT_HTTP,
                InputClassifier.classify("http://[::1]:8080/files/data.bin").getType());
        assertEquals(InputType.DIRECT_HTTP,
                InputClassifier.classify("http://localhost:9000/archive.tar.gz").getType());

        Result bareDomain = InputClassifier.classify("example.com/files/setup.exe");
        assertEquals(InputType.DIRECT_HTTP, bareDomain.getType());
        assertEquals("https://example.com/files/setup.exe", bareDomain.getNormalizedInput());

        Result bareLocal = InputClassifier.classify("localhost:8080/test.bin");
        assertEquals(InputType.DIRECT_HTTP, bareLocal.getType());
        assertEquals("http://localhost:8080/test.bin", bareLocal.getNormalizedInput());

        // Quoted input with BOM and zero-width chars
        Result dirty = InputClassifier.classify("\uFEFF\"https://example.com/a.zip\"\u200B");
        assertEquals(InputType.DIRECT_HTTP, dirty.getType());
        assertEquals("https://example.com/a.zip", dirty.getNormalizedInput());
    }

    @Test
    public void supportsForceDirectOverrideAndBatchTxtFiles() throws Exception {
        // Force direct overrides YouTube/Bilibili/remote .torrent classification
        Result forcedYt = InputClassifier.classify("https://www.youtube.com/watch?v=dQw4w9WgXcQ", true);
        assertEquals(InputType.DIRECT_HTTP, forcedYt.getType());

        Result forcedTorrent = InputClassifier.classify("https://releases.ubuntu.com/24.04/ubuntu.iso.torrent", true);
        assertEquals(InputType.DIRECT_HTTP, forcedTorrent.getType());

        // Force direct still rejects non-HTTP inputs
        assertEquals(InputType.UNKNOWN, InputClassifier.classify("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567", true).getType());

        // Existing .txt file -> BATCH_LIST
        File batch = tempFolder.newFile("urls.txt");
        Result batchRes = InputClassifier.classify(batch.getAbsolutePath());
        assertEquals(InputType.BATCH_LIST, batchRes.getType());
        assertTrue(batchRes.getNormalizedInput().endsWith("urls.txt"));
    }

    @Test
    public void rejectsUnsupportedSchemesAndBareFilenames() {
        assertEquals(InputType.UNKNOWN, InputClassifier.classify("").getType());
        assertEquals(InputType.UNKNOWN, InputClassifier.classify("   ").getType());
        assertEquals(InputType.UNKNOWN, InputClassifier.classify("ftp://example.com/file.zip").getType());
        assertEquals(InputType.UNKNOWN, InputClassifier.classify("file:///C:/Windows/win.ini").getType());
        assertEquals(InputType.UNKNOWN, InputClassifier.classify("foo.zip").getType());
        assertEquals(InputType.UNKNOWN, InputClassifier.classify("nonexistent_batch.txt").getType());
    }

    @Test
    public void classifiesBatchTextSkipsCommentsAndDeduplicates() {
        String raw = "\uFEFF# Batch download list\n"
                + "\n"
                + "https://example.com/a.zip\n"
                + "  https://example.com/a.zip  \n"
                + "https://www.youtube.com/watch?v=dQw4w9WgXcQ\n"
                + "https://www.bilibili.com/video/BV1xx411c7mD\n"
                + "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567\n"
                + "# another comment\n"
                + "not-a-valid-entry\n";

        assertTrue(InputClassifier.isMultiLineBatch(raw));
        assertFalse(InputClassifier.isMultiLineBatch("https://example.com/only-one.zip\n# comment\n"));
        assertFalse(InputClassifier.isMultiLineBatch("https://example.com/single-line.zip"));

        List<Result> items = InputClassifier.classifyBatchText(raw, false);
        assertEquals(5, items.size());
        assertEquals(InputType.DIRECT_HTTP, items.get(0).getType());
        assertEquals("https://example.com/a.zip", items.get(0).getNormalizedInput());
        assertEquals(InputType.YOUTUBE, items.get(1).getType());
        assertEquals(InputType.BILIBILI, items.get(2).getType());
        assertEquals(InputType.BITTORRENT, items.get(3).getType());
        assertEquals(InputType.UNKNOWN, items.get(4).getType());

        // forceDirect mode classifies HTTP URLs as DIRECT_HTTP
        List<Result> forced = InputClassifier.classifyBatchText(raw, true);
        assertEquals(5, forced.size());
        assertEquals(InputType.DIRECT_HTTP, forced.get(0).getType());
        assertEquals(InputType.DIRECT_HTTP, forced.get(1).getType());
        assertEquals(InputType.DIRECT_HTTP, forced.get(2).getType());
        assertEquals(InputType.UNKNOWN, forced.get(3).getType()); // magnet rejected in forceDirect
        assertEquals(InputType.UNKNOWN, forced.get(4).getType());
    }
}
