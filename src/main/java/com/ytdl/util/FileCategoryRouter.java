package com.ytdl.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Classifies completed local downloads into category subdirectories (e.g. {@code Videos},
 * {@code Audio}, {@code Archives}, {@code Software}, {@code Documents}) based on file extension.
 *
 * <p>All subfolder names are strictly validated against path traversal so rules cannot escape
 * the task's base output directory.
 */
public final class FileCategoryRouter {

    public static final String DEFAULT_RULES_TEXT =
            "mp4,mkv,webm,mov,avi,ts,flv,m4v=Videos\n"
                    + "mp3,m4a,flac,wav,aac,ogg,opus=Audio\n"
                    + "zip,rar,7z,tar,gz,bz2,xz=Archives\n"
                    + "exe,msi,dmg,pkg,deb,rpm,apk,iso=Software\n"
                    + "pdf,doc,docx,xls,xlsx,ppt,pptx,txt,md,epub=Documents";

    public static final class CategoryRule {
        private final List<String> extensions;
        private final String subfolder;

        public CategoryRule(List<String> extensions, String subfolder) {
            this.extensions = extensions != null
                    ? Collections.unmodifiableList(new ArrayList<String>(extensions))
                    : Collections.<String>emptyList();
            this.subfolder = subfolder;
        }

        public List<String> getExtensions() {
            return extensions;
        }

        public String getSubfolder() {
            return subfolder;
        }

        public boolean matchesExtension(String extLower) {
            return extLower != null && !extLower.isEmpty() && extensions.contains(extLower);
        }
    }

    private FileCategoryRouter() {
    }

    /**
     * Parses multi-line {@code ext1,ext2=Subfolder} (or {@code ext1,ext2 -> Subfolder}) rules.
     */
    public static List<CategoryRule> parseRulesText(String rulesText) {
        String source = (rulesText == null || rulesText.trim().isEmpty()) ? DEFAULT_RULES_TEXT : rulesText;
        List<CategoryRule> rules = new ArrayList<CategoryRule>();
        for (String rawLine : source.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int sep = line.indexOf("->");
            int sepLen = 2;
            if (sep < 0) {
                sep = line.indexOf('=');
                sepLen = 1;
            }
            if (sep <= 0 || sep + sepLen >= line.length()) {
                continue;
            }
            String left = line.substring(0, sep).trim();
            String right = sanitizeSubfolderName(line.substring(sep + sepLen));
            if (right == null) {
                continue;
            }
            Set<String> exts = new LinkedHashSet<String>();
            for (String token : left.split("[,;\\s]+")) {
                String ext = token.trim().toLowerCase(Locale.ROOT);
                while (ext.startsWith(".")) {
                    ext = ext.substring(1);
                }
                if (!ext.isEmpty() && ext.matches("[a-z0-9]{1,12}")) {
                    exts.add(ext);
                }
            }
            if (!exts.isEmpty()) {
                rules.add(new CategoryRule(new ArrayList<String>(exts), right));
            }
        }
        return rules;
    }

    /**
     * Sanitizes a single relative subfolder name, rejecting path separators, parent traversal,
     * drive specifiers, and illegal filesystem characters. Returns {@code null} if unsafe/empty.
     */
    public static String sanitizeSubfolderName(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty() || ".".equals(s) || "..".equals(s)) {
            return null;
        }
        if (s.contains("/") || s.contains("\\") || s.contains("..") || s.contains(":")) {
            return null;
        }
        String sanitized = s.replaceAll("[<>\"|?*\\p{Cntrl}]", "").trim();
        while (sanitized.endsWith(".")) {
            sanitized = sanitized.substring(0, sanitized.length() - 1).trim();
        }
        if (sanitized.isEmpty() || ".".equals(sanitized) || "..".equals(sanitized)) {
            return null;
        }
        return sanitized;
    }

    /**
     * Resolves the matched category subfolder name for {@code filename}, or {@code null} if no rule matches.
     */
    public static String resolveCategorySubdir(String filename, String rulesText) {
        String ext = extractExtension(filename);
        if (ext.isEmpty()) {
            return null;
        }
        for (CategoryRule rule : parseRulesText(rulesText)) {
            if (rule.matchesExtension(ext)) {
                return rule.getSubfolder();
            }
        }
        return null;
    }

    /**
     * Relocates a completed local file into its matched category subdirectory under {@code baseOutputDir}.
     * Returns the relocated path, or the original {@code completedFile} if categorization is disabled,
     * no rule matches, or the file is already inside that category directory.
     */
    public static Path relocateCompletedFile(Path baseOutputDir,
                                             Path completedFile,
                                             boolean enabled,
                                             String rulesText,
                                             boolean overwrite) throws IOException {
        if (!enabled || completedFile == null || !Files.isRegularFile(completedFile)) {
            return completedFile;
        }
        String fileName = completedFile.getFileName().toString();
        String subdir = resolveCategorySubdir(fileName, rulesText);
        if (subdir == null) {
            return completedFile;
        }

        Path root = (baseOutputDir != null ? baseOutputDir : completedFile.getParent())
                .toAbsolutePath().normalize();
        Path currentParent = completedFile.toAbsolutePath().normalize().getParent();
        if (currentParent != null && currentParent.getFileName() != null
                && subdir.equalsIgnoreCase(currentParent.getFileName().toString())
                && currentParent.getParent() != null
                && currentParent.getParent().equals(root)) {
            return completedFile;
        }

        Path targetDir = root.resolve(subdir).normalize();
        if (!targetDir.startsWith(root)) {
            throw new IOException("Refusing category directory outside base output directory: " + subdir);
        }
        Files.createDirectories(targetDir);

        Path targetFile = resolveCollisionSafeTarget(targetDir, fileName, overwrite);
        if (targetFile.equals(completedFile.toAbsolutePath().normalize())) {
            return completedFile;
        }

        try {
            if (overwrite) {
                Files.move(completedFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(completedFile, targetFile);
            }
        } catch (IOException moveEx) {
            // Cross-filesystem fallback
            Files.copy(completedFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(completedFile);
        }
        return targetFile;
    }

    private static Path resolveCollisionSafeTarget(Path dir, String fileName, boolean overwrite) {
        Path direct = dir.resolve(fileName);
        if (overwrite || !Files.exists(direct)) {
            return direct;
        }
        String base = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0 && dot < fileName.length() - 1) {
            base = fileName.substring(0, dot);
            ext = fileName.substring(dot);
        }
        for (int i = 1; i <= 9999; i++) {
            Path cand = dir.resolve(base + " (" + i + ")" + ext);
            if (!Files.exists(cand)) {
                return cand;
            }
        }
        return dir.resolve(base + "_" + System.currentTimeMillis() + ext);
    }

    static String extractExtension(String filename) {
        if (filename == null || filename.trim().isEmpty()) {
            return "";
        }
        String name = filename.trim();
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot >= name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
    }
}
