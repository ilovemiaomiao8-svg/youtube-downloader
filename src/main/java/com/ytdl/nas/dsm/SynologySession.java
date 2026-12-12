package com.ytdl.nas.dsm;

/**
 * In-memory authenticated Synology DSM session.
 * <p>
 * {@code sid} and {@code synoToken} are strictly kept in memory and NEVER persisted to disk.
 * Only {@code deviceId} ({@code did}) may be encrypted via {@code NasSecretStore} and saved into
 * {@code NasConfig} to skip repeated 2FA OTP prompts on trusted devices.
 */
public final class SynologySession {

    private final String account;
    private final String sid;
    private final String synoToken;
    private final String deviceId;
    private final int authVersion;
    private final long createdAtMs;

    public SynologySession(String account,
                           String sid,
                           String synoToken,
                           String deviceId,
                           int authVersion) {
        this.account = account != null ? account : "";
        this.sid = sid != null ? sid : "";
        this.synoToken = synoToken != null ? synoToken : "";
        this.deviceId = deviceId != null ? deviceId : "";
        this.authVersion = authVersion;
        this.createdAtMs = System.currentTimeMillis();
    }

    public String getAccount() {
        return account;
    }

    public String getSid() {
        return sid;
    }

    public String getSynoToken() {
        return synoToken;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public int getAuthVersion() {
        return authVersion;
    }

    public long getCreatedAtMs() {
        return createdAtMs;
    }

    public boolean hasSynoToken() {
        return !synoToken.isEmpty();
    }

    public boolean hasDeviceId() {
        return !deviceId.isEmpty();
    }

    @Override
    public String toString() {
        return "SynologySession{account='" + account + "', authVersion=" + authVersion
                + ", hasSynoToken=" + hasSynoToken() + ", hasDeviceId=" + hasDeviceId() + "}";
    }
}
