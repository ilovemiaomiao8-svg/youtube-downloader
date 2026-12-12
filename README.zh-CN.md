<div align="center">

<img src="docs/assets/banner.svg" alt="YTDL Studio banner" width="100%" />

<br />

<p>
  <a href="README.md"><strong>English</strong></a> &nbsp;|&nbsp; <strong>简体中文</strong>
</p>

<p>
  <img src="https://img.shields.io/badge/Java-21+-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21+" />
  <img src="https://img.shields.io/badge/JavaFX%2021-AtlantaFX-3B82F6?style=for-the-badge" alt="JavaFX 21 + AtlantaFX" />
  <img src="https://img.shields.io/badge/Version-1.2.0-FF1E4D?style=for-the-badge" alt="Version 1.2.0" />
  <img src="https://img.shields.io/badge/%E7%BA%AFJava%E5%90%88%E5%B9%B6-1080p60%20MP4-06B6D4?style=for-the-badge" alt="纯 Java 1080p60 MP4" />
  <img src="https://img.shields.io/badge/%E5%8F%8C%E8%AF%AD%E6%94%AF%E6%8C%81-English%20%7C%20%E7%AE%80%E4%BD%93%E4%B8%AD%E6%96%87-10B981?style=for-the-badge" alt="中英双语" />
</p>

<p>
  <a href="#桌面端界面预览"><strong>桌面端预览</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#核心特性"><strong>核心特性</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#快速开始"><strong>快速开始</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#系统架构"><strong>系统架构</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#命令行参数"><strong>命令行参数</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#项目结构"><strong>项目结构</strong></a>
</p>

</div>

---

## 桌面端界面预览

基于 **JavaFX 21 + AtlantaFX (`PrimerDark`)** 打造的现代暗黑桌面工作台。首次启动时自动根据操作系统语言识别显示**简体中文**或 **English**，并支持在左下角或「偏好设置」中一键实时切换中英文。

<div align="center">
  <img src="docs/assets/gui-preview-zh.png" alt="YTDL Studio JavaFX 桌面工作台（简体中文）" width="96%" />
</div>

<details>
<summary><strong>命令行终端预览</strong></summary>

<div align="center">
  <img src="docs/assets/terminal-demo.svg" alt="命令行界面预览" width="96%" />
</div>

</details>

---

## 核心特性

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>&#127912; 桌面常驻主力体验 + 免安装无感自更新</h3>
      JavaFX 21 与 AtlantaFX <code>PrimerDark</code> 暗黑工作台，支持最小化到系统托盘、完成桌面气泡通知、队列完成后休眠/关机（30 秒倒计时防误触）、可选剪贴板监听弹窗，以及<strong>SHA-256 强制校验的免安装版一键更新并重启</strong>。
    </td>
    <td width="50%" valign="top">
      <h3>&#127916; 流媒体全能（合集/多P、字幕弹幕、HLS、yt-dlp）</h3>
      默认纯 Java 1080p60 下载（无需外部依赖），支持 YouTube 播放列表 / B站多 P 合集番剧批量勾选、<code>.srt</code> 字幕与 B站 XML&rarr;ASS 弹幕转换、AES-128 HLS (<code>.m3u8</code>) 多线程分片下载，及可选一键托管 <code>yt-dlp</code> / FFmpeg 解锁 1000+ 站点与 4K。
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#9889; 多线程直链、定时计划调度与自动归档</h3>
      分片并发加速、<code>.part.meta</code> 持久化断点续传、签发链接过期一键更新续传、SHA-256/MD5 校验、全局限速与蜗牛模式；支持按星期与静音时段自动限速/暂停与闲时恢复，及本地文件按后缀自动分类归档。
    </td>
    <td width="50%" valign="top">
      <h3>&#127760; 内嵌 BitTorrent、聚合搜种与 Tracker 自动更新</h3>
      集成 <code>libtorrent4j</code> 支持磁力链接、InfoHash 与 <code>.torrent</code>，支持多文件勾选、上传限速、SSD 护盘写队列与多源聚合搜索，并内置多镜像公开 BT Tracker 每周自动更新缓存。
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#128421;&#65039; 群晖 Synology NAS 深度工作台</h3>
      支持多 NAS 配置档切换、DSM Web API 与 WebDAV、DPAPI/AES-256-GCM 凭据加密、TOFU 证书指纹固定与 2FA；支持按扩展名智能分目录上传、Emby / Jellyfin / Plex 媒体库自动刷新联动与存储卷可用空间监控。
    </td>
    <td width="50%" valign="top">
      <h3>&#129302; 浏览器扩展、本地安全 RPC 与 MCP Server</h3>
      仅监听 <code>127.0.0.1</code> 的 Bearer 鉴权 HTTP RPC，配套 Chrome/Edge Manifest V3 浏览器接管扩展（<code>browser-extension/</code>）；内置标准 <strong>MCP JSON-RPC 2.0 接口</strong>（<code>--mcp-server</code> 与 <code>/api/v1/mcp</code>），并支持 Win / macOS / Linux 三端免安装打包。
    </td>
  </tr>
</table>

### 纯 Java 模式 vs 可选 FFmpeg 模式

| 能力 | 纯 Java 模式（默认） | 配置可选 FFmpeg (`PATH`) |
| --- | :---: | :---: |
| 外部二进制依赖 | **无**（仅需 JDK 21） | `ffmpeg` |
| 单流 MP4（`360p`） | 支持 | 支持 |
| 自适应全高清（`720p` / `1080p` / `1080p60` H.264 + AAC） | **支持（纯 Java MP4 混流）** | 支持 |
| 纯音频提取（`M4A` / `WebM`） | 支持 | 支持 |
| 超清（`1440p` / `2160p 4K` VP9 & AV1） | 自动回落至 1080p H.264 | **支持（无损流拷贝）** |

---

## 快速开始

### 方式一：下载三端免安装版（Windows / macOS / Linux，无需安装 Java）

1. 前往 [GitHub Releases](https://github.com/ilovemiaomiao8-svg/youtube-downloader/releases) 下载对应系统的免安装压缩包：
   - Windows：`DownloadStudio-<version>-windows-portable.zip`（含 `DownloadStudio.exe` 与 `ytdl-cli.exe`）
   - macOS（Apple Silicon / Intel）：`DownloadStudio-<version>-macos-<arch>-portable.zip`
   - Linux（`x64` / `arm64`）：`DownloadStudio-<version>-linux-<arch>-portable.tar.gz`
2. 解压到任意目录即可直接运行桌面端（命令行与 `--mcp-server` 可使用同目录的 `ytdl-cli`）。
3. 每次启动自动按当前系统与架构匹配 GitHub Releases 新版本，Windows 免安装版支持 SHA-256 校验后一键更新并自动重启；`~/.ytdl/` 中的配置、加密 NAS 凭据与任务记录自动保留。

> [!TIP]
> 本地从源码打包免安装版（需 JDK 21+ 与 Maven）：Windows 运行 `.\package-portable.bat`，macOS / Linux 运行 `./package-portable.sh`；推送 `v*` 标签后 GitHub Actions 将自动矩阵构建并发布三端免安装包。

### 方式二：从源码编译运行

### 环境要求

- **JDK 21+**（OpenJDK / Eclipse Temurin 21 或更高版本）
- **Apache Maven 3.9+**（源码编译构建用）

### 1. 编译打包可执行 Fat JAR

```bash
# Windows 一键编译并运行全部单元测试
.\build.bat

# 或在任意系统使用 Maven
mvn clean package
```

构建完成后将生成单体可执行 JAR：`target/youtube-downloader-1.2.0.jar`。

### 2. 启动桌面工作台（JavaFX + AtlantaFX）

```bat
:: Windows 桌面端启动脚本（若未编译会自动构建）
.\ytdl-gui.bat

:: 或直接通过 java -jar 启动（自动跟随系统语言；也可通过 -Dytdl.lang=zh 或 -Dytdl.lang=en 指定语言）
java -Dfile.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar target/youtube-downloader-1.2.0.jar --gui
```

### 3. 命令行与交互模式

```bat
:: 进入交互式命令行
.\ytdl.bat

:: 下载 YouTube 或 B站高清 MP4 到 ./downloads
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx"
.\ytdl.bat "https://www.bilibili.com/video/BV1xxxxxxxxx" -q 1080p

:: 多线程断点续传直链下载 + SHA-256 校验
.\ytdl.bat "https://example.com/archive.iso" -t 8 --checksum sha256:...

:: 磁力/种子下载或命令行聚合搜种子
.\ytdl.bat "magnet:?xt=urn:btih:..."
.\ytdl.bat --search "ubuntu 24.04"

:: 查看全部可用流并自定义合并指定 itag
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -F
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" -f 137+140

:: 下载完成后自动上传至群晖 NAS，或直接推送至群晖 Download Station 远程挂机
.\ytdl.bat "https://www.youtube.com/watch?v=xxxx" --nas-upload --nas-dir /video
.\ytdl.bat "magnet:?xt=urn:btih:..." --nas-push --nas-dir /downloads
```

> [!TIP]
> 在 Windows CMD 或 PowerShell 中，包含 `&` 的链接（如 `?v=xxxx&list=yyyy`）请用英文双引号包裹。

---

## 系统架构

```mermaid
flowchart LR
    A["链接 / 磁力 / .torrent / .txt"] --> B["InputClassifier 智能识别"]
    B --> C1["YouTube InnerTube\n& B站 DASH"]
    B --> C2["HTTP 多线程直链引擎\n(分片 + 断点续传)"]
    B --> C3["内嵌 BitTorrent\n(libtorrent4j)"]
    C1 --> D["音视频混流\n(纯 Java MP4 / FFmpeg)"]
    C2 --> E["本地存储 /\nSMB 本地暂存管线"]
    C3 --> E
    D --> E
    E --> F["群晖 Synology NAS\n(DSM API / WebDAV / Download Station)"]
```

---

## 命令行参数

| 参数 | 说明 | 默认值 |
| --- | --- | --- |
| `--gui` | 启动 JavaFX + AtlantaFX 桌面工作台 | 双击无参自动启动 |
| `--mcp-server` | 启动标准 MCP JSON-RPC 2.0 stdio 服务（供 AI Agent 接入） | `false` |
| `-o, --output <path>` | 保存目录或指定输出文件路径 | `./downloads` |
| `-q, --quality <preset>` | `best`、`2160p`/`4k`、`1440p`、`1080p`、`720p`、`480p`、`360p`、`progressive`、`audio` | `best` |
| `-F, --list-formats, -i` | 仅探测元数据与可用流列表，不执行下载 | `false` |
| `-f, --format <itag\|v+a>` | 下载指定单个 itag 或自定义 `视频+音频` 组合 | 自动选择 |
| `-t, --threads <1-16>` | 单任务分片并发下载线程数 | `4` |
| `--direct` | 强制按普通 HTTP 文件直链模式下载 | `false` |
| `--limit-rate <rate>` | 限速（如 `5M`、`512K`、`2MB/s`） | 不限速 |
| `--checksum <algo:hex>` | 下载完成后校验文件哈希（`sha256:...` 或 `md5:...`） | 无 |
| `-s, --search <query>` | 命令行聚合搜索公开 BT 种子源 | - |
| `--proxy <url>` / `--no-proxy` | 手动指定代理（`http://`、`socks5://`）或直连 | 自动检测系统代理 |
| `--cookies <file>` | Netscape 格式 `cookies.txt` 路径 | 无 |
| `--ffmpeg <path>` | 自定义 `ffmpeg` 路径（可选） | 自动检测 |
| `--nas-upload` / `--nas-push` | 下载后自动上传至群晖 NAS，或推送至 Download Station | `false` |
| `--overwrite` | 目标已存在时直接覆盖（默认自动编号） | `false` |
| `-h, --help` / `-v, --version` | 查看帮助或版本信息 | - |

---

## 项目结构

<details>
<summary><strong>点击展开完整目录结构</strong></summary>

```text
youtube-downloader/
├── pom.xml                                  # Maven 配置（Java 21 + Win/macOS/Linux 自动平台 Profile）
├── package-portable.bat / .sh               # 跨平台 jlink + jpackage 免安装打包脚本
├── browser-extension/                       # Chrome / Edge Manifest V3 浏览器接管扩展
├── ytdl-gui.bat / ytdl.bat / build.bat      # Windows 启动与一键构建脚本
├── README.md / README.zh-CN.md              # 中英文双语文档
├── docs/assets/                             # Banner 与界面预览图
└── src/
    ├── main/
    │   ├── java/com/ytdl/
    │   │   ├── Main.java                    # CLI、GUI 与 --mcp-server 统一入口
    │   │   ├── DownloadService.java         # 视频解析、下载与混流调度
    │   │   ├── bilibili/                    # B站 WBI 签名、DASH 解析与扫码登录
    │   │   ├── bt/                          # libtorrent4j 引擎、Tracker 自动更新与种子搜索
    │   │   ├── cli/                         # 命令行解析、交互终端与进度条
    │   │   ├── download/                    # 多线程直链、HLS (.m3u8)、断点续传、限速与定时调度
    │   │   ├── gui/                         # JavaFX 21 + AtlantaFX 工作台、托盘、剪贴板监听与国际化
    │   │   ├── mcp/                         # 标准 MCP JSON-RPC 2.0 Server
    │   │   ├── media/                       # 合集/多P解析与字幕/弹幕转换器
    │   │   ├── mux/                         # 纯 Java MP4 混流（mp4parser）与 FFmpeg 混流
    │   │   ├── nas/                         # 群晖 DSM/WebDAV、多NAS配置档、智能路由与媒体库刷新
    │   │   ├── net/                         # 系统代理检测、HTTP 客户端与输入分类器
    │   │   ├── rpc/                         # 本机 127.0.0.1 Bearer 鉴权 HTTP RPC 服务
    │   │   ├── tools/                       # 可选一键托管 yt-dlp 与 FFmpeg 引擎
    │   │   ├── update/                      # 跨平台 GitHub Release 检测与免安装无感自更新
    │   │   ├── util/                        # 文件名清洗、本地自动归档、电源动作与格式化工具
    │   │   └── youtube/                     # InnerTube 多端配置、探测与画质选择
    │   └── resources/com/ytdl/gui/
    │       ├── styles.css                   # AtlantaFX PrimerDark 定制样式表
    │       └── i18n/                        # messages_zh_CN.properties & messages_en_US.properties
    └── test/java/com/ytdl/                  # JUnit 全量单元测试（181 个用例）
```

</details>

<details>
<summary><strong>运行单元测试</strong></summary>

```bash
mvn test
```

覆盖链接解析、B站 WBI 签名、BT 配置与搜索、多线程断点续传、校验与限速、群晖 DSM/WebDAV 模拟服务、TLS 证书固定、SMB 暂存恢复，以及中英文国际化资源键完整性校验。

</details>
