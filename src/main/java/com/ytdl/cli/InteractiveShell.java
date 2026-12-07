package com.ytdl.cli;

import com.ytdl.DownloadService;
import com.ytdl.youtube.VideoInfo;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.util.Locale;

/**
 * Interactive command-line shell when the user launches the tool without URL arguments.
 */
public final class InteractiveShell {

    private final DownloadService service;
    private final CliOptions baseOptions;
    private final BufferedReader reader;
    private final PrintStream out;

    public InteractiveShell(DownloadService service, CliOptions baseOptions, PrintStream out) {
        this.service = service;
        this.baseOptions = baseOptions;
        this.out = out != null ? out : System.out;
        this.reader = new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset()));
    }

    public void run() {
        printBanner();

        while (true) {
            out.println();
            out.print("Enter YouTube video URL (type 'h' for help, 'q' to quit): ");
            out.flush();

            String line;
            try {
                line = reader.readLine();
            } catch (IOException e) {
                out.println("\nFailed to read input: " + e.getMessage());
                break;
            }
            if (line == null) {
                break; // EOF
            }

            String trimmed = line.replace("\uFEFF", "").trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if ("q".equals(lower) || "quit".equals(lower) || "exit".equals(lower)) {
                out.println("Goodbye!");
                break;
            }
            if ("h".equals(lower) || "help".equals(lower) || "?".equals(lower)) {
                out.println(CliParser.buildHelpText());
                continue;
            }

            handleSingleVideo(trimmed);
        }
    }

    private void handleSingleVideo(String urlInput) {
        try {
            VideoInfo info = service.fetchInfo(urlInput, reader);
            FormatTablePrinter.printVideoSummary(out, info);

            out.println("Select download option:");
            out.println("  [1] Best quality MP4 (default, press Enter)");
            out.println("  [2] 1080p Full HD MP4");
            out.println("  [3] 720p HD MP4");
            out.println("  [4] 360p Fast progressive MP4 (no muxing)");
            out.println("  [5] Audio only (M4A)");
            out.println("  [6] List all formats and choose by itag");
            out.println("  [0] Cancel");
            out.print("Choice [1]: ");
            out.flush();

            String choice = reader.readLine();
            if (choice == null) {
                return;
            }
            choice = choice.trim();
            if (choice.isEmpty()) {
                choice = "1";
            }

            String quality = baseOptions.getQuality();
            String formatSpec = null;

            if ("0".equals(choice)) {
                out.println("Cancelled.");
                return;
            } else if ("1".equals(choice)) {
                quality = "best";
            } else if ("2".equals(choice)) {
                quality = "1080p";
            } else if ("3".equals(choice)) {
                quality = "720p";
            } else if ("4".equals(choice)) {
                quality = "progressive";
            } else if ("5".equals(choice)) {
                quality = "audio";
            } else if ("6".equals(choice)) {
                FormatTablePrinter.printFormatTable(out, info);
                out.print("Enter itag (e.g. 18 for single stream, 137+140 for muxed, Enter to cancel): ");
                out.flush();
                String custom = reader.readLine();
                if (custom == null || custom.trim().isEmpty()) {
                    out.println("Cancelled.");
                    return;
                }
                formatSpec = custom.trim();
            } else {
                out.println("Invalid option: " + choice);
                return;
            }

            service.download(info, baseOptions.getOutputPath(), formatSpec, quality, baseOptions.isOverwrite());
        } catch (IllegalArgumentException e) {
            out.println("Invalid input: " + e.getMessage());
        } catch (IOException e) {
            out.println("Download failed: " + e.getMessage());
        } catch (Exception e) {
            out.println("Error: " + e.getMessage());
        }
    }

    private void printBanner() {
        out.println("========================================================================");
        out.println("         YouTube CLI Video Downloader (Java 8) v" + CliParser.APP_VERSION);
        out.println("========================================================================");
        out.println("Proxy      : " + service.getProxyConfig().getSourceDescription());
        out.println("Mux Engine : " + (service.isFfmpegAvailable()
                ? "Pure-Java MP4 Muxer + FFmpeg (up to 4K)"
                : "Pure-Java MP4 Muxer (no FFmpeg required, up to 1080p60)"));
        out.println("Output Dir : " + new File(baseOptions.getOutputPath()).getAbsolutePath());
        out.println("========================================================================");
    }
}
