package com.ytdl.youtube;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Metadata and available media streams for a YouTube video.
 */
public final class VideoInfo {

    private final String videoId;
    private final String title;
    private final String author;
    private final String channelId;
    private final long lengthSeconds;
    private final long viewCount;
    private final boolean liveStream;
    private final String clientUsed;
    private final List<StreamFormat> formats;
    private final String qualityNotice;
    private final boolean loginRecommended;

    public VideoInfo(String videoId,
                     String title,
                     String author,
                     String channelId,
                     long lengthSeconds,
                     long viewCount,
                     boolean liveStream,
                     String clientUsed,
                     List<StreamFormat> formats) {
        this(videoId, title, author, channelId, lengthSeconds, viewCount, liveStream, clientUsed, formats, null, false);
    }

    public VideoInfo(String videoId,
                     String title,
                     String author,
                     String channelId,
                     long lengthSeconds,
                     long viewCount,
                     boolean liveStream,
                     String clientUsed,
                     List<StreamFormat> formats,
                     String qualityNotice,
                     boolean loginRecommended) {
        this.videoId = videoId;
        this.title = title != null ? title : videoId;
        this.author = author != null ? author : "Unknown";
        this.channelId = channelId != null ? channelId : "";
        this.lengthSeconds = lengthSeconds;
        this.viewCount = viewCount;
        this.liveStream = liveStream;
        this.clientUsed = clientUsed != null ? clientUsed : "";
        this.formats = Collections.unmodifiableList(new ArrayList<StreamFormat>(formats));
        this.qualityNotice = qualityNotice;
        this.loginRecommended = loginRecommended;
    }

    public String getVideoId() {
        return videoId;
    }

    public String getTitle() {
        return title;
    }

    public String getAuthor() {
        return author;
    }

    public String getChannelId() {
        return channelId;
    }

    public long getLengthSeconds() {
        return lengthSeconds;
    }

    public long getViewCount() {
        return viewCount;
    }

    public boolean isLiveStream() {
        return liveStream;
    }

    public String getClientUsed() {
        return clientUsed;
    }

    public List<StreamFormat> getFormats() {
        return formats;
    }

    public String getQualityNotice() {
        return qualityNotice;
    }

    public boolean isLoginRecommended() {
        return loginRecommended;
    }

    public List<StreamFormat> getProgressiveFormats() {
        List<StreamFormat> result = new ArrayList<StreamFormat>();
        for (StreamFormat f : formats) {
            if (f.isProgressive()) {
                result.add(f);
            }
        }
        return result;
    }

    public List<StreamFormat> getVideoOnlyFormats() {
        List<StreamFormat> result = new ArrayList<StreamFormat>();
        for (StreamFormat f : formats) {
            if (f.isVideoOnly()) {
                result.add(f);
            }
        }
        return result;
    }

    public List<StreamFormat> getAudioOnlyFormats() {
        List<StreamFormat> result = new ArrayList<StreamFormat>();
        for (StreamFormat f : formats) {
            if (f.isAudioOnly()) {
                result.add(f);
            }
        }
        return result;
    }

    public StreamFormat findByItag(int itag) {
        StreamFormat fallback = null;
        for (StreamFormat f : formats) {
            if (f.getItag() == itag) {
                if (f.isAudioTrackDefault()) {
                    return f;
                }
                if (fallback == null) {
                    fallback = f;
                }
            }
        }
        return fallback;
    }
}
