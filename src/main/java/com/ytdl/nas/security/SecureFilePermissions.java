package com.ytdl.nas.security;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * Cross-platform file permission hardening for sensitive files (such as {@code ~/.ytdl/nas.key}
 * and {@code gui_config.json}). On Windows NTFS, uses {@link AclFileAttributeView} to strip
 * inherited group/everyone entries and restrict access strictly to the current file owner.
 */
public final class SecureFilePermissions {

    private SecureFilePermissions() {
    }

    /**
     * Restricts {@code file} so only the current OS owner can read/write it.
     *
     * @return true if platform ACL or POSIX permissions were successfully tightened
     */
    public static boolean restrictToOwnerOnly(Path file) {
        if (file == null || !Files.exists(file)) {
            return false;
        }
        PosixFileAttributeView posix = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (posix != null) {
            try {
                Set<PosixFilePermission> perms = EnumSet.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE);
                posix.setPermissions(perms);
                return true;
            } catch (IOException | UnsupportedOperationException ignored) {
            }
        }

        AclFileAttributeView aclView = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (aclView != null) {
            try {
                UserPrincipal owner = aclView.getOwner();
                if (owner != null) {
                    Set<AclEntryPermission> ownerPerms = EnumSet.of(
                            AclEntryPermission.READ_DATA,
                            AclEntryPermission.WRITE_DATA,
                            AclEntryPermission.APPEND_DATA,
                            AclEntryPermission.READ_NAMED_ATTRS,
                            AclEntryPermission.WRITE_NAMED_ATTRS,
                            AclEntryPermission.READ_ATTRIBUTES,
                            AclEntryPermission.WRITE_ATTRIBUTES,
                            AclEntryPermission.DELETE,
                            AclEntryPermission.READ_ACL,
                            AclEntryPermission.WRITE_ACL,
                            AclEntryPermission.SYNCHRONIZE);
                    AclEntry allowOwner = AclEntry.newBuilder()
                            .setType(AclEntryType.ALLOW)
                            .setPrincipal(owner)
                            .setPermissions(ownerPerms)
                            .build();
                    aclView.setAcl(Collections.singletonList(allowOwner));
                    return true;
                }
            } catch (IOException | UnsupportedOperationException ignored) {
            }
        }

        // Best-effort fallback
        try {
            java.io.File f = file.toFile();
            f.setReadable(false, false);
            f.setWritable(false, false);
            f.setExecutable(false, false);
            f.setReadable(true, true);
            f.setWritable(true, true);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }
}
