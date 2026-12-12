package com.ytdl.nas;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * File-extension to Synology NAS remote directory routing rule
 * (e.g. {@code mp4,mkv,webm -> /video}).
 */
public final class NasRoutingRule {

    private String extensions = "";
    private String remoteDir = "/downloads";

    public NasRoutingRule() {
    }

    public NasRoutingRule(String extensions, String remoteDir) {
        this.extensions = extensions != null ? extensions.trim() : "";
        this.remoteDir = normalizeDir(remoteDir);
    }

    public String getExtensions() {
        return extensions != null ? extensions : "";
    }

    public void setExtensions(String extensions) {
        this.extensions = extensions != null ? extensions.trim() : "";
    }

    public String getRemoteDir() {
        return normalizeDir(remoteDir);
    }

    public void setRemoteDir(String remoteDir) {
        this.remoteDir = normalizeDir(remoteDir);
    }

    public boolean matchesFilename(String filename) {
        if (filename == null || filename.trim().isEmpty() || extensions == null || extensions.trim().isEmpty()) {
            return false;
        }
        String lowerName = filename.trim().toLowerCase(Locale.ROOT);
        int dot = lowerName.lastIndexOf('.');
        if (dot <= 0 || dot == lowerName.length() - 1) {
            return false;
        }
        String ext = lowerName.substring(dot + 1);
        for (String token : extensions.split("[,;\\s]+")) {
            String clean = token.trim().toLowerCase(Locale.ROOT);
            if (clean.startsWith(".")) {
                clean = clean.substring(1);
            }
            if (!clean.isEmpty() && clean.equals(ext)) {
                return true;
            }
        }
        return false;
    }

    public static List<NasRoutingRule> defaultRules() {
        return new ArrayList<>(Arrays.asList(
                new NasRoutingRule("mp4,mkv,webm,mov,avi,flv,ts", "/video"),
                new NasRoutingRule("mp3,m4a,flac,wav,ogg,opus,aac", "/music"),
                new NasRoutingRule("zip,rar,7z,tar,gz,iso,exe,msi", "/downloads")
        ));
    }

    /**
     * Resolves the destination NAS remote directory for {@code payload} using {@code rules},
     * falling back to {@code fallbackDir} when no rule matches or payload is a directory.
     */
    public static String resolveDestinationDir(File payload,
                                               List<NasRoutingRule> rules,
                                               String fallbackDir) {
        String safeFallback = normalizeDir(fallbackDir);
        if (payload == null || payload.isDirectory() || rules == null || rules.isEmpty()) {
            return safeFallback;
        }
        String name = payload.getName();
        for (NasRoutingRule rule : rules) {
            if (rule != null && rule.matchesFilename(name)) {
                return rule.getRemoteDir();
            }
        }
        return safeFallback;
    }

    /**
     * Parses multi-line {@code ext1,ext2=/remote/path} text from the Settings editor.
     */
    public static List<NasRoutingRule> parseRulesText(String rawText) {
        List<NasRoutingRule> out = new ArrayList<>();
        if (rawText == null || rawText.trim().isEmpty()) {
            return out;
        }
        for (String line : rawText.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0 || eq >= trimmed.length() - 1) {
                continue;
            }
            String exts = trimmed.substring(0, eq).trim();
            String dir = trimmed.substring(eq + 1).trim();
            if (!exts.isEmpty() && !dir.isEmpty()) {
                out.add(new NasRoutingRule(exts, dir));
            }
        }
        return out;
    }

    public static String formatRulesText(List<NasRoutingRule> rules) {
        if (rules == null || rules.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rules.size(); i++) {
            NasRoutingRule r = rules.get(i);
            if (r == null || r.getExtensions().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(r.getExtensions()).append('=').append(r.getRemoteDir());
        }
        return sb.toString();
    }

    private static String normalizeDir(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "/downloads";
        }
        String d = raw.trim().replace('\\', '/');
        if (!d.startsWith("/")) {
            d = "/" + d;
        }
        while (d.length() > 1 && d.endsWith("/")) {
            d = d.substring(0, d.length() - 1);
        }
        return d;
    }
}
