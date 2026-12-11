package com.ytdl.bt;

import org.junit.Test;
import org.libtorrent4j.SettingsPack;
import org.libtorrent4j.swig.settings_pack;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class BtConfigAndEngineTest {

    @Test
    public void defaultsEnforceConservativeUploadAndDiskProtection() {
        BtConfig cfg = new BtConfig();
        assertEquals(512, cfg.getMaxUploadRateKBps());
        assertEquals(4, cfg.getMaxUploadSlots());
        assertEquals(120, cfg.getMaxConnections());
        assertEquals(16, cfg.getMaxQueuedDiskBytesMB());
        assertEquals(2, cfg.getDiskIoThreads());
        assertTrue(cfg.isSparseAllocation());
        assertTrue(cfg.isEnableOsCache());
        assertFalse(cfg.isSeedAfterComplete());
        assertEquals(1.0, cfg.getSeedRatioLimit(), 0.001);
        assertEquals("", cfg.getBtProxyUrl());
        assertTrue(cfg.isUseDefaultTrackers());
        assertTrue(cfg.resolveEffectiveTrackers().size() >= 5);
    }

    @Test
    public void parsesCliRateLimitSpecs() {
        assertEquals(0, BtConfig.parseRateLimitKBps("0"));
        assertEquals(0, BtConfig.parseRateLimitKBps("unlimited"));
        assertEquals(512, BtConfig.parseRateLimitKBps("512K"));
        assertEquals(512, BtConfig.parseRateLimitKBps("512KB/s"));
        assertEquals(2048, BtConfig.parseRateLimitKBps("2M"));
        assertEquals(1536, BtConfig.parseRateLimitKBps("1.5MB/s"));
    }

    @Test
    public void mergesCustomAndDefaultTrackers() {
        BtConfig cfg = new BtConfig();
        cfg.setExtraTrackers("udp://custom.tracker.test:1337/announce\ninvalid-line\nhttps://my.tracker/announce");
        List<String> trackers = cfg.resolveEffectiveTrackers();
        assertTrue(trackers.contains("udp://custom.tracker.test:1337/announce"));
        assertTrue(trackers.contains("https://my.tracker/announce"));
        assertFalse(trackers.contains("invalid-line"));
        assertTrue(trackers.size() > 2);
    }

    @Test
    public void nativeLibraryLoadsAndParsesSyntheticTorrentAndAppliesProtectionSettings() throws Exception {
        BtNativeLoader.ensureLoaded();

        // Build a minimal valid single-file bencoded .torrent in memory (1 piece = 262144 bytes, 20-byte SHA1)
        String announce = "http://tracker.example.com/announce";
        String fileName = "sample.video";
        String twentyZeroBytes = new String(new byte[20], StandardCharsets.ISO_8859_1);
        String bencode = "d8:announce" + announce.length() + ":" + announce
                + "4:infod"
                + "6:lengthi262144e"
                + "4:name" + fileName.length() + ":" + fileName
                + "12:piece lengthi262144e"
                + "6:pieces20:" + twentyZeroBytes
                + "ee";
        byte[] rawTorrent = bencode.getBytes(StandardCharsets.ISO_8859_1);

        TorrentMetadata meta = BtEngine.parseTorrentBytes(rawTorrent, null);
        assertNotNull(meta);
        assertEquals("sample.video", meta.getName());
        assertEquals(262144L, meta.getTotalSize());
        assertEquals(1, meta.getNonPadFileCount());
        assertEquals(40, meta.getInfoHashHex().length());
        assertTrue(meta.getMagnetUri().contains(meta.getInfoHashHex()));

        // Verify SettingsPack faithfully applies upload caps, disk protection, and SOCKS5 proxy
        BtConfig cfg = new BtConfig();
        cfg.setMaxUploadRateKBps(256);
        cfg.setMaxUploadSlots(3);
        cfg.setMaxQueuedDiskBytesMB(12);
        cfg.setDiskIoThreads(2);
        cfg.setBtProxyUrl("socks5://127.0.0.1:7897");

        SettingsPack sp = BtEngine.buildSettingsPack(cfg);
        assertEquals(256 * 1024, sp.uploadRateLimit());
        assertEquals(3, sp.getInteger(settings_pack.int_types.unchoke_slots_limit.swigValue()));
        assertEquals(12 * 1024 * 1024, sp.maxQueuedDiskBytes());
        assertEquals(2, sp.getInteger(settings_pack.int_types.aio_threads.swigValue()));
        assertEquals(settings_pack.io_buffer_mode_t.enable_os_cache.swigValue(),
                sp.getInteger(settings_pack.int_types.disk_io_write_mode.swigValue()));
        assertTrue(sp.getBoolean(settings_pack.bool_types.rate_limit_ip_overhead.swigValue()));
        assertTrue(sp.getBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue()));
        assertTrue(sp.getBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue()));
        assertTrue(sp.getDhtBootstrapNodes().contains("87.98.162.88:6881"));
        assertTrue(BtNetworkHelper.isTunAddress("172.19.0.1"));
        assertTrue(BtNetworkHelper.isTunAddress("198.18.0.55"));
        assertFalse(BtNetworkHelper.isTunAddress("192.168.31.245"));
        assertEquals(settings_pack.proxy_type_t.socks5.swigValue(),
                sp.getInteger(settings_pack.int_types.proxy_type.swigValue()));
        assertEquals("127.0.0.1", sp.getString(settings_pack.string_types.proxy_hostname.swigValue()));
        assertEquals(7897, sp.getInteger(settings_pack.int_types.proxy_port.swigValue()));

        // Smoke test starting and shutting down the native session cleanly
        BtConfig startCfg = new BtConfig();
        startCfg.setListenPort(0); // ephemeral port for test safety
        startCfg.setEnableDht(false);
        BtEngine engine = new BtEngine(startCfg);
        try {
            engine.ensureStarted();
            assertTrue(engine.isStarted());
        } finally {
            engine.shutdown();
            assertFalse(engine.isStarted());
        }
    }
}
