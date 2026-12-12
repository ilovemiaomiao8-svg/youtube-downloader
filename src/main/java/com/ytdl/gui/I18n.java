package com.ytdl.gui;

import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

/**
 * Lightweight bilingual (Simplified Chinese / English) localization helper backed by
 * UTF-8 Java {@link ResourceBundle} files under {@code com/ytdl/gui/i18n/}.
 * Supports automatic OS locale detection ({@link GuiConfig.LanguageMode#AUTO}) and
 * instant runtime switching.
 */
public final class I18n {

    public static final String BUNDLE_BASE = "com.ytdl.gui.i18n.messages";

    private static volatile Locale currentLocale = resolveLocale(GuiConfig.LanguageMode.AUTO, Locale.getDefault());
    private static volatile ResourceBundle currentBundle = loadBundle(currentLocale);

    private I18n() {
    }

    /**
     * Resolves a {@link GuiConfig.LanguageMode} against a system locale.
     */
    public static Locale resolveLocale(GuiConfig.LanguageMode mode, Locale systemLocale) {
        if (mode == GuiConfig.LanguageMode.ZH_CN) {
            return Locale.SIMPLIFIED_CHINESE;
        }
        if (mode == GuiConfig.LanguageMode.EN_US) {
            return Locale.US;
        }
        Locale sys = systemLocale != null ? systemLocale : Locale.getDefault();
        if (sys != null && "zh".equalsIgnoreCase(sys.getLanguage())) {
            return Locale.SIMPLIFIED_CHINESE;
        }
        return Locale.US;
    }

    /**
     * Applies the requested language mode globally for GUI rendering.
     * Supports optional {@code -Dytdl.lang=en|zh} JVM override.
     */
    public static synchronized void apply(GuiConfig.LanguageMode mode) {
        String prop = System.getProperty("ytdl.lang");
        GuiConfig.LanguageMode effective = mode;
        if (prop != null && !prop.trim().isEmpty()) {
            String lower = prop.trim().toLowerCase(Locale.ROOT);
            if (lower.startsWith("en")) {
                effective = GuiConfig.LanguageMode.EN_US;
            } else if (lower.startsWith("zh")) {
                effective = GuiConfig.LanguageMode.ZH_CN;
            }
        }
        Locale target = resolveLocale(effective, Locale.getDefault());
        currentLocale = target;
        currentBundle = loadBundle(target);
    }

    /**
     * Returns whether the active UI language is Chinese.
     */
    public static boolean isChinese() {
        Locale loc = currentLocale;
        return loc != null && "zh".equalsIgnoreCase(loc.getLanguage());
    }

    public static Locale getCurrentLocale() {
        return currentLocale;
    }

    /**
     * Looks up a localized string by key.
     */
    public static String t(String key) {
        if (key == null) {
            return "";
        }
        try {
            return currentBundle.getString(key);
        } catch (MissingResourceException e) {
            return key;
        }
    }

    /**
     * Looks up a localized template and replaces {@code {0}}, {@code {1}}, ... placeholders safely
     * (immune to single-quote escaping quirks in {@link java.text.MessageFormat}).
     */
    public static String t(String key, Object... args) {
        String template = t(key);
        if (args == null || args.length == 0) {
            return template;
        }
        String result = template;
        for (int i = 0; i < args.length; i++) {
            String replacement = args[i] != null ? String.valueOf(args[i]) : "";
            result = result.replace("{" + i + "}", replacement);
        }
        return result;
    }

    private static ResourceBundle loadBundle(Locale locale) {
        ResourceBundle.Control noFallback = ResourceBundle.Control.getNoFallbackControl(
                ResourceBundle.Control.FORMAT_PROPERTIES);
        ResourceBundle.clearCache();
        return ResourceBundle.getBundle(BUNDLE_BASE, locale, noFallback);
    }
}
