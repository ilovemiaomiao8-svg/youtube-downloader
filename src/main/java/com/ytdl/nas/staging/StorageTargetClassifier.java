package com.ytdl.nas.staging;

import com.ytdl.nas.NasConfig;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Four-layer pure Java 21 network/NAS storage classifier:
 * <ol>
 *   <li>Layer 0: Explicit user policy ({@link NasConfig.StagingMode} & custom NAS path prefixes)</li>
 *   <li>Layer 1: Zero-I/O lexical UNC path detection ({@code \\host\share}, {@code //host/share}, {@code \\?\UNC\})</li>
 *   <li>Layer 2: Cross-platform {@link FileStore} type & mount-source inspection (SMB/CIFS/NFS/WebDAV/FUSE)</li>
 *   <li>Layer 3: Windows mapped network drive probe via {@code net use X:} (defeating Samba's fake {@code NTFS} report)
 *       with a 60-second per-drive TTL cache</li>
 * </ol>
 */
public final class StorageTargetClassifier {

    private static final long DRIVE_CACHE_TTL_MS = 60_000L;
    private static final long NET_USE_TIMEOUT_MS = 1_500L;

    private static final Set<String> NETWORK_FS_TYPES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "cifs", "smb", "smb2", "smb3", "smbfs",
            "nfs", "nfs4", "afpfs", "webdav", "davfs",
            "fuse.sshfs", "fuse.rclone", "fuse.smbnetfs",
            "glusterfs", "ceph", "lustre", "9p", "vboxsf", "vmhgfs", "prl_fs", "drvfs"
    )));

    private static final Pattern NFS_SOURCE_PATTERN = Pattern.compile("^[^/\\\\]+:/.*");

    public enum TargetKind {
        LOCAL_FAST,
        NAS_UNC,
        NAS_MAPPED_DRIVE,
        NAS_UNIX_MOUNT,
        USER_FORCED_NAS
    }

    public static final class Classification {
        private final TargetKind kind;
        private final boolean requiresLocalStaging;
        private final boolean eCryptfsSafeLength;
        private final String detail;

        public Classification(TargetKind kind,
                              boolean requiresLocalStaging,
                              boolean eCryptfsSafeLength,
                              String detail) {
            this.kind = kind;
            this.requiresLocalStaging = requiresLocalStaging;
            this.eCryptfsSafeLength = eCryptfsSafeLength;
            this.detail = detail != null ? detail : "";
        }

        public TargetKind getKind() {
            return kind;
        }

        public boolean requiresLocalStaging() {
            return requiresLocalStaging;
        }

        public boolean isECryptfsSafeLength() {
            return eCryptfsSafeLength;
        }

        public String getDetail() {
            return detail;
        }

        @Override
        public String toString() {
            return "Classification{kind=" + kind
                    + ", requiresLocalStaging=" + requiresLocalStaging
                    + ", eCryptfsSafeLength=" + eCryptfsSafeLength
                    + ", detail='" + detail + "'}";
        }
    }

    /** Abstraction for FileStore inspection, injectable in unit tests. */
    public interface FileStoreInspector {
        FileStoreInfo inspect(Path path);
    }

    public static final class FileStoreInfo {
        private final String type;
        private final String name;
        private final String description;

        public FileStoreInfo(String type, String name, String description) {
            this.type = type != null ? type : "";
            this.name = name != null ? name : "";
            this.description = description != null ? description : "";
        }

        public String getType() {
            return type;
        }

        public String getName() {
            return name;
        }

        public String getDescription() {
            return description;
        }
    }

    /** Abstraction for Windows mapped drive probing (e.g. {@code net use Z:}), injectable in unit tests. */
    public interface MappedDriveProbe {
        /**
         * Returns the remote UNC target string (e.g. {@code \\192.168.1.10\video}) if {@code driveLetter}
         * is a mapped network drive, or {@code null} if local/unknown.
         */
        String probeRemoteTarget(char driveLetter);
    }

    private static final class CachedDriveResult {
        final String remoteTarget;
        final long expiresAtMs;

        CachedDriveResult(String remoteTarget, long expiresAtMs) {
            this.remoteTarget = remoteTarget;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final boolean windowsOs;
    private final FileStoreInspector fileStoreInspector;
    private final MappedDriveProbe mappedDriveProbe;
    private final ConcurrentHashMap<Character, CachedDriveResult> driveCache =
            new ConcurrentHashMap<Character, CachedDriveResult>();

    public StorageTargetClassifier() {
        this(isWindowsHost(), StorageTargetClassifier::defaultInspectFileStore, StorageTargetClassifier::defaultProbeWindowsDrive);
    }

    public StorageTargetClassifier(boolean windowsOs,
                                   FileStoreInspector fileStoreInspector,
                                   MappedDriveProbe mappedDriveProbe) {
        this.windowsOs = windowsOs;
        this.fileStoreInspector = fileStoreInspector != null
                ? fileStoreInspector
                : StorageTargetClassifier::defaultInspectFileStore;
        this.mappedDriveProbe = mappedDriveProbe != null
                ? mappedDriveProbe
                : StorageTargetClassifier::defaultProbeWindowsDrive;
    }

    public Classification classify(String rawTargetPath, NasConfig nasConfig) {
        NasConfig cfg = nasConfig != null ? nasConfig : new NasConfig();
        boolean encrypted = cfg.isSynologyEncryptedMode();
        String trimmed = rawTargetPath != null ? rawTargetPath.trim() : "";

        // Layer 0: Explicit user policy
        if (cfg.getStagingMode() == NasConfig.StagingMode.DISABLED) {
            return new Classification(TargetKind.LOCAL_FAST, false, encrypted, "本地暂存已禁用");
        }
        if (cfg.getStagingMode() == NasConfig.StagingMode.ALWAYS) {
            return new Classification(TargetKind.USER_FORCED_NAS, true, encrypted, "已强制启用本地暂存");
        }
        if (!trimmed.isEmpty() && matchesConfiguredNasPrefix(trimmed, cfg)) {
            return new Classification(TargetKind.USER_FORCED_NAS, true, encrypted, "命中自定义 NAS 路径前缀");
        }

        // Layer 1: Zero-I/O lexical UNC path detection (works even when NAS is offline)
        if (isUncPathString(trimmed)) {
            return new Classification(TargetKind.NAS_UNC, true, encrypted, "检测到 UNC 网络路径: " + trimmed);
        }

        if (trimmed.isEmpty()) {
            return new Classification(TargetKind.LOCAL_FAST, false, encrypted, "空路径按本地处理");
        }

        Path targetPath;
        try {
            targetPath = Paths.get(trimmed);
            Path root = targetPath.getRoot();
            if (root != null && isUncPathString(root.toString())) {
                return new Classification(TargetKind.NAS_UNC, true, encrypted, "检测到 UNC 根路径: " + root);
            }
        } catch (Exception e) {
            return new Classification(TargetKind.LOCAL_FAST, false, encrypted, "路径解析回退本地");
        }

        // Layer 2: Cross-platform FileStore inspection
        FileStoreInfo fsInfo = fileStoreInspector.inspect(targetPath);
        if (fsInfo != null) {
            String lowerType = fsInfo.getType().toLowerCase(Locale.ROOT).trim();
            if (NETWORK_FS_TYPES.contains(lowerType)) {
                return new Classification(TargetKind.NAS_UNIX_MOUNT, true, encrypted,
                        "检测到网络文件系统 (" + fsInfo.getType() + ")");
            }
            String name = fsInfo.getName().trim();
            String descLower = fsInfo.getDescription().toLowerCase(Locale.ROOT);
            if (isUncPathString(name)
                    || NFS_SOURCE_PATTERN.matcher(name).matches()
                    || descLower.contains("webdav")
                    || descLower.contains("http://")
                    || descLower.contains("https://")) {
                return new Classification(TargetKind.NAS_UNIX_MOUNT, true, encrypted,
                        "检测到网络挂载源 (" + (name.isEmpty() ? fsInfo.getDescription() : name) + ")");
            }
        }

        // Layer 3: Windows mapped network drive detection (handles Samba spoofing "NTFS")
        if (windowsOs) {
            Character drive = extractWindowsDriveLetter(trimmed, targetPath);
            if (drive != null) {
                String remoteUnc = getCachedOrProbeMappedDrive(drive);
                if (remoteUnc != null && !remoteUnc.isEmpty()) {
                    return new Classification(TargetKind.NAS_MAPPED_DRIVE, true, encrypted,
                            "检测到 Windows 映射网络盘 " + drive + ": -> " + remoteUnc);
                }
            }
        }

        return new Classification(TargetKind.LOCAL_FAST, false, encrypted, "本地磁盘直写");
    }

    public void clearDriveCache() {
        driveCache.clear();
    }

    /**
     * Pure lexical check for UNC paths ({@code \\host\share}, {@code //host/share},
     * {@code \\?\UNC\host\share}, {@code \\.\UNC\host\share}) while excluding local Win32
     * extended paths such as {@code \\?\C:\dir}.
     */
    public static boolean isUncPathString(String raw) {
        if (raw == null || raw.length() < 3) {
            return false;
        }
        String s = raw.trim();
        String upper = s.toUpperCase(Locale.ROOT);
        if (upper.startsWith("\\\\?\\UNC\\") || upper.startsWith("\\\\.\\UNC\\")) {
            return true;
        }
        if (upper.startsWith("\\\\?\\") || upper.startsWith("\\\\.\\")) {
            return false; // Win32 device / extended local drive path like \\?\C:\...
        }
        if (s.startsWith("\\\\") && s.charAt(2) != '\\' && s.charAt(2) != '/') {
            return true;
        }
        return s.startsWith("//") && s.charAt(2) != '/' && s.charAt(2) != '\\';
    }

    private static boolean matchesConfiguredNasPrefix(String rawPath, NasConfig cfg) {
        String normTarget = normalizeForPrefixCompare(rawPath);
        if (cfg.getSmbTargetDir() != null && !cfg.getSmbTargetDir().isEmpty()) {
            String normSmb = normalizeForPrefixCompare(cfg.getSmbTargetDir());
            if (startsWithPathPrefix(normTarget, normSmb)) {
                return true;
            }
        }
        for (String prefix : cfg.getAdditionalNasPaths()) {
            if (prefix == null || prefix.trim().isEmpty()) {
                continue;
            }
            if (startsWithPathPrefix(normTarget, normalizeForPrefixCompare(prefix))) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWithPathPrefix(String path, String prefix) {
        if (prefix.isEmpty() || path.length() < prefix.length()) {
            return false;
        }
        if (!path.startsWith(prefix)) {
            return false;
        }
        if (path.length() == prefix.length()) {
            return true;
        }
        return prefix.endsWith("/") || path.charAt(prefix.length()) == '/';
    }

    private static String normalizeForPrefixCompare(String path) {
        String s = path.trim().replace('\\', '/');
        while (s.length() > 1 && s.endsWith("/") && !s.endsWith(":/")) {
            s = s.substring(0, s.length() - 1);
        }
        return isWindowsHost() ? s.toLowerCase(Locale.ROOT) : s;
    }

    private static Character extractWindowsDriveLetter(String raw, Path path) {
        if (raw != null && raw.length() >= 2 && Character.isLetter(raw.charAt(0)) && raw.charAt(1) == ':') {
            return Character.toUpperCase(raw.charAt(0));
        }
        try {
            Path abs = path.toAbsolutePath().normalize();
            String s = abs.toString();
            if (s.length() >= 2 && Character.isLetter(s.charAt(0)) && s.charAt(1) == ':') {
                return Character.toUpperCase(s.charAt(0));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String getCachedOrProbeMappedDrive(char driveLetter) {
        char upper = Character.toUpperCase(driveLetter);
        long now = System.currentTimeMillis();
        CachedDriveResult cached = driveCache.get(upper);
        if (cached != null && now < cached.expiresAtMs) {
            return cached.remoteTarget;
        }
        String probed = mappedDriveProbe.probeRemoteTarget(upper);
        driveCache.put(upper, new CachedDriveResult(probed, now + DRIVE_CACHE_TTL_MS));
        return probed;
    }

    private static FileStoreInfo defaultInspectFileStore(Path targetPath) {
        try {
            Path probe = targetPath.toAbsolutePath().normalize();
            while (probe != null && !Files.exists(probe)) {
                probe = probe.getParent();
            }
            if (probe == null) {
                return null;
            }
            FileStore store = Files.getFileStore(probe);
            return new FileStoreInfo(store.type(), store.name(), store.toString());
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Uses Windows built-in {@code net use X:} (fast, locale-independent exit code + UNC line).
     * Returns the UNC path if mapped, or {@code null} for local drives or errors.
     */
    private static String defaultProbeWindowsDrive(char driveLetter) {
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("net", "use", driveLetter + ":");
            pb.redirectErrorStream(true);
            process = pb.start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            boolean finished = process.waitFor(NET_USE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                return null;
            }
            if (process.exitValue() != 0) {
                return null;
            }
            String text = out.toString();
            int uncIdx = text.indexOf("\\\\");
            if (uncIdx >= 0) {
                int end = uncIdx;
                while (end < text.length() && text.charAt(end) != '\r' && text.charAt(end) != '\n') {
                    end++;
                }
                return text.substring(uncIdx, end).trim();
            }
            return "mapped://" + driveLetter + ":";
        } catch (Exception ignored) {
            if (process != null) {
                process.destroyForcibly();
            }
            return null;
        }
    }

    private static boolean isWindowsHost() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
