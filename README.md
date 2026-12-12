<div align="center">

<img src="docs/assets/banner.svg" alt="YTDL Studio banner" width="100%" />

<br />

<p>
  <strong>English</strong> &nbsp;|&nbsp; <a href="README.zh-CN.md"><strong>简体中文</strong></a>
</p>

<p>
  <img src="https://img.shields.io/badge/Java-21+-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21+" />
  <img src="https://img.shields.io/badge/JavaFX%2021-AtlantaFX-3B82F6?style=for-the-badge" alt="JavaFX 21 + AtlantaFX" />
  <img src="https://img.shields.io/badge/Version-1.2.0-FF1E4D?style=for-the-badge" alt="Version 1.2.0" />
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
      <h3>&#127912; Desktop Resident UX &amp; Self-Update</h3>
      JavaFX 21 &amp; AtlantaFX <code>PrimerDark</code> workspace with system tray minimize-to-background, desktop completion notifications, post-queue Sleep/Shutdown (30s countdown), optional clipboard link watcher, and <strong>one-click SHA-256 verified portable self-update</strong>.
    </td>
    <td width="50%" valign="top">
      <h3>&#127916; Video, Playlists, Subtitles, HLS &amp; yt-dlp</h3>
      Pure-Java 1080p60 YouTube &amp; Bilibili downloads (no external binaries required), multi-episode playlist/bangumi picker, <code>.srt</code> subtitles &amp; Bilibili XML&rarr;ASS danmaku, native multi-threaded AES-128 HLS (<code>.m3u8</code>) downloader, plus optional one-click managed <code>yt-dlp</code> / FFmpeg for 1000+ sites &amp; 4K.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#9889; Multi-Threaded HTTP, Scheduler &amp; Auto-Sort</h3>
      Parallel range-chunked transfer with persistent <code>.part.meta</code> resume, expired-link refresh, SHA-256/MD5 verification, global rate caps &amp; Snail Mode, quiet-hours speed/pause scheduler, and automatic local folder categorization by file type.
    </td>
    <td width="50%" valign="top">
      <h3>&#127760; Embedded BitTorrent, Search &amp; Auto Trackers</h3>
      Integrated <code>libtorrent4j</code> engine with Magnet / InfoHash / <code>.torrent</code> support, selective file picking, upload caps, SSD disk-write protection, parallel multi-indexer torrent search, and automatic weekly public tracker list updates.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#128421;&#65039; Synology NAS Deep Workbench</h3>
      Multi-NAS profiles, native DSM Web API &amp; WebDAV with DPAPI/AES-256-GCM encrypted credentials, TOFU TLS pinning, 2FA/OTP, remote file browser + pull, extension-based smart upload routing, Emby / Jellyfin / Plex library refresh webhooks, and storage volume capacity monitoring.
    </td>
    <td width="50%" valign="top">
      <h3>&#129302; Browser Extension, Local RPC &amp; MCP Server</h3>
      Loopback-only (<code>127.0.0.1</code>) Bearer-authenticated HTTP RPC powering the bundled Chrome/Edge MV3 companion extension (<code>browser-extension/</code>), plus a standard <strong>MCP JSON-RPC 2.0 server</strong> (<code>--mcp-server</code> &amp; <code>/api/v1/mcp</code>) for AI agents and cross-platform Win/macOS/Linux portable builds.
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

### Option A: Portable Release — Windows / macOS / Linux (Recommended — No Java Required)

1. Download the portable package for your OS from [GitHub Releases](https://github.com/ilovemiaomiao8-svg/youtube-downloader/releases):
   - Windows: `DownloadStudio-<version>-windows-portable.zip` (`DownloadStudio.exe` / `ytdl-cli.exe`)
   - macOS (Apple Silicon / Intel): `DownloadStudio-<version>-macos-<arch>-portable.zip`
   - Linux (`x64` / `arm64`): `DownloadStudio-<version>-linux-<arch>-portable.tar.gz`
2. Extract anywhere and launch **`DownloadStudio`** (or run `ytdl-cli` for CLI / `--mcp-server` mode).
3. The app automatically checks GitHub Releases for updates on every startup (and supports one-click SHA-256 verified self-update on Windows portable builds). Your settings, encrypted NAS credentials, and tasks in `~/.ytdl/` are preserved across upgrades.

> [!TIP]
> To build a portable package locally from source (requires JDK 21+ & Maven), run `.\package-portable.bat` on Windows or `./package-portable.sh` on macOS/Linux. Pushing a `v*` tag automatically builds and publishes all 3 platforms via GitHub Actions.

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

This builds a self-contained executable JAR at `target/youtube-downloader-1.2.0.jar`.

### 2. Launch the Desktop GUI (JavaFX + AtlantaFX)

```bat
:: Windows launcher (auto-builds if JAR is missing)
.\ytdl-gui.bat

:: Or directly via java -jar (auto-detects OS language; override with -Dytdl.lang=en or -Dytdl.lang=zh)
java -Dfile.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar target/youtube-downloader-1.2.0.jar --gui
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
| `--mcp-server` | Run as a standard MCP JSON-RPC 2.0 stdio server for AI agents | `false` |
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
├── pom.xml                                  # Maven config (Java 21 + OS/arch Profiles for Win/macOS/Linux)
├── package-portable.bat / .sh               # Cross-platform jlink + jpackage portable packagers
├── browser-extension/                       # Chrome / Edge Manifest V3 companion extension
├── ytdl-gui.bat / ytdl.bat / build.bat      # Windows launchers & one-click build script
├── README.md / README.zh-CN.md              # Bilingual documentation (English / Simplified Chinese)
├── docs/assets/                             # Banners & UI previews
└── src/
    ├── main/
    │   ├── java/com/ytdl/
    │   │   ├── Main.java                    # Unified CLI, GUI & --mcp-server entry point
    │   │   ├── DownloadService.java         # Video extraction, download & mux orchestration
    │   │   ├── bilibili/                    # Bilibili WBI signer, DASH client & QR sign-in
    │   │   ├── bt/                          # libtorrent4j engine, tracker auto-updater & torrent search
    │   │   ├── cli/                         # CLI parser, interactive shell & progress printers
    │   │   ├── download/                    # Chunked HTTP, HLS (.m3u8), resume, rate limiter & scheduler
    │   │   ├── gui/                         # JavaFX 21 + AtlantaFX studio, tray, clipboard & I18n
    │   │   ├── mcp/                         # Standard MCP JSON-RPC 2.0 server for AI agents
    │   │   ├── media/                       # Playlist/multi-P extractor & subtitle/danmaku converter
    │   │   ├── mux/                         # Pure-Java MP4 muxer (mp4parser) & FFmpeg muxer
    │   │   ├── nas/                         # Synology DSM/WebDAV, multi-NAS, smart routing & media refresh
    │   │   ├── net/                         # Proxy detector, HTTP helper & input classifier
    │   │   ├── rpc/                         # Localhost Bearer-authenticated HTTP RPC server
    │   │   ├── tools/                       # Optional managed yt-dlp & FFmpeg installer/runner
    │   │   ├── update/                      # Cross-platform GitHub Release checker & portable self-updater
    │   │   ├── util/                        # Filename sanitizer, auto-categorizer, power actions & formatters
    │   │   └── youtube/                     # InnerTube client profiles, probing & format selector
    │   └── resources/com/ytdl/gui/
    │       ├── styles.css                   # Custom AtlantaFX PrimerDark stylesheet
    │       └── i18n/                        # messages_en_US.properties & messages_zh_CN.properties
    └── test/java/com/ytdl/                  # Comprehensive JUnit test suite (181 tests)
```

</details>

<details>
<summary><strong>Running unit tests</strong></summary>

```bash
mvn test
```

Covers URL parsing, Bilibili WBI signing, BitTorrent config/search, chunked HTTP download & resume, checksum & rate limiting, Synology DSM/WebDAV mock servers, TLS pinning, SMB staging recovery, and EN/ZH i18n bundle parity.

</details>
