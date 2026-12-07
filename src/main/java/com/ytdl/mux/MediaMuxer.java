package com.ytdl.mux;

import java.io.File;
import java.io.IOException;

/**
 * Combines separate adaptive video and audio files into a single playable media container.
 */
public interface MediaMuxer {

    void mux(File videoFile, File audioFile, File outputFile) throws IOException;

    String getName();
}
