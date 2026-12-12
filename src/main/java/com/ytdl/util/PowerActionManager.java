package com.ytdl.util;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Resolves and executes optional post-queue system power actions (Sleep / Shutdown)
 * with cross-platform OS command selection.
 */
public final class PowerActionManager {

    public enum PostQueueAction {
        NONE,
        SLEEP,
        SHUTDOWN
    }

    private PowerActionManager() {
    }

    /**
     * Builds the native OS command line for the given {@link PostQueueAction},
     * or returns an empty list for {@link PostQueueAction#NONE}.
     */
    public static List<String> buildCommand(PostQueueAction action, String osName) {
        if (action == null || action == PostQueueAction.NONE) {
            return Collections.emptyList();
        }
        String os = osName != null ? osName.toLowerCase(Locale.ROOT) : "";
        if (os.contains("win")) {
            if (action == PostQueueAction.SHUTDOWN) {
                return Arrays.asList("shutdown.exe", "/s", "/t", "0");
            }
            if (action == PostQueueAction.SLEEP) {
                return Arrays.asList(
                        "powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                        "-Command",
                        "Add-Type -AssemblyName System.Windows.Forms; "
                                + "[System.Windows.Forms.Application]::SetSuspendState('Suspend', $false, $false)");
            }
        } else if (os.contains("mac")) {
            if (action == PostQueueAction.SHUTDOWN) {
                return Arrays.asList("osascript", "-e", "tell app \"System Events\" to shut down");
            }
            if (action == PostQueueAction.SLEEP) {
                return Arrays.asList("pmset", "sleepnow");
            }
        } else {
            if (action == PostQueueAction.SHUTDOWN) {
                return Arrays.asList("systemctl", "poweroff");
            }
            if (action == PostQueueAction.SLEEP) {
                return Arrays.asList("systemctl", "suspend");
            }
        }
        return Collections.emptyList();
    }

    /**
     * Executes the requested system power action on the current OS.
     */
    public static void execute(PostQueueAction action) throws IOException {
        List<String> cmd = buildCommand(action, System.getProperty("os.name", ""));
        if (cmd.isEmpty()) {
            return;
        }
        new ProcessBuilder(cmd).start();
    }
}
