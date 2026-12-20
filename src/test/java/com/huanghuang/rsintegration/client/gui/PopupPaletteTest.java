package com.huanghuang.rsintegration.client.gui;

import com.electronwill.nightconfig.toml.TomlParser;
import com.huanghuang.rsintegration.client.gui.style.TargetBanner;
import com.huanghuang.rsintegration.config.CraftingUiTheme.Scope;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PopupPaletteTest extends BootstrapTest {
    @Test
    void nestedPopupsRestoreColorsEvenOnRenderFailure() {
        PlanUiConfig.SPEC.setConfig(new TomlParser().parse(
                "[layout]\nspawnerPalette='MOONLIGHT'\nautoEatPalette='SHARED'\n"));
        RSIntegrationConfig.CLIENT_SPEC.setConfig(new TomlParser().parse("[craftingUi]\ntheme='MOONLIGHT'\n"));
        try {
            PlanUiConfig.withScopedColors(Scope.APOTH_SPAWNER, () -> {
                assertTrue(PlanUiConfig.renderingMoonlight());
                assertThrows(IllegalStateException.class, () ->
                        PlanUiConfig.withScopedColors(Scope.AUTO_EAT, () -> {
                            assertTrue(PlanUiConfig.renderingMoonlight());
                            throw new IllegalStateException("interrupted render");
                        }));
                assertTrue(PlanUiConfig.renderingMoonlight());
            });
            assertTrue(PlanUiConfig.renderingMoonlight());
        } finally {
            RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
            PlanUiConfig.SPEC.setConfig(null);
        }
    }

    @Test
    void bannerSettingsStayWithinTextureAndCropBounds() {
        var style = new TargetBanner.Style(null, 4, null, 104, -20);
        assertEquals(TargetBanner.Mode.AUTO, style.mode());
        assertEquals(3, style.art());
        assertEquals(90, style.shade());
        assertEquals(0, style.crop());
        var external = new TargetBanner.Style(TargetBanner.Mode.PICTURE, 4, "test.png", 32, 50);
        assertEquals(4, external.art());
        assertEquals(50, external.crop());
    }
}
