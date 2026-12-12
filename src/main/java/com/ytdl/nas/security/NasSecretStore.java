package com.ytdl.nas.security;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Zero-dependency encrypted secret envelope for Synology NAS credentials ({@code passwd}, WebDAV
 * password, and trusted 2FA {@code did} device token).
 * <ul>
 *   <li>On Windows (default): uses OS-level DPAPI ({@code CurrentUser}) via stdin-piped PowerShell
 *       (never passing secrets on the command line), stored with prefix {@code dpapi:v1:}.</li>
 *   <li>On macOS/Linux or if DPAPI is unavailable/disabled: falls back to AES-256-GCM with a
 *       per-user random 256-bit key stored in {@code ~/.ytdl/nas.key} (hardened via
 *       {@link SecureFilePermissions#restrictToOwnerOnly(Path)}), stored with prefix
 *       {@code aesgcm:v1:}.</li>
 * </ul>
 */
public final class NasSecretStore {

    public static final String PREFIX_DPAPI_V1 = "dpapi:v1:";
    public static final String PREFIX_AESGCM_V1 = "aesgcm:v1:";

    private static final int AES_KEY_BYTES = 32; // 256-bit
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final long DPAPI_TIMEOUT_MS = 8_000L;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final Path keyFilePath;
    private final boolean preferDpapi;

    public NasSecretStore() {
        this(getDefaultKeyFilePath(), isWindowsOs());
    }

    public NasSecretStore(Path keyFilePath, boolean preferDpapi) {
        this.keyFilePath = keyFilePath != null ? keyFilePath : getDefaultKeyFilePath();
        this.preferDpapi = preferDpapi;
    }

    public static Path getDefaultKeyFilePath() {
        String home = System.getProperty("user.home", ".");
        return Paths.get(home, ".ytdl", "nas.key").toAbsolutePath().normalize();
    }

    public Path getKeyFilePath() {
        return keyFilePath;
    }

    /**
     * Encrypts {@code plaintext} into a self-describing secret envelope ({@code dpapi:v1:...} or
     * {@code aesgcm:v1:...}). Returns empty string for null/empty input.
     */
    public String encrypt(String plaintext) throws IOException {
        if (plaintext == null || plaintext.isEmpty()) {
            return "";
        }
        if (preferDpapi && isWindowsOs()) {
            try {
                return encryptDpapi(plaintext);
            } catch (IOException ignored) {
                // Fall back gracefully to AES-256-GCM when PowerShell/DPAPI is restricted
            }
        }
        return encryptAesGcm(plaintext);
    }

    /**
     * Decrypts a secret envelope previously produced by {@link #encrypt(String)}.
     * Returns empty string for null/empty input.
     */
    public String decrypt(String envelope) throws IOException {
        if (envelope == null || envelope.trim().isEmpty()) {
            return "";
        }
        String trimmed = envelope.trim();
        if (trimmed.startsWith(PREFIX_DPAPI_V1)) {
            return decryptDpapi(trimmed.substring(PREFIX_DPAPI_V1.length()));
        }
        if (trimmed.startsWith(PREFIX_AESGCM_V1)) {
            return decryptAesGcm(trimmed.substring(PREFIX_AESGCM_V1.length()));
        }
        throw new IOException("Unsupported NAS secret envelope format");
    }

    public static boolean isEncryptedEnvelope(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        return trimmed.startsWith(PREFIX_DPAPI_V1) || trimmed.startsWith(PREFIX_AESGCM_V1);
    }

    // ==================== AES-256-GCM ====================

    private String encryptAesGcm(String plaintext) throws IOException {
        byte[] keyBytes = loadOrCreateAesKey();
        byte[] iv = new byte[GCM_IV_BYTES];
        SECURE_RANDOM.nextBytes(iv);
        byte[] plainBytes = plaintext.getBytes(StandardCharsets.UTF_8);
        try {
            SecretKey key = new SecretKeySpec(keyBytes, "AES");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plainBytes);

            byte[] combined = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);
            return PREFIX_AESGCM_V1 + Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException e) {
            throw new IOException("Failed to encrypt NAS secret with AES-256-GCM", e);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
            Arrays.fill(plainBytes, (byte) 0);
        }
    }

    private String decryptAesGcm(String base64Payload) throws IOException {
        byte[] combined;
        try {
            combined = Base64.getDecoder().decode(base64Payload);
        } catch (IllegalArgumentException e) {
            throw new IOException("Corrupted AES-GCM NAS secret payload", e);
        }
        if (combined.length <= GCM_IV_BYTES + (GCM_TAG_BITS / 8)) {
            throw new IOException("Truncated AES-GCM NAS secret payload");
        }
        byte[] keyBytes = loadExistingAesKey();
        byte[] iv = Arrays.copyOfRange(combined, 0, GCM_IV_BYTES);
        byte[] cipherText = Arrays.copyOfRange(combined, GCM_IV_BYTES, combined.length);
        byte[] plainBytes = null;
        try {
            SecretKey key = new SecretKeySpec(keyBytes, "AES");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            plainBytes = cipher.doFinal(cipherText);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IOException("Failed to decrypt NAS secret (key mismatch or tampered data)", e);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
            if (plainBytes != null) {
                Arrays.fill(plainBytes, (byte) 0);
            }
        }
    }

    private synchronized byte[] loadOrCreateAesKey() throws IOException {
        if (Files.isRegularFile(keyFilePath)) {
            return loadExistingAesKey();
        }
        Path parent = keyFilePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] keyBytes = new byte[AES_KEY_BYTES];
        SECURE_RANDOM.nextBytes(keyBytes);
        String encoded = Base64.getEncoder().encodeToString(keyBytes);
        Path tmp = keyFilePath.resolveSibling(keyFilePath.getFileName().toString() + ".tmp");
        try {
            Files.write(tmp, encoded.getBytes(StandardCharsets.UTF_8));
            SecureFilePermissions.restrictToOwnerOnly(tmp);
            try {
                Files.move(tmp, keyFilePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ignored) {
                Files.move(tmp, keyFilePath, StandardCopyOption.REPLACE_EXISTING);
            }
            SecureFilePermissions.restrictToOwnerOnly(keyFilePath);
            return keyBytes;
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
        }
    }

    private byte[] loadExistingAesKey() throws IOException {
        if (!Files.isRegularFile(keyFilePath)) {
            throw new IOException("NAS encryption key file missing: " + keyFilePath);
        }
        String raw = new String(Files.readAllBytes(keyFilePath), StandardCharsets.UTF_8).trim();
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(raw);
        } catch (IllegalArgumentException e) {
            throw new IOException("Corrupted NAS encryption key file: " + keyFilePath, e);
        }
        if (decoded.length != AES_KEY_BYTES) {
            throw new IOException("Invalid NAS encryption key length (" + decoded.length + " bytes)");
        }
        return decoded;
    }

    // ==================== Windows DPAPI (stdin-piped, zero CLI args) ====================

    private String encryptDpapi(String plaintext) throws IOException {
        String script = "Add-Type -AssemblyName System.Security; "
                + "$inB64 = [Console]::In.ReadToEnd().Trim(); "
                + "$bytes = [Convert]::FromBase64String($inB64); "
                + "$prot = [System.Security.Cryptography.ProtectedData]::Protect("
                + "$bytes, $null, [System.Security.Cryptography.DataProtectionScope]::CurrentUser); "
                + "[Console]::Out.Write([Convert]::ToBase64String($prot))";
        String inputB64 = Base64.getEncoder().encodeToString(plaintext.getBytes(StandardCharsets.UTF_8));
        String outB64 = runPowerShellStdin(script, inputB64);
        if (outB64.isEmpty()) {
            throw new IOException("DPAPI Protect returned empty output");
        }
        return PREFIX_DPAPI_V1 + outB64;
    }

    private String decryptDpapi(String base64Protected) throws IOException {
        if (!isWindowsOs()) {
            throw new IOException("DPAPI secret cannot be decrypted on non-Windows OS");
        }
        String script = "Add-Type -AssemblyName System.Security; "
                + "$inB64 = [Console]::In.ReadToEnd().Trim(); "
                + "$bytes = [Convert]::FromBase64String($inB64); "
                + "$plain = [System.Security.Cryptography.ProtectedData]::Unprotect("
                + "$bytes, $null, [System.Security.Cryptography.DataProtectionScope]::CurrentUser); "
                + "[Console]::Out.Write([Convert]::ToBase64String($plain))";
        String outB64 = runPowerShellStdin(script, base64Protected.trim());
        try {
            byte[] plainBytes = Base64.getDecoder().decode(outB64);
            try {
                return new String(plainBytes, StandardCharsets.UTF_8);
            } finally {
                Arrays.fill(plainBytes, (byte) 0);
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("DPAPI Unprotect returned invalid Base64", e);
        }
    }

    private static String runPowerShellStdin(String script, String stdinPayload) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(
                "powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", script);
        pb.redirectErrorStream(false);
        Process proc = pb.start();
        try {
            try (OutputStream os = proc.getOutputStream()) {
                os.write(stdinPayload.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            byte[] stdout = readAllBounded(proc.getInputStream(), 1024 * 1024);
            byte[] stderr = readAllBounded(proc.getErrorStream(), 64 * 1024);
            boolean finished = proc.waitFor(DPAPI_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                throw new IOException("DPAPI PowerShell helper timed out");
            }
            if (proc.exitValue() != 0) {
                String err = new String(stderr, StandardCharsets.UTF_8).trim();
                throw new IOException("DPAPI PowerShell helper failed (exit " + proc.exitValue() + "): " + err);
            }
            return new String(stdout, StandardCharsets.UTF_8).trim();
        } catch (InterruptedException ie) {
            proc.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("DPAPI operation interrupted", ie);
        } finally {
            proc.destroy();
        }
    }

    private static byte[] readAllBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            int allow = Math.min(n, maxBytes - total);
            if (allow > 0) {
                out.write(buf, 0, allow);
                total += allow;
            }
            if (total >= maxBytes) {
                break;
            }
        }
        return out.toByteArray();
    }

    private static boolean isWindowsOs() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
