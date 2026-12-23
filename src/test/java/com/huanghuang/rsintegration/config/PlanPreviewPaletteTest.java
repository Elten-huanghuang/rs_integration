package com.huanghuang.rsintegration.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import com.huanghuang.rsintegration.client.gui.CraftingThemeWheel;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlanPreviewPaletteTest extends BootstrapTest {
    @AfterEach
    void unload() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        PlanUiConfig.SPEC.setConfig(null);
    }

    @Test
    void firstOpenIsVanillaTreeAndPreviewSharesColorsWithItsHost() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
        PlanUiConfig.SPEC.setConfig(CommentedConfig.inMemory());
        assertFalse(PlanUiConfig.lastViewMaterials());
        assertEquals(CraftingUiTheme.CLASSIC, CraftingUiTheme.current());
        assertFalse(PlanUiConfig.usesMoonlight());
        assertTrue(PlanUiConfig.selectMoonlight());
        int shared = Color.PANEL.value();
        assertTrue(PlanUiConfig.usesMoonlight());
        assertThrows(IllegalStateException.class, () -> PlanUiConfig.withPreviewColors(() -> {
            assertEquals(0xFF191C2B, Color.PANEL.value());
            PlanUiConfig.withPreviewColors(() -> assertEquals(0xFFB6A2FF, Color.ACCENT.value()));
            assertEquals(0xFF626883, Color.CONNECTOR.value());
            throw new IllegalStateException();
        }));
        assertEquals(shared, Color.PANEL.value());
        assertEquals(CraftingUiTheme.MOONLIGHT, CraftingUiTheme.current());
        assertTrue(PlanUiConfig.selectSharedTheme(CraftingUiTheme.QUARTZ));
        PlanUiConfig.withPreviewColors(() -> assertEquals(Color.PANEL.value(CraftingUiTheme.QUARTZ), Color.PANEL.value()));
    }

    @Test
    void existingPaletteAndMaterialViewSurviveSwitchingAndReload() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(new TomlParser().parse("[craftingUi]\ntheme = \"CUSTOM\"\n"));
        CommentedConfig ui = CommentedConfig.inMemory();
        ui.set("layout.lastViewMaterials", true);
        ui.set("colors.panel", "#2D3045");
        PlanUiConfig.SPEC.setConfig(ui);
        assertFalse(PlanUiConfig.usesMoonlight());
        PlanUiConfig.withPreviewColors(() -> assertEquals(0xFF2D3045, Color.PANEL.value()));
        assertTrue(PlanUiConfig.selectMoonlight());
        PlanUiConfig.SPEC.setConfig(null);
        PlanUiConfig.SPEC.setConfig(ui);
        assertTrue(PlanUiConfig.usesMoonlight());
        assertTrue(PlanUiConfig.lastViewMaterials());
        assertEquals(CraftingUiTheme.MOONLIGHT, CraftingUiTheme.current(CraftingUiTheme.Scope.MONITOR));
        assertEquals(0xFF191C2B, Color.PANEL.value());
        assertTrue(PlanUiConfig.selectSharedTheme(CraftingUiTheme.CUSTOM));
        assertEquals(0xFF2D3045, Color.PANEL.value());
        assertTrue(PlanUiConfig.selectSharedTheme(CraftingUiTheme.PARCHMENT));
        assertFalse(PlanUiConfig.usesMoonlight());
        assertEquals("#2D3045", ui.get("colors.panel"));
    }

    @Test
    void localColorAndBackgroundTargetsStayClearOfTheWheelAtEveryScale() {
        for (int[] size : new int[][]{{320, 180}, {320, 240}, {427, 240}, {640, 360}, {853, 456}, {960, 540}, {1920, 1080}}) {
            int width = size[0], height = size[1];
            var wheel = CraftingThemeWheel.Layout.forViewport(width, height);
            var palette = wheel.editButton(width, height);
            var background = wheel.backgroundButton(width, height, UiBackgroundTarget.PLAN);
            assertTrue(palette.x() >= 0 && palette.x() + palette.width() < background.x());
            assertTrue(background.x() + background.width() <= width && background.y() + background.height() <= height);
            assertEquals(wheel.customBackgroundButton(width, height),
                    wheel.backgroundButton(width, height, UiBackgroundTarget.CONTROL_CENTER));
            assertEquals(CraftingUiTheme.values().length, CraftingThemeWheel.themeCount());
            var preview = wheel.preview();
            assertEquals(width / 2, preview.x() + preview.w() / 2);
            assertTrue(preview.w() >= 120 && preview.h() >= 44);
            assertTrue(preview.bottom() < wheel.previousPage().y());
            assertEquals(-1, wheel.pageStepAt(wheel.previousPage().x() + 1, wheel.previousPage().y() + 1));
            assertEquals(1, wheel.pageStepAt(wheel.nextPage().x() + 1, wheel.nextPage().y() + 1));
            for (int i = 0; i < CraftingThemeWheel.themeCount(); i++) {
                var card = wheel.card(i);
                assertTrue(card.x() >= 0 && card.x() + card.width() <= width && card.y() >= 0);
                assertTrue(card.y() + card.height() <= palette.y());
                assertTrue(card.x() + card.width() <= preview.x() || card.x() >= preview.right()
                        || card.y() + card.height() <= preview.y()
                        || card.y() >= wheel.nextPage().y() + wheel.nextPage().height());
                assertEquals(i, wheel.themeAt(wheel.pointX(i), wheel.pointY(i), i / CraftingThemeWheel.PAGE_SIZE));
            }
        }
    }
}
