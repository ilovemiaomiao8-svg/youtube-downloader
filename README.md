<div align="center">

<img src="docs/assets/banner.svg" alt="YTDL Studio banner" width="100%" />

<br />

<p>
  <strong>English</strong> &nbsp;|&nbsp; <a href="README.zh-CN.md"><strong>简体中文</strong></a>
</p>

<p>
  <img src="https://img.shields.io/badge/Java-21+-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21+" />
  <img src="https://img.shields.io/badge/JavaFX%2021-AtlantaFX-3B82F6?style=for-the-badge" alt="JavaFX 21 + AtlantaFX" />
  <img src="https://img.shields.io/badge/Version-1.1.0-FF1E4D?style=for-the-badge" alt="Version 1.1.0" />
  <img src="https://img.shields.io/badge/Pure%20Java-1080p60%20MP4-06B6D4?style=for-the-badge" alt="Pure Java 1080p60 MP4" />
  <img src="https://img.shields.io/badge/i18n-English%20%7C%20%E7%AE%80%E4%BD%93%E4%B8%AD%E6%96%87-10B981?style=for-the-badge" alt="Bilingual EN / ZH" />
</p>

<p>
  <a href="#desktop-gui-preview"><strong>Desktop Preview</strong></a>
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

## Desktop GUI Preview

Built with **JavaFX 21 + AtlantaFX (`PrimerDark`)**, YTDL Studio automatically detects your OS locale (English / Simplified Chinese) on startup and supports instant one-click language switching in the sidebar or Settings.

<div align="center">
  <img src="docs/assets/gui-preview-en.png" alt="YTDL Studio JavaFX Desktop Workspace (English)" width="96%" />
</div>

<details>
<summary><strong>Terminal CLI Preview</strong></summary>

<div align="center">
  <img src="docs/assets/terminal-demo.svg" alt="YouTube CLI Downloader Terminal Preview" width="96%" />
</div>

</details>

---

## Features

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>&#127912; Modern JavaFX + AtlantaFX Studio</h3>
      Clean dark workspace powered by JavaFX 21 &amp; AtlantaFX <code>PrimerDark</code>, responsive non-overlapping action bar, drag-and-drop <code>.torrent</code> / <code>.txt</code> batch import, and automatic English / Simplified Chinese i18n.
    </td>
    <td width="50%" valign="top">
      <h3>&#127916; YouTube &amp; Bilibili (Pure-Java 1080p60)</h3>
      Resilient YouTube InnerTube extraction with 403 tail-range probing + Bilibili DASH with in-app QR code sign-in. Bundles <code>org.mp4parser</code> to mux H.264 + AAC into MP4 with <strong>no yt-dlp or FFmpeg required</strong> (optional FFmpeg unlocks 4K VP9/AV1).
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#9889; Multi-Threaded HTTP Direct Downloads</h3>
      Parallel range-chunked transfer with persistent <code>.part.meta</code> resume checkpoints, expired link (HTTP 403) seamless URL refresh, SHA-256 / MD5 checksum verification, global rate limits &amp; one-click Snail Mode, and SSRF protection.
    </td>
    <td width="50%" valign="top">
      <h3>&#127760; Embedded BitTorrent Engine &amp; Search</h3>
      Integrated <code>libtorrent4j</code> engine supporting Magnet URIs, InfoHash, and local <code>.torrent</code> files with selective file picking, upload caps, SSD disk-write protection, and parallel multi-indexer torrent search.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#128421;&#65039; Synology NAS Integration</h3>
      Native DSM Web API &amp; WebDAV support with encrypted credential storage, TOFU TLS certificate pinning, 2FA/OTP login, remote file browser + multi-threaded pull, auto-upload after download, SMB local staging, and Download Station remote offloading.
    </td>
    <td width="50%" valign="top">
      <h3>&#128187; Portable Zero-Install + Auto-Update</h3>
      Ready-to-run Windows portable ZIP bundles a trimmed Java 21 runtime (double-click <code>DownloadStudio.exe</code>, no JDK install needed) with automatic GitHub Release update checks on every startup, plus CLI &amp; interactive mode via <code>ytdl-cli.exe</code> / Fat JAR.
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

### Option A: Windows Portable Release (Recommended — No Java Required)

1. Download `DownloadStudio-<version>-windows-portable.zip` from [GitHub Releases](https://github.com/ilovemiaomiao8-svg/youtube-downloader/releases).
2. Extract anywhere and double-click **`DownloadStudio.exe`** (or run `ytdl-cli.exe` for CLI mode).
3. The app automatically checks GitHub Releases for updates on every startup (you can also click **Check for Updates** in **Settings**). Your configuration, NAS credentials, and tasks in `~/.ytdl/` are preserved across portable upgrades.

> [!TIP]
> To build the portable ZIP locally from source on Windows (requires JDK 21+ & Maven), run `.\package-portable.bat`. Pushing a `v*` tag automatically publishes a new portable GitHub Release via GitHub Actions.

### Option B: Build & Run from Source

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

This builds a self-contained executable JAR at `target/youtube-downloader-1.1.0.jar`.

### 2. Launch the Desktop GUI (JavaFX + AtlantaFX)

```bat
:: Windows launcher (auto-builds if JAR is missing)
.\ytdl-gui.bat

:: Or directly via java -jar (auto-detects OS language; override with -Dytdl.lang=en or -Dytdl.lang=zh)
java -Dfile.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar target/youtube-downloader-1.1.0.jar --gui
```

### 3. Direct & Interactive CLI Mode

```bat
:: Interactive CLI shell
.\ytdl.bat

:: Download best compatible YouTube or Bilibili MP4 to ./downloads
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx"
.\ytdl.bat "https://www.bilibili.com/video/BV1xxxxxxxxx" -q 1080p

:: Multi-threaded resumable HTTP direct download with checksum verification
.\ytdl.bat "https://example.com/archive.iso" -t 8 --checksum sha256:...

:: Download Magnet / .torrent or search public torrent indexers
.\ytdl.bat "magnet:?xt=urn:btih:..."
.\ytdl.bat --search "ubuntu 24.04"

:: Inspect all formats without downloading & mux custom streams
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -F
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -f 137+140

:: Push link to Synology Download Station or auto-upload after download
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" --nas-upload --nas-dir /video
.\ytdl.bat "magnet:?xt=urn:btih:..." --nas-push --nas-dir /downloads
```

> [!TIP]
> On Windows CMD or PowerShell, wrap URLs containing `&` (such as `?v=xxxx&list=yyyy`) in double quotes.

---

## Architecture

```mermaid
flowchart LR
    A["URL / Magnet / .torrent / .txt"] --> B["InputClassifier"]
    B --> C1["YouTube InnerTube\n& Bilibili DASH"]
    B --> C2["Direct HTTP Engine\n(Chunked + Resume)"]
    B --> C3["Embedded BitTorrent\n(libtorrent4j)"]
    C1 --> D["Muxer\n(Pure-Java MP4 / FFmpeg)"]
    C2 --> E["Local Storage /\nSMB Staging Pipeline"]
    C3 --> E
    D --> E
    E --> F["Synology NAS\n(DSM API / WebDAV / Download Station)"]
```

---

## CLI Reference

| Option | Description | Default |
| --- | --- | --- |
| `--gui` | Launch the JavaFX + AtlantaFX desktop studio | Auto when double-clicked |
| `-o, --output <path>` | Output directory or explicit file path | `./downloads` |
| `-q, --quality <preset>` | `best`, `2160p`/`4k`, `1440p`, `1080p`, `720p`, `480p`, `360p`, `progressive`, `audio` | `best` |
| `-F, --list-formats, -i` | Inspect video/file metadata & formats without downloading | `false` |
| `-f, --format <itag\|v+a>` | Download a specific single itag or muxed `video+audio` pair | Auto |
| `-t, --threads <1-16>` | Concurrent chunk download threads | `4` |
| `--direct` | Force HTTP direct file download mode | `false` |
| `--limit-rate <rate>` | Bandwidth cap (e.g. `5M`, `512K`, `2MB/s`) | Unlimited |
| `--checksum <algo:hex>` | Verify file hash (`sha256:...` or `md5:...`) | None |
| `-s, --search <query>` | Search public torrent indexers from CLI | - |
| `--proxy <url>` / `--no-proxy` | Manual proxy (`http://`, `socks5://`) or direct connection | Auto-detected |
| `--cookies <file>` | Netscape `cookies.txt` file | None |
| `--ffmpeg <path>` | Custom `ffmpeg` executable path (optional) | Auto-detected |
| `--nas-upload` / `--nas-push` | Auto-upload to Synology NAS or push to Download Station | `false` |
| `--overwrite` | Overwrite existing file instead of auto-numbering | `false` |
| `-h, --help` / `-v, --version` | Show help or version info | - |

---

## Project Structure

<details>
<summary><strong>Click to expand full source tree</strong></summary>

```text
youtube-downloader/
├── pom.xml                                  # Maven config (Java 21 + JavaFX 21 + AtlantaFX + Shade Fat JAR)
├── ytdl-gui.bat                             # Windows Desktop GUI launcher
├── ytdl.bat / ytdl.ps1                      # Windows CLI launchers
├── build.bat                                # One-click build and test script
├── README.md / README.zh-CN.md              # Bilingual documentation (English / Simplified Chinese)
├── docs/assets/                             # Banners & UI previews
└── src/
    ├── main/
    │   ├── java/com/ytdl/
    │   │   ├── Main.java                    # Unified CLI & GUI entry point
    │   │   ├── DownloadService.java         # Video extraction, download & mux orchestration
    │   │   ├── bilibili/                    # Bilibili WBI signer, DASH client & QR sign-in
    │   │   ├── bt/                          # libtorrent4j engine, config & multi-indexer search
    │   │   ├── cli/                         # CLI parser, interactive shell & progress printers
    │   │   ├── download/                    # Multi-threaded chunked engine, resume & rate limiter
    │   │   ├── gui/                         # JavaFX 21 + AtlantaFX workspace, dialogs & I18n engine
    │   │   ├── mux/                         # Pure-Java MP4 muxer (mp4parser) & FFmpeg muxer
    │   │   ├── nas/                         # Synology DSM API, WebDAV, TLS TOFU & SMB staging
    │   │   ├── net/                         # Proxy detector, HTTP helper, input classifier
    │   │   ├── util/                        # Filename sanitizer & formatters
    │   │   └── youtube/                     # InnerTube client profiles, probing & format selector
    │   └── resources/com/ytdl/gui/
    │       ├── styles.css                   # Custom AtlantaFX PrimerDark stylesheet
    │       └── i18n/                        # messages_en_US.properties & messages_zh_CN.properties
    └── test/java/com/ytdl/                  # Comprehensive JUnit test suite (150+ tests)
```

</details>

<details>
<summary><strong>Running unit tests</strong></summary>

```bash
mvn test
```

Covers URL parsing, Bilibili WBI signing, BitTorrent config/search, chunked HTTP download & resume, checksum & rate limiting, Synology DSM/WebDAV mock servers, TLS pinning, SMB staging recovery, and EN/ZH i18n bundle parity.

</details>
