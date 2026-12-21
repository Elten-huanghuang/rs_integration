package com.huanghuang.rsintegration.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import com.huanghuang.rsintegration.client.gui.style.CraftingUiStyle;
import com.huanghuang.rsintegration.config.ConfigEditorModel.ConfigFile;
import com.huanghuang.rsintegration.config.ConfigEditorModel.Option;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CraftingUiThemeTest extends BootstrapTest {
    @AfterEach
    void unload() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        PlanUiConfig.SPEC.setConfig(null);
    }

    @Test
    void defaultThemeIsClassicAndSwitchingToCustomPreservesUserColorsAndLayout() {
        CommentedConfig client = new TomlParser().parse("[craftingUi]\npanel = \"#80123456\"\n");
        RSIntegrationConfig.CLIENT_SPEC.setConfig(client);
        CommentedConfig tree = CommentedConfig.inMemory();
        tree.set("colors.panel", "#90654321");
        tree.set("layout.panelWidth", 333);
        PlanUiConfig.SPEC.setConfig(tree);
        // 原版石板使用浅色面板和高对比度的按钮文字
        assertEquals(CraftingUiTheme.CLASSIC, CraftingUiTheme.current());
        assertEquals(0xFFC6C6C6, Color.FRAME.value());
        assertEquals(0xFFC6C6C6, Color.PANEL.value());
        assertEquals(0xFFC6C6C6, CraftingUiStyle.panel());
        assertEquals(0xFFF7F7FA, CraftingUiColors.BUTTON_TEXT.argb());

        for (CraftingUiTheme theme : CraftingUiTheme.values()) {
            if (theme == CraftingUiTheme.CUSTOM) continue;
            apply(theme);
            assertEquals(theme, CraftingUiTheme.current());
            assertEquals(Color.PANEL.value(), CraftingUiStyle.panel());
            assertNotEquals(0x80123456, CraftingUiStyle.panel());
            assertEquals(333, PlanUiConfig.panelWidth());
            assertEquals("#80123456", client.get("craftingUi.panel"));
            assertEquals("#90654321", tree.get("colors.panel"));
        }

        apply(CraftingUiTheme.CUSTOM);
        assertEquals(0x80123456, CraftingUiStyle.panel());
        assertEquals(0x90654321, Color.PANEL.value());
    }

    @Test
    void reloadingAndUnloadingClientConfigUpdatesAlreadyInitializedTreeAndMonitor() {
        assertEquals(CraftingUiTheme.CLASSIC, CraftingUiTheme.current());
        assertEquals(0xFFC6C6C6, Color.PANEL.value());
        assertEquals(0xFFC6C6C6, CraftingUiStyle.panel());
        for (String theme : List.of("OBSIDIAN", "PARCHMENT", "ARCTIC_BLUEPRINT", "BRASS_WORKS", "SMOKED_GLASS")) {
            RSIntegrationConfig.CLIENT_SPEC.setConfig(new TomlParser().parse("[craftingUi]\ntheme = \"" + theme + "\"\n"));
            assertEquals(CraftingUiTheme.valueOf(theme), CraftingUiTheme.current());
            assertEquals(CraftingUiTheme.valueOf(theme), CraftingUiTheme.current(CraftingUiTheme.Scope.TREE));
            assertEquals(Color.PANEL.value(), CraftingUiStyle.panel());
        }
        RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        assertEquals(CraftingUiTheme.CLASSIC, CraftingUiTheme.current());
        assertEquals(0xFFC6C6C6, Color.PANEL.value());
        assertEquals(0xFFC6C6C6, CraftingUiStyle.panel());
    }

    @Test
    void previewRestoresOuterThemeEvenWhenNestedDrawingFails() {
        CraftingUiTheme saved = CraftingUiTheme.current();
        CraftingUiTheme.VANILLA.preview(() -> {
            assertEquals(CraftingUiTheme.VANILLA, CraftingUiTheme.current());
            Assertions.assertThrows(IllegalStateException.class, () ->
                    CraftingUiTheme.CLASSIC.preview(() -> {
                        assertEquals(CraftingUiTheme.CLASSIC, CraftingUiTheme.current());
                        throw new IllegalStateException();
                    }));
            assertEquals(CraftingUiTheme.VANILLA, CraftingUiTheme.current());
        });
        assertEquals(saved, CraftingUiTheme.current());
    }

    @Test
    void invalidThemeFallsBackToClassicWithoutResettingCustomColors() {
        CommentedConfig client = new TomlParser().parse("[craftingUi]\ntheme = \"UNKNOWN_PRESET\"\npanel = \"#123456\"\n");
        RSIntegrationConfig.CLIENT_SPEC.setConfig(client);
        assertEquals(CraftingUiTheme.CLASSIC, CraftingUiTheme.current());
        assertEquals(0xFFC6C6C6, CraftingUiStyle.panel());
        assertEquals("#123456", client.get("craftingUi.panel"));
        apply(CraftingUiTheme.CUSTOM);
        assertEquals(0xFF123456, CraftingUiStyle.panel());
    }

    @Test
    void invalidLegacyThemeAndTreeFallbackToClassicWithoutDiscardingPanelColors() {
        var data = new TomlParser().parse("[craftingUi]\ntheme='UNKNOWN'\ntreeTheme='OBSOLETE'\npanel='#123456'\n");
        assertTrue(CraftingUiTheme.migrateLegacyTheme(data));
        assertEquals("CLASSIC", data.get("craftingUi.theme"));
        assertFalse(data.contains("craftingUi.treeTheme"));
        assertEquals("#123456", data.get("craftingUi.panel"));
        assertFalse(CraftingUiTheme.migrateLegacyTheme(data));
    }

    @Test
    void legacyThemesMigrateBeforeForgeCorrectsTheTomlOnLoadAndReload(@TempDir Path directory) throws Exception {
        var spec = new CraftingClientConfigSpec(RSIntegrationConfig.CLIENT_SPEC);
        Path file = directory.resolve("client.toml");
        Files.writeString(file, "[craftingUi]\ntheme = \"warm_paper\"\ntreeTheme = \"FOREST\"\n"
                + "themeSchema = 1\npanel = \"#123456\"\n");
        try (var config = CommentedFileConfig.builder(file).sync().build()) {
            config.load();
            spec.acceptConfig(config);
            assertEquals(CraftingUiTheme.PARCHMENT, CraftingUiTheme.current());
            assertFalse(config.contains("craftingUi.treeTheme"));
            assertFalse(config.contains("craftingUi.themeSchema"));
            assertEquals("PARCHMENT", new TomlParser().parse(Files.readString(file)).get("craftingUi.theme"));

            config.set("craftingUi.theme", "INVALID");
            config.set("craftingUi.treeTheme", "BLACK_GLASS");
            assertFalse(spec.isCorrect(config));
            spec.correct(config);
            spec.afterReload();
            assertEquals(CraftingUiTheme.SMOKED_GLASS, CraftingUiTheme.current());
            assertEquals("#123456", config.get("craftingUi.panel"));
            assertTrue(CraftingUiTheme.select(CraftingUiTheme.CUSTOM));
            assertEquals(0xFF123456, CraftingUiStyle.panel());
            spec.acceptConfig(null);
        }
    }
    @Test
    void customPrimaryButtonKeepsFollowingCustomAccent() {
        CommentedConfig client = new TomlParser().parse(
                "[craftingUi]\ntheme = \"CUSTOM\"\naccent = \"#80402010\"\nbutton = \"#112233\"\n");
        RSIntegrationConfig.CLIENT_SPEC.setConfig(client);
        assertEquals(0x80402010, CraftingUiColors.primaryButtonArgb());
        apply(CraftingUiTheme.OBSIDIAN);
        assertNotEquals(CraftingUiStyle.accent(), CraftingUiColors.primaryButtonArgb());
        apply(CraftingUiTheme.CUSTOM);
        assertEquals(0x80402010, CraftingUiColors.primaryButtonArgb());
    }

    @Test
    void configEditorCyclesOnlyDraftUntilApplyAndResetRestoresClassic() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
        var model = new ConfigEditorModel(List.of(new ConfigFile("client", "rs_integration/client.toml",
                RSIntegrationConfig.CLIENT_SPEC, false)));
        Option option = model.entries().stream().filter(entry -> entry.path().equals("craftingUi.theme"))
                .findFirst().orElseThrow();
        assertFalse(option.requiresRestart());
        for (int index = 0; index < CraftingUiTheme.values().length; index++) {
            CraftingUiTheme next = ((CraftingUiTheme) option.parsed()).next();
            option.setText(next.name());
            assertTrue(option.isValid());
            assertEquals(CraftingUiTheme.CLASSIC, CraftingUiTheme.current());
        }
        assertFalse(model.isDirty());
        option.setText("ARCTIC_BLUEPRINT");
        model.save(ignored -> {});
        assertEquals(CraftingUiTheme.ARCTIC_BLUEPRINT, CraftingUiTheme.current());
        option.resetDefault();
        assertEquals(CraftingUiTheme.ARCTIC_BLUEPRINT, CraftingUiTheme.current());
        model.save(ignored -> {});
        assertEquals(CraftingUiTheme.CLASSIC, CraftingUiTheme.current());
    }

    @Test
    void directSelectionSavesOnceAndRollsBackOnSaveFailure() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
        try (var config = mockStatic(RSIntegrationConfig.class, CALLS_REAL_METHODS)) {
            config.when(RSIntegrationConfig::saveClientConfig).thenAnswer(ignored -> null);
            assertTrue(CraftingUiTheme.select(CraftingUiTheme.OBSIDIAN));
            assertTrue(CraftingUiTheme.select(CraftingUiTheme.OBSIDIAN));
            assertEquals(CraftingUiTheme.OBSIDIAN, CraftingUiTheme.current());
            config.verify(RSIntegrationConfig::saveClientConfig, times(1));
            config.when(RSIntegrationConfig::saveClientConfig).thenThrow(new IllegalStateException("模拟磁盘写入失败"));
            assertThrows(IllegalStateException.class, () -> CraftingUiTheme.select(CraftingUiTheme.BRASS_WORKS));
            assertEquals(CraftingUiTheme.OBSIDIAN, CraftingUiTheme.current());
        }
    }

    @Test
    void unloadedConfigCannotBeChanged() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        assertFalse(CraftingUiTheme.select(CraftingUiTheme.ARCANE_CODEX));
    }

    @Test
    void unifiedThemeAppliesToBothTreeAndMonitorScopesTogether() {
        CommentedConfig values = new TomlParser().parse("[craftingUi]\ntheme = \"PARCHMENT\"\n");
        RSIntegrationConfig.CLIENT_SPEC.setConfig(values);
        assertEquals(CraftingUiTheme.PARCHMENT, CraftingUiTheme.current());
        assertEquals(CraftingUiTheme.PARCHMENT, CraftingUiTheme.current(CraftingUiTheme.Scope.TREE));
        assertTrue(CraftingUiTheme.select(CraftingUiTheme.Scope.TREE, CraftingUiTheme.ARCANE_CODEX));
        assertEquals(CraftingUiTheme.ARCANE_CODEX, CraftingUiTheme.current());
        assertEquals(CraftingUiTheme.ARCANE_CODEX, CraftingUiTheme.current(CraftingUiTheme.Scope.MONITOR));
        assertEquals(Color.PANEL.value(), CraftingUiStyle.panel());
        assertTrue(CraftingUiTheme.select(CraftingUiTheme.Scope.MONITOR, CraftingUiTheme.SMOKED_GLASS));
        assertEquals(CraftingUiTheme.SMOKED_GLASS, CraftingUiTheme.current(CraftingUiTheme.Scope.TREE));
        RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        RSIntegrationConfig.CLIENT_SPEC.setConfig(values);
        assertEquals(CraftingUiTheme.SMOKED_GLASS, CraftingUiTheme.current(CraftingUiTheme.Scope.TREE));
        assertEquals(CraftingUiTheme.SMOKED_GLASS, CraftingUiTheme.current(CraftingUiTheme.Scope.MONITOR));
    }

    @Test
    void saveFailureRestoresUnifiedTheme() {
        CommentedConfig values = new TomlParser().parse("[craftingUi]\ntheme = \"BRASS_WORKS\"\n");
        RSIntegrationConfig.CLIENT_SPEC.setConfig(values);
        try (var config = mockStatic(RSIntegrationConfig.class, CALLS_REAL_METHODS)) {
            config.when(RSIntegrationConfig::saveClientConfig).thenThrow(new IllegalStateException("模拟保存失败"));
            assertThrows(IllegalStateException.class, () -> CraftingUiTheme.select(CraftingUiTheme.Scope.TREE, CraftingUiTheme.ARCANE_CODEX));
            assertEquals(CraftingUiTheme.BRASS_WORKS, CraftingUiTheme.current());
            assertEquals(CraftingUiTheme.BRASS_WORKS, CraftingUiTheme.current(CraftingUiTheme.Scope.TREE));
        }
    }

    @Test
    void everyPresetThemeMeetsReadabilityContrastHierarchyAndI18n() throws Exception {
        String zh = Files.readString(Path.of("src/main/resources/assets/rs_integration/lang/zh_cn.json"), StandardCharsets.UTF_8);
        String en = Files.readString(Path.of("src/main/resources/assets/rs_integration/lang/en_us.json"), StandardCharsets.UTF_8);

        for (CraftingUiTheme theme : CraftingUiTheme.values()) {
            String key = "\"config.rs_integration.crafting_theme." + theme.name().toLowerCase(Locale.ROOT) + "\"";
            assertTrue(zh.contains(key), "zh_cn.json 缺少主题翻译键: " + key);
            assertTrue(en.contains(key), "en_us.json 缺少主题翻译键: " + key);
            if (theme == CraftingUiTheme.CUSTOM) continue;

            int frame = Color.FRAME.value(theme);
            int bg = Color.BACKGROUND.value(theme);
            int panel = Color.PANEL.value(theme);
            int surface = Color.SURFACE.value(theme);
            int selected = Color.SELECTED.value(theme);
            int text = Color.TEXT.value(theme);
            int muted = Color.MUTED.value(theme);
            int accent = Color.ACCENT.value(theme);
            int ready = Color.READY.value(theme);
            int warning = Color.WARNING.value(theme);
            int error = Color.ERROR.value(theme);
            int reference = Color.REFERENCE.value(theme);
            int btn = CraftingUiColors.BUTTON.argb(theme);
            int btnText = CraftingUiColors.BUTTON_TEXT.argb(theme);

            assertNotEquals(frame, bg, theme + ": FRAME 必须与 BACKGROUND 区分以建立外框层级");
            assertTrue(contrast(text, panel) >= 7.0, theme + ": TEXT/PANEL 对比度不足: " + contrast(text, panel));
            assertTrue(contrast(text, surface) >= 7.0, theme + ": TEXT/SURFACE 对比度不足: " + contrast(text, surface));
            assertTrue(contrast(muted, panel) >= 4.2, theme + ": MUTED/PANEL 对比度不足: " + contrast(muted, panel));
            assertTrue(contrast(muted, surface) >= 4.0, theme + ": MUTED/SURFACE 对比度不足: " + contrast(muted, surface));
            assertTrue(contrast(accent, panel) >= 4.5, theme + ": ACCENT/PANEL 对比度不足: " + contrast(accent, panel));
            assertTrue(contrast(accent, selected) >= 4.2, theme + ": ACCENT/SELECTED 对比度不足: " + contrast(accent, selected));
            assertTrue(contrast(ready, panel) >= 4.5, theme + ": READY/PANEL 对比度不足: " + contrast(ready, panel));
            assertTrue(contrast(warning, panel) >= 4.5, theme + ": WARNING/PANEL 对比度不足: " + contrast(warning, panel));
            assertTrue(contrast(error, panel) >= 4.5, theme + ": ERROR/PANEL 对比度不足: " + contrast(error, panel));
            assertTrue(contrast(reference, panel) >= 4.5, theme + ": REFERENCE/PANEL 对比度不足: " + contrast(reference, panel));
            assertTrue(contrast(btnText, btn) >= 4.5, theme + ": BUTTON_TEXT/BUTTON 对比度不足: " + contrast(btnText, btn));
        }

        // 双玻璃主题必须同时启用磨砂模糊且外框/面板真正保持通透，避免叠成实色糊块
        for (CraftingUiTheme glassTheme : List.of(CraftingUiTheme.FROSTED_GLASS, CraftingUiTheme.SMOKED_GLASS)) {
            assertTrue(glassTheme.isGlass());
            assertTrue(glassTheme.usesFrostBlur(), glassTheme + " 必须启用磨砂背景模糊");
            int frameAlpha = (Color.FRAME.value(glassTheme) >>> 24) & 0xFF;
            int panelAlpha = (Color.PANEL.value(glassTheme) >>> 24) & 0xFF;
            assertTrue(frameAlpha <= 0x70, glassTheme + " 外框透明度过高，失去玻璃感: " + frameAlpha);
            assertTrue(panelAlpha <= 0x80, glassTheme + " 面板透明度过高，失去玻璃感: " + panelAlpha);
        }
    }

    @Test
    void legacyPopupOverridesYieldToOnePersistedThemeAndFailedSavesRollBackEverywhere() {
        CommentedConfig values = new TomlParser().parse("[craftingUi]\ntheme = 'PARCHMENT'\n"
                + "apothSpawnerTheme = 'OBSIDIAN'\naetherworksAnvilTheme = 'FROSTED_GLASS'\nautoEatTheme = 'QUARTZ'\n");
        RSIntegrationConfig.CLIENT_SPEC.setConfig(values);
        assertSharedTheme(CraftingUiTheme.PARCHMENT);
        assertTrue(CraftingUiTheme.select(CraftingUiTheme.Scope.APOTH_SPAWNER, CraftingUiTheme.OBSIDIAN));
        assertSharedTheme(CraftingUiTheme.OBSIDIAN);
        assertTrue(CraftingUiTheme.select(CraftingUiTheme.Scope.AETHERWORKS_ANVIL, CraftingUiTheme.FROSTED_GLASS));
        assertSharedTheme(CraftingUiTheme.FROSTED_GLASS);
        assertTrue(CraftingUiTheme.select(CraftingUiTheme.Scope.AUTO_EAT, CraftingUiTheme.SAKURA_PORCELAIN));
        assertSharedTheme(CraftingUiTheme.SAKURA_PORCELAIN);
        RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        assertSharedTheme(CraftingUiTheme.CLASSIC);
        RSIntegrationConfig.CLIENT_SPEC.setConfig(values);
        assertSharedTheme(CraftingUiTheme.SAKURA_PORCELAIN);

        try (var config = mockStatic(RSIntegrationConfig.class, CALLS_REAL_METHODS)) {
            config.when(RSIntegrationConfig::saveClientConfig).thenThrow(new IllegalStateException("模拟保存失败"));
            assertThrows(IllegalStateException.class,
                    () -> CraftingUiTheme.select(CraftingUiTheme.Scope.AUTO_EAT, CraftingUiTheme.DEEP_COSMOS));
            assertSharedTheme(CraftingUiTheme.SAKURA_PORCELAIN);
        }
    }

    private static void assertSharedTheme(CraftingUiTheme expected) {
        assertEquals(expected, CraftingUiTheme.current());
        for (var scope : CraftingUiTheme.Scope.values()) {
            assertEquals(expected, CraftingUiTheme.current(scope));
            CraftingUiTheme.withScope(scope, () -> {
                assertEquals(expected, CraftingUiTheme.current());
                assertEquals(Color.FRAME.value(expected), Color.FRAME.value());
            });
        }
    }

    @Test
    void presetTextStaysReadableAcrossCardStates() {
        for (CraftingUiTheme theme : CraftingUiTheme.values()) {
            if (theme == CraftingUiTheme.CUSTOM) continue;
            for (Color background : List.of(Color.FRAME, Color.BACKGROUND, Color.PANEL, Color.SURFACE,
                    Color.HOVER, Color.SELECTED, Color.ROOT, Color.STEP, Color.LEAF,
                    Color.ERROR_SURFACE, Color.WARNING_SURFACE)) {
                for (Color ink : List.of(Color.TEXT, Color.ACCENT, Color.MUTED, Color.READY,
                        Color.WARNING, Color.ERROR, Color.REFERENCE, Color.DISABLED)) {
                    double ratio = contrast(ink.value(theme), background.value(theme));
                    assertTrue(ratio >= (ink == Color.DISABLED ? 3.0 : 4.5),
                            () -> theme + " " + ink + " over " + background + " = " + ratio);
                }
            }
        }
    }

    private static double contrast(int fgArgb, int bgArgb) {
        double l1 = relativeLuminance(fgArgb);
        double l2 = relativeLuminance(bgArgb);
        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
    }

    private static double relativeLuminance(int argb) {
        double r = linearize(((argb >>> 16) & 0xFF) / 255.0);
        double g = linearize(((argb >>> 8) & 0xFF) / 255.0);
        double b = linearize((argb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearize(double channel) {
        return channel <= 0.03928 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
    }

    private static void apply(CraftingUiTheme theme) {
        var model = new ConfigEditorModel(List.of(new ConfigFile("client", "rs_integration/client.toml",
                RSIntegrationConfig.CLIENT_SPEC, false)));
        Option option = model.entries().stream().filter(entry -> entry.path().equals("craftingUi.theme"))
                .findFirst().orElseThrow();
        option.setText(theme.name());
        model.save(ignored -> {});
    }
}
