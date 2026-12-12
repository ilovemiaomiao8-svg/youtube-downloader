package com.ytdl.cli;

import com.ytdl.net.DirectFileMetadata;
import com.ytdl.util.FormatUtils;

import java.io.PrintStream;

/**
 * Formats probed direct HTTP/HTTPS file metadata for CLI and interactive shell display.
 */
public final class DirectCliPrinter {

    private DirectCliPrinter() {
    }

    public static void printMetadataSummary(PrintStream out, DirectFileMetadata meta) {
        if (out == null || meta == null) {
            return;
        }
        out.println("------------------------------------------------------------------------");
        out.println("File Name    : " + (meta.getSuggestedFilename() != null ? meta.getSuggestedFilename() : "download"));
        out.println("File Size    : " + (meta.isKnownLength()
                ? FormatUtils.formatBytes(meta.getContentLength()) + " (" + meta.getContentLength() + " bytes)"
                : "Unknown (streaming)"));
        out.println("Content-Type : " + (meta.getContentType() != null ? meta.getContentType() : "unknown"));
        out.println("Resume/Range : " + (meta.isSupportsRange()
                ? "Supported (multi-thread + resumable)"
                : "Not supported (single-stream)"));
        if (meta.getFinalUrl() != null && !meta.getFinalUrl().equals(meta.getSourceUrl())) {
            out.println("Final URL    : " + meta.getFinalUrl());
        }
        if (meta.getEtag() != null) {
            out.println("ETag         : " + meta.getEtag() + (meta.isEtagWeak() ? " (weak)" : ""));
        }
        if (meta.getLastModified() != null) {
            out.println("Last-Modified: " + meta.getLastModified());
        }
        if (meta.getServerDigest() != null) {
            out.println("Server Digest: " + meta.getServerDigest());
        }
        out.println("------------------------------------------------------------------------");

        if (meta.isHtmlWarning()) {
            out.println("WARNING: Server returned an HTML page (text/html) instead of a binary attachment.");
            out.println("         This may be a login/interstitial page. Consider --cookies or -H \"Referer: ...\".");
        }
        if (meta.isTorrentContent()) {
            out.println("NOTE: Response appears to be a .torrent file (use --auto-bt to parse & download its contents).");
        }
    }
}
