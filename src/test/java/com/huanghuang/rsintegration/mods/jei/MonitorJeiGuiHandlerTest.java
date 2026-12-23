package com.huanghuang.rsintegration.mods.jei;

import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.client.gui.style.CraftingPanelBounds;
import com.huanghuang.rsintegration.crafting.monitor.MonitorLayout;
import com.huanghuang.rsintegration.crafting.monitor.MonitorTaskList;
import com.huanghuang.rsintegration.machine.client.MachineFavoritesClient;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import com.refinedmods.refinedstorage.screen.widget.sidebutton.SideButton;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.gui.handlers.IGuiProperties;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MonitorJeiGuiHandlerTest extends BootstrapTest {
    @Test
    void uninitializedMonitorDoesNotPublishZeroDimensionsAndRecoversAfterInit() {
        CraftingMonitorScreen screen = mock(CraftingMonitorScreen.class);
        mainPanel(screen, 0, 0, 340, 201);
        MonitorJeiGuiHandler handler = new MonitorJeiGuiHandler();
        assertNull(handler.apply(screen));

        screen.width = 640;
        screen.height = 360;
        mainPanel(screen, 184, 79, 340, 201);
        assertBounds(handler.apply(screen), 184, 79, 340, 201);
        assertEquals(640, handler.apply(screen).getScreenWidth());
    }

    @Test
    void gridReservesBothNavigationAndIngredientSpaceWhileHubMoves() {
        GridScreen screen = mock(GridScreen.class);
        screen.width = 640;
        screen.height = 342;
        when(screen.getGuiLeft()).thenReturn(207);
        when(screen.getGuiTop()).thenReturn(30);
        when(screen.getXSize()).thenReturn(227);
        when(screen.getYSize()).thenReturn(279);
        try (var dock = mockStatic(MachineFavoritesClient.class)) {
            dock.when(() -> MachineFavoritesClient.hubBounds(screen)).thenReturn(
                    new UiRect(438, 15, 199, 318), new UiRect(4, 2, 199, 318), UiRect.EMPTY);
            assertBounds(RSJeiOptionalHooks.gridProperties(screen), 207, 15, 430, 318);
            assertBounds(RSJeiOptionalHooks.gridProperties(screen), 4, 2, 430, 318);
            assertBounds(RSJeiOptionalHooks.gridProperties(screen), 207, 30, 227, 279);
        }
    }

    @Test
    void optionalRsRegistrationIncludesTheMonitor() {
        IGuiHandlerRegistration registration = mock(IGuiHandlerRegistration.class);
        RSJeiOptionalHooks.registerGridGuiHandler(registration);
        verify(registration).addGuiScreenHandler(eq(GridScreen.class), any());
        verify(registration).addGuiScreenHandler(eq(CraftingMonitorScreen.class), isA(MonitorJeiGuiHandler.class));
        verify(registration, never()).addGuiContainerHandler(eq(CraftingMonitorScreen.class), any());
    }

    @Test
    void guiBoundsStartAtTaskRailSoBookmarksHaveAFullHeightColumnAfterResize() {
        CraftingMonitorScreen screen = mock(CraftingMonitorScreen.class);
        screen.width = 640;
        screen.height = 360;
        mainPanel(screen, 142, 34, 400, 201);
        MonitorTaskList tasks = new MonitorTaskList(52, 34, 86, 201, id -> {}, widget -> {});
        doReturn(List.of(tasks)).when(screen).children();
        SideButton visible = button(545, 40, 18, 18);
        SideButton hidden = button(590, 300, 18, 18);
        hidden.visible = false;
        when(screen.getSideButtons()).thenReturn(List.of(visible, hidden));
        MonitorJeiGuiHandler handler = new MonitorJeiGuiHandler();

        IGuiProperties properties = handler.apply(screen);
        assertBounds(properties, 52, 34, 511, 201);
        assertEquals(640, properties.getScreenWidth());
        assertEquals(360, properties.getScreenHeight());
        assertEquals(screen.getClass(), properties.getScreenClass());

        tasks.setX(100);
        tasks.setY(80);
        tasks.setWidth(96);
        screen.width = 854;
        screen.height = 480;
        mainPanel(screen, 200, 80, 476, 231);
        when(visible.getX()).thenReturn(680);
        when(visible.getY()).thenReturn(86);
        properties = handler.apply(screen);
        assertBounds(properties, 100, 80, 598, 231);
        assertEquals(854, properties.getScreenWidth());
        assertEquals(480, properties.getScreenHeight());
        tasks.visible = false;
        assertBounds(handler.apply(screen), 200, 80, 498, 231);
    }

    @Test
    void realMonitorLayoutLeavesRoomForFourJeiColumnsOnBothSidesOfTheWiredMonitor() {
        var screen = mock(CraftingMonitorScreen.class);
        var handler = new MonitorJeiGuiHandler();
        for (int width : new int[]{520, 640, 750, 854}) {
            screen.width = width;
            screen.height = 360;
            var layout = MonitorLayout.forViewport(width, screen.height, true);
            int x = layout.mainLeft(width);
            int y = layout.mainTop(screen.height);
            mainPanel(screen, x, y, layout.width(), layout.height());
            var tasks = new MonitorTaskList(x + layout.railX(), y + layout.railY(),
                    layout.railWidth(), layout.railHeight(), id -> {}, widget -> {});
            doReturn(List.of(tasks)).when(screen).children();
            int redstoneX = layout.nativeSideButtonX(width);
            var redstone = button(redstoneX, y + 6, 18, 18);
            when(screen.getSideButtons()).thenReturn(List.of(redstone));

            var area = handler.apply(screen);
            assertBounds(area, x, y, redstoneX + 18 - x, layout.height());
            // JEI 四列 72px，背景和基础边距合计每侧最多再占 26px。
            int minimumJeiWidth = 4 * 18 + 2 * (6 + 7);
            assertTrue(area.getGuiLeft() >= minimumJeiWidth);
            assertTrue(width - area.getGuiLeft() - area.getGuiXSize() >= minimumJeiWidth);
        }
    }

    @Test
    void hostedPlanUsesItsOwnPanelAndRestoresMonitorBoundsOnReturn() {
        CraftingMonitorScreen screen = mock(CraftingMonitorScreen.class,
                withSettings().extraInterfaces(PlanScreenHost.class));
        PlanScreenHost host = (PlanScreenHost) screen;
        screen.width = 640;
        screen.height = 360;
        mainPanel(screen, 142, 34, 400, 201);
        Screen page = mock(Screen.class, withSettings().extraInterfaces(CraftingPanelBounds.class));
        when(((CraftingPanelBounds) page).panelBounds()).thenReturn(new Rect2i(130, 46, 380, 268));
        when(host.rsi$planPage()).thenReturn(page);
        MonitorJeiGuiHandler handler = new MonitorJeiGuiHandler();
        assertBounds(handler.apply(screen), 130, 46, 380, 268);

        when(host.rsi$planPage()).thenReturn(mock(Screen.class));
        assertBounds(handler.apply(screen), 0, 0, 640, 360);

        when(host.rsi$planPage()).thenReturn(null);
        assertBounds(handler.apply(screen), 142, 34, 400, 201);
    }

    private static void mainPanel(CraftingMonitorScreen screen, int x, int y, int width, int height) {
        when(screen.getGuiLeft()).thenReturn(x);
        when(screen.getGuiTop()).thenReturn(y);
        when(screen.getXSize()).thenReturn(width);
        when(screen.getYSize()).thenReturn(height);
    }

    private static SideButton button(int x, int y, int width, int height) {
        SideButton button = mock(SideButton.class);
        button.visible = true;
        when(button.getX()).thenReturn(x);
        when(button.getY()).thenReturn(y);
        when(button.getWidth()).thenReturn(width);
        when(button.getHeight()).thenReturn(height);
        return button;
    }

    private static void assertBounds(IGuiProperties area, int x, int y, int width, int height) {
        assertEquals(x, area.getGuiLeft());
        assertEquals(y, area.getGuiTop());
        assertEquals(width, area.getGuiXSize());
        assertEquals(height, area.getGuiYSize());
    }
}
