package com.ytdl.gui;

import com.ytdl.net.InputClassifier;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.scene.input.Clipboard;
import javafx.util.Duration;

import java.net.URI;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Lightweight JavaFX clipboard watcher that detects copied downloadable URLs (YouTube, Bilibili,
 * Magnet, InfoHash, .torrent, .m3u8, and direct downloadable files) with deduplication.
 */
public final class ClipboardWatcher {

    private static final int MAX_CLIPBOARD_LENGTH = 2048;

    private static final Set<String> DIRECT_FILE_EXTENSIONS = new HashSet<>(Arrays.asList(
            ".zip", ".rar", ".7z", ".tar", ".gz", ".xz", ".bz2", ".zst",
            ".iso", ".img", ".dmg", ".exe", ".msi", ".deb", ".rpm", ".apk", ".appimage",
            ".mp4", ".mkv", ".webm", ".mov", ".avi", ".flv", ".ts", ".m3u8",
            ".mp3", ".m4a", ".flac", ".wav", ".ogg", ".opus", ".aac",
            ".pdf", ".epub", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx",
            ".bin", ".pkg", ".jar", ".war", ".torrent"
    ));

    private final Consumer<InputClassifier.Result> onLinkDetected;
    private final Predicate<String> shouldSuppress;
    private final Timeline pollTimeline;

    private boolean enabled = false;
    private String lastSeenRaw = "";

    public ClipboardWatcher(Consumer<InputClassifier.Result> onLinkDetected,
                            Predicate<String> shouldSuppress) {
        this.onLinkDetected = onLinkDetected;
        this.shouldSuppress = shouldSuppress;
        this.pollTimeline = new Timeline(new KeyFrame(Duration.millis(900), e -> pollOnce()));
        this.pollTimeline.setCycleCount(Timeline.INDEFINITE);
    }

    public void setEnabled(boolean enabled) {
        if (this.enabled == enabled) {
            return;
        }
        this.enabled = enabled;
        if (enabled) {
            // Snapshot current clipboard so enabling does not immediately trigger on stale content
            lastSeenRaw = readClipboardTextSafely();
            pollTimeline.play();
        } else {
            pollTimeline.stop();
            ClipboardToastDialog.closeActive();
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void stop() {
        enabled = false;
        pollTimeline.stop();
        ClipboardToastDialog.closeActive();
    }

    private void pollOnce() {
        if (!enabled) {
            return;
        }
        String current = readClipboardTextSafely();
        if (current.isEmpty() || current.equals(lastSeenRaw)) {
            return;
        }
        lastSeenRaw = current;

        InputClassifier.Result detected = detectDownloadableCandidate(current);
        if (detected == null) {
            return;
        }
        if (shouldSuppress != null && shouldSuppress.test(detected.getNormalizedInput())) {
            return;
        }
        if (onLinkDetected != null) {
            onLinkDetected.accept(detected);
        }
    }

    private static String readClipboardTextSafely() {
        try {
            Clipboard cb = Clipboard.getSystemClipboard();
            if (cb != null && cb.hasString()) {
                String text = cb.getString();
                return text != null ? text.trim() : "";
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /**
     * Pure classification filter for clipboard text: accepts YouTube, Bilibili, Magnet/Torrent,
     * and direct downloadable file/stream URLs while ignoring ordinary webpage URLs or prose.
     */
    public static InputClassifier.Result detectDownloadableCandidate(String rawText) {
        if (rawText == null) {
            return null;
        }
        String trimmed = rawText.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_CLIPBOARD_LENGTH) {
            return null;
        }
        // Ignore multi-line text or text containing whitespace (prose/paragraphs)
        if (trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\r') >= 0 || trimmed.indexOf(' ') >= 0) {
            return null;
        }

        InputClassifier.Result result = InputClassifier.classify(trimmed);
        switch (result.getType()) {
            case YOUTUBE:
            case BILIBILI:
            case BITTORRENT:
            case HLS_STREAM:
                return result;
            case DIRECT_HTTP:
                return looksLikeDownloadableDirectUrl(result.getNormalizedInput()) ? result : null;
            default:
                return null;
        }
    }

    static boolean looksLikeDownloadableDirectUrl(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        try {
            URI uri = URI.create(url);
            String path = uri.getPath();
            if (path == null || path.isEmpty() || "/".equals(path)) {
                return false;
            }
            String lowerPath = path.toLowerCase(Locale.ROOT);
            for (String ext : DIRECT_FILE_EXTENSIONS) {
                if (lowerPath.endsWith(ext)) {
                    return true;
                }
            }
            String query = uri.getQuery();
            if (query != null) {
                String lowerQuery = query.toLowerCase(Locale.ROOT);
                if (lowerQuery.contains("response-content-disposition=")
                        || lowerQuery.contains("attname=")
                        || lowerQuery.contains(".m3u8")) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }
}
