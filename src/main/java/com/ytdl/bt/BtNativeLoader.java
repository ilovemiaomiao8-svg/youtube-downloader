package com.ytdl.bt;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * Extracts and configures the bundled libtorrent4j native library from the classpath / shaded fat JAR
 * so {@link org.libtorrent4j.swig.libtorrent_jni} can load it reliably without external installation.
 */
public final class BtNativeLoader {

    private static final String LIBTORRENT4J_VERSION = "2.1.0-39";
    private static volatile boolean initialized = false;

    private BtNativeLoader() {
    }

    /**
     * Ensures {@code libtorrent4j.jni.path} points to an extracted native library on disk
     * before any libtorrent4j JNI class is loaded.
     */
    public static synchronized void ensureLoaded() throws IOException {
        if (initialized) {
            return;
        }
        String existing = System.getProperty("libtorrent4j.jni.path", "");
        if (!existing.trim().isEmpty() && new File(existing).isFile()) {
            initialized = true;
            return;
        }

        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);

        String resourcePath;
        String fileName;
        if (os.contains("win")) {
            if (arch.contains("64")) {
                resourcePath = "/lib/x86_64/libtorrent4j.dll";
                fileName = "libtorrent4j.dll";
            } else {
                resourcePath = "/lib/x86/libtorrent4j.dll";
                fileName = "libtorrent4j.dll";
            }
        } else if (os.contains("mac") || os.contains("darwin")) {
            resourcePath = arch.contains("aarch64") || arch.contains("arm64")
                    ? "/lib/arm64/libtorrent4j.dylib"
                    : "/lib/x86_64/libtorrent4j.dylib";
            fileName = "libtorrent4j.dylib";
        } else {
            resourcePath = arch.contains("aarch64") || arch.contains("arm64")
                    ? "/lib/arm64/libtorrent4j.so"
                    : "/lib/x86_64/libtorrent4j.so";
            fileName = "libtorrent4j.so";
        }

        try (InputStream is = BtNativeLoader.class.getResourceAsStream(resourcePath)) {
            if (is == null) {
                throw new IOException("Bundled libtorrent4j native library not found at classpath resource: "
                        + resourcePath + " (OS=" + os + ", arch=" + arch + ")");
            }

            File cacheDir = getNativeCacheDir();
            if (!cacheDir.exists() && !cacheDir.mkdirs()) {
                throw new IOException("Failed to create native cache directory: " + cacheDir.getAbsolutePath());
            }

            File target = new File(cacheDir, fileName);
            byte[] payload = is.readAllBytes();
            if (!target.isFile() || target.length() != payload.length) {
                File tmp = new File(cacheDir, fileName + ".tmp." + ProcessHandle.current().pid());
                Files.write(tmp.toPath(), payload);
                try {
                    Files.move(tmp.toPath(), target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException e) {
                    try {
                        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException locked) {
                        // On Windows, another running instance may hold a lock on the existing identical DLL
                        Files.deleteIfExists(tmp.toPath());
                        if (!target.isFile()) {
                            throw locked;
                        }
                    }
                }
            }

            System.setProperty("libtorrent4j.jni.path", target.getAbsolutePath());
            initialized = true;
        }
    }

    public static File getNativeCacheDir() {
        String home = System.getProperty("user.home", ".");
        return new File(new File(new File(home, ".ytdl"), "native"), "libtorrent4j-" + LIBTORRENT4J_VERSION);
    }
}
