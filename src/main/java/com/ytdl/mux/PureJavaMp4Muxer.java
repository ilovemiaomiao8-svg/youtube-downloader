package com.ytdl.mux;

import org.mp4parser.Container;
import org.mp4parser.muxer.FileRandomAccessSourceImpl;
import org.mp4parser.muxer.Movie;
import org.mp4parser.muxer.Track;
import org.mp4parser.muxer.builder.DefaultMp4Builder;
import org.mp4parser.muxer.container.mp4.MovieCreator;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * Pure-Java MP4 muxer using org.mp4parser (isoparser + muxer).
 * Combines H.264 (.mp4) video and AAC (.m4a) audio streams into a standard playable .mp4
 * without requiring ffmpeg or any native binary.
 */
public final class PureJavaMp4Muxer implements MediaMuxer {

    private static final PrintStream SILENT_STREAM = new PrintStream(new OutputStream() {
        @Override
        public void write(int b) {
            // discard third-party library debug stdout/stderr noise
        }

        @Override
        public void write(byte[] b, int off, int len) {
            // discard
        }
    });

    @Override
    public String getName() {
        return "PureJava MP4 Muxer (mp4parser)";
    }

    @Override
    public void mux(File videoFile, File audioFile, File outputFile) throws IOException {
        if (videoFile == null || !videoFile.isFile()) {
            throw new IOException("Temporary video file not found: " + videoFile);
        }
        if (audioFile == null || !audioFile.isFile()) {
            throw new IOException("Temporary audio file not found: " + audioFile);
        }

        File parent = outputFile.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create output directory: " + parent.getAbsolutePath());
        }

        File tempOut = new File(outputFile.getAbsolutePath() + ".muxtmp");
        FileInputStream videoFis = null;
        RandomAccessFile videoRaf = null;
        FileRandomAccessSourceImpl videoRas = null;
        FileInputStream audioFis = null;
        RandomAccessFile audioRaf = null;
        FileRandomAccessSourceImpl audioRas = null;
        boolean success = false;

        try {
            // Explicitly manage channels and RandomAccessSource so Windows file locks are cleanly released
            videoFis = new FileInputStream(videoFile);
            videoRaf = new RandomAccessFile(videoFile, "r");
            videoRas = new FileRandomAccessSourceImpl(videoRaf);

            audioFis = new FileInputStream(audioFile);
            audioRaf = new RandomAccessFile(audioFile, "r");
            audioRas = new FileRandomAccessSourceImpl(audioRaf);

            final FileInputStream vFis = videoFis;
            final FileRandomAccessSourceImpl vRas = videoRas;
            final FileInputStream aFis = audioFis;
            final FileRandomAccessSourceImpl aRas = audioRas;

            // mp4parser 1.9.41 has a stray System.out.println inside sample writing;
            // isolate stdout/stderr while mp4parser runs so CLI output stays clean.
            synchronized (PureJavaMp4Muxer.class) {
                PrintStream origOut = System.out;
                PrintStream origErr = System.err;
                System.setOut(SILENT_STREAM);
                System.setErr(SILENT_STREAM);
                try {
                    Movie videoMovie = MovieCreator.build(vFis.getChannel(), vRas, videoFile.getName());
                    Movie audioMovie = MovieCreator.build(aFis.getChannel(), aRas, audioFile.getName());

                    Movie merged = new Movie();
                    boolean hasVideoTrack = false;
                    for (Track track : videoMovie.getTracks()) {
                        if ("vide".equalsIgnoreCase(track.getHandler())) {
                            merged.addTrack(track);
                            hasVideoTrack = true;
                        }
                    }
                    if (!hasVideoTrack && !videoMovie.getTracks().isEmpty()) {
                        merged.addTrack(videoMovie.getTracks().get(0));
                    }

                    boolean hasAudioTrack = false;
                    for (Track track : audioMovie.getTracks()) {
                        if ("soun".equalsIgnoreCase(track.getHandler())) {
                            merged.addTrack(track);
                            hasAudioTrack = true;
                        }
                    }
                    if (!hasAudioTrack && !audioMovie.getTracks().isEmpty()) {
                        merged.addTrack(audioMovie.getTracks().get(0));
                    }

                    if (merged.getTracks().size() < 2) {
                        throw new IOException("Failed to extract valid audio/video tracks (track count=" + merged.getTracks().size() + ")");
                    }

                    Container outContainer = new DefaultMp4Builder().build(merged);
                    FileOutputStream fos = new FileOutputStream(tempOut);
                    try {
                        FileChannel outChannel = fos.getChannel();
                        try {
                            outContainer.writeContainer(outChannel);
                        } finally {
                            outChannel.close();
                        }
                    } finally {
                        fos.close();
                    }
                } finally {
                    System.setOut(origOut);
                    System.setErr(origErr);
                }
            }

            Files.move(tempOut.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            success = true;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Pure-Java MP4 muxing failed: " + e.getMessage(), e);
        } finally {
            closeQuietly(videoRas);
            closeQuietly(videoRaf);
            closeQuietly(videoFis);
            closeQuietly(audioRas);
            closeQuietly(audioRaf);
            closeQuietly(audioFis);
            if (!success && tempOut.exists()) {
                tempOut.delete();
            }
        }
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
            }
        }
    }
}
