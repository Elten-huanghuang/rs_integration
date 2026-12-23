package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.config.CraftingUiColors;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MonitorMaterialCellTest extends BootstrapTest {
    @ParameterizedTest
    @CsvSource({
            "RUNNING, RUNNING, MATERIAL_RUNNING",
            "SCHEDULED, QUEUED, MATERIAL_SCHEDULED",
            "COMPLETED, SUCCEEDED, MATERIAL_COMPLETED",
            "BLOCKED, ATTENTION, MATERIAL_BLOCKED",
            "STOPPING, STOPPING, MATERIAL_STOPPING"
    })
    void quartzMaterialCellsAndTaskRowsUseClassicStatusTints(
            MonitorCellStyle style, MonitorDiagnostics.Kind kind, CraftingUiColors color) {
        var graphics = mock(GuiGraphics.class);
        try (var themes = mockStatic(CraftingUiTheme.class, CALLS_REAL_METHODS)) {
            themes.when(CraftingUiTheme::current).thenReturn(CraftingUiTheme.QUARTZ);
            int stripe = color.defaultArgb();
            assertEquals(stripe, MonitorTaskList.statusStripe(kind));
            MonitorVisualStyle.materialCell(graphics, 0, 0, 72, 26, style, false);
            verify(graphics).fill(0, 1, 2, 25, stripe);
            verify(graphics).fill(0, 0, 72, 26, PlanUiDraw.blend(Color.BACKGROUND.value(), stripe, 0.28f));
            int selected = ControlCenterChrome.cardFill(true, false, false);
            assertEquals(PlanUiDraw.blend(selected, stripe, 0.24f),
                    MonitorVisualStyle.statusFill(style, stripe, true, false));
        }
    }

    @Test
    void darkPresetMaterialCellsStillUseThemeTints() {
        var graphics = mock(GuiGraphics.class);
        try (var themes = mockStatic(CraftingUiTheme.class, CALLS_REAL_METHODS)) {
            themes.when(CraftingUiTheme::current).thenReturn(CraftingUiTheme.OBSIDIAN);
            MonitorVisualStyle.materialCell(graphics, 0, 0, 72, 26, MonitorCellStyle.RUNNING, false);
            MonitorVisualStyle.materialCell(graphics, 0, 0, 72, 26, MonitorCellStyle.SCHEDULED, false);
            int canvas = ControlCenterChrome.cardFill(false, false, false);
            int running = Color.ACCENT.value();
            int queued = Color.WARNING.value();
            assertEquals(running, MonitorTaskList.statusStripe(MonitorDiagnostics.Kind.RUNNING));
            assertEquals(queued, MonitorTaskList.statusStripe(MonitorDiagnostics.Kind.QUEUED));
            verify(graphics).fill(0, 1, 2, 25, running);
            verify(graphics).fill(0, 1, 2, 25, queued);
            verify(graphics).fill(0, 0, 72, 26, PlanUiDraw.blend(canvas, running, 0.18f));
            verify(graphics).fill(0, 0, 72, 26, PlanUiDraw.blend(canvas, queued, 0.18f));
        }
    }

    @Test
    void customMaterialColorsStillDriveTaskStripes() {
        try (var themes = mockStatic(CraftingUiTheme.class, CALLS_REAL_METHODS)) {
            themes.when(CraftingUiTheme::current).thenReturn(CraftingUiTheme.CUSTOM);
            assertEquals(CraftingUiColors.MATERIAL_RUNNING.argb(),
                    MonitorTaskList.statusStripe(MonitorDiagnostics.Kind.RUNNING));
            assertEquals(CraftingUiColors.MATERIAL_SCHEDULED.argb(),
                    MonitorTaskList.statusStripe(MonitorDiagnostics.Kind.QUEUED));
        }
    }

    @Test
    void narrowMaterialLinesKeepTheQuantityWhenTheLabelDoesNotFit() {
        var font = mock(Font.class);
        var detail = MonitorMaterialCell.amount("processing", 64);
        var full = Component.translatable("rsi.monitor.material.processing", "64").getString();
        when(font.width(full)).thenReturn(75);
        when(font.width(detail.getString())).thenReturn(42);
        when(font.width("64")).thenReturn(12);

        assertEquals(full, MonitorMaterialCell.TextCell.fitDetail(font, detail, 75));
        assertEquals(detail.getString(), MonitorMaterialCell.TextCell.fitDetail(font, detail, 42));
        assertEquals("64", MonitorMaterialCell.TextCell.fitDetail(font, detail, 28));
    }

    @ParameterizedTest
    @CsvSource({"21, 18, CLASSIC", "26, 20, CLASSIC", "21, 18, QUARTZ", "26, 20, OBSIDIAN"})
    void cellsShowQuantitiesAndAFullSizeIconInARecessedSlot(int height, int slotSize, CraftingUiTheme theme)
            throws ReflectiveOperationException {
        var minecraft = mock(Minecraft.class);
        var fontField = Minecraft.class.getDeclaredField("font");
        fontField.setAccessible(true);
        fontField.set(minecraft, mock(Font.class));
        var graphics = mock(GuiGraphics.class);

        var layout = MonitorLayout.forViewport(320, 240, true);
        int width = layout.cellWidth();
        int x = 12;
        int y = 34;
        var icon = mock(MonitorIcon.class);
        var cell = new MonitorMaterialCell.TextCell(MonitorCellStyle.STORED, icon,
                List.of(Component.literal("64"), Component.literal("32")), List.of());
        try (var games = mockStatic(Minecraft.class);
             var themes = mockStatic(CraftingUiTheme.class, CALLS_REAL_METHODS)) {
            games.when(Minecraft::getInstance).thenReturn(minecraft);
            themes.when(CraftingUiTheme::current).thenReturn(theme);
            cell.draw(graphics, x, y, width, height);

            int slotX = x + width - 20 - (slotSize - 16) / 2;
            int slotY = y + (height - slotSize) / 2;
            var order = inOrder(graphics, icon);
            if (theme == CraftingUiTheme.CLASSIC) {
                order.verify(graphics).fill(slotX, slotY, slotX + slotSize, slotY + slotSize, 0xFFFFFFFF);
                order.verify(graphics).fill(slotX + 1, slotY + 1,
                        slotX + slotSize - 1, slotY + slotSize - 1, 0xFF8B8B8B);
            } else {
                order.verify(graphics).fill(eq(slotX), eq(slotY), eq(slotX + slotSize), eq(slotY + 1), anyInt());
                order.verify(graphics).fill(eq(slotX + 1), eq(slotY + slotSize - 1),
                        eq(slotX + slotSize), eq(slotY + slotSize), anyInt());
            }
            order.verify(icon).draw(graphics, x + width - 20, y + (height - 16) / 2);
            int textY = PlanUiDraw.textCenterY(minecraft.font, y, height - 10);
            verify(graphics).drawString(minecraft.font, "64", x + 4, textY, Color.TEXT.value(), false);
            verify(graphics).drawString(minecraft.font, "32", x + 4, textY + 10, Color.TEXT.value(), false);
        }
    }
}
