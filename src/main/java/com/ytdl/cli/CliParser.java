package com.ytdl.cli;

/**
 * Parses CLI flags and positional arguments for the video downloader.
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
            } else if ("--overwrite".equals(arg)) {
                opts.setOverwrite(true);
            } else if ("--verbose".equals(arg)) {
                opts.setVerbose(true);
            } else if ("-g".equals(arg) || "--gui".equals(arg)) {
                opts.setGui(true);
            } else if (arg.startsWith("-")) {
                throw new IllegalArgumentException("Unknown option: " + arg + " (use --help for usage)");
            } else {
                if (opts.getUrl() != null) {
                    throw new IllegalArgumentException("Only one video URL can be specified at a time; unexpected argument: " + arg);
                }
                opts.setUrl(arg);
            }
        }
        return opts;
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

    public static String buildHelpText() {
        return ""
                + "CLI Video Downloader (Java 21) v" + APP_VERSION + "\n"
                + "\n"
                + "Usage:\n"
                + "  ytdl                          Launch interactive CLI mode\n"
                + "  ytdl --gui                    Launch desktop GUI mode (supports pause & resume)\n"
                + "  ytdl <video URL> [options]    Download a video directly from the command line\n"
                + "\n"
                + "Options:\n"
                + "  -o, --output <path>           Output directory or file path (default: ./downloads)\n"
                + "  -q, --quality <preset>        Quality preset (default: best)\n"
                + "                                Values: best, 2160p/4k, 1440p, 1080p, 720p,\n"
                + "                                        480p, 360p, progressive, audio\n"
                + "  -F, --list-formats, -i        Show video metadata and all available formats\n"
                + "  -f, --format <itag|v+a>       Download specific itag (e.g. -f 18 or -f 137+140)\n"
                + "  -t, --threads <1-16>          Concurrent chunk download threads (default: 4)\n"
                + "  --proxy <url>                 Manual proxy URL (auto-detects env/Windows proxy by default)\n"
                + "                                Examples: --proxy http://127.0.0.1:7897 or socks5://127.0.0.1:7897\n"
                + "  --no-proxy                    Disable automatic proxy detection and connect directly\n"
                + "  --cookies <file>              Path to Netscape cookies.txt (for restricted videos)\n"
                + "  --ffmpeg <path>               Custom ffmpeg executable path (optional; 1080p MP4 muxes in pure Java)\n"
                + "  --overwrite                   Overwrite existing output file instead of auto-numbering\n"
                + "  --verbose                     Enable verbose debug logging\n"
                + "  -g, --gui                     Launch the desktop GUI window\n"
                + "  -h, --help                    Show this help message\n"
                + "  -v, --version                 Show version information\n"
                + "\n"
                + "Examples:\n"
                + "  ytdl <url>\n"
                + "  ytdl <url> -q 1080p -o D:\\Videos\n"
                + "  ytdl <url> -q audio\n"
                + "  ytdl <url> -F\n"
                + "  ytdl <url> -f 137+140\n";
    }
}
