package com.ytdl.gui;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persists GUI download tasks to ~/.ytdl/gui_tasks.json so paused and interrupted
 * tasks survive application restarts and can be resumed seamlessly.
 * Backward compatible with legacy v1 records lacking {@code sourceType} and direct-file fields.
 */
public final class TaskStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type RECORD_LIST_TYPE = new TypeToken<List<TaskRecord>>() {
    }.getType();

    private final File storeFile;

    public TaskStore() {
        this(getDefaultStoreFile());
    }

    public TaskStore(File storeFile) {
        this.storeFile = storeFile;
    }

    public static File getDefaultStoreFile() {
        String home = System.getProperty("user.home", ".");
        return new File(new File(home, ".ytdl"), "gui_tasks.json");
    }

    public synchronized List<DownloadTask> loadTasks() {
        List<DownloadTask> result = new ArrayList<DownloadTask>();
        if (storeFile == null || !storeFile.isFile()) {
            return result;
        }
        try {
            String json = new String(Files.readAllBytes(storeFile.toPath()), StandardCharsets.UTF_8);
            List<TaskRecord> records = GSON.fromJson(json, RECORD_LIST_TYPE);
            if (records == null) {
                return result;
            }
            for (TaskRecord r : records) {
                if (r == null || r.url == null || r.url.trim().isEmpty()) {
                    continue;
                }
                DownloadTask.Status restoredStatus = parseStatus(r.status);
                String stage = r.stageLabel;
                boolean restoredDownloadDone = r.downloadPhaseCompleted;
                boolean restoredNasDone = r.nasTransferCompleted;
                long restoredNasTransferred = r.nasTransferredBytes;
                long restoredNasTotal = r.nasTotalBytes;
                // Crash-recovery state machine: preserve finished local staging payloads without re-downloading
                if (restoredStatus == DownloadTask.Status.TRANSFERRING_TO_NAS
                        || restoredStatus == DownloadTask.Status.STAGED_PENDING_NAS
                        || (restoredStatus == DownloadTask.Status.SEEDING && r.nasStaged && !r.nasTransferCompleted)) {
                    File stagedPayload = (r.stagingPayloadPath != null && !r.stagingPayloadPath.trim().isEmpty())
                            ? new File(r.stagingPayloadPath)
                            : null;
                    File finalNas = (r.nasFinalTargetPath != null && !r.nasFinalTargetPath.trim().isEmpty())
                            ? new File(r.nasFinalTargetPath)
                            : null;
                    if (stagedPayload != null && stagedPayload.exists()) {
                        restoredStatus = DownloadTask.Status.STAGED_PENDING_NAS;
                        restoredDownloadDone = true;
                        stage = "本地文件已就绪，点击继续写入 NAS（无需重下）";
                    } else if (finalNas != null && finalNas.exists()
                            && (finalNas.isDirectory() || r.stagedPayloadBytes <= 0L || finalNas.length() == r.stagedPayloadBytes)) {
                        restoredStatus = DownloadTask.Status.COMPLETED;
                        restoredDownloadDone = true;
                        restoredNasDone = true;
                        long healedBytes = finalNas.isFile() ? finalNas.length() : Math.max(r.nasTotalBytes, r.stagedPayloadBytes);
                        if (healedBytes > 0L) {
                            restoredNasTotal = Math.max(restoredNasTotal, healedBytes);
                            restoredNasTransferred = restoredNasTotal;
                        }
                        stage = "下载完成（已同步至 NAS）";
                    } else {
                        restoredStatus = DownloadTask.Status.PAUSED;
                        restoredDownloadDone = false;
                        stage = "已保存断点，点击继续下载";
                    }
                } else if (restoredStatus == DownloadTask.Status.UPLOADING_TO_NAS) {
                    restoredStatus = DownloadTask.Status.PAUSED;
                    stage = "本地文件已就绪，点击继续上传至 NAS";
                } else if (restoredStatus == DownloadTask.Status.SEEDING) {
                    restoredStatus = DownloadTask.Status.COMPLETED;
                    stage = "下载完成（已停止做种）";
                } else if (restoredStatus == DownloadTask.Status.QUEUED
                        || restoredStatus == DownloadTask.Status.PARSING
                        || restoredStatus == DownloadTask.Status.DOWNLOADING
                        || restoredStatus == DownloadTask.Status.MUXING) {
                    restoredStatus = DownloadTask.Status.PAUSED;
                    stage = "已保存断点，点击继续下载";
                } else if (r.authExpired && restoredStatus == DownloadTask.Status.PAUSED) {
                    if (stage == null || stage.trim().isEmpty()) {
                        stage = "链接/鉴权已过期，请点击「更新链接」续传";
                    }
                }
                DownloadTask task = new DownloadTask(
                        r.id,
                        r.url,
                        r.title,
                        r.author,
                        r.platform,
                        r.quality,
                        r.formatSpec,
                        r.formatSummary,
                        r.outputDir,
                        r.targetFilePath,
                        restoredStatus,
                        stage,
                        r.downloadedBytes,
                        r.totalBytes,
                        r.errorMessage,
                        r.downloadedBytes > 0 && restoredStatus == DownloadTask.Status.PAUSED,
                        r.createdAtMs
                );
                task.setSourceType(parseSourceType(r.sourceType, r.platform));
                task.setBtSelectedFiles(r.btSelectedFiles);
                task.setBtInfoHash(r.btInfoHash);
                task.setTotalUploadedBytes(r.totalUploadedBytes);

                // Direct HTTP/HTTPS fields
                task.setPreferredFilename(r.preferredFilename);
                task.setFinalUrl(r.finalUrl);
                task.setContentType(r.contentType);
                task.setEtag(r.etag);
                task.setLastModified(r.lastModified);
                task.setSupportsRange(r.supportsRange);
                if (r.customHeaders != null && !r.customHeaders.isEmpty()) {
                    task.setCustomHeaders(r.customHeaders);
                }
                task.setExpectedChecksum(r.expectedChecksum);
                task.setAuthExpired(r.authExpired);

                // NAS staging & transfer fields
                task.setNasStaged(r.nasStaged);
                task.setDownloadPhaseCompleted(restoredDownloadDone);
                task.setNasTransferCompleted(restoredNasDone);
                task.setStagingDir(r.stagingDir);
                task.setStagingPayloadPath(r.stagingPayloadPath);
                task.setNasFinalTargetPath(r.nasFinalTargetPath);
                task.setStagedPayloadBytes(r.stagedPayloadBytes);
                task.setNasTransferredBytes(restoredNasTransferred);
                task.setNasTotalBytes(restoredNasTotal);
                task.setBtCopyWhileSeeding(r.btCopyWhileSeeding);
                task.setNasRemotePath(r.nasRemotePath);
                task.setUploadToNasAfterDownload(r.uploadToNasAfterDownload);
                task.setDeleteLocalAfterNasUpload(r.deleteLocalAfterNasUpload);
                task.setNasRemoteUploaded(r.nasRemoteUploaded);

                result.add(task);
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    public synchronized void saveTasks(List<DownloadTask> tasks) {
        if (storeFile == null) {
            return;
        }
        List<TaskRecord> records = new ArrayList<TaskRecord>(tasks.size());
        for (DownloadTask t : tasks) {
            TaskRecord r = new TaskRecord();
            r.id = t.getId();
            r.url = t.getUrl();
            r.sourceType = t.getSourceType().name();
            r.title = t.getTitle();
            r.author = t.getAuthor();
            r.platform = t.getPlatform();
            r.quality = t.getQuality();
            r.formatSpec = t.getFormatSpec();
            r.formatSummary = t.getFormatSummary();
            r.outputDir = t.getOutputDir();
            r.targetFilePath = t.getTargetFilePath();
            r.status = t.getStatus().name();
            r.stageLabel = t.getStageLabel();
            r.downloadedBytes = t.getDownloadedBytes();
            r.totalBytes = t.getTotalBytes();
            r.errorMessage = t.getErrorMessage();
            r.createdAtMs = t.getCreatedAtMs();
            r.btSelectedFiles = t.getBtSelectedFiles();
            r.btInfoHash = t.getBtInfoHash();
            r.totalUploadedBytes = t.getTotalUploadedBytes();

            r.preferredFilename = t.getPreferredFilename();
            // Security: strip NAS credentials / session tokens from persisted NAS_PULL tasks
            if (t.isNasPullTask()) {
                r.finalUrl = com.ytdl.nas.security.NasLogSanitizer.sanitize(t.getFinalUrl());
            } else {
                r.finalUrl = t.getFinalUrl();
                if (!t.getCustomHeaders().isEmpty()) {
                    r.customHeaders = new LinkedHashMap<String, String>(t.getCustomHeaders());
                }
            }
            r.contentType = t.getContentType();
            r.etag = t.getEtag();
            r.lastModified = t.getLastModified();
            r.supportsRange = t.isSupportsRange();
            r.expectedChecksum = t.getExpectedChecksum();
            r.authExpired = t.isAuthExpired();

            r.nasStaged = t.isNasStaged();
            r.downloadPhaseCompleted = t.isDownloadPhaseCompleted();
            r.nasTransferCompleted = t.isNasTransferCompleted();
            r.stagingDir = t.getStagingDir();
            r.stagingPayloadPath = t.getStagingPayloadPath();
            r.nasFinalTargetPath = t.getNasFinalTargetPath();
            r.stagedPayloadBytes = t.getStagedPayloadBytes();
            r.nasTransferredBytes = t.getNasTransferredBytes();
            r.nasTotalBytes = t.getNasTotalBytes();
            r.btCopyWhileSeeding = t.isBtCopyWhileSeeding();
            r.nasRemotePath = t.getNasRemotePath();
            r.uploadToNasAfterDownload = t.isUploadToNasAfterDownload();
            r.deleteLocalAfterNasUpload = t.isDeleteLocalAfterNasUpload();
            r.nasRemoteUploaded = t.isNasRemoteUploaded();

            records.add(r);
        }
        try {
            File parent = storeFile.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            File tmp = new File(storeFile.getAbsolutePath() + ".tmp");
            Files.write(tmp.toPath(), GSON.toJson(records).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp.toPath(), storeFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp.toPath(), storeFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
        }
    }

    private static DownloadTask.Status parseStatus(String name) {
        if (name == null) {
            return DownloadTask.Status.PAUSED;
        }
        try {
            return DownloadTask.Status.valueOf(name);
        } catch (IllegalArgumentException e) {
            return DownloadTask.Status.PAUSED;
        }
    }

    private static DownloadTask.SourceType parseSourceType(String name, String platform) {
        if (name != null && !name.trim().isEmpty()) {
            try {
                return DownloadTask.SourceType.valueOf(name.trim());
            } catch (IllegalArgumentException ignored) {
            }
        }
        return DownloadTask.inferSourceType(platform);
    }

    private static final class TaskRecord {
        String id;
        String url;
        String sourceType;
        String title;
        String author;
        String platform;
        String quality;
        String formatSpec;
        String formatSummary;
        String outputDir;
        String targetFilePath;
        String status;
        String stageLabel;
        long downloadedBytes;
        long totalBytes;
        String errorMessage;
        long createdAtMs;
        String btSelectedFiles;
        String btInfoHash;
        long totalUploadedBytes;

        // Direct HTTP/HTTPS fields (optional in v1 JSON)
        String preferredFilename;
        String finalUrl;
        String contentType;
        String etag;
        String lastModified;
        boolean supportsRange;
        Map<String, String> customHeaders;
        String expectedChecksum;
        boolean authExpired;

        // NAS local staging & remote transfer fields (optional in v1/v2 JSON)
        boolean nasStaged;
        boolean downloadPhaseCompleted;
        boolean nasTransferCompleted;
        String stagingDir;
        String stagingPayloadPath;
        String nasFinalTargetPath;
        long stagedPayloadBytes;
        long nasTransferredBytes;
        long nasTotalBytes;
        boolean btCopyWhileSeeding;
        String nasRemotePath;
        boolean uploadToNasAfterDownload;
        boolean deleteLocalAfterNasUpload;
        boolean nasRemoteUploaded;
    }
}
