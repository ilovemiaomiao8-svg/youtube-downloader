package com.ytdl.gui;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies complete key parity between Chinese and English UI bundles,
 * validates every I18n.t(...) key referenced in GUI sources, and tests
 * automatic OS locale detection and GuiConfig language persistence.
 */
public class I18nTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @After
    public void resetLangOverride() {
        System.clearProperty("ytdl.lang");
        I18n.apply(GuiConfig.LanguageMode.AUTO);
    }

    @Test
    public void testAutoLocaleDetectionMatchesRegion() {
        assertEquals(Locale.SIMPLIFIED_CHINESE,
                I18n.resolveLocale(GuiConfig.LanguageMode.AUTO, Locale.SIMPLIFIED_CHINESE));
        assertEquals(Locale.SIMPLIFIED_CHINESE,
                I18n.resolveLocale(GuiConfig.LanguageMode.AUTO, Locale.TRADITIONAL_CHINESE));
        assertEquals(Locale.US,
                I18n.resolveLocale(GuiConfig.LanguageMode.AUTO, Locale.US));
        assertEquals(Locale.US,
                I18n.resolveLocale(GuiConfig.LanguageMode.AUTO, Locale.UK));
        assertEquals(Locale.US,
                I18n.resolveLocale(GuiConfig.LanguageMode.AUTO, Locale.JAPAN));
        assertEquals(Locale.US,
                I18n.resolveLocale(GuiConfig.LanguageMode.EN_US, Locale.SIMPLIFIED_CHINESE));
        assertEquals(Locale.SIMPLIFIED_CHINESE,
                I18n.resolveLocale(GuiConfig.LanguageMode.ZH_CN, Locale.US));
    }

    @Test
    public void testBundleSwitchAndPlaceholderFormatting() {
        I18n.apply(GuiConfig.LanguageMode.EN_US);
        assertFalse(I18n.isChinese());
        assertEquals("All Tasks", I18n.t("nav.all"));
        assertEquals("Dir: downloads", I18n.t("composer.dir_chip", "downloads"));

        I18n.apply(GuiConfig.LanguageMode.ZH_CN);
        assertTrue(I18n.isChinese());
        assertEquals("全部任务", I18n.t("nav.all"));
        assertEquals("目录: downloads", I18n.t("composer.dir_chip", "downloads"));
    }

    @Test
    public void testZhAndEnBundlesHaveIdenticalKeysAndCoverAllGuiCalls() throws Exception {
        ResourceBundle.Control noFallback = ResourceBundle.Control.getNoFallbackControl(
                ResourceBundle.Control.FORMAT_PROPERTIES);
        ResourceBundle zh = ResourceBundle.getBundle(I18n.BUNDLE_BASE, Locale.SIMPLIFIED_CHINESE, noFallback);
        ResourceBundle en = ResourceBundle.getBundle(I18n.BUNDLE_BASE, Locale.US, noFallback);

        Set<String> zhKeys = new TreeSet<>(zh.keySet());
        Set<String> enKeys = new TreeSet<>(en.keySet());

        Set<String> missingInEn = new TreeSet<>(zhKeys);
        missingInEn.removeAll(enKeys);
        assertTrue("Keys missing in messages_en_US.properties: " + missingInEn, missingInEn.isEmpty());

        Set<String> missingInZh = new TreeSet<>(enKeys);
        missingInZh.removeAll(zhKeys);
        assertTrue("Keys missing in messages_zh_CN.properties: " + missingInZh, missingInZh.isEmpty());

        // Scan every I18n.t("...") call in src/main/java/com/ytdl/gui
        Path guiDir = Paths.get("src/main/java/com/ytdl/gui");
        assertTrue(Files.isDirectory(guiDir));
        Pattern callPattern = Pattern.compile("I18n\\.t\\(\"([a-zA-Z0-9_.-]+)\"");
        Set<String> missingReferenced = new TreeSet<>();
        try (Stream<Path> files = Files.list(guiDir)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                if (p.toString().endsWith(".java")) {
                    String src = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                    Matcher m = callPattern.matcher(src);
                    while (m.find()) {
                        String key = m.group(1);
                        if (!zhKeys.contains(key) || !enKeys.contains(key)) {
                            missingReferenced.add(p.getFileName() + ":" + key);
                        }
                    }
                }
            }
        }
        assertTrue("Referenced I18n keys missing from bundles: " + missingReferenced, missingReferenced.isEmpty());
    }

    @Test
    public void testGuiConfigLanguageRoundTrip() throws Exception {
        File cfgFile = new File(tempFolder.getRoot(), "gui_lang_config.json");
        GuiConfig cfg = new GuiConfig();
        assertEquals(GuiConfig.LanguageMode.AUTO, cfg.getLanguageMode());

        cfg.setLanguageMode(GuiConfig.LanguageMode.EN_US);
        cfg.saveToFile(cfgFile);

        GuiConfig loaded = GuiConfig.loadFromFile(cfgFile);
        assertEquals(GuiConfig.LanguageMode.EN_US, loaded.getLanguageMode());
    }
}
