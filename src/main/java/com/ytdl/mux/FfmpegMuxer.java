package com.ytdl.mux;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Optional external FFmpeg muxer for lossless stream-copy merging of VP9/AV1/Opus/4K streams.
 */
public final class FfmpegMuxer implements MediaMuxer {

    private final String ffmpegExecutable;

    public FfmpegMuxer(String ffmpegExecutable) {
        this.ffmpegExecutable = ffmpegExecutable;
    }

    /**
     * Checks if ffmpeg is runnable (using user-provided path or system PATH).
     * Returns the verified executable command/path, or null if not available.
     */
    public static String detectFfmpeg(String customPath) {
        String candidate = (customPath != null && !customPath.trim().isEmpty())
                ? customPath.trim()
                : "ffmpeg";
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(candidate, "-version");
            pb.redirectErrorStream(true);
            proc = pb.start();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
            while (reader.readLine() != null) {
                // drain output
            }
            int code = proc.waitFor();
            return code == 0 ? candidate : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (proc != null) {
                proc.destroy();
            }
        }
    }

    @Override
    public String getName() {
        return "FFmpeg Muxer (" + ffmpegExecutable + ")";
    }

    @Override
    public void mux(File videoFile, File audioFile, File outputFile) throws IOException {
        if (ffmpegExecutable == null) {
            throw new IOException("ffmpeg executable not found");
        }

        File parent = outputFile.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create output directory: " + parent.getAbsolutePath());
        }

        String lowerName = outputFile.getName().toLowerCase(Locale.ROOT);
        String ext = lowerName.endsWith(".mkv") ? ".mkv" : ".mp4";
        File tempOut = new File(outputFile.getParentFile(), "." + outputFile.getName() + ".muxtmp" + ext);

        List<String> cmd = new ArrayList<String>();
        cmd.add(ffmpegExecutable);
        cmd.add("-y");
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-i");
        cmd.add(videoFile.getAbsolutePath());
        cmd.add("-i");
        cmd.add(audioFile.getAbsolutePath());
        cmd.add("-c");
        cmd.add("copy");
        if (".mp4".equals(ext)) {
            cmd.add("-movflags");
            cmd.add("+faststart");
        }
        cmd.add(tempOut.getAbsolutePath());

        Process proc = null;
        boolean success = false;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            proc = pb.start();

            StringBuilder stderr = new StringBuilder();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                stderr.append(line).append('\n');
            }
            int code = proc.waitFor();
            if (code != 0) {
                throw new IOException("ffmpeg mux failed (exit code " + code + "): " + stderr.toString().trim());
            }

            Files.move(tempOut.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            success = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("ffmpeg mux interrupted", e);
        } finally {
            if (proc != null) {
                proc.destroy();
            }
            if (!success && tempOut.exists()) {
                tempOut.delete();
            }
        }
    }
}
