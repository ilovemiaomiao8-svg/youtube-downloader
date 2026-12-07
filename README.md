# YouTube CLI Video Downloader (Java 8)

A lightweight command-line YouTube video downloader built with **Java 8** and **Maven**. It works out of the box without requiring `yt-dlp` or `ffmpeg` to download and mux up to **1080p60 Full HD MP4** (video + audio), while also supporting automatic proxy detection and optional FFmpeg muxing for 2K/4K streams.

## Features

- **Dual CLI Modes**: Pass a URL directly on the command line, or run without arguments (or double-click `ytdl.bat`) to enter interactive mode.
- **All YouTube URL Formats**: Supports `youtube.com/watch?v=...`, `youtu.be/...`, `youtube.com/shorts/...`, `embed`, `live`, `music.youtube.com`, and bare 11-character video IDs.
- **Multi-Threaded Chunked Downloads**: Splits media streams into parallel byte-range chunks (4 threads by default) to avoid single-stream throttling, with automatic per-chunk retries and `.part` temporary file safety.
- **Pure-Java MP4 Muxing**: Bundles `org.mp4parser` to losslessly mux adaptive H.264 video (`.mp4`) and AAC audio (`.m4a`) streams into a standard playable `.mp4` with zero native dependencies. If `ffmpeg` is available on `PATH`, 2K/4K VP9/AV1 muxing is enabled automatically.
- **Resilient InnerTube Extraction**: Automatically provisions `visitorData`, runs tail-range probes to avoid mid-stream HTTP 403 cutoffs, and falls back across multiple client profiles (`VISIONOS`, `ANDROID`, `IOS`, `ANDROID_VR`).
- **Automatic Proxy Detection**: Reads `HTTPS_PROXY` / `HTTP_PROXY` / `ALL_PROXY` environment variables and Windows system proxy settings automatically, with `--proxy` and `--no-proxy` overrides.
- **Live Terminal Progress Bar**: Single-line updating progress bar displaying percentage, downloaded/total size, transfer speed, and ETA.

---

## Requirements

- **JDK 8** (OpenJDK / Eclipse Temurin 1.8+)
- **Apache Maven 3.6+** (for building from source)

---

## Quick Start

### 1. Build the Executable JAR

```bat
.\build.bat
```

Or with Maven directly:

```bash
mvn clean package
```

This builds a self-contained executable fat JAR at `target/youtube-downloader-1.1.0.jar`.

### 2. Interactive Mode

Run with no arguments (or double-click `ytdl.bat` on Windows):

```bat
.\ytdl.bat
```

Paste any YouTube URL, pick a quality preset (or press Enter for best MP4), and download to `./downloads`.

### 3. Direct CLI Mode

Using Windows CMD (`ytdl.bat`) or PowerShell (`ytdl.ps1`):

```bat
:: Download best compatible MP4 to ./downloads
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx"

:: Download 1080p MP4 to a custom directory
.\ytdl.bat "https://youtu.be/xxxx" -q 1080p -o D:\Videos

:: Download audio only (M4A)
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -q audio

:: Download progressive single stream (no muxing)
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -q progressive

:: Inspect video metadata and all available itag formats without downloading
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -F

:: Download and mux specific video + audio itags
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -f 137+140

:: Override proxy and download thread count
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" --proxy http://127.0.0.1:7897 -t 6
```

> **Windows Tip**: Wrap URLs containing `&` (e.g. `?v=xxxx&list=yyyy`) in double quotes when using CMD/PowerShell. In interactive mode, no quotes are needed.

### 4. Run Directly with `java -jar`

```bash
java -Dfile.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar target/youtube-downloader-1.1.0.jar "https://www.youtube.com/watch?v=xxxx"
```

---

## CLI Options

| Option | Description | Default |
| --- | --- | --- |
| `-o, --output <path>` | Output directory or explicit file path (e.g. `D:\Videos\clip.mp4`) | `./downloads` |
| `-q, --quality <preset>` | `best`, `2160p`/`4k`, `1440p`, `1080p`, `720p`, `480p`, `360p`, `progressive`, `audio` | `best` |
| `-F, --list-formats, -i` | Print video metadata and all available formats without downloading | `false` |
| `-f, --format <itag\|v+a>` | Download a specific single itag (e.g. `18`) or muxed pair (e.g. `137+140`) | Auto |
| `-t, --threads <1-16>` | Concurrent chunk download threads | `4` |
| `--proxy <url>` | Manual proxy URL (`http://`, `socks5://`, optional `user:pass@`) | Auto-detected |
| `--no-proxy` | Disable environment and system proxy detection | `false` |
| `--cookies <file>` | Netscape `cookies.txt` file for login/age-restricted videos | None |
| `--ffmpeg <path>` | Custom `ffmpeg` executable path (optional) | Auto-detected |
| `--overwrite` | Overwrite existing file instead of auto-numbering `Title (1).mp4` | `false` |
| `--verbose` | Print detailed debug logs (proxy, InnerTube clients, probes) | `false` |
| `-h, --help` | Show help text | - |
| `-v, --version` | Show version information | - |

---

## Running Tests

```bash
mvn test
```

---

## Project Structure

```text
youtube-downloader/
├── pom.xml                                  # Maven build config (Java 8 + Shade Fat JAR)
├── ytdl.bat                                 # Windows CMD launcher script
├── ytdl.ps1                                 # Windows PowerShell launcher script
├── build.bat                                # One-click build and test script
├── README.md                                # Project documentation
└── src/
    ├── main/java/com/ytdl/
    │   ├── Main.java                        # CLI entry point
    │   ├── DownloadService.java             # Download and muxing orchestration
    │   ├── cli/
    │   │   ├── CliOptions.java              # Parsed CLI options model
    │   │   ├── CliParser.java               # CLI argument parser and help text
    │   │   ├── FormatTablePrinter.java      # Video summary and format table renderer
    │   │   ├── InteractiveShell.java        # Interactive CLI prompt loop
    │   │   └── ProgressBar.java             # Single-line real-time progress bar
    │   ├── download/
    │   │   ├── ChunkedDownloader.java       # Multi-threaded range-chunked downloader
    │   │   └── ProgressListener.java        # Progress callback interface
    │   ├── mux/
    │   │   ├── MediaMuxer.java              # Media muxer abstraction
    │   │   ├── PureJavaMp4Muxer.java        # Pure-Java MP4 muxer (org.mp4parser)
    │   │   └── FfmpegMuxer.java             # Optional FFmpeg lossless stream-copy muxer
    │   ├── net/
    │   │   ├── CookieLoader.java            # Netscape cookies.txt parser
    │   │   ├── HttpHelper.java              # Proxy- and redirect-aware HTTP client
    │   │   └── ProxyConfig.java             # Proxy resolver and Windows registry detector
    │   ├── util/
    │   │   ├── FilenameSanitizer.java       # Cross-platform safe filename sanitizer
    │   │   └── FormatUtils.java             # Size, speed, duration, and count formatters
    │   └── youtube/
    │       ├── ClientProfile.java           # YouTube InnerTube client profiles
    │       ├── FormatSelector.java          # Smart quality and format selection logic
    │       ├── InnerTubeClient.java         # InnerTube API client with fallback & probing
    │       ├── StreamFormat.java            # Media stream representation
    │       ├── UrlParser.java               # YouTube URL and video ID extractor
    │       └── VideoInfo.java               # Video metadata model
    └── test/java/com/ytdl/                  # JUnit 4 unit test suite
```
