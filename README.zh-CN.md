<div align="center">

<img src="docs/assets/banner.svg" alt="YTDL Studio banner" width="100%" />

<br />

<p>
  <a href="README.md"><strong>English</strong></a> &nbsp;|&nbsp; <strong>简体中文</strong>
</p>

<p>
  <img src="https://img.shields.io/badge/Java-21+-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21+" />
  <img src="https://img.shields.io/badge/JavaFX%2021-AtlantaFX-3B82F6?style=for-the-badge" alt="JavaFX 21 + AtlantaFX" />
  <img src="https://img.shields.io/badge/Version-1.1.0-FF1E4D?style=for-the-badge" alt="Version 1.1.0" />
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
      <h3>&#127912; 现代 JavaFX + AtlantaFX 桌面工作台</h3>
      采用 JavaFX 21 与 AtlantaFX <code>PrimerDark</code> 主题、响应式不遮蔽双行工具栏、全矢量 SVG 图标，支持拖入 <code>.torrent</code> / <code>.txt</code> 批量导入，以及中英文自动识别与一键热切换。
    </td>
    <td width="50%" valign="top">
      <h3>&#127916; YouTube &amp; B站高清下载（纯 Java 1080p60）</h3>
      YouTube InnerTube 多端容灾与 403 尾段探测 + B站 DASH 与应用内扫码登录；内置 <code>org.mp4parser</code> 无损混流 H.264 + AAC，<strong>无需 yt-dlp 或 FFmpeg</strong> 即可开箱即用（安装 FFmpeg 可解锁 4K VP9/AV1）。
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#9889; 多线程 HTTP/HTTPS 文件直链下载</h3>
      分片并发加速、<code>.part.meta</code> 持久化断点续传、签发链接过期（HTTP 403）一键更新链接无损续传、SHA-256 / MD5 完整性校验、全局限速与「蜗牛模式」一键切速、SSRF 安全防护。
    </td>
    <td width="50%" valign="top">
      <h3>&#127760; 内嵌 BitTorrent 引擎与种子聚合搜索</h3>
      集成 <code>libtorrent4j</code> 支持磁力链接、InfoHash 与本地 <code>.torrent</code> 种子，提供多文件按需勾选、上传限速与 SSD 护盘写队列策略，内置多源并发公开种子搜索。
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#128421;&#65039; 群晖 Synology NAS 深度集成</h3>
      支持 DSM Web API 与 WebDAV、本地加密凭据存储、自签名证书 SHA-256 指纹固定（TOFU）与 2FA 双重验证；支持 NAS 文件浏览与多线程高速拉取、下载完成自动上传、SMB 本地暂存及 Download Station 24×7 远程挂机。
    </td>
    <td width="50%" valign="top">
      <h3>&#128187; 免安装便携版 + 启动自动检查更新</h3>
      Windows 免安装便携版内置精简 Java 21 运行时，解压后双击 <code>DownloadStudio.exe</code> 即用（无需安装 JDK），每次启动自动检测 GitHub Releases 新版本并支持一键下载更新；同时附带 <code>ytdl-cli.exe</code> 命令行模式。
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

### 方式一：下载 Windows 免安装版（推荐，无需安装 Java）

1. 前往 [GitHub Releases](https://github.com/ilovemiaomiao8-svg/youtube-downloader/releases) 下载最新的 `DownloadStudio-<version>-windows-portable.zip`。
2. 解压到任意目录，双击 **`DownloadStudio.exe`** 即可启动桌面端（命令行可使用同目录下的 `ytdl-cli.exe`）。
3. 软件每次启动时都会自动检测 GitHub 新版本（也可在「偏好设置 → 应用与更新」中手动检查）。升级免安装版时，位于 `~/.ytdl/` 的配置、NAS 凭据与任务记录会自动保留。

> [!TIP]
> 如需在本地从源码构建免安装便携包（需 JDK 21+ 与 Maven），运行 `.\package-portable.bat` 即可在 `dist/` 生成免安装目录与 `.zip`；推送 `v*` 标签到 GitHub 时，GitHub Actions 会自动编译打包并发布 Release。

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

构建完成后将生成单体可执行 JAR：`target/youtube-downloader-1.1.0.jar`。

### 2. 启动桌面工作台（JavaFX + AtlantaFX）

```bat
:: Windows 桌面端启动脚本（若未编译会自动构建）
.\ytdl-gui.bat

:: 或直接通过 java -jar 启动（自动跟随系统语言；也可通过 -Dytdl.lang=zh 或 -Dytdl.lang=en 指定语言）
java -Dfile.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar target/youtube-downloader-1.1.0.jar --gui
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
├── pom.xml                                  # Maven 配置（Java 21 + JavaFX 21 + AtlantaFX + Fat JAR）
├── ytdl-gui.bat                             # Windows 桌面端启动脚本
├── ytdl.bat / ytdl.ps1                      # Windows 命令行启动脚本
├── build.bat                                # 一键构建与测试脚本
├── README.md / README.zh-CN.md              # 中英文双语文档
├── docs/assets/                             # Banner 与界面预览图
└── src/
    ├── main/
    │   ├── java/com/ytdl/
    │   │   ├── Main.java                    # CLI 与 GUI 统一入口
    │   │   ├── DownloadService.java         # 视频解析、下载与混流调度
    │   │   ├── bilibili/                    # B站 WBI 签名、DASH 解析与扫码登录
    │   │   ├── bt/                          # libtorrent4j 引擎、护盘配置与种子搜索
    │   │   ├── cli/                         # 命令行解析、交互终端与进度条
    │   │   ├── download/                    # 多线程分片下载、断点续传与令牌桶限速
    │   │   ├── gui/                         # JavaFX 21 + AtlantaFX 桌面工作台与中英国际化
    │   │   ├── mux/                         # 纯 Java MP4 混流（mp4parser）与 FFmpeg 混流
    │   │   ├── nas/                         # 群晖 DSM API、WebDAV、TLS 指纹固定与 SMB 暂存
    │   │   ├── net/                         # 系统代理检测、HTTP 客户端与输入分类器
    │   │   ├── util/                        # 跨平台文件名清洗与格式化工具
    │   │   └── youtube/                     # InnerTube 多端配置、探测与画质选择
    │   └── resources/com/ytdl/gui/
    │       ├── styles.css                   # AtlantaFX PrimerDark 定制样式表
    │       └── i18n/                        # messages_zh_CN.properties & messages_en_US.properties
    └── test/java/com/ytdl/                  # JUnit 全量单元测试（150+ 用例）
```

</details>

<details>
<summary><strong>运行单元测试</strong></summary>

```bash
mvn test
```

覆盖链接解析、B站 WBI 签名、BT 配置与搜索、多线程断点续传、校验与限速、群晖 DSM/WebDAV 模拟服务、TLS 证书固定、SMB 暂存恢复，以及中英文国际化资源键完整性校验。

</details>
