package com.ytdl.cli;

import com.ytdl.util.FormatUtils;
import com.ytdl.youtube.StreamFormat;
import com.ytdl.youtube.VideoInfo;

import java.io.PrintStream;

/**
 * Formats video metadata and stream tables cleanly for CLI output.
 */
public final class FormatTablePrinter {

    private FormatTablePrinter() {
    }

    public static void printVideoSummary(PrintStream out, VideoInfo info) {
        out.println("================================================================================");
        out.println("Title    : " + info.getTitle());
        out.println("Author   : " + info.getAuthor());
        out.println("Duration : " + FormatUtils.formatDuration(info.getLengthSeconds())
                + "   |   Views : " + FormatUtils.formatCount(info.getViewCount())
                + "   |   ID : " + info.getVideoId());
        out.println("================================================================================");
    }

    public static void printFormatTable(PrintStream out, VideoInfo info) {
        out.println(formatRow("ITAG", "TYPE", "EXT", "QUALITY", "CODEC", "BITRATE", "SIZE", "NOTES"));
        out.println("--------------------------------------------------------------------------------------------");

        for (StreamFormat f : info.getFormats()) {
            out.println(formatRow(
                    String.valueOf(f.getItag()),
                    f.getTypeLabel(),
                    f.getFileExtension(),
                    f.getResolutionLabel(),
                    f.getShortCodecLabel(),
                    FormatUtils.formatBitrate(f.getEffectiveBitrate()),
                    FormatUtils.formatBytes(f.getContentLength()),
                    buildNote(f)
            ));
        }
        out.println("--------------------------------------------------------------------------------------------");
        out.println("Tip: single stream example '-f 18'; muxed HD example '-f 137+140' (H.264 + AAC muxes in pure Java)");
    }

    private static String formatRow(String itag,
                                    String type,
                                    String container,
                                    String resolution,
                                    String codec,
                                    String bitrate,
                                    String size,
                                    String note) {
        return padRight(itag, 7)
                + padRight(type, 13)
                + padRight(container, 7)
                + padRight(resolution, 12)
                + padRight(codec, 12)
                + padRight(bitrate, 12)
                + padRight(size, 12)
                + note;
    }

    private static String padRight(String text, int targetWidth) {
        String s = text != null ? text : "";
        int width = displayWidth(s);
        if (width >= targetWidth) {
            return s + " ";
        }
        StringBuilder sb = new StringBuilder(s);
        for (int i = width; i < targetWidth; i++) {
            sb.append(' ');
        }
        return sb.toString();
    }

    private static int displayWidth(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            w += isWideChar(c) ? 2 : 1;
        }
        return w;
    }

    private static boolean isWideChar(char c) {
        return (c >= 0x1100 && c <= 0x115F)
                || (c >= 0x2E80 && c <= 0xA4CF)
                || (c >= 0xAC00 && c <= 0xD7A3)
                || (c >= 0xF900 && c <= 0xFAFF)
                || (c >= 0xFE10 && c <= 0xFE6F)
                || (c >= 0xFF00 && c <= 0xFF60)
                || (c >= 0xFFE0 && c <= 0xFFE6);
    }

    private static String buildNote(StreamFormat f) {
        StringBuilder sb = new StringBuilder();
        if (f.getFps() > 30) {
            sb.append(f.getFps()).append("fps ");
        }
        if (f.isPureJavaMuxVideo() || f.isPureJavaMuxAudio()) {
            sb.append("[pure-Java mux]");
        } else if (f.isVideoOnly() || f.isAudioOnly()) {
            sb.append("[requires ffmpeg]");
        }
        if (f.getAudioTrackName() != null && !f.getAudioTrackName().isEmpty()) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(f.getAudioTrackName());
        }
        return sb.toString().trim();
    }
}
