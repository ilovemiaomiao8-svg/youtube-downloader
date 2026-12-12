package com.ytdl.download;

import com.sun.net.httpserver.HttpServer;
import com.ytdl.bt.BtConfig;
import com.ytdl.bt.TrackerListUpdater;
import com.ytdl.gui.GuiConfig;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;
import com.ytdl.util.FileCategoryRouter;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class Phase5SchedulerAndTrackersTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void schedulerEvaluatesSameDayOvernightAndTransitionsOnlyOnChange() {
        DownloadScheduler.ScheduleConfig cfg = new DownloadScheduler.ScheduleConfig();
        cfg.setEnabled(false);
        assertEquals(DownloadScheduler.ScheduleMode.DISABLED,
                DownloadScheduler.evaluate(LocalDateTime.of(2026, 6, 1, 12, 0), cfg));

        // Same-day quiet window: 08:00 - 23:59 Mon..Fri (2026-06-01 is Monday)
        cfg.setEnabled(true);
        cfg.setQuietStart("08:00");
        cfg.setQuietEnd("23:59");
        cfg.setQuietAction(DownloadScheduler.QuietAction.SNAIL_MODE);
        cfg.setActiveDays("MON,TUE,WED,THU,FRI");

        assertEquals(DownloadScheduler.ScheduleMode.QUIET_SNAIL,
                DownloadScheduler.evaluate(LocalDateTime.of(2026, 6, 1, 10, 30), cfg));
        assertEquals(DownloadScheduler.ScheduleMode.OFF_PEAK,
                DownloadScheduler.evaluate(LocalDateTime.of(2026, 6, 1, 3, 15), cfg));
        // Saturday (2026-06-06) should be OFF_PEAK even at noon
        assertEquals(DownloadScheduler.ScheduleMode.OFF_PEAK,
                DownloadScheduler.evaluate(LocalDateTime.of(2026, 6, 6, 12, 0), cfg));

        // Overnight wrap-around window: 23:00 - 07:00 on Friday night -> extends into Saturday 02:00!
        cfg.setQuietStart("23:00");
        cfg.setQuietEnd("07:00");
        cfg.setQuietAction(DownloadScheduler.QuietAction.PAUSE_ALL);
        cfg.setActiveDays("FRI");

        // Friday 23:30 -> QUIET_PAUSE
        assertEquals(DownloadScheduler.ScheduleMode.QUIET_PAUSE,
                DownloadScheduler.evaluate(LocalDateTime.of(2026, 6, 5, 23, 30), cfg));
        // Saturday 02:00 -> still inside Friday's overnight window!
        assertEquals(DownloadScheduler.ScheduleMode.QUIET_PAUSE,
                DownloadScheduler.evaluate(LocalDateTime.of(2026, 6, 6, 2, 0), cfg));
        // Saturday 08:00 -> OFF_PEAK
        assertEquals(DownloadScheduler.ScheduleMode.OFF_PEAK,
                DownloadScheduler.evaluate(LocalDateTime.of(2026, 6, 6, 8, 0), cfg));
        // Friday 02:00 -> Thursday was NOT active -> OFF_PEAK
        assertEquals(DownloadScheduler.ScheduleMode.OFF_PEAK,
                DownloadScheduler.evaluate(LocalDateTime.of(2026, 6, 5, 2, 0), cfg));

        // Transition hook firing check (must not spam on duplicate ticks)
        AtomicInteger pauseCalls = new AtomicInteger();
        AtomicInteger resumeCalls = new AtomicInteger();
        AtomicInteger snailFalseCalls = new AtomicInteger();
        DownloadScheduler scheduler = new DownloadScheduler(new DownloadScheduler.Hooks() {
            @Override
            public void setSnailMode(boolean enabled) {
                if (!enabled) {
                    snailFalseCalls.incrementAndGet();
                }
            }

            @Override
            public void pauseAll() {
                pauseCalls.incrementAndGet();
            }

            @Override
            public void resumeAll() {
                resumeCalls.incrementAndGet();
            }

            @Override
            public void onScheduleTransition(DownloadScheduler.ScheduleMode mode) {
            }
        });
        scheduler.updateConfig(cfg);
        scheduler.tick(LocalDateTime.of(2026, 6, 5, 23, 30));
        scheduler.tick(LocalDateTime.of(2026, 6, 5, 23, 35)); // same mode -> no extra call
        scheduler.tick(LocalDateTime.of(2026, 6, 6, 8, 0));   // exit quiet -> resume + snail off
        scheduler.tick(LocalDateTime.of(2026, 6, 6, 8, 5));   // same mode -> no extra call
        scheduler.stop();

        assertEquals(1, pauseCalls.get());
        assertEquals(1, resumeCalls.get());
        assertEquals(1, snailFalseCalls.get());
        assertTrue(DownloadScheduler.isValidTimeString("08:00"));
        assertFalse(DownloadScheduler.isValidTimeString("25:99"));
    }

    @Test
    public void fileCategoryRouterCategorizesSafelyAndBlocksTraversal() throws Exception {
        Path tempDir = temporaryFolder.newFolder("cat").toPath();

        assertEquals("Videos", FileCategoryRouter.resolveCategorySubdir("movie.MP4", null));
        assertEquals("Audio", FileCategoryRouter.resolveCategorySubdir("song.flac", null));
        assertEquals("Archives", FileCategoryRouter.resolveCategorySubdir("backup.7z", null));
        assertEquals("Software", FileCategoryRouter.resolveCategorySubdir("setup.exe", null));
        assertEquals("Documents", FileCategoryRouter.resolveCategorySubdir("manual.pdf", null));
        assertNull(FileCategoryRouter.resolveCategorySubdir("unknown.xyz", null));

        // Path traversal rules must be ignored
        String maliciousRules = "mp4=../../escape\nmkv=sub/nested\nzip=C:bad\nmp3=MyMusic";
        assertNull(FileCategoryRouter.resolveCategorySubdir("clip.mp4", maliciousRules));
        assertNull(FileCategoryRouter.resolveCategorySubdir("clip.mkv", maliciousRules));
        assertNull(FileCategoryRouter.resolveCategorySubdir("a.zip", maliciousRules));
        assertEquals("MyMusic", FileCategoryRouter.resolveCategorySubdir("track.mp3", maliciousRules));

        // Disabled -> leaves file in place
        Path video1 = tempDir.resolve("demo.mp4");
        Files.write(video1, "video-bytes".getBytes(StandardCharsets.UTF_8));
        Path untouched = FileCategoryRouter.relocateCompletedFile(tempDir, video1, false, null, false);
        assertEquals(video1, untouched);
        assertTrue(Files.isRegularFile(video1));

        // Enabled -> moves into Videos/demo.mp4
        Path moved1 = FileCategoryRouter.relocateCompletedFile(tempDir, video1, true, null, false);
        assertEquals(tempDir.resolve("Videos").resolve("demo.mp4"), moved1);
        assertTrue(Files.isRegularFile(moved1));
        assertFalse(Files.exists(video1));

        // Already inside Videos/ -> does not double-nest into Videos/Videos/
        Path noDoubleNest = FileCategoryRouter.relocateCompletedFile(tempDir, moved1, true, null, false);
        assertEquals(moved1, noDoubleNest);

        // Collision auto-rename when overwrite=false
        Path video2 = tempDir.resolve("demo.mp4");
        Files.write(video2, "video-bytes-2".getBytes(StandardCharsets.UTF_8));
        Path moved2 = FileCategoryRouter.relocateCompletedFile(tempDir, video2, true, null, false);
        assertEquals(tempDir.resolve("Videos").resolve("demo (1).mp4"), moved2);
        assertTrue(Files.isRegularFile(moved2));
    }

    @Test
    public void trackerListUpdaterFallsBackAcrossMirrorsAndIntegratesWithBtConfig() throws Exception {
        Path tempDir = temporaryFolder.newFolder("trackers").toPath();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/broken.txt", ex -> {
                byte[] body = "service unavailable".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(503, body.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(body);
                }
            });
            server.createContext("/best.txt", ex -> {
                String payload = "# comment line\n\n"
                        + "udp://tracker.example.org:1337/announce\n"
                        + "https://tracker.mirror.net:443/announce\n"
                        + "udp://tracker.example.org:1337/announce\n" // duplicate
                        + "ftp://invalid.scheme/announce\n"
                        + "not-a-uri\n";
                byte[] body = payload.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, body.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(body);
                }
            });
            server.start();

            int port = server.getAddress().getPort();
            List<String> mirrors = Arrays.asList(
                    "http://127.0.0.1:" + port + "/broken.txt",
                    "http://127.0.0.1:" + port + "/best.txt");
            Path cacheFile = tempDir.resolve("bt_trackers_cache.txt");

            TrackerListUpdater updater = new TrackerListUpdater(new HttpHelper(ProxyConfig.direct(), 5000, 5000));
            TrackerListUpdater.UpdateResult result = updater.updateFromUrls(mirrors, cacheFile);

            assertEquals(2, result.getTrackers().size());
            assertEquals("udp://tracker.example.org:1337/announce", result.getTrackers().get(0));
            assertEquals("https://tracker.mirror.net:443/announce", result.getTrackers().get(1));
            assertTrue(result.getSourceUrl().endsWith("/best.txt"));
            assertTrue(Files.isRegularFile(cacheFile));

            // Verify BtConfig merges extra + cached + default trackers cleanly
            BtConfig bt = new BtConfig();
            bt.setExtraTrackers("http://custom.tracker.local:8080/announce");
            List<String> effective = bt.resolveEffectiveTrackers(cacheFile);
            assertEquals("http://custom.tracker.local:8080/announce", effective.get(0));
            assertTrue(effective.contains("udp://tracker.example.org:1337/announce"));
            assertTrue(effective.contains("https://tracker.mirror.net:443/announce"));
            assertTrue(effective.containsAll(BtConfig.DEFAULT_PUBLIC_TRACKERS));

            // Refresh interval check
            assertTrue(TrackerListUpdater.isRefreshDue(0L, System.currentTimeMillis()));
            assertFalse(TrackerListUpdater.isRefreshDue(result.getUpdatedAtEpochMs(), result.getUpdatedAtEpochMs() + 3600_000L));
            assertTrue(TrackerListUpdater.isRefreshDue(result.getUpdatedAtEpochMs(),
                    result.getUpdatedAtEpochMs() + TrackerListUpdater.AUTO_REFRESH_INTERVAL_MS + 1000L));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void guiConfigPersistsPhase5FieldsRoundTrip() throws Exception {
        File cfgFile = new File(temporaryFolder.newFolder("cfg"), "gui_config.json");
        GuiConfig cfg = new GuiConfig();
        cfg.setAutoCategorizeLocalFiles(true);
        cfg.setLocalCategoryRules("mp4=Films\nzip=Packs");
        cfg.getSchedule().setEnabled(true);
        cfg.getSchedule().setQuietStart("09:30");
        cfg.getSchedule().setQuietEnd("22:15");
        cfg.getSchedule().setQuietAction(DownloadScheduler.QuietAction.PAUSE_ALL);
        cfg.getSchedule().setAutoResumeOffPeak(false);
        cfg.getSchedule().setActiveDays("MON,WED,FRI");
        cfg.getBt().setAutoUpdateTrackers(false);
        cfg.getBt().setTrackerListUrls("https://example.com/trackers.txt");
        cfg.getBt().setLastTrackersUpdatedEpochMs(1700000000000L);
        cfg.saveToFile(cfgFile);

        GuiConfig reloaded = GuiConfig.loadFromFile(cfgFile);
        assertTrue(reloaded.isAutoCategorizeLocalFiles());
        assertEquals("mp4=Films\nzip=Packs", reloaded.getLocalCategoryRules());
        assertTrue(reloaded.getSchedule().isEnabled());
        assertEquals("09:30", reloaded.getSchedule().getQuietStart());
        assertEquals("22:15", reloaded.getSchedule().getQuietEnd());
        assertEquals(DownloadScheduler.QuietAction.PAUSE_ALL, reloaded.getSchedule().getQuietAction());
        assertFalse(reloaded.getSchedule().isAutoResumeOffPeak());
        assertTrue(reloaded.getSchedule().resolveActiveDaySet().contains(DayOfWeek.MONDAY));
        assertFalse(reloaded.getSchedule().resolveActiveDaySet().contains(DayOfWeek.SUNDAY));
        assertFalse(reloaded.getBt().isAutoUpdateTrackers());
        assertEquals("https://example.com/trackers.txt", reloaded.getBt().getTrackerListUrls());
        assertEquals(1700000000000L, reloaded.getBt().getLastTrackersUpdatedEpochMs());
    }
}
