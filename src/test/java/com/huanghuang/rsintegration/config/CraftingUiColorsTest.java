package com.huanghuang.rsintegration.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.client.gui.CraftingUiStyle;
import com.huanghuang.rsintegration.client.gui.MaterialCellStyle;
import com.huanghuang.rsintegration.config.ConfigEditorModel.ConfigFile;
import com.huanghuang.rsintegration.crafting.monitor.MonitorCellStyle;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CraftingUiColorsTest extends BootstrapTest {
    @BeforeEach
    @AfterEach
    void unloadClientConfig() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
    }

    @Test
    void parsesRgbAndArgbColors() {
        assertEquals(0xFFD0CFD6, CraftingUiColors.parse("#D0CFD6"));
        assertEquals(0x50000000, CraftingUiColors.parse("#50000000"));
        assertEquals(0xFFABCDEF, CraftingUiColors.parse(" #abcdef "));
    }

    @Test
    void rejectsAmbiguousOrMalformedColors() {
        assertFalse(CraftingUiColors.isValid("D0CFD6"));
        assertFalse(CraftingUiColors.isValid("#12345"));
        assertFalse(CraftingUiColors.isValid("#GGGGGG"));
        assertFalse(CraftingUiColors.isValid(null));
    }

    @Test
    void loadedAndReloadedColorsReachAlreadyInitializedUiAndMaterialStyles() {
        assertEquals(0xFFF0F0F4, CraftingUiStyle.panel());
        assertEquals(CraftingUiTheme.QUARTZ.craftingColor(CraftingUiColors.MATERIAL_RUNNING), MaterialCellStyle.RUNNING.color());
        assertEquals(CraftingUiTheme.QUARTZ.craftingColor(CraftingUiColors.MATERIAL_RUNNING), MonitorCellStyle.RUNNING.color());

        CommentedConfig first = CommentedConfig.inMemory();
        RSIntegrationConfig.CLIENT_SPEC.correct(first);
        first.set("craftingUi.theme", "CUSTOM");
        first.set("craftingUi.panel", "#123456");
        first.set("craftingUi.materialRunning", "#80402010");
        RSIntegrationConfig.CLIENT_SPEC.setConfig(first);
        assertEquals(0xFF123456, CraftingUiStyle.panel());
        assertEquals(0x80402010, MaterialCellStyle.RUNNING.color());
        assertEquals(0x80402010, MonitorCellStyle.RUNNING.color());

        CommentedConfig second = CommentedConfig.inMemory();
        RSIntegrationConfig.CLIENT_SPEC.correct(second);
        second.set("craftingUi.theme", "CUSTOM");
        second.set("craftingUi.panel", "#ABCDEF");
        second.set("craftingUi.materialRunning", "#112233");
        RSIntegrationConfig.CLIENT_SPEC.setConfig(second);
        assertEquals(0xFFABCDEF, CraftingUiStyle.panel());
        assertEquals(0xFF112233, MaterialCellStyle.RUNNING.color());
        assertEquals(0xFF112233, MonitorCellStyle.RUNNING.color());

        RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        assertEquals(0xFFF0F0F4, CraftingUiStyle.panel());
        assertEquals(CraftingUiTheme.QUARTZ.craftingColor(CraftingUiColors.MATERIAL_RUNNING), MonitorCellStyle.RUNNING.color());
    }

    @Test
    void configEditorValidatesColorsAndAppliesThemToBothMaterialViews() {
        CommentedConfig values = CommentedConfig.inMemory();
        RSIntegrationConfig.CLIENT_SPEC.correct(values);
        values.set("craftingUi.theme", "CUSTOM");
        RSIntegrationConfig.CLIENT_SPEC.setConfig(values);
        var file = new ConfigFile("client", "rs_integration/client.toml", RSIntegrationConfig.CLIENT_SPEC, false);
        var model = new ConfigEditorModel(List.of(file));
        var option = model.entries().stream().filter(entry -> entry.path().equals("craftingUi.materialBlocked"))
                .findFirst().orElseThrow();
        assertFalse(option.requiresRestart());
        option.setText("#GG0000");
        assertFalse(option.isValid());
        option.setText("#CC1122");
        assertTrue(option.isValid());
        model.save(ignored -> {});
        assertEquals(0xFFCC1122, MaterialCellStyle.BLOCKED.color());
        assertEquals(0xFFCC1122, MonitorCellStyle.BLOCKED.color());
    }

    @Test
    void invalidFileColorsAreCorrectedWithoutChangingValidOverrides() {
        CommentedConfig values = CommentedConfig.inMemory();
        values.set("craftingUi.theme", "CUSTOM");
        values.set("craftingUi.panel", "#bad-color");
        values.set("craftingUi.text", "#ffffff");
        RSIntegrationConfig.CLIENT_SPEC.correct(values);
        RSIntegrationConfig.CLIENT_SPEC.setConfig(values);
        assertEquals(0xFFD0CFD6, CraftingUiStyle.panel());
        assertEquals(0xFFFFFFFF, CraftingUiStyle.text());
    }
}
