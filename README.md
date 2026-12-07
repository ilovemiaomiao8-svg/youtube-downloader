<div align="center">

<img src="docs/assets/banner.svg" alt="youtube-downloader banner" width="100%" />

<br />

<p>
  <img src="https://img.shields.io/badge/Java-21+-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21+" />
  <img src="https://img.shields.io/badge/Maven-3.9+-C71A36?style=for-the-badge&logo=apachemaven&logoColor=white" alt="Maven 3.9+" />
  <img src="https://img.shields.io/badge/Version-1.1.0-FF1E4D?style=for-the-badge" alt="Version 1.1.0" />
  <img src="https://img.shields.io/badge/Zero%20External%20Binaries-Pure%20Java%201080p60-06B6D4?style=for-the-badge" alt="Zero External Binaries" />
  <img src="https://img.shields.io/badge/Platform-Windows%20%7C%20macOS%20%7C%20Linux-1E293B?style=for-the-badge" alt="Cross Platform" />
</p>

<p>
  <a href="#terminal-preview"><strong>Terminal Preview</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#features"><strong>Features</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#quick-start"><strong>Quick Start</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#architecture"><strong>Architecture</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#cli-reference"><strong>CLI Reference</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#project-structure"><strong>Project Structure</strong></a>
</p>

</div>

---

## Terminal Preview

<div align="center">
  <img src="docs/assets/terminal-demo.svg" alt="YouTube CLI Downloader Terminal Preview" width="96%" />
</div>

<br />

---

## Features

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>&#9889; Multi-Threaded Chunked Transfer</h3>
      Splits adaptive media streams into parallel byte-range chunks (4 threads by default) to bypass single-stream rate throttling, with automatic per-chunk retries and <code>.part</code> temp-file safety.
    </td>
    <td width="50%" valign="top">
      <h3>&#127916; Pure-Java 1080p60 MP4 Muxing</h3>
      Bundles <code>org.mp4parser</code> to losslessly combine H.264 video and AAC audio streams into a standard playable <code>.mp4</code> — <strong>no yt-dlp or FFmpeg required</strong> out of the box.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#128737;&#65039; Resilient InnerTube Extraction</h3>
      Automatically provisions <code>visitorData</code>, runs a 1 KB tail-range probe to detect mid-stream HTTP 403 cutoffs early, and falls back across <code>VISIONOS</code>, <code>ANDROID</code>, <code>IOS</code>, and <code>ANDROID_VR</code>.
    </td>
    <td width="50%" valign="top">
      <h3>&#128187; Direct &amp; Interactive CLI Modes</h3>
      Run one-liner commands for automation, or launch with no arguments (or double-click <code>ytdl.bat</code>) for an interactive prompt with guided quality selection.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#127760; Automatic Proxy Detection</h3>
      Detects <code>HTTPS_PROXY</code> / <code>HTTP_PROXY</code> / <code>ALL_PROXY</code> environment variables and Windows system proxy settings automatically, with <code>--proxy</code> and <code>--no-proxy</code> overrides.
    </td>
    <td width="50%" valign="top">
      <h3>&#128279; Universal YouTube URL Support</h3>
      Accepts standard watch URLs, <code>youtu.be</code> short links, Shorts, embeds, live URLs, YouTube Music links, and bare 11-character video IDs.
    </td>
  </tr>
</table>

### Pure-Java vs. Optional FFmpeg Mode

| Capability | Pure-Java Mode (Default) | With Optional FFmpeg on `PATH` |
| --- | :---: | :---: |
| External binaries required | **None** (JDK 21 only) | `ffmpeg` |
| Progressive MP4 (`360p`) | Yes | Yes |
| Adaptive Full HD (`720p` / `1080p` / `1080p60` H.264 + AAC) | **Yes (Pure-Java MP4 mux)** | Yes |
| Audio-only extraction (`M4A` / `WebM`) | Yes | Yes |
| Ultra HD (`1440p` / `2160p 4K` VP9 & AV1 muxing) | Auto-fallback to 1080p H.264 | **Yes (Lossless stream copy)** |

---

## Quick Start

### Prerequisites

- **JDK 21+** (OpenJDK / Eclipse Temurin 21 or later)
- **Apache Maven 3.9+** (for building from source)

### 1. Build the Executable Fat JAR

```bash
# Windows one-click build + unit tests
.\build.bat

# Or via Maven on any OS
mvn clean package
```

This generates a self-contained executable JAR at `target/youtube-downloader-1.1.0.jar`.

### 2. Interactive Mode

Launch without arguments (or double-click `ytdl.bat` on Windows):

```bat
.\ytdl.bat
```

Paste any YouTube URL, press **Enter** for the highest-quality MP4 (or pick another preset), and save directly into `./downloads`.

### 3. Direct CLI Mode

```bat
:: Download best compatible MP4 to ./downloads
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx"

:: Download 1080p Full HD MP4 into a custom directory
.\ytdl.bat "https://youtu.be/xxxx" -q 1080p -o D:\Videos

:: Download audio only (M4A)
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -q audio

:: Fast progressive download (single stream, no muxing)
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -q progressive

:: Inspect video metadata and all available itags without downloading
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -F

:: Download and mux specific video + audio itags
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -f 137+140

:: Override proxy and download thread count
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" --proxy http://127.0.0.1:7897 -t 6
```

> [!TIP]
> On Windows CMD or PowerShell, wrap URLs containing `&` (such as `?v=xxxx&list=yyyy`) in double quotes. When using interactive mode, paste the URL directly without quotes.

### 4. Run Directly via `java -jar`

```bash
java -Dfile.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar target/youtube-downloader-1.1.0.jar "https://www.youtube.com/watch?v=xxxx"
```

---

## Architecture

```mermaid
flowchart LR
    A["YouTube URL / ID"] --> B["UrlParser"]
    B --> C["InnerTubeClient\n(VISIONOS -> ANDROID -> IOS)"]
    C --> D{"Tail-Range\n403 Probe"}
    D -- "HTTP 403\n(Rotate Client)" --> C
    D -- "HTTP 200 OK" --> E["FormatSelector\n(Quality / itag Plan)"]
    E --> F["ChunkedDownloader\n(Multi-Threaded Range + Retry)"]
    F --> G{"Mux Required?"}
    G -- "Progressive / Audio" --> I["Final Media File\n(.mp4 / .m4a)"]
    G -- "H.264 + AAC" --> H1["PureJavaMp4Muxer\n(org.mp4parser)"]
    G -- "VP9 / AV1 / 4K" --> H2["FfmpegMuxer\n(Lossless -c copy)"]
    H1 --> I
    H2 --> I
```

---

## CLI Reference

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
| `-h, --help` | Show help message | - |
| `-v, --version` | Show version information | - |

---

## Project Structure

<details>
<summary><strong>Click to expand full source tree</strong></summary>

```text
youtube-downloader/
├── pom.xml                                  # Maven build config (Java 21 + Shade Fat JAR)
├── ytdl.bat                                 # Windows CMD launcher script
├── ytdl.ps1                                 # Windows PowerShell launcher script
├── build.bat                                # One-click build and test script
├── README.md                                # Project documentation
├── docs/
│   └── assets/
│       ├── banner.svg                       # Custom dark cyber hero banner
│       └── terminal-demo.svg                # CLI session showcase card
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
    └── test/java/com/ytdl/                  # JUnit 4 unit test suite (28 tests)
```

</details>

<details>
<summary><strong>Running unit tests</strong></summary>

```bash
mvn test
```

Covers URL parsing, filename sanitization, proxy auto-detection, CLI flag parsing, InnerTube client profile payloads, format selection, and local HTTP multi-threaded chunked download retry & byte-integrity verification.

</details>
