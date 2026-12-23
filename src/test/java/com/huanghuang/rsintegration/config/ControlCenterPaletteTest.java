package com.huanghuang.rsintegration.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.client.gui.CraftingThemeWheel;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

class ControlCenterPaletteTest extends BootstrapTest {
    @AfterEach
    void unload() {
        PlanUiConfig.SPEC.setConfig(null);
        RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
    }

    @Test
    void centerAndPreviewShareOneThemeThroughNestedRendering() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
        PlanUiConfig.SPEC.setConfig(CommentedConfig.inMemory());
        assertFalse(PlanUiConfig.usesCenterMoonlight());
        assertTrue(PlanUiConfig.selectSharedTheme(CraftingUiTheme.QUARTZ));
        assertFalse(PlanUiConfig.usesMoonlight());
        assertTrue(PlanUiConfig.selectCenterMoonlight());
        int original = PlanUiConfig.Color.ACCENT.value();
        PlanUiConfig.withCenterColors(() -> {
            assertEquals(0xFFB6A2FF, PlanUiConfig.Color.ACCENT.value());
            assertThrows(IllegalStateException.class, () -> PlanUiConfig.withPreviewColors(() -> {
                assertEquals(original, PlanUiConfig.Color.ACCENT.value());
                throw new IllegalStateException();
            }));
            assertTrue(PlanUiConfig.renderingMoonlight());
        });
        assertEquals(original, PlanUiConfig.Color.ACCENT.value());
        assertTrue(PlanUiConfig.selectCenterSharedTheme(CraftingUiTheme.QUARTZ));
        assertTrue(PlanUiConfig.selectMoonlight());
        PlanUiConfig.withPreviewColors(() -> {
            PlanUiConfig.withCenterColors(() -> assertTrue(PlanUiConfig.renderingMoonlight()));
            assertTrue(PlanUiConfig.renderingMoonlight());
        });
        assertTrue(PlanUiConfig.renderingMoonlight());
    }

    @Test
    void preservesExistingThemeAndRestoresSelectionOnSaveFailure() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(new TomlParser().parse("[craftingUi]\ntheme = \"CUSTOM\"\n"));
        var config = CommentedConfig.inMemory();
        config.set("colors.panel", "#112233");
        PlanUiConfig.SPEC.setConfig(config);
        assertFalse(PlanUiConfig.usesCenterMoonlight());
        PlanUiConfig.withCenterColors(() -> assertEquals(0xFF112233, PlanUiConfig.Color.PANEL.value()));
        assertTrue(PlanUiConfig.selectCenterMoonlight());
        PlanUiConfig.SPEC.setConfig(null);
        PlanUiConfig.SPEC.setConfig(config);
        assertTrue(PlanUiConfig.usesCenterMoonlight());
        assertTrue(PlanUiConfig.usesMoonlight());
        try (var rs = mockStatic(RSIntegrationConfig.class, CALLS_REAL_METHODS)) {
            rs.when(RSIntegrationConfig::saveClientConfig).thenThrow(new IllegalStateException());
            assertThrows(IllegalStateException.class,
                    () -> PlanUiConfig.selectCenterSharedTheme(CraftingUiTheme.PARCHMENT));
        }
        assertTrue(PlanUiConfig.usesCenterMoonlight());
        assertEquals(CraftingUiTheme.MOONLIGHT, CraftingUiTheme.current());
        assertEquals("#112233", config.get("colors.panel"));
    }

    @Test
    void wheelCanReturnToSavedCustomColorsAndCancellingKeepsTheSelection() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
        var plan = CommentedConfig.inMemory();
        plan.set("colors.accent", "#123456");
        PlanUiConfig.SPEC.setConfig(plan);
        var button = new CraftingThemeButton(4, 4, UiBackgroundTarget.PLAN);
        button.onPress();
        button.wheelScrolled(1);
        assertEquals(CraftingUiTheme.CLASSIC, CraftingUiTheme.current());
        button.wheelKeyPressed(GLFW.GLFW_KEY_ENTER);
        assertEquals(CraftingUiTheme.CUSTOM, CraftingUiTheme.current());
        assertEquals(0xFF123456, PlanUiConfig.Color.ACCENT.value());
        button.onPress();
        button.wheelScrolled(-1);
        button.wheelKeyPressed(GLFW.GLFW_KEY_ESCAPE);
        assertEquals(CraftingUiTheme.CUSTOM, CraftingUiTheme.current());
        assertEquals("#123456", plan.get("colors.accent"));
    }

    @Test
    void allPagesOfferMoonlightAndCenterSharesWheelLayout() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
        PlanUiConfig.SPEC.setConfig(CommentedConfig.inMemory());
        assertTrue(PlanUiConfig.selectCenterSharedTheme(CraftingUiTheme.QUARTZ));
        for (UiBackgroundTarget target : UiBackgroundTarget.values()) {
            assertTrue(PlanUiConfig.selectCenterSharedTheme(CraftingUiTheme.VANILLA));
            var page = new CraftingThemeButton(4, 4, target);
            page.onPress();
            assertTrue(page.wheelKeyPressed(GLFW.GLFW_KEY_M));
            assertFalse(page.isWheelOpen());
            var scope = switch (target) {
                case PLAN -> CraftingUiTheme.Scope.TREE;
                case CONTROL_CENTER -> CraftingUiTheme.Scope.MONITOR;
                case APOTH_SPAWNER -> CraftingUiTheme.Scope.APOTH_SPAWNER;
                case AETHERWORKS_ANVIL -> CraftingUiTheme.Scope.AETHERWORKS_ANVIL;
                case AUTO_EAT -> CraftingUiTheme.Scope.AUTO_EAT;
            };
            assertTrue(PlanUiConfig.usesMoonlight(scope));
        }
        var button = new CraftingThemeButton(4, 4, UiBackgroundTarget.CONTROL_CENTER);
        for (int[] size : new int[][]{{320, 240}, {427, 240}, {640, 360}, {960, 540}, {1920, 1080}}) {
            int width = size[0], height = size[1];
            var wheel = CraftingThemeWheel.Layout.forViewport(width, height);
            var moon = wheel.card(1);
            var background = wheel.backgroundButton(width, height, true);
            assertTrue(moon.y() + moon.height() < background.y());
            assertTrue(background.x() + background.width() <= width);
            button.setWheelViewport(width, height);
            button.onPress();
            assertTrue(button.mouseClicked(wheel.pointX(0), wheel.pointY(0), 0));
            assertFalse(PlanUiConfig.usesCenterMoonlight());
            button.onPress();
            assertTrue(button.mouseClicked(moon.x() + 1, moon.y() + 1, 0));
            assertTrue(PlanUiConfig.usesCenterMoonlight());
        }
    }
}
