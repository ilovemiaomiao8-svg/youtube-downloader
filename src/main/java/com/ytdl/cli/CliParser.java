package com.ytdl.cli;

import com.ytdl.bt.BtConfig;
import com.ytdl.download.ChecksumVerifier;
import com.ytdl.download.TokenBucketRateLimiter;
import com.ytdl.net.HttpHelper;

/**
 * Parses CLI flags and positional arguments for the video, BitTorrent, and direct file downloader.
 */
public final class CliParser {

    public static final String APP_VERSION = "1.1.0";

    private CliParser() {
    }

    public static CliOptions parse(String[] args) {
        CliOptions opts = new CliOptions();
        if (args == null) {
            return opts;
        }

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null || arg.isEmpty()) {
                continue;
            }
            if ("-h".equals(arg) || "--help".equals(arg)) {
                opts.setShowHelp(true);
            } else if ("-v".equals(arg) || "--version".equals(arg)) {
                opts.setShowVersion(true);
            } else if ("-i".equals(arg) || "--info".equals(arg) || "-F".equals(arg) || "--list-formats".equals(arg)) {
                opts.setListFormats(true);
            } else if ("-o".equals(arg) || "--output".equals(arg)) {
                opts.setOutputPath(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--output=")) {
                opts.setOutputPath(arg.substring("--output=".length()));
            } else if ("-q".equals(arg) || "--quality".equals(arg)) {
                opts.setQuality(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--quality=")) {
                opts.setQuality(arg.substring("--quality=".length()));
            } else if ("-f".equals(arg) || "--format".equals(arg)) {
                opts.setFormatSpec(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--format=")) {
                opts.setFormatSpec(arg.substring("--format=".length()));
            } else if ("-t".equals(arg) || "--threads".equals(arg)) {
                opts.setThreads(parseThreads(requireNextValue(args, ++i, arg)));
            } else if (arg.startsWith("--threads=")) {
                opts.setThreads(parseThreads(arg.substring("--threads=".length())));
            } else if ("--proxy".equals(arg)) {
                opts.setProxy(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--proxy=")) {
                opts.setProxy(arg.substring("--proxy=".length()));
            } else if ("--no-proxy".equals(arg)) {
                opts.setNoProxy(true);
            } else if ("--cookies".equals(arg)) {
                opts.setCookiesPath(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--cookies=")) {
                opts.setCookiesPath(arg.substring("--cookies=".length()));
            } else if ("--ffmpeg".equals(arg)) {
                opts.setFfmpegPath(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--ffmpeg=")) {
                opts.setFfmpegPath(arg.substring("--ffmpeg=".length()));
            } else if ("--overwrite".equals(arg) || "--force".equals(arg)) {
                opts.setOverwrite(true);
            } else if ("-H".equals(arg) || "--header".equals(arg)) {
                parseAndAddHeader(opts, requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--header=")) {
                parseAndAddHeader(opts, arg.substring("--header=".length()));
            } else if ("--referer".equals(arg)) {
                String ref = requireNextValue(args, ++i, arg);
                HttpHelper.validateHeader("Referer", ref);
                opts.addCustomHeader("Referer", ref);
            } else if (arg.startsWith("--referer=")) {
                String ref = arg.substring("--referer=".length()).trim();
                HttpHelper.validateHeader("Referer", ref);
                opts.addCustomHeader("Referer", ref);
            } else if ("--user-agent".equals(arg)) {
                String ua = requireNextValue(args, ++i, arg);
                HttpHelper.validateHeader("User-Agent", ua);
                opts.addCustomHeader("User-Agent", ua);
            } else if (arg.startsWith("--user-agent=")) {
                String ua = arg.substring("--user-agent=".length()).trim();
                HttpHelper.validateHeader("User-Agent", ua);
                opts.addCustomHeader("User-Agent", ua);
            } else if ("--direct".equals(arg)) {
                opts.setDirect(true);
            } else if ("--resume".equals(arg)) {
                opts.setResume(true);
            } else if ("--no-resume".equals(arg)) {
                opts.setResume(false);
            } else if ("--limit-rate".equals(arg)) {
                opts.setLimitRateBytesPerSec(TokenBucketRateLimiter.parseRateLimit(requireNextValue(args, ++i, arg)));
            } else if (arg.startsWith("--limit-rate=")) {
                opts.setLimitRateBytesPerSec(TokenBucketRateLimiter.parseRateLimit(arg.substring("--limit-rate=".length())));
            } else if ("--checksum".equals(arg)) {
                ChecksumVerifier.ChecksumSpec spec = ChecksumVerifier.parseSpec(requireNextValue(args, ++i, arg));
                opts.setChecksum(spec != null ? spec.toNormalizedString() : null);
            } else if (arg.startsWith("--checksum=")) {
                ChecksumVerifier.ChecksumSpec spec = ChecksumVerifier.parseSpec(arg.substring("--checksum=".length()));
                opts.setChecksum(spec != null ? spec.toNormalizedString() : null);
            } else if ("--auto-bt".equals(arg)) {
                opts.setAutoBt(true);
            } else if ("--block-private-net".equals(arg)) {
                opts.setBlockPrivateNet(true);
            } else if ("--verbose".equals(arg)) {
                opts.setVerbose(true);
            } else if ("-g".equals(arg) || "--gui".equals(arg)) {
                opts.setGui(true);
            } else if ("--mcp-server".equals(arg)) {
                opts.setMcpServer(true);
            } else if ("-s".equals(arg) || "--search".equals(arg)) {
                opts.setSearchQuery(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--search=")) {
                opts.setSearchQuery(arg.substring("--search=".length()));
            } else if ("--files".equals(arg)) {
                opts.setBtFiles(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--files=")) {
                opts.setBtFiles(arg.substring("--files=".length()));
            } else if ("--seed".equals(arg)) {
                opts.setBtSeed(true);
            } else if ("--seed-ratio".equals(arg)) {
                opts.setBtSeedRatio(parseSeedRatio(requireNextValue(args, ++i, arg)));
            } else if (arg.startsWith("--seed-ratio=")) {
                opts.setBtSeedRatio(parseSeedRatio(arg.substring("--seed-ratio=".length())));
            } else if ("--bt-max-down".equals(arg)) {
                opts.setBtMaxDownKBps(BtConfig.parseRateLimitKBps(requireNextValue(args, ++i, arg)));
            } else if (arg.startsWith("--bt-max-down=")) {
                opts.setBtMaxDownKBps(BtConfig.parseRateLimitKBps(arg.substring("--bt-max-down=".length())));
            } else if ("--bt-max-up".equals(arg)) {
                opts.setBtMaxUpKBps(BtConfig.parseRateLimitKBps(requireNextValue(args, ++i, arg)));
            } else if (arg.startsWith("--bt-max-up=")) {
                opts.setBtMaxUpKBps(BtConfig.parseRateLimitKBps(arg.substring("--bt-max-up=".length())));
            } else if ("--bt-proxy".equals(arg)) {
                opts.setBtProxy(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--bt-proxy=")) {
                opts.setBtProxy(arg.substring("--bt-proxy=".length()));
            } else if ("--no-dht".equals(arg)) {
                opts.setBtNoDht(true);
            } else if ("--bt-port".equals(arg)) {
                opts.setBtPort(parsePort(requireNextValue(args, ++i, arg)));
            } else if (arg.startsWith("--bt-port=")) {
                opts.setBtPort(parsePort(arg.substring("--bt-port=".length())));
            } else if ("--nas-staging".equals(arg)) {
                opts.setNasStagingDir(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--nas-staging=")) {
                opts.setNasStagingDir(arg.substring("--nas-staging=".length()));
            } else if ("--nas-upload".equals(arg)) {
                opts.setNasUpload(true);
            } else if (arg.startsWith("--nas-upload=")) {
                opts.setNasUpload(true);
                opts.setNasRemoteDir(arg.substring("--nas-upload=".length()));
            } else if ("--nas-dir".equals(arg)) {
                opts.setNasRemoteDir(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--nas-dir=")) {
                opts.setNasRemoteDir(arg.substring("--nas-dir=".length()));
            } else if ("--nas-delete-local".equals(arg)) {
                opts.setNasDeleteLocal(true);
            } else if ("--nas-push".equals(arg)) {
                opts.setNasPush(true);
            } else if ("--nas-test".equals(arg)) {
                opts.setNasTest(true);
            } else if ("--nas-list".equals(arg)) {
                opts.setNasList(true);
                if (i + 1 < args.length && args[i + 1] != null && !args[i + 1].startsWith("-")) {
                    opts.setNasListPath(args[++i]);
                } else {
                    opts.setNasListPath("/");
                }
            } else if (arg.startsWith("--nas-list=")) {
                opts.setNasList(true);
                opts.setNasListPath(arg.substring("--nas-list=".length()));
            } else if ("--nas-pull".equals(arg)) {
                opts.setNasPullPath(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--nas-pull=")) {
                opts.setNasPullPath(arg.substring("--nas-pull=".length()));
            } else if ("--nas-tasks".equals(arg)) {
                opts.setNasTasks(true);
            } else if ("--nas-task-pause".equals(arg)) {
                opts.setNasTaskPauseId(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--nas-task-pause=")) {
                opts.setNasTaskPauseId(arg.substring("--nas-task-pause=".length()));
            } else if ("--nas-task-resume".equals(arg)) {
                opts.setNasTaskResumeId(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--nas-task-resume=")) {
                opts.setNasTaskResumeId(arg.substring("--nas-task-resume=".length()));
            } else if ("--nas-task-delete".equals(arg)) {
                opts.setNasTaskDeleteId(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--nas-task-delete=")) {
                opts.setNasTaskDeleteId(arg.substring("--nas-task-delete=".length()));
            } else if ("--nas-host".equals(arg)) {
                opts.setNasHost(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--nas-host=")) {
                opts.setNasHost(arg.substring("--nas-host=".length()));
            } else if ("--nas-user".equals(arg)) {
                opts.setNasUser(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--nas-user=")) {
                opts.setNasUser(arg.substring("--nas-user=".length()));
            } else if ("--nas-protocol".equals(arg)) {
                opts.setNasProtocol(parseNasProtocol(requireNextValue(args, ++i, arg)));
            } else if (arg.startsWith("--nas-protocol=")) {
                opts.setNasProtocol(parseNasProtocol(arg.substring("--nas-protocol=".length())));
            } else if ("--nas-otp".equals(arg)) {
                opts.setNasOtp(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--nas-otp=")) {
                opts.setNasOtp(arg.substring("--nas-otp=".length()));
            } else if ("--nas-trust-cert".equals(arg)) {
                opts.setNasTrustCert(requireNextValue(args, ++i, arg));
            } else if (arg.startsWith("--nas-trust-cert=")) {
                opts.setNasTrustCert(arg.substring("--nas-trust-cert=".length()));
            } else if ("--nas-password-stdin".equals(arg)) {
                opts.setNasPasswordStdin(true);
            } else if ("--nas-http".equals(arg)) {
                opts.setNasInsecureHttp(true);
            } else if ("--nas-password".equals(arg) || arg.startsWith("--nas-password=")) {
                throw new IllegalArgumentException(
                        "Plaintext --nas-password is not supported for security. "
                                + "Use --nas-password-stdin or set YTDL_NAS_PASSWORD.");
            } else if (arg.startsWith("-")) {
                throw new IllegalArgumentException("Unknown option: " + arg + " (use --help for usage)");
            } else {
                if (opts.getUrl() != null) {
                    throw new IllegalArgumentException("Only one URL or target can be specified at a time; unexpected argument: " + arg);
                }
                opts.setUrl(arg);
            }
        }
        return opts;
    }

    private static void parseAndAddHeader(CliOptions opts, String rawHeader) {
        if (rawHeader == null || rawHeader.trim().isEmpty()) {
            throw new IllegalArgumentException("Header value cannot be empty (expected 'Name: Value')");
        }
        int colon = rawHeader.indexOf(':');
        if (colon <= 0) {
            throw new IllegalArgumentException("Invalid header format (expected 'Name: Value'): " + rawHeader);
        }
        String name = rawHeader.substring(0, colon).trim();
        String value = rawHeader.substring(colon + 1).trim();
        HttpHelper.validateHeader(name, value);
        opts.addCustomHeader(name, value);
    }

    private static String requireNextValue(String[] args, int index, String flag) {
        if (index >= args.length || args[index] == null || args[index].trim().isEmpty()) {
            throw new IllegalArgumentException("Missing value for option: " + flag);
        }
        return args[index].trim();
    }

    private static int parseThreads(String value) {
        try {
            int n = Integer.parseInt(value);
            if (n < 1 || n > 16) {
                throw new IllegalArgumentException("Thread count must be between 1 and 16: " + value);
            }
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid thread count: " + value);
        }
    }

    private static double parseSeedRatio(String value) {
        try {
            double r = Double.parseDouble(value);
            if (r < 0.0 || Double.isNaN(r) || Double.isInfinite(r)) {
                throw new IllegalArgumentException("Seed ratio must be >= 0: " + value);
            }
            return r;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid seed ratio: " + value);
        }
    }

    private static int parsePort(String value) {
        try {
            int p = Integer.parseInt(value);
            if (p < 0 || p > 65535) {
                throw new IllegalArgumentException("BT listen port must be between 0 and 65535: " + value);
            }
            return p;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid BT listen port: " + value);
        }
    }

    private static String parseNasProtocol(String value) {
        String lower = value != null ? value.trim().toLowerCase(java.util.Locale.ROOT) : "";
        if ("dsm".equals(lower) || "dsm_api".equals(lower)) {
            return "DSM_API";
        }
        if ("webdav".equals(lower) || "dav".equals(lower)) {
            return "WEBDAV";
        }
        if ("smb".equals(lower) || "smb_staging".equals(lower)) {
            return "SMB_STAGING";
        }
        throw new IllegalArgumentException("Invalid --nas-protocol (expected dsm, webdav, or smb): " + value);
    }

    public static String buildHelpText() {
        return ""
                + "CLI Video, Direct File & BitTorrent Downloader (Java 21) v" + APP_VERSION + "\n"
                + "\n"
                + "Usage:\n"
                + "  ytdl                             Launch interactive CLI mode\n"
                + "  ytdl --gui                       Launch desktop GUI mode (supports pause & resume)\n"
                + "  ytdl <URL|magnet|.torrent> [opt] Download a video, direct HTTP file, or BitTorrent resource\n"
                + "  ytdl -s <keyword>                Search public BitTorrent indexers\n"
                + "\n"
                + "Video Options:\n"
                + "  -o, --output <path>              Output directory or file path (default: ./downloads)\n"
                + "  -q, --quality <preset>           Quality preset (default: best)\n"
                + "                                   Values: best, 2160p/4k, 1440p, 1080p, 720p,\n"
                + "                                           480p, 360p, progressive, audio\n"
                + "  -F, --list-formats, -i, --info   Show video formats, file metadata, or torrent file list\n"
                + "  -f, --format <itag|v+a>          Download specific itag (e.g. -f 18 or -f 137+140)\n"
                + "  -t, --threads <1-16>             Concurrent chunk download threads (default: 4)\n"
                + "  --proxy <url>                    Manual HTTP/SOCKS proxy\n"
                + "  --no-proxy                       Disable automatic proxy detection and connect directly\n"
                + "  --cookies <file>                 Path to Netscape cookies.txt\n"
                + "  --ffmpeg <path>                  Custom ffmpeg executable path\n"
                + "  --overwrite, --force             Overwrite existing output file instead of auto-numbering\n"
                + "\n"
                + "Direct File Download Options:\n"
                + "  -H, --header \"Name: Value\"       Add custom HTTP request header (repeatable)\n"
                + "  --referer <url>                  Set HTTP Referer header\n"
                + "  --user-agent <ua>                Set custom User-Agent header\n"
                + "  --direct                         Force direct HTTP download (bypass video/BT extractors)\n"
                + "  --resume / --no-resume           Enable (default) or disable resuming matching .part files\n"
                + "  --limit-rate <rate>              Max download speed (e.g. 5M, 500K, 2MB/s; 0=unlimited)\n"
                + "  --checksum <algo:hex>            Verify file integrity (sha256:..., sha1:..., md5:..., crc32:...)\n"
                + "  --auto-bt                        Auto-parse dynamic application/x-bittorrent responses as BT\n"
                + "  --block-private-net              Block redirects/connections to loopback & private LAN IPs\n"
                + "\n"
                + "BitTorrent & Search Options:\n"
                + "  -s, --search <keyword>           Search public torrent sources (Apibay/Nyaa/SolidTorrents/YTS)\n"
                + "  --files <indices>                Select torrent file indices to download (e.g. 0,2-4)\n"
                + "  --seed                           Keep seeding after 100% until ratio limit or Ctrl+C\n"
                + "  --seed-ratio <ratio>             Seeding share-ratio cap when --seed is enabled (default: 1.0)\n"
                + "  --bt-max-down <rate>             Max BT download speed (e.g. 5M, 1024K; 0=unlimited)\n"
                + "  --bt-max-up <rate>               Max BT upload speed (default: 512K, disk/uplink safe)\n"
                + "  --bt-proxy <url>                 Dedicated BT proxy (default: direct; e.g. socks5://127.0.0.1:7897)\n"
                + "  --bt-port <0-65535>              BT listen port (default: 6881; 0=random)\n"
                + "  --no-dht                         Disable BitTorrent DHT\n"
                + "\n"
                + "Synology NAS & Local Staging Options:\n"
                + "  --nas-staging <dir>              Local fast staging dir before sequential copy to SMB/NAS\n"
                + "  --nas-upload[=<remoteDir>]       Upload completed download to Synology NAS (DSM/WebDAV)\n"
                + "  --nas-dir <remoteDir>            Remote NAS target folder (default from config: /downloads)\n"
                + "  --nas-delete-local               Delete local copy only after verified NAS upload succeeds\n"
                + "  --nas-push                       Push URL/magnet/.torrent to Synology Download Station\n"
                + "  --nas-test                       Test Synology NAS connection & Download Station status\n"
                + "  --nas-list [remoteDir]           List Synology NAS shared folders or directory entries\n"
                + "  --nas-pull <remotePath>          Multi-threaded resumable pull from NAS to -o <dir>\n"
                + "  --nas-tasks                      List Synology Download Station remote tasks\n"
                + "  --nas-task-pause <id>            Pause a Download Station remote task\n"
                + "  --nas-task-resume <id>           Resume a Download Station remote task\n"
                + "  --nas-task-delete <id>           Delete a Download Station remote task\n"
                + "  --nas-host <host[:port]>         Override NAS host (e.g. 192.168.1.10:5001 or http://...)\n"
                + "  --nas-user <user>                Override NAS username\n"
                + "  --nas-protocol <dsm|webdav|smb>  Override NAS protocol\n"
                + "  --nas-http                       Use HTTP instead of HTTPS for this invocation\n"
                + "  --nas-otp <6-digit>              Provide 2FA OTP code (also saves trusted device token)\n"
                + "  --nas-trust-cert <sha256>        Pin self-signed NAS HTTPS certificate SHA-256 fingerprint\n"
                + "  --nas-password-stdin             Read NAS password from stdin (or use YTDL_NAS_PASSWORD)\n"
                + "\n"
                + "General Options:\n"
                + "  --verbose                        Enable verbose debug logging\n"
                + "  -g, --gui                        Launch the desktop GUI window\n"
                + "  --mcp-server                     Run as an MCP (Model Context Protocol) JSON-RPC 2.0 stdio server\n"
                + "  -h, --help                       Show this help message\n"
                + "  -v, --version                    Show version information\n"
                + "\n"
                + "Examples:\n"
                + "  ytdl <youtube-or-bilibili-url> -q 1080p -o D:\\Videos\n"
                + "  ytdl https://example.com/archive.zip -o D:\\Downloads -t 8 --limit-rate 10M\n"
                + "  ytdl https://example.com/app.iso --checksum sha256:<64-hex> --cookies cookies.txt\n"
                + "  ytdl https://example.com/file.bin -i\n"
                + "  ytdl \"magnet:?xt=urn:btih:...\" -o D:\\Downloads --bt-max-up 512K\n"
                + "  ytdl movie.torrent -F\n"
                + "  ytdl movie.torrent --files 0,2-3 -o D:\\Downloads\n"
                + "  ytdl -s \"ubuntu 24.04\"\n";
    }
}
