package com.ytdl.util;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FilenameSanitizerTest {

    @Test
    public void testReplacesForbiddenCharsAndNormalizesUnicodeToNfc() {
        String sanitized = FilenameSanitizer.sanitize("Sample Video: Java/C++ <Guide>? \"2026\" *Full* Cafe\u0301", "fallbackId");
        // NFD Cafe\u0301 is normalized to NFC Caf\u00e9 for Synology/Windows/macOS compatibility
        assertEquals("Sample Video_ Java_C++ _Guide__ _2026_ _Full_ Caf\u00e9", sanitized);
    }

    @Test
    public void testTrailingDotsAndReservedNames() {
        assertEquals("hello", FilenameSanitizer.sanitize("  hello...  ", "id"));
        assertEquals("_CON", FilenameSanitizer.sanitize("CON", "id"));
        assertEquals("_nul.txt", FilenameSanitizer.sanitize("nul.txt", "id"));
    }

    @Test
    public void testEmptyFallsBackToId() {
        assertEquals("aBcDeFgHiJk", FilenameSanitizer.sanitize("   ...  ", "aBcDeFgHiJk"));
        assertEquals("aBcDeFgHiJk", FilenameSanitizer.sanitize(null, "aBcDeFgHiJk"));
    }

    @Test
    public void testLengthLimitDoesNotBreakSurrogates() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 80; i++) {
            sb.append("\uD83C\uDFAC"); // movie clapperboard emoji (2 chars each)
        }
        String result = FilenameSanitizer.sanitize(sb.toString(), "id");
        assertTrue(result.length() <= 120);
        // Ensure final char is never an unpaired high surrogate
        assertFalse(Character.isHighSurrogate(result.charAt(result.length() - 1)));
    }

    @Test
    public void testPathTraversalAndCrossPlatformBasenameBlocked() {
        Path base = Paths.get("C:/downloads").toAbsolutePath().normalize();

        Path p1 = FilenameSanitizer.resolveSafeChildPath(base, "../../etc/passwd", "fallback.bin", true);
        assertEquals(base, p1.getParent());
        assertEquals("passwd", p1.getFileName().toString());

        Path p2 = FilenameSanitizer.resolveSafeChildPath(base, "..\\..\\Windows\\System32\\evil.exe", "fallback.bin", true);
        assertEquals(base, p2.getParent());
        assertEquals("evil.exe", p2.getFileName().toString());

        Path p3 = FilenameSanitizer.resolveSafeChildPath(base, "C:secret.zip", "fallback.bin", true);
        assertEquals("secret.zip", p3.getFileName().toString());

        Path p4 = FilenameSanitizer.resolveSafeChildPath(base, "\\\\host\\share\\payload.msi", "fallback.bin", true);
        assertEquals("payload.msi", p4.getFileName().toString());

        Path p5 = FilenameSanitizer.resolveSafeChildPath(base, "..", "fallback.bin", true);
        assertEquals("fallback.bin", p5.getFileName().toString());
    }

    @Test
    public void testBidiRtloAndZeroWidthCharactersStripped() {
        String spoofed = "invoice\u202Egpj.exe";
        String safe = FilenameSanitizer.sanitizePreservingExtension(spoofed, null, "fallback", true);
        assertEquals("invoicegpj.exe", safe);
        assertFalse(safe.contains("\u202E"));

        String zw = "\uFEFFreport\u200B_2026\u200D.pdf";
        assertEquals("report_2026.pdf", FilenameSanitizer.sanitizePreservingExtension(zw, null, "fallback", true));
    }

    @Test
    public void testWindowsReservedNamesIncludingSuperscriptsAndAds() {
        assertEquals("_CON.zip", FilenameSanitizer.sanitizePreservingExtension("CON.zip", null, "fallback", true));
        assertEquals("_COM\u00B9.txt", FilenameSanitizer.sanitizePreservingExtension("COM\u00B9.txt", null, "fallback", true));
        assertEquals("_LPT\u00B3.tar.gz", FilenameSanitizer.sanitizePreservingExtension("LPT\u00B3.tar.gz", null, "fallback", true));
        assertEquals("a.txt_evil.exe", FilenameSanitizer.sanitizePreservingExtension("a.txt:evil.exe", null, "fallback", true));
    }

    @Test
    public void testPreservesCompoundExtensionUnderMaxPathBudget() {
        Path dir = Paths.get("C:/Users/tester/Downloads/project-releases");
        StringBuilder longStem = new StringBuilder();
        for (int i = 0; i < 240; i++) {
            longStem.append('a');
        }
        String raw = longStem + ".tar.gz";

        String safe = FilenameSanitizer.sanitizePreservingExtension(raw, dir, "fallback", true);
        assertTrue("Must preserve .tar.gz extension: " + safe, safe.endsWith(".tar.gz"));

        int totalWithTempSuffix = dir.toAbsolutePath().normalize().toString().length()
                + 1 + safe.length() + FilenameSanitizer.TEMP_SUFFIX_RESERVE;
        assertTrue("Total path + temp suffix must fit 259 chars, got " + totalWithTempSuffix,
                totalWithTempSuffix <= FilenameSanitizer.WINDOWS_MAX_PATH_BUDGET);
    }

    @Test
    public void testDeepDirectoryFallsBackToShortHashName() {
        StringBuilder deep = new StringBuilder("C:/a");
        for (int i = 0; i < 25; i++) {
            deep.append("/subdir_12345");
        }
        Path deepDir = Paths.get(deep.toString());
        String safe = FilenameSanitizer.sanitizePreservingExtension("very_long_archive_name.zip", deepDir, "fallback", true);
        assertTrue("Expected short hash fallback starting with dl_, got: " + safe, safe.startsWith("dl_"));
        assertTrue(safe.length() <= 15);
    }

    @Test
    public void testUtf8ComponentByteLimitForCjkCharacters() {
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < 120; i++) {
            cjk.append('\u6D4B'); // 3 bytes in UTF-8 -> 360 bytes total
        }
        String safe = FilenameSanitizer.sanitizePreservingExtension(cjk + ".mp4", null, "fallback", false);
        assertTrue(safe.endsWith(".mp4"));
        assertTrue(safe.getBytes(StandardCharsets.UTF_8).length <= FilenameSanitizer.MAX_UTF8_COMPONENT_BYTES);
    }

    @Test
    public void testSynologyEcryptfs143ByteLimitAndNfcNormalization() {
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < 80; i++) {
            cjk.append('\u7FA4'); // 3 bytes each -> 240 bytes
        }
        String safe = FilenameSanitizer.sanitizePreservingExtension(
                cjk + ".tar.gz", null, "fallback", false, FilenameSanitizer.MAX_SYNOLOGY_ECRYPTFS_BYTES);
        assertTrue("Compound extension preserved: " + safe, safe.endsWith(".tar.gz"));
        assertTrue("Must fit 143-byte eCryptfs limit, got " + safe.getBytes(StandardCharsets.UTF_8).length,
                safe.getBytes(StandardCharsets.UTF_8).length <= FilenameSanitizer.MAX_SYNOLOGY_ECRYPTFS_BYTES);

        String nfc = FilenameSanitizer.sanitizePreservingExtension("Re\u0301sume\u0301.pdf", null, "fallback", false);
        assertEquals("R\u00e9sum\u00e9.pdf", nfc);
    }

    @Test
    public void testSynologySystemEntriesAndRelativePathSanitization() {
        assertTrue(FilenameSanitizer.isSynologySystemEntry("@eaDir"));
        assertTrue(FilenameSanitizer.isSynologySystemEntry("#recycle"));
        assertTrue(FilenameSanitizer.isSynologySystemEntry("#snapshot"));
        assertTrue(FilenameSanitizer.isSynologySystemEntry(".DS_Store"));
        assertTrue(FilenameSanitizer.isSynologySystemEntry("Thumbs.db"));
        assertFalse(FilenameSanitizer.isSynologySystemEntry("movie.mkv"));

        java.util.List<String> rel = FilenameSanitizer.sanitizeRelativePathSegmentsForNas(
                "Season 01: Special/Episode 01? Cafe\u0301.mkv", false);
        assertEquals(java.util.Arrays.asList("Season 01_ Special", "Episode 01_ Caf\u00e9.mkv"), rel);
    }
}
