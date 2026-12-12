package com.ytdl.download;

/**
 * Policy governing how a direct download handles existing target or partial files.
 */
public enum ConflictPolicy {
    /** Automatically choose {@code name (1).ext}, {@code name (2).ext}, ... when target or foreign .part exists. */
    AUTO_RENAME,
    /** Resume existing {@code .part} + {@code .part.meta} when compatible with remote metadata; auto-rename if final file already exists. */
    RESUME_IF_MATCH,
    /** Download to {@code .part} and atomically replace any existing target file upon verified completion. */
    OVERWRITE,
    /** Skip downloading if the target file already exists. */
    SKIP
}
