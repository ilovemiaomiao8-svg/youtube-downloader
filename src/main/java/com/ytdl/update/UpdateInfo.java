package com.ytdl.update;

/**
 * Immutable metadata describing the result of checking GitHub Releases for a newer application version.
 */
public final class UpdateInfo {

    private final String currentVersion;
    private final String latestVersion;
    private final String releaseTag;
    private final String releaseName;
    private final String releaseNotes;
    private final String releasePageUrl;
    private final String publishedAt;
    private final String assetName;
    private final String assetDownloadUrl;
    private final long assetSizeBytes;
    private final String assetSha256;
    private final boolean updateAvailable;
    private final boolean noReleasePublished;

    private UpdateInfo(Builder b) {
        this.currentVersion = b.currentVersion != null ? b.currentVersion : "";
        this.latestVersion = b.latestVersion != null ? b.latestVersion : "";
        this.releaseTag = b.releaseTag != null ? b.releaseTag : "";
        this.releaseName = b.releaseName != null ? b.releaseName : "";
        this.releaseNotes = b.releaseNotes != null ? b.releaseNotes : "";
        this.releasePageUrl = b.releasePageUrl != null ? b.releasePageUrl : "";
        this.publishedAt = b.publishedAt != null ? b.publishedAt : "";
        this.assetName = b.assetName != null ? b.assetName : "";
        this.assetDownloadUrl = b.assetDownloadUrl != null ? b.assetDownloadUrl : "";
        this.assetSizeBytes = Math.max(0L, b.assetSizeBytes);
        this.assetSha256 = b.assetSha256 != null ? b.assetSha256 : "";
        this.updateAvailable = b.updateAvailable;
        this.noReleasePublished = b.noReleasePublished;
    }

    public String getCurrentVersion() {
        return currentVersion;
    }

    public String getLatestVersion() {
        return latestVersion;
    }

    public String getReleaseTag() {
        return releaseTag;
    }

    public String getReleaseName() {
        return releaseName;
    }

    public String getReleaseNotes() {
        return releaseNotes;
    }

    public String getReleasePageUrl() {
        return releasePageUrl;
    }

    public String getPublishedAt() {
        return publishedAt;
    }

    public String getAssetName() {
        return assetName;
    }

    public String getAssetDownloadUrl() {
        return assetDownloadUrl;
    }

    public long getAssetSizeBytes() {
        return assetSizeBytes;
    }

    public String getAssetSha256() {
        return assetSha256;
    }

    public boolean isUpdateAvailable() {
        return updateAvailable;
    }

    public boolean isNoReleasePublished() {
        return noReleasePublished;
    }

    public boolean hasDirectAssetDownload() {
        return assetDownloadUrl != null && !assetDownloadUrl.isEmpty();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String currentVersion = "";
        private String latestVersion = "";
        private String releaseTag = "";
        private String releaseName = "";
        private String releaseNotes = "";
        private String releasePageUrl = "";
        private String publishedAt = "";
        private String assetName = "";
        private String assetDownloadUrl = "";
        private long assetSizeBytes = 0L;
        private String assetSha256 = "";
        private boolean updateAvailable = false;
        private boolean noReleasePublished = false;

        public Builder currentVersion(String currentVersion) {
            this.currentVersion = currentVersion;
            return this;
        }

        public Builder latestVersion(String latestVersion) {
            this.latestVersion = latestVersion;
            return this;
        }

        public Builder releaseTag(String releaseTag) {
            this.releaseTag = releaseTag;
            return this;
        }

        public Builder releaseName(String releaseName) {
            this.releaseName = releaseName;
            return this;
        }

        public Builder releaseNotes(String releaseNotes) {
            this.releaseNotes = releaseNotes;
            return this;
        }

        public Builder releasePageUrl(String releasePageUrl) {
            this.releasePageUrl = releasePageUrl;
            return this;
        }

        public Builder publishedAt(String publishedAt) {
            this.publishedAt = publishedAt;
            return this;
        }

        public Builder assetName(String assetName) {
            this.assetName = assetName;
            return this;
        }

        public Builder assetDownloadUrl(String assetDownloadUrl) {
            this.assetDownloadUrl = assetDownloadUrl;
            return this;
        }

        public Builder assetSizeBytes(long assetSizeBytes) {
            this.assetSizeBytes = assetSizeBytes;
            return this;
        }

        public Builder assetSha256(String assetSha256) {
            this.assetSha256 = assetSha256;
            return this;
        }

        public Builder updateAvailable(boolean updateAvailable) {
            this.updateAvailable = updateAvailable;
            return this;
        }

        public Builder noReleasePublished(boolean noReleasePublished) {
            this.noReleasePublished = noReleasePublished;
            return this;
        }

        public UpdateInfo build() {
            return new UpdateInfo(this);
        }
    }
}
