package com.huanghuang.rsintegration.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class CustomPaletteTest extends BootstrapTest {
    @Test void scopedPreviewResetImportAndSave(@TempDir Path dir) {
        try (var plan = CommentedFileConfig.builder(dir.resolve("palette.toml")).sync().build()) {
            RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
            PlanUiConfig.SPEC.setConfig(plan);
            CustomPalette draft = new CustomPalette();
            int a = CraftingUiColors.PANEL.ordinal();
            int b = CraftingUiColors.values().length + PlanUiConfig.Color.PANEL.ordinal();
            assertEquals(CraftingUiColors.values().length + PlanUiConfig.Color.values().length, draft.size());
            var before = CraftingUiTheme.current();
            int old = draft.color(a);
            draft.load(CraftingUiTheme.MOONLIGHT);
            assertEquals(CraftingUiColors.PANEL.argb(CraftingUiTheme.MOONLIGHT), draft.color(a));
            draft.resetAll();
            assertEquals(CraftingUiColors.PANEL.defaultArgb(), draft.color(a));
            draft.cancel();
            assertEquals(old, draft.color(a));
            draft.set(a, 0x80112233);
            draft.set(b, 0x12345678);
            draft.preview(() -> {
                assertEquals(0x80112233, CraftingUiColors.PANEL.argb());
                assertEquals(0x12345678, PlanUiConfig.Color.PANEL.value());
            });
            assertSame(before, CraftingUiTheme.current());
            assertTrue(draft.save());
            assertSame(CraftingUiTheme.CUSTOM, CraftingUiTheme.current());
            assertEquals(0x80112233, CraftingUiColors.PANEL.argb());
            assertEquals(0x12345678, PlanUiConfig.Color.PANEL.value());
            assertEquals(0x12345678, new CustomPalette().color(b));
        } finally {
            RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
            PlanUiConfig.SPEC.setConfig(null);
        }
    }
}
