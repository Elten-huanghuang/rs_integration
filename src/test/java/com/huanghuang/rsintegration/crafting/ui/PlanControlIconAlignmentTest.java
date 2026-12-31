package com.huanghuang.rsintegration.crafting.ui;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 校验预览控制图标在不同主题、奇偶尺寸及不同字体下的居中对齐与回退点阵对称性。 */
class PlanControlIconAlignmentTest extends BootstrapTest {

    @Test
    void modernPlanThemesRenderFitAndFoldFromCenteredAtlasAcrossEvenAndOddBoxes() {
        var game = mock(Minecraft.class);
        var window = mock(Window.class);
        when(game.getWindow()).thenReturn(window);
        when(window.getGuiScale()).thenReturn(2.0);
        try (var mc = mockStatic(Minecraft.class)) {
            mc.when(Minecraft::getInstance).thenReturn(game);
            for (CraftingUiTheme theme : List.of(CraftingUiTheme.VANILLA, CraftingUiTheme.QUARTZ, CraftingUiTheme.MOONLIGHT)) {
                for (int size : new int[]{18, 19}) {
                    Rect box = new Rect(10, 20, size, size);
                    float expectedCx = box.x() + size * 0.5f;
                    float expectedCy = box.y() + size * 0.5f;
                    for (PlanControlIcon icon : List.of(
                            PlanControlIcon.MINUS, PlanControlIcon.PLUS,
                            PlanControlIcon.FIT, PlanControlIcon.FOLD, PlanControlIcon.UNFOLD,
                            PlanControlIcon.HELP)) {
                        List<float[]> verts = new ArrayList<>();
                        PlanGraphics graphics = recordingPlanGraphics(verts);
                        theme.preview(() -> icon.draw(graphics, box, true, false));
                        verify(graphics, never()).fill(anyInt(), anyInt(), anyInt(), anyInt(), anyInt());
                        assertEquals(4, verts.size(), theme + " " + icon + " size=" + size);
                        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
                        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
                        for (float[] v : verts) {
                            minX = Math.min(minX, v[0]);
                            maxX = Math.max(maxX, v[0]);
                            minY = Math.min(minY, v[1]);
                            maxY = Math.max(maxY, v[1]);
                        }
                        assertEquals(expectedCx, (minX + maxX) * 0.5f, 1e-5f, theme + " " + icon + " cx");
                        assertEquals(expectedCy, (minY + maxY) * 0.5f, 1e-5f, theme + " " + icon + " cy");
                    }
                }
            }
        }
    }

    @Test
    void fitFallbackBitmapIsVerticallyAndHorizontallySymmetric() {
        boolean[][] grid = new boolean[9][9];
        GuiGraphics graphics = mock(GuiGraphics.class);
        Rect box = new Rect(10, 20, 19, 19);
        int originX = box.x() + (box.width() - 9) / 2;
        int originY = box.y() + (box.height() - 9) / 2;
        doAnswer(call -> {
            int x1 = call.getArgument(0), y1 = call.getArgument(1);
            int x2 = call.getArgument(2), y2 = call.getArgument(3);
            for (int y = y1; y < y2; y++) {
                for (int x = x1; x < x2; x++) {
                    grid[y - originY][x - originX] = true;
                }
            }
            return null;
        }).when(graphics).fill(anyInt(), anyInt(), anyInt(), anyInt(), anyInt());

        CraftingUiTheme.CLASSIC.preview(() -> PlanControlIcon.FIT.draw(graphics, box, true, false));

        for (int row = 0; row < 9; row++) {
            for (int col = 0; col < 9; col++) {
                assertEquals(grid[row][col], grid[8 - row][col], "FIT 点阵上下应完全对称 row=" + row + " col=" + col);
                assertEquals(grid[row][col], grid[row][8 - col], "FIT 点阵左右应完全对称 row=" + row + " col=" + col);
            }
        }
        // 中央 3x3 实心块应精确位于第 3..5 行、第 3..5 列，不得上偏进入第 2 行。
        for (int row = 3; row <= 5; row++) {
            for (int col = 3; col <= 5; col++) {
                assertTrue(grid[row][col], "中央方块缺失 row=" + row + " col=" + col);
            }
        }
        assertFalse(grid[2][4], "第 2 行中央不应被上偏的中心块占据");
        assertFalse(grid[6][4], "第 6 行中央不应被中心块占据");
    }

    @Test
    void hudShortcutCentersInkInsideOddWidthKeyWithUnicodeAndVanillaFonts() {
        var game = mock(Minecraft.class);
        Font font = mock(Font.class);
        RsiTestKit.setField(font, "lineHeight", 9);
        when(font.width("P")).thenReturn(4, 6);
        PlanGraphics g = mock(PlanGraphics.class);
        when(g.pixelScale()).thenReturn(3.0f);
        try (var mc = mockStatic(Minecraft.class)) {
            mc.when(Minecraft::getInstance).thenReturn(game);
            when(game.isEnforceUnicode()).thenReturn(true, false);
            CraftingUiTheme.CLASSIC.preview(() -> {
                PlanSurface.keyLabel(g, font, "P", 15.5f, 30.5f, -1);
                PlanSurface.keyLabel(g, font, "P", 15.5f, 30.5f, -1);
            });
            verify(g).drawString(font, "P", 14f, 26f, -1, false);
            verify(g).drawString(font, "P", 13f, 27f, -1, false);
        }
    }

    @Test
    void strongCenteredAlignsUnicodeAndAsciiDigitsToCapsuleMidline() {
        var game = mock(Minecraft.class);
        Font font = mock(Font.class);
        RsiTestKit.setField(font, "lineHeight", 9);
        when(font.width("100%")).thenReturn(16);
        try (var mc = mockStatic(Minecraft.class)) {
            mc.when(Minecraft::getInstance).thenReturn(game);

            // Unicode 字体数字占 [y+2, y+7]，视觉中线在 y+4.5
            when(game.isEnforceUnicode()).thenReturn(true);
            PlanGraphics gUnicode = mock(PlanGraphics.class);
            when(gUnicode.pixelScale()).thenReturn(4.0f);
            CraftingUiTheme.VANILLA.preview(() -> PlanSurface.strongCentered(gUnicode, font, "100%", 25.0f, 29.0f, 0xFF1F1F1F));
            ArgumentCaptor<Float> yCap = ArgumentCaptor.forClass(Float.class);
            verify(gUnicode).drawString(eq(font), eq("100%"), eq(25.0f), yCap.capture(), eq(0xFF1F1F1F), eq(false));
            assertEquals(24.5f, yCap.getValue(), 1e-5f, "紧凑高度 h=18（中线 29）下 Unicode 100% 应绘制在 24.5 使视觉中线严格落于 29.0");

            // 标准 ASCII 字体数字占 [y+0, y+7]，视觉中线在 y+3.5
            when(game.isEnforceUnicode()).thenReturn(false);
            PlanGraphics gAscii = mock(PlanGraphics.class);
            when(gAscii.pixelScale()).thenReturn(2.0f);
            CraftingUiTheme.VANILLA.preview(() -> PlanSurface.strongCentered(gAscii, font, "100%", 25.0f, 29.5f, 0xFF1F1F1F));
            ArgumentCaptor<Float> asciiYCap = ArgumentCaptor.forClass(Float.class);
            verify(gAscii).drawString(eq(font), eq("100%"), eq(25.0f), asciiYCap.capture(), eq(0xFF1F1F1F), eq(false));
            assertEquals(26.0f, asciiYCap.getValue(), 1e-5f, "常规高度 h=19（中线 29.5）下 ASCII 100% 应绘制在 26.0 使视觉中线严格落于 29.5");
        }
    }

    private static PlanGraphics recordingPlanGraphics(List<float[]> verticesOut) {
        PlanGraphics graphics = mock(PlanGraphics.class);
        MultiBufferSource.BufferSource buffers = mock(MultiBufferSource.BufferSource.class);
        VertexConsumer consumer = mock(VertexConsumer.class, RETURNS_SELF);
        when(graphics.pose()).thenReturn(new PoseStack());
        when(graphics.bufferSource()).thenReturn(buffers);
        when(buffers.getBuffer(any())).thenReturn(consumer);
        when(consumer.vertex(any(Matrix4f.class), anyFloat(), anyFloat(), anyFloat())).thenAnswer(call -> {
            verticesOut.add(new float[]{call.getArgument(1), call.getArgument(2)});
            return consumer;
        });
        return graphics;
    }
}
