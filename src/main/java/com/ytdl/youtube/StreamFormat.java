package com.ytdl.youtube;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable representation of a single playable media stream (progressive or adaptive).
 */
public final class StreamFormat {

    private final int itag;
    private final String url;
    private final List<String> backupUrls;
    private final Map<String, String> requestHeaders;
    private final String mimeType;
    private final String container;
    private final String codecs;
    private final int width;
    private final int height;
    private final int fps;
    private final String qualityLabel;
    private final int bitrate;
    private final int averageBitrate;
    private final long contentLength;
    private final int audioChannels;
    private final String audioSampleRate;
    private final String audioQuality;
    private final String audioTrackName;
    private final boolean audioTrackDefault;
    private final boolean progressive;
    private final String clientUserAgent;

    private StreamFormat(Builder builder) {
        this.itag = builder.itag;
        this.url = builder.url;
        this.backupUrls = Collections.unmodifiableList(new ArrayList<String>(builder.backupUrls));
        this.requestHeaders = Collections.unmodifiableMap(new LinkedHashMap<String, String>(builder.requestHeaders));
        this.mimeType = builder.mimeType;
        this.container = builder.container;
        this.codecs = builder.codecs;
        this.width = builder.width;
        this.height = builder.height;
        this.fps = builder.fps;
        this.qualityLabel = builder.qualityLabel;
        this.bitrate = builder.bitrate;
        this.averageBitrate = builder.averageBitrate;
        this.contentLength = builder.contentLength;
        this.audioChannels = builder.audioChannels;
        this.audioSampleRate = builder.audioSampleRate;
        this.audioQuality = builder.audioQuality;
        this.audioTrackName = builder.audioTrackName;
        this.audioTrackDefault = builder.audioTrackDefault;
        this.progressive = builder.progressive;
        this.clientUserAgent = builder.clientUserAgent;
    }

    public int getItag() {
        return itag;
    }

    public String getUrl() {
        return url;
    }

    public List<String> getBackupUrls() {
        return backupUrls;
    }

    public Map<String, String> getRequestHeaders() {
        return requestHeaders;
    }

    public String getMimeType() {
        return mimeType;
    }

    public String getContainer() {
        return container;
    }

    public String getCodecs() {
        return codecs;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public int getFps() {
        return fps;
    }

    public String getQualityLabel() {
        return qualityLabel;
    }

    public int getBitrate() {
        return bitrate;
    }

    public int getAverageBitrate() {
        return averageBitrate;
    }

    public long getContentLength() {
        return contentLength;
    }

    public int getAudioChannels() {
        return audioChannels;
    }

    public String getAudioSampleRate() {
        return audioSampleRate;
    }

    public String getAudioQuality() {
        return audioQuality;
    }

    public String getAudioTrackName() {
        return audioTrackName;
    }

    public boolean isAudioTrackDefault() {
        return audioTrackDefault;
    }

    public boolean isProgressive() {
        return progressive;
    }

    public String getClientUserAgent() {
        return clientUserAgent;
    }

    public boolean hasVideo() {
        return mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("video/");
    }

    public boolean hasAudio() {
        if (progressive) {
            return true;
        }
        return mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("audio/");
    }

    public boolean isVideoOnly() {
        return !progressive && hasVideo();
    }

    public boolean isAudioOnly() {
        return !progressive && !hasVideo() && hasAudio();
    }

    public boolean isMp4Container() {
        return "mp4".equalsIgnoreCase(container);
    }

    public boolean isWebmContainer() {
        return "webm".equalsIgnoreCase(container);
    }

    public boolean isH264() {
        return codecs != null && codecs.toLowerCase(Locale.ROOT).contains("avc1");
    }

    public boolean isHevc() {
        if (codecs == null) {
            return false;
        }
        String lower = codecs.toLowerCase(Locale.ROOT);
        return lower.contains("hev1") || lower.contains("hvc1");
    }

    public boolean isVp9() {
        if (codecs == null) {
            return false;
        }
        String lower = codecs.toLowerCase(Locale.ROOT);
        return lower.contains("vp9") || lower.contains("vp09");
    }

    public boolean isAv1() {
        return codecs != null && codecs.toLowerCase(Locale.ROOT).contains("av01");
    }

    public boolean isAac() {
        return codecs != null && codecs.toLowerCase(Locale.ROOT).contains("mp4a");
    }

    public boolean isOpus() {
        return codecs != null && codecs.toLowerCase(Locale.ROOT).contains("opus");
    }

    public boolean isFlac() {
        return codecs != null && codecs.toLowerCase(Locale.ROOT).contains("flac");
    }

    public boolean isDolbyAudio() {
        if (codecs == null) {
            return false;
        }
        String lower = codecs.toLowerCase(Locale.ROOT);
        return lower.contains("ec-3") || lower.contains("ac-3");
    }

    /**
     * Whether this video-only stream can be muxed directly using pure-Java mp4parser.
     */
    public boolean isPureJavaMuxVideo() {
        return isVideoOnly() && isMp4Container() && isH264();
    }

    /**
     * Whether this audio-only stream can be muxed directly using pure-Java mp4parser.
     */
    public boolean isPureJavaMuxAudio() {
        return isAudioOnly() && isMp4Container() && isAac();
    }

    public String getTypeLabel() {
        if (progressive) {
            return "Video+Audio";
        }
        if (isVideoOnly()) {
            return "Video Only";
        }
        if (isAudioOnly()) {
            return "Audio Only";
        }
        return "Unknown";
    }

    public String getResolutionLabel() {
        if (qualityLabel != null && !qualityLabel.isEmpty()) {
            return qualityLabel;
        }
        if (width > 0 && height > 0) {
            return height + "p";
        }
        if (isAudioOnly()) {
            if (averageBitrate > 0) {
                return Math.round(averageBitrate / 1000.0f) + "kbps";
            }
            if (bitrate > 0) {
                return Math.round(bitrate / 1000.0f) + "kbps";
            }
            return "audio";
        }
        return "-";
    }

    public String getShortCodecLabel() {
        if (codecs == null || codecs.isEmpty()) {
            return container != null ? container.toUpperCase(Locale.ROOT) : "-";
        }
        String lower = codecs.toLowerCase(Locale.ROOT);
        if (progressive) {
            String v = lower.contains("avc1") ? "H.264" : (lower.contains("vp9") ? "VP9" : "video");
            String a = lower.contains("mp4a") ? "AAC" : (lower.contains("opus") ? "Opus" : "audio");
            return v + "+" + a;
        }
        if (lower.contains("avc1")) {
            return "H.264";
        }
        if (lower.contains("hev1") || lower.contains("hvc1")) {
            return "HEVC";
        }
        if (lower.contains("av01")) {
            return "AV1";
        }
        if (lower.contains("vp9") || lower.contains("vp09")) {
            return "VP9";
        }
        if (lower.contains("mp4a")) {
            return "AAC";
        }
        if (lower.contains("opus")) {
            return "Opus";
        }
        if (lower.contains("flac")) {
            return "FLAC";
        }
        if (lower.contains("ec-3") || lower.contains("ac-3")) {
            return "Dolby";
        }
        return codecs;
    }

    public String getFileExtension() {
        if (isAudioOnly()) {
            if (isMp4Container()) {
                return "m4a";
            }
            if (isWebmContainer()) {
                return "webm";
            }
        }
        if (container != null && !container.isEmpty()) {
            return container.toLowerCase(Locale.ROOT);
        }
        return "mp4";
    }

    public int getEffectiveBitrate() {
        return averageBitrate > 0 ? averageBitrate : bitrate;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int itag;
        private String url;
        private final List<String> backupUrls = new ArrayList<String>();
        private final Map<String, String> requestHeaders = new LinkedHashMap<String, String>();
        private String mimeType = "";
        private String container = "mp4";
        private String codecs = "";
        private int width;
        private int height;
        private int fps;
        private String qualityLabel = "";
        private int bitrate;
        private int averageBitrate;
        private long contentLength = -1L;
        private int audioChannels;
        private String audioSampleRate = "";
        private String audioQuality = "";
        private String audioTrackName = "";
        private boolean audioTrackDefault = true;
        private boolean progressive;
        private String clientUserAgent = "";

        public Builder itag(int itag) {
            this.itag = itag;
            return this;
        }

        public Builder url(String url) {
            this.url = url;
            return this;
        }

        public Builder backupUrls(List<String> urls) {
            this.backupUrls.clear();
            if (urls != null) {
                for (String u : urls) {
                    if (u != null && !u.trim().isEmpty()) {
                        this.backupUrls.add(u.trim());
                    }
                }
            }
            return this;
        }

        public Builder requestHeader(String name, String value) {
            if (name != null && !name.trim().isEmpty() && value != null) {
                this.requestHeaders.put(name.trim(), value);
            }
            return this;
        }

        public Builder requestHeaders(Map<String, String> headers) {
            this.requestHeaders.clear();
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    requestHeader(entry.getKey(), entry.getValue());
                }
            }
            return this;
        }

        public Builder mimeType(String mimeType) {
            this.mimeType = mimeType != null ? mimeType : "";
            parseMimeType(this.mimeType);
            return this;
        }

        private void parseMimeType(String rawMime) {
            // Example: video/mp4; codecs="avc1.64002A"
            int semi = rawMime.indexOf(';');
            String base = (semi >= 0 ? rawMime.substring(0, semi) : rawMime).trim();
            int slash = base.indexOf('/');
            if (slash >= 0 && slash + 1 < base.length()) {
                this.container = base.substring(slash + 1).trim().toLowerCase(Locale.ROOT);
            }
            int codecIdx = rawMime.indexOf("codecs=");
            if (codecIdx >= 0) {
                String c = rawMime.substring(codecIdx + "codecs=".length()).trim();
                if (c.startsWith("\"")) {
                    int endQuote = c.indexOf('"', 1);
                    if (endQuote > 1) {
                        this.codecs = c.substring(1, endQuote);
                    }
                } else {
                    int nextSemi = c.indexOf(';');
                    this.codecs = (nextSemi >= 0 ? c.substring(0, nextSemi) : c).trim();
                }
            }
        }

        public Builder width(int width) {
            this.width = width;
            return this;
        }

        public Builder height(int height) {
            this.height = height;
            return this;
        }

        public Builder fps(int fps) {
            this.fps = fps;
            return this;
        }

        public Builder qualityLabel(String qualityLabel) {
            this.qualityLabel = qualityLabel != null ? qualityLabel : "";
            return this;
        }

        public Builder bitrate(int bitrate) {
            this.bitrate = bitrate;
            return this;
        }

        public Builder averageBitrate(int averageBitrate) {
            this.averageBitrate = averageBitrate;
            return this;
        }

        public Builder contentLength(long contentLength) {
            this.contentLength = contentLength;
            return this;
        }

        public Builder audioChannels(int audioChannels) {
            this.audioChannels = audioChannels;
            return this;
        }

        public Builder audioSampleRate(String audioSampleRate) {
            this.audioSampleRate = audioSampleRate != null ? audioSampleRate : "";
            return this;
        }

        public Builder audioQuality(String audioQuality) {
            this.audioQuality = audioQuality != null ? audioQuality : "";
            return this;
        }

        public Builder audioTrackName(String audioTrackName) {
            this.audioTrackName = audioTrackName != null ? audioTrackName : "";
            return this;
        }

        public Builder audioTrackDefault(boolean audioTrackDefault) {
            this.audioTrackDefault = audioTrackDefault;
            return this;
        }

        public Builder progressive(boolean progressive) {
            this.progressive = progressive;
            return this;
        }

        public Builder clientUserAgent(String clientUserAgent) {
            this.clientUserAgent = clientUserAgent != null ? clientUserAgent : "";
            return this;
        }

        public StreamFormat build() {
            return new StreamFormat(this);
        }
    }
}
