package com.ytdl.nas;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable download descriptor returned by DSM File Station or WebDAV clients so the existing
 * {@code DirectFileService} / {@code ChunkedDownloader} engine can execute multi-threaded resumable
 * downloads directly from Synology NAS.
 */
public final class NasDownloadSpec {

    private final String url;
    private final Map<String, String> headers;
    private final String suggestedFileName;
    private final String remotePath;
    private final boolean dsmFileStation;

    public NasDownloadSpec(String url,
                           Map<String, String> headers,
                           String suggestedFileName,
                           String remotePath,
                           boolean dsmFileStation) {
        this.url = url != null ? url : "";
        this.headers = headers != null
                ? Collections.unmodifiableMap(new LinkedHashMap<String, String>(headers))
                : Collections.<String, String>emptyMap();
        this.suggestedFileName = suggestedFileName != null ? suggestedFileName : "";
        this.remotePath = SynologyPathUtil.toFileStationPath(remotePath);
        this.dsmFileStation = dsmFileStation;
    }

    public String getUrl() {
        return url;
    }

    public Map<String, String> getHeaders() {
        return headers;
    }

    public String getSuggestedFileName() {
        return suggestedFileName;
    }

    public String getRemotePath() {
        return remotePath;
    }

    public boolean isDsmFileStation() {
        return dsmFileStation;
    }
}
