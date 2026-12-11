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
import java.util.List;

/**
 * Persists GUI download tasks to ~/.ytdl/gui_tasks.json so paused and interrupted
 * tasks survive application restarts and can be resumed seamlessly.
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
                // Any in-flight task from a previous session becomes PAUSED so the user can resume cleanly
                if (restoredStatus == DownloadTask.Status.SEEDING) {
                    restoredStatus = DownloadTask.Status.COMPLETED;
                    stage = "下载完成（已停止做种）";
                } else if (restoredStatus == DownloadTask.Status.QUEUED
                        || restoredStatus == DownloadTask.Status.PARSING
                        || restoredStatus == DownloadTask.Status.DOWNLOADING
                        || restoredStatus == DownloadTask.Status.MUXING) {
                    restoredStatus = DownloadTask.Status.PAUSED;
                    stage = "已保存断点，点击继续下载";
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
                task.setBtSelectedFiles(r.btSelectedFiles);
                task.setBtInfoHash(r.btInfoHash);
                task.setTotalUploadedBytes(r.totalUploadedBytes);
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

    private static final class TaskRecord {
        String id;
        String url;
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
    }
}
