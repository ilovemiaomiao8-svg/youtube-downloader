package com.ytdl.download;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Time-window download scheduler supporting quiet-hours throttling (Snail Mode) or full queue pause,
 * plus automatic off-peak restoration / resume across configurable days of the week.
 *
 * <p>Handles both same-day windows (e.g. {@code 08:00-23:59}) and overnight wrap-around windows
 * (e.g. {@code 23:00-07:00}). Applies actions only on mode transitions so manual user overrides
 * mid-window are respected.
 */
public final class DownloadScheduler {

    public enum QuietAction {
        SNAIL_MODE,
        PAUSE_ALL
    }

    public enum ScheduleMode {
        DISABLED,
        QUIET_SNAIL,
        QUIET_PAUSE,
        OFF_PEAK
    }

    /**
     * Persistent scheduler configuration serialized inside {@code GuiConfig}.
     */
    public static final class ScheduleConfig {
        public static final String DEFAULT_QUIET_START = "08:00";
        public static final String DEFAULT_QUIET_END = "23:59";
        public static final String DEFAULT_ACTIVE_DAYS = "MON,TUE,WED,THU,FRI,SAT,SUN";

        private boolean enabled = false;
        private String quietStart = DEFAULT_QUIET_START;
        private String quietEnd = DEFAULT_QUIET_END;
        private QuietAction quietAction = QuietAction.SNAIL_MODE;
        private boolean autoResumeOffPeak = true;
        private String activeDays = DEFAULT_ACTIVE_DAYS;

        public ScheduleConfig() {
        }

        public ScheduleConfig copy() {
            ScheduleConfig c = new ScheduleConfig();
            c.enabled = this.enabled;
            c.quietStart = this.quietStart;
            c.quietEnd = this.quietEnd;
            c.quietAction = this.quietAction;
            c.autoResumeOffPeak = this.autoResumeOffPeak;
            c.activeDays = this.activeDays;
            c.normalize();
            return c;
        }

        public void normalize() {
            quietStart = formatLocalTime(parseLocalTime(quietStart, LocalTime.of(8, 0)));
            quietEnd = formatLocalTime(parseLocalTime(quietEnd, LocalTime.of(23, 59)));
            if (quietAction == null) {
                quietAction = QuietAction.SNAIL_MODE;
            }
            Set<DayOfWeek> days = parseActiveDays(activeDays);
            activeDays = formatActiveDays(days);
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getQuietStart() {
            return quietStart;
        }

        public void setQuietStart(String quietStart) {
            this.quietStart = quietStart != null ? quietStart.trim() : DEFAULT_QUIET_START;
        }

        public String getQuietEnd() {
            return quietEnd;
        }

        public void setQuietEnd(String quietEnd) {
            this.quietEnd = quietEnd != null ? quietEnd.trim() : DEFAULT_QUIET_END;
        }

        public QuietAction getQuietAction() {
            return quietAction != null ? quietAction : QuietAction.SNAIL_MODE;
        }

        public void setQuietAction(QuietAction quietAction) {
            this.quietAction = quietAction != null ? quietAction : QuietAction.SNAIL_MODE;
        }

        public boolean isAutoResumeOffPeak() {
            return autoResumeOffPeak;
        }

        public void setAutoResumeOffPeak(boolean autoResumeOffPeak) {
            this.autoResumeOffPeak = autoResumeOffPeak;
        }

        public String getActiveDays() {
            return activeDays != null ? activeDays : DEFAULT_ACTIVE_DAYS;
        }

        public void setActiveDays(String activeDays) {
            this.activeDays = activeDays != null ? activeDays.trim() : DEFAULT_ACTIVE_DAYS;
        }

        public Set<DayOfWeek> resolveActiveDaySet() {
            return parseActiveDays(activeDays);
        }
    }

    public interface Hooks {
        void setSnailMode(boolean enabled);

        void pauseAll();

        void resumeAll();

        void onScheduleTransition(ScheduleMode mode);
    }

    private final Hooks hooks;
    private final Object lock = new Object();
    private volatile ScheduleConfig currentConfig = new ScheduleConfig();
    private volatile ScheduleMode lastAppliedMode = ScheduleMode.DISABLED;
    private ScheduledExecutorService executor;

    public DownloadScheduler(Hooks hooks) {
        this.hooks = hooks;
    }

    public void start(ScheduleConfig config) {
        updateConfig(config);
    }

    public void updateConfig(ScheduleConfig config) {
        boolean shouldRun;
        synchronized (lock) {
            this.currentConfig = config != null ? config.copy() : new ScheduleConfig();
            shouldRun = this.currentConfig.isEnabled();
            if (!shouldRun) {
                this.lastAppliedMode = ScheduleMode.DISABLED;
                if (executor != null) {
                    executor.shutdownNow();
                    executor = null;
                }
            } else if (executor == null || executor.isShutdown()) {
                executor = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "ytdl-download-scheduler");
                    t.setDaemon(true);
                    return t;
                });
                executor.scheduleAtFixedRate(() -> tick(LocalDateTime.now()), 30L, 30L, TimeUnit.SECONDS);
            }
        }
        if (shouldRun) {
            tick(LocalDateTime.now());
        }
    }

    public void stop() {
        synchronized (lock) {
            if (executor != null) {
                executor.shutdownNow();
                executor = null;
            }
        }
    }

    public ScheduleMode getLastAppliedMode() {
        return lastAppliedMode;
    }

    /**
     * Evaluates the schedule at {@code now} and invokes {@link Hooks} only when transitioning to a new mode.
     */
    public ScheduleMode tick(LocalDateTime now) {
        ScheduleConfig cfg;
        ScheduleMode prev;
        ScheduleMode next;
        synchronized (lock) {
            cfg = this.currentConfig;
            prev = this.lastAppliedMode;
            next = evaluate(now, cfg);
            if (next == prev) {
                return next;
            }
            this.lastAppliedMode = next;
        }

        if (hooks != null && next != ScheduleMode.DISABLED) {
            if (next == ScheduleMode.QUIET_SNAIL) {
                hooks.setSnailMode(true);
                hooks.onScheduleTransition(next);
            } else if (next == ScheduleMode.QUIET_PAUSE) {
                hooks.pauseAll();
                hooks.onScheduleTransition(next);
            } else if (next == ScheduleMode.OFF_PEAK
                    && (prev == ScheduleMode.QUIET_SNAIL || prev == ScheduleMode.QUIET_PAUSE)) {
                if (cfg.isAutoResumeOffPeak()) {
                    hooks.setSnailMode(false);
                    if (prev == ScheduleMode.QUIET_PAUSE) {
                        hooks.resumeAll();
                    }
                }
                hooks.onScheduleTransition(next);
            }
        }
        return next;
    }

    /**
     * Pure deterministic evaluation of which schedule window applies at {@code now}.
     */
    public static ScheduleMode evaluate(LocalDateTime now, ScheduleConfig config) {
        if (config == null || !config.isEnabled() || now == null) {
            return ScheduleMode.DISABLED;
        }
        Set<DayOfWeek> days = parseActiveDays(config.getActiveDays());
        if (days.isEmpty()) {
            return ScheduleMode.OFF_PEAK;
        }

        LocalTime start = parseLocalTime(config.getQuietStart(), LocalTime.of(8, 0));
        LocalTime end = parseLocalTime(config.getQuietEnd(), LocalTime.of(23, 59));
        LocalTime time = now.toLocalTime();
        DayOfWeek today = now.getDayOfWeek();

        boolean inQuiet;
        if (start.equals(end)) {
            inQuiet = days.contains(today);
        } else if (start.isBefore(end)) {
            // Same-day window: [start, end]
            inQuiet = days.contains(today) && !time.isBefore(start) && !time.isAfter(end);
        } else {
            // Overnight wrap-around window: [start..23:59:59] on active day OR [00:00..end] on the following day
            if (!time.isBefore(start)) {
                inQuiet = days.contains(today);
            } else if (!time.isAfter(end)) {
                inQuiet = days.contains(now.minusDays(1).getDayOfWeek());
            } else {
                inQuiet = false;
            }
        }

        if (!inQuiet) {
            return ScheduleMode.OFF_PEAK;
        }
        return config.getQuietAction() == QuietAction.PAUSE_ALL
                ? ScheduleMode.QUIET_PAUSE
                : ScheduleMode.QUIET_SNAIL;
    }

    public static LocalTime parseLocalTime(String raw, LocalTime fallback) {
        if (raw == null || raw.trim().isEmpty()) {
            return fallback;
        }
        String s = raw.trim();
        String[] parts = s.split(":");
        if (parts.length < 2) {
            return fallback;
        }
        try {
            int hour = Integer.parseInt(parts[0].trim());
            int minute = Integer.parseInt(parts[1].trim());
            if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
                return fallback;
            }
            return LocalTime.of(hour, minute);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public static boolean isValidTimeString(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return false;
        }
        String[] parts = raw.trim().split(":");
        if (parts.length != 2) {
            return false;
        }
        try {
            int hour = Integer.parseInt(parts[0].trim());
            int minute = Integer.parseInt(parts[1].trim());
            return hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static String formatLocalTime(LocalTime time) {
        LocalTime t = time != null ? time : LocalTime.of(8, 0);
        return String.format(Locale.ROOT, "%02d:%02d", t.getHour(), t.getMinute());
    }

    public static Set<DayOfWeek> parseActiveDays(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptySet();
        }
        String cleaned = raw.trim().toUpperCase(Locale.ROOT);
        if ("ALL".equals(cleaned) || "*".equals(cleaned)) {
            return EnumSet.allOf(DayOfWeek.class);
        }
        EnumSet<DayOfWeek> out = EnumSet.noneOf(DayOfWeek.class);
        for (String tok : cleaned.split("[,;\\s]+")) {
            String t = tok.trim();
            if (t.isEmpty()) {
                continue;
            }
            if (t.startsWith("MON") || "1".equals(t)) {
                out.add(DayOfWeek.MONDAY);
            } else if (t.startsWith("TUE") || "2".equals(t)) {
                out.add(DayOfWeek.TUESDAY);
            } else if (t.startsWith("WED") || "3".equals(t)) {
                out.add(DayOfWeek.WEDNESDAY);
            } else if (t.startsWith("THU") || "4".equals(t)) {
                out.add(DayOfWeek.THURSDAY);
            } else if (t.startsWith("FRI") || "5".equals(t)) {
                out.add(DayOfWeek.FRIDAY);
            } else if (t.startsWith("SAT") || "6".equals(t)) {
                out.add(DayOfWeek.SATURDAY);
            } else if (t.startsWith("SUN") || "7".equals(t)) {
                out.add(DayOfWeek.SUNDAY);
            }
        }
        return out;
    }

    public static String formatActiveDays(Set<DayOfWeek> days) {
        if (days == null || days.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (DayOfWeek d : DayOfWeek.values()) {
            if (days.contains(d)) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(d.name().substring(0, 3));
            }
        }
        return sb.toString();
    }
}
