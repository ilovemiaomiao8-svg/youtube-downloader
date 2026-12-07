package com.ytdl.youtube;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Selects the optimal single stream or adaptive video+audio pair based on user quality preference,
 * explicit itag selection, and available muxer capabilities (pure Java vs ffmpeg).
 */
public final class FormatSelector {

    private FormatSelector() {
    }

    /**
     * Represents the resolved download plan: either a single stream or a video+audio pair to mux.
     */
    public static final class DownloadPlan {
        private final StreamFormat primaryStream;
        private final StreamFormat audioStream; // null when single stream
        private final boolean requiresFfmpeg;
        private final String outputExtension;
        private final String note;

        private DownloadPlan(StreamFormat primaryStream,
                             StreamFormat audioStream,
                             boolean requiresFfmpeg,
                             String outputExtension,
                             String note) {
            this.primaryStream = primaryStream;
            this.audioStream = audioStream;
            this.requiresFfmpeg = requiresFfmpeg;
            this.outputExtension = outputExtension;
            this.note = note;
        }

        public static DownloadPlan single(StreamFormat stream, String note) {
            return new DownloadPlan(stream, null, false, stream.getFileExtension(), note);
        }

        public static DownloadPlan muxed(StreamFormat video, StreamFormat audio, boolean requiresFfmpeg, String note) {
            boolean useMkv = requiresFfmpeg
                    && (!video.isMp4Container() || !audio.isMp4Container() || audio.isFlac());
            String ext = useMkv ? "mkv" : "mp4";
            return new DownloadPlan(video, audio, requiresFfmpeg, ext, note);
        }

        public boolean isMuxed() {
            return audioStream != null;
        }

        public StreamFormat getPrimaryStream() {
            return primaryStream;
        }

        public StreamFormat getVideoStream() {
            return primaryStream;
        }

        public StreamFormat getAudioStream() {
            return audioStream;
        }

        public boolean isRequiresFfmpeg() {
            return requiresFfmpeg;
        }

        public String getOutputExtension() {
            return outputExtension;
        }

        public String getNote() {
            return note;
        }
    }

    /**
     * Selects streams according to explicit format spec (-f) or quality preset (-q).
     */
    public static DownloadPlan select(VideoInfo videoInfo,
                                      String formatSpec,
                                      String quality,
                                      boolean ffmpegAvailable) {
        if (formatSpec != null && !formatSpec.trim().isEmpty()) {
            return selectByFormatSpec(videoInfo, formatSpec.trim(), ffmpegAvailable);
        }
        String q = (quality == null || quality.trim().isEmpty())
                ? "best"
                : quality.trim().toLowerCase(Locale.ROOT);
        return selectByQuality(videoInfo, q, ffmpegAvailable);
    }

    private static DownloadPlan selectByFormatSpec(VideoInfo info, String spec, boolean ffmpegAvailable) {
        if (spec.contains("+")) {
            String[] parts = spec.split("\\+");
            if (parts.length != 2) {
                throw new IllegalArgumentException("Invalid format spec: " + spec + " (example: -f 137+140)");
            }
            int videoItag = parseItag(parts[0].trim());
            int audioItag = parseItag(parts[1].trim());
            StreamFormat v = info.findByItag(videoItag);
            StreamFormat a = info.findByItag(audioItag);
            if (v == null) {
                throw new IllegalArgumentException("Video itag not found: " + videoItag + ". Use -F to list available formats.");
            }
            if (a == null) {
                throw new IllegalArgumentException("Audio itag not found: " + audioItag + ". Use -F to list available formats.");
            }
            boolean pureJavaCompatible = v.isPureJavaMuxVideo() && a.isPureJavaMuxAudio();
            if (!pureJavaCompatible && !ffmpegAvailable) {
                throw new IllegalArgumentException(
                        "Selected pair (" + videoItag + "+" + audioItag + ", "
                                + v.getShortCodecLabel() + "+" + a.getShortCodecLabel()
                                + ") requires ffmpeg to mux. Without ffmpeg, choose an H.264 (video/mp4) + AAC (audio/mp4) pair such as 137+140 or 136+140.");
            }
            return DownloadPlan.muxed(v, a, !pureJavaCompatible, "Custom muxed streams (" + videoItag + "+" + audioItag + ")");
        }

        int itag = parseItag(spec);
        StreamFormat fmt = info.findByItag(itag);
        if (fmt == null) {
            throw new IllegalArgumentException("Format itag not found: " + itag + ". Use -F to list available formats.");
        }
        String note = fmt.isVideoOnly()
                ? "Custom single stream (note: video-only without audio; use -f videoItag+audioItag to include audio)"
                : "Custom single stream (itag " + itag + ")";
        return DownloadPlan.single(fmt, note);
    }

    private static DownloadPlan selectByQuality(VideoInfo info, String quality, boolean ffmpegAvailable) {
        // 1. Audio-only mode
        if ("audio".equals(quality) || "m4a".equals(quality) || "audio-only".equals(quality)) {
            StreamFormat audio = pickBestAudio(info, true);
            if (audio == null) {
                audio = pickBestAudio(info, false);
            }
            if (audio == null) {
                throw new IllegalArgumentException("No audio-only streams available for this video.");
            }
            return DownloadPlan.single(audio, "Best audio (" + audio.getShortCodecLabel() + " " + audio.getResolutionLabel() + ")");
        }

        // 2. Progressive-only (single stream, no muxing)
        if ("progressive".equals(quality) || "fast".equals(quality)) {
            StreamFormat prog = pickBestProgressive(info, Integer.MAX_VALUE);
            if (prog == null) {
                // Gracefully fallback to muxed MP4 if YouTube returned no progressive formats
                return selectVideoWithAudio(info, 720, ffmpegAvailable, "No progressive stream available; falling back to adaptive muxed download");
            }
            return DownloadPlan.single(prog, "Progressive MP4 (" + prog.getResolutionLabel() + ")");
        }

        // 3. Resolution presets
        int maxHeight = parseMaxHeight(quality);
        return selectVideoWithAudio(info, maxHeight, ffmpegAvailable, null);
    }

    private static DownloadPlan selectVideoWithAudio(VideoInfo info,
                                                     int maxHeight,
                                                     boolean ffmpegAvailable,
                                                     String overrideNote) {
        StreamFormat bestProg = pickBestProgressive(info, maxHeight);
        StreamFormat bestPureVideo = pickBestVideo(info, maxHeight, true);
        StreamFormat bestPureAudio = pickBestAudio(info, true);

        // If ffmpeg is available and user wants >1080p (or best with >1080p available), check all codecs
        if (ffmpegAvailable) {
            StreamFormat bestAnyVideo = pickBestVideo(info, maxHeight, false);
            StreamFormat bestAnyAudio = pickBestAudio(info, false);
            if (bestAnyVideo != null && bestAnyAudio != null) {
                // Prefer pure-Java H.264+AAC when it achieves the same height (higher universal MP4 compatibility)
                if (bestPureVideo != null && bestPureAudio != null
                        && bestPureVideo.getHeight() >= bestAnyVideo.getHeight()) {
                    if (bestProg != null && bestProg.getHeight() >= bestPureVideo.getHeight()) {
                        return DownloadPlan.single(bestProg,
                                overrideNote != null ? overrideNote : "Progressive MP4 (" + bestProg.getResolutionLabel() + ")");
                    }
                    return DownloadPlan.muxed(bestPureVideo, bestPureAudio, false,
                            overrideNote != null ? overrideNote : "HD MP4 (" + bestPureVideo.getResolutionLabel() + " H.264+AAC)");
                }
                boolean needsFfmpeg = !(bestAnyVideo.isPureJavaMuxVideo() && bestAnyAudio.isPureJavaMuxAudio());
                return DownloadPlan.muxed(bestAnyVideo, bestAnyAudio, needsFfmpeg,
                        overrideNote != null ? overrideNote
                                : "UHD Muxed (" + bestAnyVideo.getResolutionLabel() + " " + bestAnyVideo.getShortCodecLabel() + ")");
            }
        }

        // Pure-Java path (zero external binary required): H.264 MP4 + AAC M4A
        if (bestPureVideo != null && bestPureAudio != null) {
            // If progressive MP4 already equals or exceeds best adaptive H.264 height, skip muxing
            if (bestProg != null && bestProg.getHeight() >= bestPureVideo.getHeight()) {
                return DownloadPlan.single(bestProg,
                        overrideNote != null ? overrideNote : "Progressive MP4 (" + bestProg.getResolutionLabel() + ")");
            }
            String note = overrideNote;
            if (note == null) {
                StreamFormat highestAny = pickBestVideo(info, maxHeight, false);
                if (highestAny != null && highestAny.getHeight() > bestPureVideo.getHeight()) {
                    note = "HD MP4 (" + bestPureVideo.getResolutionLabel() + " H.264+AAC; tip: higher "
                            + highestAny.getResolutionLabel() + " " + highestAny.getShortCodecLabel()
                            + " stream detected, install ffmpeg to mux 2K/4K)";
                } else {
                    note = "HD MP4 (" + bestPureVideo.getResolutionLabel() + " H.264+AAC pure-Java mux)";
                }
            }
            return DownloadPlan.muxed(bestPureVideo, bestPureAudio, false, note);
        }

        // Fallback to any progressive stream
        if (bestProg != null) {
            return DownloadPlan.single(bestProg,
                    overrideNote != null ? overrideNote : "Progressive MP4 (" + bestProg.getResolutionLabel() + ")");
        }

        // Fallback to any progressive regardless of height cap
        StreamFormat anyProg = pickBestProgressive(info, Integer.MAX_VALUE);
        if (anyProg != null) {
            return DownloadPlan.single(anyProg, "Compatible progressive (" + anyProg.getResolutionLabel() + ")");
        }

        throw new IllegalArgumentException("No compatible downloadable video stream found. Use -F to inspect available formats and select one with -f.");
    }

    private static StreamFormat pickBestProgressive(VideoInfo info, int maxHeight) {
        List<StreamFormat> candidates = new ArrayList<StreamFormat>();
        for (StreamFormat f : info.getProgressiveFormats()) {
            if (f.getHeight() <= maxHeight || maxHeight == Integer.MAX_VALUE) {
                candidates.add(f);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        Collections.sort(candidates, new Comparator<StreamFormat>() {
            @Override
            public int compare(StreamFormat a, StreamFormat b) {
                int mp4 = Boolean.compare(b.isMp4Container(), a.isMp4Container());
                if (mp4 != 0) {
                    return mp4;
                }
                int h = Integer.compare(b.getHeight(), a.getHeight());
                if (h != 0) {
                    return h;
                }
                return Integer.compare(b.getEffectiveBitrate(), a.getEffectiveBitrate());
            }
        });
        return candidates.get(0);
    }

    private static StreamFormat pickBestVideo(VideoInfo info, int maxHeight, boolean pureJavaOnly) {
        List<StreamFormat> matching = new ArrayList<StreamFormat>();
        List<StreamFormat> fallbackAll = new ArrayList<StreamFormat>();
        for (StreamFormat f : info.getVideoOnlyFormats()) {
            if (pureJavaOnly && !f.isPureJavaMuxVideo()) {
                continue;
            }
            fallbackAll.add(f);
            if (f.getHeight() <= maxHeight) {
                matching.add(f);
            }
        }
        List<StreamFormat> pool = !matching.isEmpty() ? matching : fallbackAll;
        if (pool.isEmpty()) {
            return null;
        }
        Collections.sort(pool, new Comparator<StreamFormat>() {
            @Override
            public int compare(StreamFormat a, StreamFormat b) {
                // If user capped height and we fell back because all streams exceed maxHeight, pick closest (lowest)
                if (matching.isEmpty()) {
                    int hAsc = Integer.compare(a.getHeight(), b.getHeight());
                    if (hAsc != 0) {
                        return hAsc;
                    }
                } else {
                    int hDesc = Integer.compare(b.getHeight(), a.getHeight());
                    if (hDesc != 0) {
                        return hDesc;
                    }
                }
                int fps = Integer.compare(b.getFps(), a.getFps());
                if (fps != 0) {
                    return fps;
                }
                // Prefer H.264 > VP9 > AV1 at equal resolution for widest player support
                int codec = Integer.compare(videoCodecRank(b), videoCodecRank(a));
                if (codec != 0) {
                    return codec;
                }
                return Integer.compare(b.getEffectiveBitrate(), a.getEffectiveBitrate());
            }
        });
        return pool.get(0);
    }

    private static int videoCodecRank(StreamFormat f) {
        if (f.isH264()) {
            return 4;
        }
        if (f.isHevc()) {
            return 3;
        }
        if (f.isVp9()) {
            return 2;
        }
        if (f.isAv1()) {
            return 1;
        }
        return 0;
    }

    private static StreamFormat pickBestAudio(VideoInfo info, boolean pureJavaAacOnly) {
        List<StreamFormat> candidates = new ArrayList<StreamFormat>();
        for (StreamFormat f : info.getAudioOnlyFormats()) {
            if (pureJavaAacOnly && !f.isPureJavaMuxAudio()) {
                continue;
            }
            candidates.add(f);
        }
        if (candidates.isEmpty()) {
            return null;
        }
        Collections.sort(candidates, new Comparator<StreamFormat>() {
            @Override
            public int compare(StreamFormat a, StreamFormat b) {
                // Prefer default audio track
                int def = Boolean.compare(b.isAudioTrackDefault(), a.isAudioTrackDefault());
                if (def != 0) {
                    return def;
                }
                // For pure Java MP4 muxing, prefer standard AAC-LC (mp4a.40.2, e.g. itag 140) over HE-AAC/AC3
                int aacLc = Boolean.compare(isStandardAacLc(b), isStandardAacLc(a));
                if (pureJavaAacOnly && aacLc != 0) {
                    return aacLc;
                }
                // Prefer stereo (2 channels) for universal player compatibility when pure Java
                int stereo = Boolean.compare(b.getAudioChannels() == 2, a.getAudioChannels() == 2);
                if (pureJavaAacOnly && stereo != 0) {
                    return stereo;
                }
                return Integer.compare(b.getEffectiveBitrate(), a.getEffectiveBitrate());
            }
        });
        return candidates.get(0);
    }

    private static boolean isStandardAacLc(StreamFormat f) {
        return f.getCodecs() != null && f.getCodecs().toLowerCase(Locale.ROOT).contains("mp4a.40.2");
    }

    private static int parseMaxHeight(String quality) {
        if ("best".equals(quality) || "max".equals(quality) || "auto".equals(quality) || "highest".equals(quality)) {
            return Integer.MAX_VALUE;
        }
        if ("4k".equals(quality) || "2160p".equals(quality) || "2160".equals(quality)) {
            return 2160;
        }
        if ("2k".equals(quality) || "1440p".equals(quality) || "1440".equals(quality)) {
            return 1440;
        }
        if ("1080p".equals(quality) || "1080".equals(quality) || "fhd".equals(quality)) {
            return 1080;
        }
        if ("720p".equals(quality) || "720".equals(quality) || "hd".equals(quality)) {
            return 720;
        }
        if ("480p".equals(quality) || "480".equals(quality)) {
            return 480;
        }
        if ("360p".equals(quality) || "360".equals(quality)) {
            return 360;
        }
        if ("240p".equals(quality) || "240".equals(quality)) {
            return 240;
        }
        if ("144p".equals(quality) || "144".equals(quality)) {
            return 144;
        }
        // Accept arbitrary numeric height like "1080p" or "540"
        String digits = quality.endsWith("p") ? quality.substring(0, quality.length() - 1) : quality;
        try {
            int val = Integer.parseInt(digits);
            if (val > 0) {
                return val;
            }
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalArgumentException(
                "Unsupported quality preset: " + quality
                        + " (valid: best, 2160p/4k, 1440p, 1080p, 720p, 480p, 360p, progressive, audio)");
    }

    private static int parseItag(String s) {
        try {
            int id = Integer.parseInt(s);
            if (id <= 0) {
                throw new IllegalArgumentException("Invalid itag: " + s);
            }
            return id;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid numeric itag: " + s);
        }
    }
}
