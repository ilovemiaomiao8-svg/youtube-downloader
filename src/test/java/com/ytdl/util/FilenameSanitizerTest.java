package com.ytdl.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class FilenameSanitizerTest {

    @Test
    public void testReplacesForbiddenCharsAndPreservesUnicode() {
        String sanitized = FilenameSanitizer.sanitize("Sample Video: Java/C++ <Guide>? \"2026\" *Full* Cafe\u0301", "fallbackId");
        assertEquals("Sample Video_ Java_C++ _Guide__ _2026_ _Full_ Cafe\u0301", sanitized);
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
        assertTrue(!Character.isHighSurrogate(result.charAt(result.length() - 1)));
    }
}
