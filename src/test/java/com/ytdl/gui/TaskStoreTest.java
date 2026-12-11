package com.ytdl.gui;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TaskStoreTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testSaveAndRestoreConvertsInFlightToPaused() {
        File storeFile = new File(tempFolder.getRoot(), "gui_tasks.json");
        TaskStore store = new TaskStore(storeFile);

        DownloadTask active = new DownloadTask(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                "Active Video", "Author", "YouTube", "1080p", null, "1080p H.264+AAC",
                "downloads", "downloads/Active Video.mp4");
        active.setStatus(DownloadTask.Status.DOWNLOADING);
        active.setDownloadedBytes(10_000_000L);
        active.setTotalBytes(25_000_000L);

        DownloadTask done = new DownloadTask(
                "https://www.bilibili.com/video/BV1xx411c7mD",
                "Done Video", "UP", "Bilibili", "best", null, "1080p",
                "downloads", "downloads/Done Video.mp4");
        done.setStatus(DownloadTask.Status.COMPLETED);
        done.setDownloadedBytes(12_000_000L);
        done.setTotalBytes(12_000_000L);

        store.saveTasks(Arrays.asList(active, done));

        List<DownloadTask> loaded = store.loadTasks();
        assertEquals(2, loaded.size());

        DownloadTask restoredActive = loaded.get(0);
        assertEquals(DownloadTask.Status.PAUSED, restoredActive.getStatus());
        assertEquals(10_000_000L, restoredActive.getDownloadedBytes());
        assertEquals(25_000_000L, restoredActive.getTotalBytes());
        assertTrue(restoredActive.isResumed());
        assertEquals("downloads/Active Video.mp4", restoredActive.getTargetFilePath());

        DownloadTask restoredDone = loaded.get(1);
        assertEquals(DownloadTask.Status.COMPLETED, restoredDone.getStatus());
    }

    @Test
    public void testSaveAndRestoreBtTaskFieldsAndSeedingCompletion() {
        File storeFile = new File(tempFolder.getRoot(), "gui_bt_tasks.json");
        TaskStore store = new TaskStore(storeFile);

        DownloadTask seeding = new DownloadTask(
                "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
                "Ubuntu ISO", "BitTorrent", "BT", "bt", null, "BT · 已选 2 个文件",
                "downloads", "downloads/Ubuntu ISO");
        seeding.setStatus(DownloadTask.Status.SEEDING);
        seeding.setBtSelectedFiles("0,2");
        seeding.setBtInfoHash("0123456789abcdef0123456789abcdef01234567");
        seeding.setDownloadedBytes(100_000L);
        seeding.setTotalBytes(100_000L);
        seeding.setTotalUploadedBytes(50_000L);

        store.saveTasks(Arrays.asList(seeding));

        List<DownloadTask> loaded = store.loadTasks();
        assertEquals(1, loaded.size());
        DownloadTask restored = loaded.get(0);
        assertTrue(restored.isBtTask());
        assertEquals(DownloadTask.Status.COMPLETED, restored.getStatus());
        assertEquals("0,2", restored.getBtSelectedFiles());
        assertEquals("0123456789abcdef0123456789abcdef01234567", restored.getBtInfoHash());
        assertEquals(50_000L, restored.getTotalUploadedBytes());
    }
}
