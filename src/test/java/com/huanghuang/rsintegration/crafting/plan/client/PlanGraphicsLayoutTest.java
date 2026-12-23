package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiButton;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 帧缓冲像素、取整后的 GUI 坐标和预览坐标可能各不相同。 */
class PlanGraphicsLayoutTest extends BootstrapTest {
    @Test
    void previewUsesNativeGuiPixelsWhenDesignedCanvasFits() {
        for (int[] screen : new int[][]{{1280, 720}, {1920, 1080}, {2560, 1440}}) {
            for (int gui = 1; gui <= 4; gui++) {
                int width = (screen[0] + gui - 1) / gui;
                int height = (screen[1] + gui - 1) / gui;
                float expected = Math.min(1.0f, Math.min(width / 540.0f, height / 340.0f));
                assertEquals(expected, PlanGraphics.scaleFor(width, height, gui),
                        "GUI scale should follow Minecraft unless the canvas cannot fit");
            }
        }
        assertTrue(PlanGraphics.scaleFor(320, 180, 6) < 1);
        assertEquals(1.0f, PlanGraphics.scaleFor(0, 0, 3));
    }

    @Test
    void buttonCaptionSurvivesTextureBatchingAfterTheTitle() {
        var drawn = new ArrayList<RenderType>();
        var graphics = batchingGraphics(drawn);
        var glyphs = mock(RenderType.class);
        graphics.bufferSource().getBuffer(glyphs);
        CraftingUiTheme.VANILLA.preview(() ->
                PlanSurface.button(graphics, 10, 10, 60, 20, 0xFFEEEEEE, 0xFF444444));
        graphics.bufferSource().getBuffer(glyphs);
        graphics.bufferSource().endLastBatch();
        assertTrue(drawn.stream().anyMatch(layer -> layer != glyphs));
        assertSame(glyphs, drawn.get(drawn.size() - 1), "按钮底色不能覆盖文字");
    }

    @Test
    void classicButtonIconSurvivesAtlasReuse() {
        var drawn = new ArrayList<RenderType>();
        var graphics = batchingGraphics(drawn);
        var game = mock(Minecraft.class);
        var window = mock(Window.class);
        when(game.getWindow()).thenReturn(window);
        when(window.getGuiScale()).thenReturn(2.0);
        try (var mc = mockStatic(Minecraft.class)) {
            mc.when(Minecraft::getInstance).thenReturn(game);
            CraftingUiTheme.CLASSIC.preview(() -> {
                PlanControlIcon.SEARCH.paint(graphics, 5, 20, 10, 0xFFFFFFFF);
                PlanSurface.nativeButton(graphics, 10, 10, 20, 20, false, true);
                PlanControlIcon.FIT.paint(graphics, 20, 20, 10, 0xFFFFFFFF);
                graphics.bufferSource().endLastBatch();
            });
        }
        assertEquals(3, drawn.size(), "适配图标不能与底图之前的搜索图标合批");
        assertNotSame(drawn.get(0), drawn.get(1));
        assertSame(drawn.get(0), drawn.get(2));
    }

    private static PlanGraphics batchingGraphics(List<RenderType> drawn) {
        var graphics = mock(PlanGraphics.class);
        var buffers = mock(MultiBufferSource.BufferSource.class);
        var vertices = mock(VertexConsumer.class, RETURNS_SELF);
        when(graphics.pose()).thenReturn(new PoseStack());
        when(graphics.bufferSource()).thenReturn(buffers);
        // 模拟按纹理首次出现的顺序合批，同一批内复用的图集只提交一次。
        var pending = new LinkedHashSet<RenderType>();
        when(buffers.getBuffer(any())).thenAnswer(call -> {
            pending.add(call.getArgument(0));
            return vertices;
        });
        doAnswer(call -> {
            drawn.addAll(pending);
            pending.clear();
            return null;
        }).when(buffers).endLastBatch();
        return graphics;
    }

    @Test
    void overlappingExecutionPreviewCannotCoverSettings() {
        assertTrue(UiDepth.PROGRESS_SETTINGS > UiDepth.PROGRESS + 200);
        assertTrue(UiDepth.ABOVE_ITEMS > 200);
        assertTrue(UiDepth.DIALOG > 200);
        assertTrue(UiDepth.THEME > 1600);
    }

    @Test
    void overlayDrainsTheItemBatchAndRestoresTheHostDepth() {
        GuiGraphics graphics = mock(GuiGraphics.class);
        PoseStack pose = new PoseStack();
        pose.translate(0, 0, 57);
        when(graphics.pose()).thenReturn(pose);
        PlanGraphics.renderLayer(graphics, 350, () -> {
            verify(graphics).flush();
            assertEquals(407f, pose.last().pose().m32());
        });
        verify(graphics, times(2)).flush();
        assertEquals(57f, pose.last().pose().m32());
        assertThrows(IllegalStateException.class, () -> PlanGraphics.renderLayer(graphics, 300, () -> {
            throw new IllegalStateException("interrupted overlay");
        }));
        assertEquals(57f, pose.last().pose().m32());
    }

    @ParameterizedTest(name = "{0}×{1} framebuffer")
    @CsvSource({
            "320,240", "427,240", "530,325", "540,340", "640,360", "854,480",
            "1024,768", "1280,720", "1366,768", "1600,900", "1919,1079", "1920,1080",
            "2560,1440", "3440,1440", "3839,2159", "3840,2160"
    })
    void previewFitsAndControlsMatchTheirDrawnBounds(int pixelWidth, int pixelHeight) {
        // 覆盖强制缩放，包括在小屏幕上超过原版限制的比例。
        for (int gui = 1; gui <= 8; gui++) {
            int guiWidth = (pixelWidth + gui - 1) / gui;
            int guiHeight = (pixelHeight + gui - 1) / gui;
            float ratio = PlanGraphics.scaleFor(guiWidth, guiHeight, gui);
            double pixels = gui * (double) ratio;
            int width = Math.round(guiWidth / ratio);
            int height = Math.round(guiHeight / ratio);
            String context = "GUI " + gui + ", preview " + width + "×" + height;
            assertTrue(pixels >= 1 - 1e-6, context);
            assertTrue(width >= Math.min(540, pixelWidth), context);
            assertTrue(height >= Math.min(340, pixelHeight), context);
            assertEquals(guiWidth, width * (double) ratio, ratio / 2 + 1e-4, context);
            assertEquals(guiHeight, height * (double) ratio, ratio / 2 + 1e-4, context);

            for (boolean full : new boolean[]{false, true}) {
                for (int panel : new int[]{180, 270, 480}) {
                    int summary = height < 280 ? 11 : 22;
                    var plan = PlanWorkspaceLayout.arrange(width, height, panel, summary, full, false, true);
                    verifyLayout(plan, width, height, full, false, context);
                    var external = PlanWorkspaceLayout.arrange(width, height, panel, 0, full, true, true);
                    verifyLayout(external, width, height, full, true, context);
                    for (Rect target : new Rect[]{plan.confirm(), plan.cancel(), external.confirm()}) {
                        checkButton(target, pixelWidth, pixelHeight, guiWidth, guiHeight, gui, ratio, context);
                    }
                }
            }
        }
    }

    private static void verifyLayout(PlanWorkspaceLayout layout, int width, int height,
                                     boolean full, boolean external, String context) {
        Rect viewport = new Rect(0, 0, width, height);
        if (full) assertEquals(viewport, layout.frame(), context);
        checkRegions(viewport, context, layout.frame());
        checkRegions(layout.frame(), context, layout.header(), layout.extensionBar(), layout.toolbar(),
                layout.content(), layout.sourcesBar(), layout.inspector());
        checkRegions(layout.inspector(), context, layout.inspectorBody(), layout.footer());
        checkRegions(layout.footer(), context, layout.quantity(), layout.confirm(), layout.cancel());
        assertTrue(layout.content().width() >= 150 && layout.content().height() >= 100, context);
        assertTrue(layout.inspectorBody().height() >= 110, context);
        assertTrue(layout.confirm().width() >= 80 && layout.confirm().height() >= 18, context);
        assertTrue(layout.cancel().width() >= 36, context);
        assertEquals(external, layout.quantity().height() == 0, context);
        assertEquals(external, layout.sourcesBar().height() == 0, context);
        if (!external) {
            assertTrue(layout.quantity().width() >= 128, context);
            assertTrue(layout.quantity().height() >= (layout.stackedQuantity() ? 50 : 36), context);
            int gap = layout.confirm().y() - layout.quantity().bottom();
            assertTrue(gap >= 0 && gap <= 8, context);
        }
    }

    private static void checkRegions(Rect parent, String context, Rect... regions) {
        for (int i = 0; i < regions.length; i++) {
            Rect r = regions[i];
            assertTrue(r.width() > 0 && r.height() >= 0, context);
            assertTrue(r.x() >= parent.x() && r.y() >= parent.y()
                    && r.right() <= parent.right() && r.bottom() <= parent.bottom(),
                    () -> context + " outside " + parent + ": " + r);
            for (int j = 0; j < i; j++) {
                Rect s = regions[j];
                assertFalse(Math.max(r.x(), s.x()) < Math.min(r.right(), s.right())
                                && Math.max(r.y(), s.y()) < Math.min(r.bottom(), s.bottom()),
                        () -> context + " overlap " + r + " / " + s);
            }
        }
    }

    private static void checkButton(Rect r, int pixelWidth, int pixelHeight, int guiWidth, int guiHeight,
                                    int gui, float ratio, String context) {
        var button = new PlanUiButton(r.x(), r.y(), r.width(), r.height(), Component.empty(), ignored -> {});
        double unit = gui * (double) ratio;
        double left = r.x() * unit, top = r.y() * unit;
        double right = r.right() * unit, bottom = r.bottom() * unit;
        assertTrue(right <= pixelWidth && bottom <= pixelHeight, context);

        // 用传给界面的 GUI 坐标，在边界两侧各取半个物理像素处的点。
        double x = map(left + .5, pixelWidth, guiWidth, gui, ratio);
        double y = map(top + .5, pixelHeight, guiHeight, gui, ratio);
        assertTrue(button.isMouseOver(x, y), context);
        assertFalse(button.isMouseOver(map(left - .5, pixelWidth, guiWidth, gui, ratio), y), context);
        assertFalse(button.isMouseOver(x, map(top - .5, pixelHeight, guiHeight, gui, ratio)), context);
        assertTrue(button.isMouseOver(map(right - .5, pixelWidth, guiWidth, gui, ratio),
                map(bottom - .5, pixelHeight, guiHeight, gui, ratio)), context);
        assertFalse(button.isMouseOver(map(right + .5, pixelWidth, guiWidth, gui, ratio), y), context);
        assertFalse(button.isMouseOver(x, map(bottom + .5, pixelHeight, guiHeight, gui, ratio)), context);
    }

    @Test
    void highDpiHoverKeepsFractionalCoordinatesAtTheConfirmButtonEdge() {
        var game = mock(Minecraft.class);
        var window = mock(Window.class);
        var mouse = mock(MouseHandler.class);
        RsiTestKit.setField(game, "mouseHandler", mouse);
        when(game.getWindow()).thenReturn(window);
        when(window.getGuiScale()).thenReturn(8.0);
        when(window.getWidth()).thenReturn(3840);
        when(window.getHeight()).thenReturn(2160);
        when(window.getGuiScaledWidth()).thenReturn(480);
        when(window.getGuiScaledHeight()).thenReturn(270);
        when(window.getScreenWidth()).thenReturn(1920);
        when(window.getScreenHeight()).thenReturn(1080);
        try (var mc = mockStatic(Minecraft.class)) {
            mc.when(Minecraft::getInstance).thenReturn(game);
            float ratio = PlanGraphics.scaleFor(480, 270, 8);
            int width = Math.round(480 / ratio), height = Math.round(270 / ratio);
            var graphics = new PlanGraphics(mock(GuiGraphics.class), ratio, width, height);
            Rect button = PlanWorkspaceLayout.arrange(width, height, 270, 0, false, false, true).confirm();
            // 两个采样点的整数绘制坐标可能相同，实际点击目标却不同。
            for (double offset : new double[]{-.5, .5}) {
                double x = button.right() * (double) ratio + offset / 8;
                double y = (button.y() + button.height() / 2.0) * ratio;
                when(mouse.xpos()).thenReturn(x * 4);
                when(mouse.ypos()).thenReturn(y * 4);
                boolean clicked = button.contains(graphics.pointer(x, true), graphics.pointer(y, false));
                boolean hovered = button.contains(graphics.hover((int) x, true), graphics.hover((int) y, false));
                assertEquals(offset < 0, clicked);
                assertEquals(clicked, hovered);
            }
            assertTrue(graphics.hover(-1, true) < 0);
        }
    }

    private static double map(double pixel, int physical, int logical, int gui, float ratio) {
        double event = pixel * logical / physical;
        double mapped = PlanGraphics.mapMouse(event, physical, logical, gui, ratio);
        assertEquals(pixel, mapped * gui * ratio, 1e-4);
        return mapped;
    }
}
