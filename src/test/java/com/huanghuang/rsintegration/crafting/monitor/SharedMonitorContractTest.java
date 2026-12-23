package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.config.CraftingUiColors;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftOutputProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.model.CraftProgressTiming;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SharedMonitorContractTest extends BootstrapTest {
    private static final String ROOT = "com/huanghuang/rsintegration/";

    @Test void sharedUiHasNoLinkageToOptionalStorageMods() throws IOException {
        for (Class<?> view : List.of(MonitorPanel.class, MonitorLayout.class, MonitorTaskList.class,
                MonitorDetailsPanel.class, MonitorMaterialCell.class, MonitorExecution.class, MonitorStepEntry.class)) {
            var constants = new String(bytecode(view.getName().replace('.', '/')), StandardCharsets.ISO_8859_1);
            assertFalse(constants.contains("com/refinedmods/refinedstorage"), view.getName());
            assertFalse(constants.contains("com/wintercogs/beyonddimensions"), view.getName());
            assertFalse(constants.contains(ROOT + "mods/rs/monitor"), view.getName());
        }
    }

    @Test void controlsFitWithAndWithoutJeiAtCompactAndWideSizes() {
        for (boolean jeiLoaded : new boolean[]{false, true}) {
            for (int width : new int[]{320, 480, 520, 576, 640, 701, 702, 750, 854, 1_000}) {
                for (int height : new int[]{240, 300, 360, 480}) {
                    var layout = MonitorLayout.forViewport(width, height, jeiLoaded);
                    int main = layout.mainLeft(width);
                    int top = layout.mainTop(height);
                    // 三页共用窗体，预留的原生侧栏按钮和导航都必须留在各自范围内。
                    assertEquals(ControlCenterChrome.panelWidth(width, jeiLoaded), layout.width());
                    assertEquals(ControlCenterChrome.panelHeight(height), layout.height());
                    assertEquals((width - layout.width()) / 2, main);
                    assertEquals((height - layout.height()) / 2, top);
                    assertTrue(main + layout.width() < layout.nativeSideButtonX(width));
                    assertTrue(layout.nativeSideButtonX(width) + 18 <= width, "redstone button at " + width);
                    assertTrue(top + layout.height() <= height, "fits height " + width + "x" + height);
                    var nav = ControlCenterChrome.layoutHeaderNav(main, top, layout.width());
                    assertTrue(nav.titleRight() <= nav.returnX() - 6);
                    assertTrue(nav.returnX() + nav.returnWidth() < nav.themeX());
                    assertTrue(nav.titleRight() - (main + 34) - 8 >= 100);
                    assertEquals(main + layout.width() / 2, nav.wellX() + nav.wellW() / 2);
                    assertTrue(nav.wellW() <= 194);
                    assertTrue(nav.tabY() + 20 < top + layout.headerHeight());
                    assertTrue(nav.tabX(2) + nav.tabW() < nav.wellX() + nav.wellW());
                    if (layout.headerHeight() == ControlCenterChrome.HEADER_HEIGHT) {
                        assertEquals(nav.wellX(), nav.titleRight());
                        assertTrue(nav.wellX() + nav.wellW() <= nav.returnX() - 8);
                    } else {
                        assertTrue(nav.wellY() >= top + 29);
                    }

                    assertTrue(layout.railX() + layout.railWidth() < layout.centerX());
                    assertEquals(layout.gridWellX() + layout.gridWellWidth() - MonitorLayout.WELL_PAD,
                            layout.gridScrollbarX() + ScrollBarStyle.WIDTH);
                    assertTrue(layout.gridRight() + ScrollBarStyle.CONTENT_GAP <= layout.gridScrollbarX());
                    int gridBottom = layout.gridWellY() + layout.gridWellHeight() - MonitorLayout.WELL_PAD;
                    assertEquals(gridBottom, layout.gridY() + layout.gridScrollbarHeight());
                    assertEquals(layout.gridWellY() + MonitorLayout.WELL_PAD, layout.gridY());
                    assertTrue(layout.cellWidth() >= 44);
                    assertEquals(1, layout.cellX(1) - layout.cellX(0) - layout.cellWidth());
                    int rowTop = layout.gridY();
                    for (int row = 0; row < layout.rows(); row++) {
                        int index = row * MonitorLayout.COLUMNS;
                        int rowHeight = layout.cellHeight(index);
                        assertTrue(rowHeight >= 21 && rowHeight <= 35);
                        assertTrue(rowHeight * 3 <= layout.cellWidth() * 2);
                        assertEquals(rowTop, layout.cellY(index));
                        rowTop += rowHeight + MonitorLayout.CELL_GAP;
                    }
                    assertEquals(gridBottom, rowTop - MonitorLayout.CELL_GAP);
                    assertTrue(layout.gridWellY() + layout.gridWellHeight() < layout.footerTop());
                    if (layout.detailsWidth() > 0) {
                        assertTrue(layout.centerX() + layout.materialWidth() < layout.detailsX());
                        assertEquals(layout.width() - MonitorLayout.PAD_X, layout.detailsX() + layout.detailsWidth());
                        assertTrue(layout.detailsWidth() >= 142);
                    } else {
                        assertEquals(layout.centerX(), layout.detailsX());
                        assertEquals(layout.materialWidth(), layout.detailsPanelWidth());
                    }
                }
            }
        }
    }

    @Test void selectedHeaderTabIsRaisedInsideTheRecessedNavigationWell() throws ReflectiveOperationException {
        var minecraft = minecraftWithFont();
        try (var games = mockStatic(Minecraft.class);
             var themes = mockStatic(CraftingUiTheme.class, CALLS_REAL_METHODS)) {
            games.when(Minecraft::getInstance).thenReturn(minecraft);
            themes.when(CraftingUiTheme::current).thenReturn(CraftingUiTheme.QUARTZ);
            var nav = ControlCenterChrome.layoutHeaderNav(40, 12, 580);
            int x = nav.tabX(1), y = nav.tabY(), right = x + nav.tabW();
            var tab = new ControlCenterChrome.NavTabButton(x, y, nav.tabW(), 20, Component.literal("Monitor"),
                    true, () -> 1, null, button -> {});

            // 原生监控与缩放工作区必须绘制同一套凹槽和直角页签。
            for (GuiGraphics graphics : List.of(mock(GuiGraphics.class), mock(PlanGraphics.class))) {
                ControlCenterChrome.drawHeaderNav(graphics, nav, 12, true);
                tab.render(graphics, -1, -1, 0);

                verify(graphics).fill(nav.wellX(), nav.wellY(), nav.wellX() + nav.wellW(), nav.wellY() + 1,
                        PlanUiDraw.darken(Color.BACKGROUND.value(), 0.36f));
                verify(graphics).fill(x, y, right, y + 1, Color.ACTIVE_BORDER.value());
                verify(graphics).fill(x + 1, y + 1, right - 1, y + 2, 0x70FFFFFF);
                verify(graphics).fill(x + 1, y + 18, right - 1, y + 19, 0x28000000);
            }
        }
    }

    @Test void workspaceHoverStaysInsideTheTabWithoutPaintingAnExtendedUnderline() throws ReflectiveOperationException {
        var minecraft = minecraftWithFont();
        try (var games = mockStatic(Minecraft.class);
             var themes = mockStatic(CraftingUiTheme.class, CALLS_REAL_METHODS)) {
            games.when(Minecraft::getInstance).thenReturn(minecraft);
            themes.when(CraftingUiTheme::current).thenReturn(CraftingUiTheme.QUARTZ);
            var nav = ControlCenterChrome.centerHeader(40, 12, 580);
            int x = nav.tabX(0), y = nav.tabY(), right = x + nav.tabW();
            var tab = new ControlCenterChrome.NavTabButton(x, y, nav.tabW(), 20, Component.literal("Plans"),
                    false, null, null, button -> {});
            var graphics = mock(PlanGraphics.class);

            tab.render(graphics, x + 1, y + 1, 0);

            verify(graphics).fill(x, y, right, y + 20, PlanUiDraw.withAlpha(Color.HOVER.value(), 0xC8));
            for (var call : mockingDetails(graphics).getInvocations()) {
                if (!call.getMethod().getName().equals("fill")) continue;
                assertTrue((int) call.getArgument(0) >= x);
                assertTrue((int) call.getArgument(1) >= y);
                assertTrue((int) call.getArgument(2) <= right);
                assertTrue((int) call.getArgument(3) <= y + 20);
            }
        }
    }

    @Test void headerToolIconsKeepTheirRenderingAndActionsAcrossThemesAndCanvases() {
        for (CraftingUiTheme theme : List.of(CraftingUiTheme.CLASSIC, CraftingUiTheme.QUARTZ)) {
            try (var themes = mockStatic(CraftingUiTheme.class, CALLS_REAL_METHODS)) {
                themes.when(CraftingUiTheme::current).thenReturn(theme);
                for (GuiGraphics graphics : List.of(mock(GuiGraphics.class), mock(PlanGraphics.class))) {
                    var icon = mock(PlanControlIcon.class);
                    var action = mock(Runnable.class);
                    var button = new ControlCenterChrome.FlatButton(30, 20, 18, 18,
                            Component.literal("Return"), pressed -> action.run()).tool(icon);

                    button.render(graphics, -1, -1, 0);
                    verify(icon).paint(graphics, 39, 29, 11, Color.MUTED.value());
                    verifyNoInteractions(graphics);
                    button.onPress();
                    verify(action).run();

                    button.render(graphics, 31, 21, 0);
                    verify(icon).paint(graphics, 39, 29, 11, Color.ACCENT.value());
                    verify(graphics).fill(30, 20, 48, 38, Color.HOVER.value());

                    button.active = false;
                    button.render(graphics, -1, -1, 0);
                    verify(icon).paint(graphics, 39, 29, 11, Color.DISABLED.value());
                }
            }
        }
    }

    @Test void bothCancellationButtonsStayAdjacentInTheFooter() throws ReflectiveOperationException {
        var minecraft = minecraftWithFont();
        try (var games = mockStatic(Minecraft.class)) {
            games.when(Minecraft::getInstance).thenReturn(minecraft);
            for (int width : new int[]{320, 640, 854, 960}) {
                var layout = MonitorLayout.forViewport(width, 360, true);
                int x = layout.mainLeft(width), y = layout.mainTop(360);
                var widgets = new ArrayList<AbstractWidget>();
                var panel = new MonitorPanel(layout, x, y, width, 360, widgets::add,
                        id -> {}, row -> {}, null, true, callbacks());
                var selected = panel.cancelSelectedButton();
                var all = panel.cancelAllNativeButton();
                assertNotNull(all);
                assertEquals(y + layout.footerY(), selected.getY());
                assertEquals(selected.getY(), all.getY());
                assertEquals(selected.getHeight(), all.getHeight());
                assertEquals(layout.detailsWidth() == 0 ? 3 : 5, all.getX() - selected.getX() - selected.getWidth());
                for (var widget : widgets) {
                    if (widget.getY() == selected.getY()) {
                        assertTrue(widget.getX() >= x && widget.getX() + widget.getWidth() <= x + layout.width());
                    }
                }
            }
        }
    }

    @Test void materialGridKeepsEmptySlotsUnpaintedAndDrawsDividersToTheBottom() throws ReflectiveOperationException {
        var minecraft = minecraftWithFont();
        try (var games = mockStatic(Minecraft.class);
             var themes = mockStatic(CraftingUiTheme.class, CALLS_REAL_METHODS)) {
            games.when(Minecraft::getInstance).thenReturn(minecraft);
            themes.when(CraftingUiTheme::current).thenReturn(CraftingUiTheme.QUARTZ);
            var layout = MonitorLayout.forViewport(960, 480, true);
            int x = layout.mainLeft(960);
            int y = layout.mainTop(480);
            var panel = new MonitorPanel(layout, x, y, 960, 480, widget -> {},
                    id -> {}, row -> {}, null, true, callbacks());

            var cell = mock(MonitorMaterialCell.class);
            when(cell.style()).thenReturn(MonitorCellStyle.RUNNING);
            for (var cells : List.of(List.<MonitorMaterialCell>of(), List.of(cell))) {
                var graphics = mock(GuiGraphics.class);
                panel.updateSelection(new Object(), null, null, List::of, cells, false, false, false);
                panel.renderMaterialGrid(graphics, -1, -1, 0);

                int left = x + layout.gridX();
                int top = y + layout.gridY();
                int bottom = top + layout.gridScrollbarHeight();
                int color = PlanUiDraw.blend(CraftingUiColors.GRID_LINE.argb(), Color.BORDER.value(), 0.28f);
                verify(graphics).renderOutline(left - 1, top - 1, layout.gridWidth() + 2, bottom - top + 2, color);
                int secondColumn = x + layout.cellX(1);
                verify(graphics).fill(secondColumn - 1, top, secondColumn, bottom, color);
                int lastRow = y + layout.cellY((layout.rows() - 1) * MonitorLayout.COLUMNS);
                verify(graphics).fill(left, lastRow - 1, left + layout.cellWidth(), lastRow, color);
                verify(graphics, never()).fill(eq(secondColumn), eq(top),
                        eq(secondColumn + layout.cellWidth()), eq(top + layout.cellHeight(1)), anyInt());
            }
        }
    }

    @Test void stepsOnlyExpandWhenTheActualPanelHasRoom() {
        assertEquals(0, MonitorLayout.forViewport(640, 360, true).detailsWidth());
        assertTrue(MonitorLayout.forViewport(640, 360, false).detailsWidth() > 0);
        assertEquals(0, MonitorLayout.forViewport(701, 360, true).detailsWidth());
        assertTrue(MonitorLayout.forViewport(702, 360, true).detailsWidth() > 0);
    }

    @Test void shorterWindowsScrollToMaterialsThatFitWithoutScrollingOnTallWindows() {
        var shortLayout = MonitorLayout.forViewport(854, 240, true);
        var tallLayout = MonitorLayout.forViewport(854, 480, true);
        assertEquals(3, shortLayout.rows());
        assertEquals(8, tallLayout.rows());
        assertEquals(0, shortLayout.maxGridOffset(9));
        assertEquals(1, shortLayout.maxGridOffset(10));
        assertEquals(2, shortLayout.maxGridOffset(15));
        assertEquals(0, tallLayout.maxGridOffset(24));
        assertEquals(1, tallLayout.maxGridOffset(25));
    }

    @Test void compactOverviewShowsStatusBadgesAndReservesSpaceForElapsedTime() throws ReflectiveOperationException {
        var minecraft = minecraftWithFont();
        var snapshot = new CraftProgressSnapshot(UUID.randomUUID(), 1, CraftProgressSnapshot.Result.WAITING,
                CraftProgressSnapshot.Reason.WAITING_MATERIALS, 0, 2, 0, null, List.of(),
                new CraftOutputProgress(0, 64), new CraftProgressTiming(64_000, 2_000));
        var execution = new MonitorExecution(new ItemStack(Items.IRON_INGOT), snapshot, CraftMaterialView.EMPTY);
        var task = execution.taskView();
        var font = minecraft.font;
        String progress = task.progress().getString();
        String status = MonitorDiagnostics.category(task.diagnosis()).getString();
        String timing = MonitorDiagnostics.timingLabel(snapshot).getString();
        String elapsed = MonitorDiagnostics.elapsedLabel(64_000).getString();
        String source = Component.translatable("rsi.monitor.tag.rsi").getString();
        String separator = " \u00b7 ";
        when(font.width(progress)).thenReturn(47);
        when(font.width(status)).thenReturn(33);
        when(font.width(timing)).thenReturn(125);
        when(font.width(elapsed)).thenReturn(58);
        when(font.width(source)).thenReturn(18);
        when(font.width(separator)).thenReturn(8);
        when(font.width(any(Component.class))).thenReturn(44);

        try (var games = mockStatic(Minecraft.class)) {
            games.when(Minecraft::getInstance).thenReturn(minecraft);
            for (int width : new int[]{320, 960}) {
                var layout = MonitorLayout.forViewport(width, 360, true);
                int x = layout.mainLeft(width), y = layout.mainTop(360);
                var panel = new MonitorPanel(layout, x, y, width, 360, widget -> {},
                        id -> {}, row -> {}, null, true, callbacks());
                panel.updateTasks(List.of(task), task.id(), true);
                panel.updateSelection(execution, task.id(), execution, List::of, List.of(), true, false, false);
                var graphics = mock(GuiGraphics.class);

                int ox = x + layout.overviewX(), oy = y + layout.overviewY();
                int left = ox + 7, right = ox + layout.overviewWidth() - 7;
                assertEquals(32, layout.overviewHeight());
                panel.renderOverviewContent(graphics, font, ox, oy, layout.overviewWidth(), layout.overviewHeight());

                int badgeY = PlanUiDraw.textCenterY(font, oy + 3, 12);
                int sourceLeft = right - 26;
                int statusLeft = sourceLeft - 4 - 41;
                verify(graphics).drawString(font, source, sourceLeft + 4, badgeY, Color.MUTED.value(), false);
                verify(graphics).drawString(font, status, statusLeft + 4, badgeY,
                        MonitorTaskList.statusTextColor(task.diagnosis()), false);
                verify(graphics).drawString(font, progress + separator + (width == 320 ? elapsed : timing),
                        left + 23, oy + 18, Color.MUTED.value(), false);
                verify(graphics).drawString(eq(font), any(Component.class), eq(left + 23), eq(badgeY),
                        eq(Color.TEXT.value()), eq(false));
            }
        }
    }

    @Test void nativeOverviewKeepsTheClockWhenTheElapsedLabelIsTooWide() throws ReflectiveOperationException {
        var minecraft = minecraftWithFont();
        var font = minecraft.font;
        var elapsed = MonitorDiagnostics.elapsedLabel(47_000);
        String separator = " \u00b7 ";
        when(font.width("x384 98%")).thenReturn(63);
        when(font.width(elapsed.getString())).thenReturn(90);
        when(font.width("00:47")).thenReturn(29);
        when(font.width(separator)).thenReturn(8);
        var task = new MonitorTaskView(UUID.randomUUID(), Component.literal("Oak Planks"), Component.literal("x384 98%"),
                MonitorDiagnostics.Kind.RUNNING, 0.98f, (g, x, y) -> {}, (f, g, x, y) -> {}, () -> elapsed);

        try (var games = mockStatic(Minecraft.class)) {
            games.when(Minecraft::getInstance).thenReturn(minecraft);
            var layout = MonitorLayout.forViewport(320, 240, true);
            var panel = new MonitorPanel(layout, 0, 0, 320, 240, widget -> {},
                    id -> {}, row -> {}, null, true, callbacks());
            panel.updateTasks(List.of(task), task.id(), true);
            var graphics = mock(GuiGraphics.class);
            panel.renderOverviewContent(graphics, font, 0, 0, layout.overviewWidth(), layout.overviewHeight());
            verify(graphics).drawString(font, "x384 98%" + separator + "00:47", 30, 18,
                    Color.MUTED.value(), false);
        }
    }

    @Test void compactTimingDropsIdleBeforeElapsedAndKeepsTotalForFinishedTasks() {
        var font = mock(Font.class);
        var timing = new CraftProgressTiming(64_000, 2_000);
        var running = new CraftProgressSnapshot(UUID.randomUUID(), 1, CraftProgressSnapshot.Result.RUNNING,
                CraftProgressSnapshot.Reason.NONE, 0, 1, 1, null, List.of(), null, timing);
        var finished = new CraftProgressSnapshot(running.craftId(), 2, CraftProgressSnapshot.Result.SUCCEEDED,
                CraftProgressSnapshot.Reason.NONE, 1, 1, 0, null, List.of(), null, timing);
        var full = MonitorDiagnostics.timingLabel(running).getString();
        var elapsed = Component.translatable("rsi.monitor.overview_elapsed", "01:04").getString();
        var total = Component.translatable("rsi.monitor.overview_total_time", "01:04").getString();
        when(font.width(full)).thenReturn(120);
        when(font.width(MonitorDiagnostics.timingLabel(finished).getString())).thenReturn(95);
        when(font.width(elapsed)).thenReturn(60);
        when(font.width(total)).thenReturn(50);

        assertEquals(full, MonitorDiagnostics.fitTimingLabel(font, running, 120));
        assertEquals(elapsed, MonitorDiagnostics.fitTimingLabel(font, running, 65));
        assertEquals(total, MonitorDiagnostics.fitTimingLabel(font, finished, 65));
        assertEquals("01:04", MonitorDiagnostics.fitTimingLabel(font, running, 40));
    }

    private static Minecraft minecraftWithFont() throws ReflectiveOperationException {
        var minecraft = mock(Minecraft.class);
        var fontField = Minecraft.class.getDeclaredField("font");
        fontField.setAccessible(true);
        var font = mock(Font.class);
        when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> call.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> call.getArgument(0));
        fontField.set(minecraft, font);
        return minecraft;
    }

    private static MonitorPanel.Callbacks callbacks() {
        Runnable action = () -> {};
        return new MonitorPanel.Callbacks(action, () -> true, () -> 0, () -> false,
                action, () -> 0, () -> false, action, action, action, action, action, () -> 0);
    }

    private static byte[] bytecode(String name) throws IOException {
        try (var stream = SharedMonitorContractTest.class.getResourceAsStream("/" + name + ".class")) {
            assertNotNull(stream, name);
            return stream.readAllBytes();
        }
    }
}
