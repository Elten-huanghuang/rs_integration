package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelFeatureFlag;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelClickPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelRequestPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelSyncPacket;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import com.huanghuang.rsintegration.client.ui.UiRect;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.event.ContainerScreenEvent;
import net.minecraftforge.client.event.RenderTooltipEvent;
import com.huanghuang.rsintegration.client.ClientTooltipGuard;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.GuiGraphics;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.MockedStatic;
import org.lwjgl.glfw.GLFW;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SidePanelToolTest extends BootstrapTest {
    private MockedStatic<RSSidePanelFeatureFlag> flag;
    @BeforeEach void enableForInteraction() {
        flag = mockStatic(RSSidePanelFeatureFlag.class);
        flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
    }

    @Test void reopenUsesCachedGenerationOnlyForThirtySeconds() {
        RSSidePanelClient.clearOnLogout();
        try (var packets = mockStatic(RSSidePanelRequestPacket.class)) {
            SyncHandler.openView();
            SyncHandler.onSyncReceived(new RSSidePanelSyncPacket(List.of(), List.of(), List.of(), List.of(),
                    0, true, "rs", 0, 1, 1));
            SyncHandler.setViewActive(false);
            SyncHandler.setViewActive(true);
            packets.verify(() -> RSSidePanelRequestPacket.sendResume(1));
            SyncHandler.onSyncReceived(new RSSidePanelSyncPacket(List.of(), List.of(), List.of(), List.of(),
                    RSSidePanelSyncPacket.CLOSED_SESSION, false, "", 0, 1, 2));
            SyncHandler.onSyncReceived(new RSSidePanelSyncPacket(List.of(), List.of(), List.of(), List.of(),
                    0, true, "rs", 0, 1, 3));
            SyncHandler.setViewActive(false);
            SyncHandler.expireCache(System.nanoTime() + 30_000_000_000L);
            SyncHandler.setViewActive(true);
            packets.verify(RSSidePanelRequestPacket::sendRequestSync);
            packets.verify(() -> RSSidePanelRequestPacket.sendResume(3), never());
        }
    }

    @Test void buttonsStartAtTopAndGapsDoNotTriggerActions() {
        int x = 40 + SidePanelLayout.SIDE_BTN_FLOAT_X;
        for (int i = 0; i < 5; i++) {
            int y = 10 + i * SidePanelLayout.SIDE_BTN_PITCH;
            assertTrue(SidePanelInputHandler.anyPanelContains(x, y, 40, 10, 1, false, SidePanelLayout.NORMAL));
            assertEquals(i, SidePanelInputHandler.sideButtonIndex(x, y, 40, 10));
            assertEquals(-1, SidePanelInputHandler.sideButtonIndex(x, y + SidePanelLayout.SIDE_BTN_SIZE, 40, 10));
        }
        assertFalse(SidePanelInputHandler.sideButtonContains(x, 10 + SidePanelLayout.SIDE_BTN_COLUMN_H, 40, 10));
        assertFalse(SidePanelInputHandler.anyPanelContains(x, 10, 40, 10, 5, true, SidePanelLayout.NORMAL));
    }
    @AfterEach void resetPanel() {
        if (flag != null) flag.close();
        RSSidePanelClient.clearOnLogout();
        SearchController.searchWidget = null;
        SearchController.searchChangedSinceBlur = false;
        SearchController.searchHistory.clear();
        SidePanelState.panelHidden = true;
        SidePanelState.panelVisible = SidePanelState.panelScreenBound = false;
        SidePanelState.searchText = "";
        SidePanelState.KEY_TOGGLE_PANEL = null;
        SidePanelState.gridSize = 3;
        SidePanelState.visibleRows = 5;
        SidePanelState.panelX = SidePanelState.panelY = 100;
        SidePanelState.scrollRow = SidePanelState.viewType = 0;
    }

    @Test void disabledStartupRegistersOnceThenHotToggleClosesAndCanReopen() {
        // 使用真实 Forge COMMON 配置与早期默认键，不伪造运行时开关。
        flag.close();
        flag = null;
        var config = CommentedConfig.inMemory();
        config.set("sidePanel.enableRSSidePanel", false);
        RSIntegrationConfig.COMMON_SPEC.setConfig(config);
        var host = mock(AbstractContainerScreen.class);
        var mc = client(host);
        SidePanelState.panelVisible = false;
        var modBus = mock(IEventBus.class);
        var gameBus = mock(IEventBus.class);
        var mods = mock(ModList.class);
        when(mods.isLoaded(ModIds.REFINED_STORAGE)).thenReturn(true);
        var registration = new RSSidePanelClient.Registration();
        try (var modList = mockStatic(ModList.class); var game = mockStatic(Minecraft.class);
             var browser = mockStatic(RecipeBrowserBridge.class); var packets = mockStatic(RSSidePanelRequestPacket.class)) {
            modList.when(ModList::get).thenReturn(mods);
            game.when(Minecraft::getInstance).thenReturn(mc);
            registration.registerKeys(modBus);
            registration.registerListeners(modBus, gameBus);
            var mapping = SidePanelState.KEY_TOGGLE_PANEL;
            assertNotNull(mapping);
            assertEquals(GLFW.GLFW_KEY_Y, mapping.getDefaultKey().getValue());
            int listeners = mockingDetails(gameBus).getInvocations().size();
            assertTrue(listeners > 0);
            registration.registerListeners(modBus, gameBus);
            assertSame(mapping, SidePanelState.KEY_TOGGLE_PANEL);
            assertEquals(1, mockingDetails(modBus).getInvocations().size());
            assertEquals(listeners, mockingDetails(gameBus).getInvocations().size());

            assertFalse(toggle(host).isCanceled());
            packets.verifyNoInteractions();
            RSIntegrationConfig.ENABLE_RS_SIDE_PANEL.set(true);
            assertTrue(toggle(host).isCanceled());
            assertTrue(SidePanelState.panelVisible);
            packets.verify(RSSidePanelRequestPacket::sendRequestSync);
            RSIntegrationConfig.ENABLE_RS_SIDE_PANEL.set(false);
            assertFalse(press(host, gx(), gy(), 0).isCanceled());
            var tick = new TickEvent.ClientTickEvent(TickEvent.Phase.END);
            RSSidePanelClient.onClientTick(tick);
            RSSidePanelClient.onClientTick(tick);
            assertFalse(SidePanelState.panelVisible);
            packets.verify(RSSidePanelRequestPacket::sendCloseRequest, times(1));
            RSIntegrationConfig.ENABLE_RS_SIDE_PANEL.set(true);
            assertTrue(toggle(host).isCanceled());
            packets.verify(RSSidePanelRequestPacket::sendRequestSync, times(2));
            // 下一用例不继承此订阅。
            RSIntegrationConfig.ENABLE_RS_SIDE_PANEL.set(false);
            RSSidePanelClient.onClientTick(tick);
        } finally {
            RSIntegrationConfig.COMMON_SPEC.setConfig(null);
        }
    }

    @Test void toggleOnlyOwnsHostWhenNotTypingAndRepeatsDoNotRetoggle() {
        var host = mock(AbstractContainerScreen.class);
        var nonHost = mock(Screen.class);
        var mapping = mock(KeyMapping.class);
        SidePanelState.KEY_TOGGLE_PANEL = mapping;
        SidePanelState.panelHidden = false;
        when(mapping.isActiveAndMatches(InputConstants.getKey(GLFW.GLFW_KEY_Y, 0))).thenReturn(true);
        try (var packets = mockStatic(RSSidePanelRequestPacket.class);
             var browser = mockStatic(RecipeBrowserBridge.class)) {
            assertFalse(toggle(nonHost).isCanceled());
            browser.when(RecipeBrowserBridge::hasSearchFocus).thenReturn(true);
            assertFalse(toggle(host).isCanceled());
            browser.when(RecipeBrowserBridge::hasSearchFocus).thenReturn(false);
            var box = mock(EditBox.class);
            when(box.isFocused()).thenReturn(true);
            when(box.isVisible()).thenReturn(true);
            when(host.getFocused()).thenReturn(box);
            assertFalse(toggle(host).isCanceled());
            when(host.getFocused()).thenReturn(null);
            assertTrue(toggle(host).isCanceled());
            assertTrue(toggle(host).isCanceled());
            assertTrue(SidePanelState.panelVisible);
            packets.verify(RSSidePanelRequestPacket::sendRequestSync, times(1));
            var up = new ScreenEvent.KeyReleased.Pre(host, GLFW.GLFW_KEY_Y, 0, 0) {
                @Override public boolean isCancelable() { return true; }
            };
            RSSidePanelClient.onScreenKeyReleased(up);
            assertTrue(up.isCanceled());
            assertTrue(toggle(host).isCanceled());
            assertFalse(SidePanelState.panelVisible);
            packets.verify(RSSidePanelRequestPacket::sendCloseRequest);
        }
    }

    @Test void mouseCaptureFollowsPressedButtonAcrossBoundsButNotAcrossScreens() {
        var host = mock(AbstractContainerScreen.class);
        var nonHost = mock(Screen.class);
        var mc = client(host);
        var search = mock(EditBox.class);
        SearchController.searchWidget = search;
        SearchController.searchFocused = true;
        when(search.getValue()).thenReturn("铁");
        try (var game = mockStatic(Minecraft.class); var packets = mockStatic(RSSidePanelClickPacket.class)) {
            game.when(Minecraft::getInstance).thenReturn(mc);
            assertFalse(press(host, -10, -10, 0).isCanceled());
            assertFalse(SearchController.searchFocused);
            verify(search).setFocused(false);
            assertFalse(drag(host, gx(), gy(), 0).isCanceled());
            assertFalse(release(host, gx(), gy(), 0).isCanceled());
            assertFalse(press(nonHost, gx(), gy(), 2).isCanceled());
            assertTrue(press(host, gx(), gy(), 2).isCanceled());
            assertFalse(release(host, gx(), gy(), 1).isCanceled());
            assertTrue(drag(host, -10, -10, 2).isCanceled());
            assertTrue(release(host, -10, -10, 2).isCanceled());
            assertFalse(release(host, gx(), gy(), 2).isCanceled());
            assertTrue(press(host, gx(), gy(), 2).isCanceled());
            RSSidePanelClient.onScreenClosing(new ScreenEvent.Closing(host));
            assertFalse(release(host, gx(), gy(), 2).isCanceled());
            packets.verifyNoInteractions();
        }
    }

    @Test void gridRightClickUsesPhysicalHalfStackAndDepositWaitsForServerCursor() {
        var host = mock(AbstractContainerScreen.class);
        var mc = client(host);
        var id = UUID.randomUUID();
        var stock = new PanelStack(id, new ItemStack(Items.IRON_INGOT, 10000), 0, true);
        SidePanelState.dataModel.fullSync(List.of(stock), 1, true, "RS");
        var held = new ItemStack(Items.GOLD_INGOT, 8);
        try (var game = mockStatic(Minecraft.class); var keys = mockStatic(Screen.class);
             var sync = mockStatic(SyncHandler.class); var packets = mockStatic(RSSidePanelClickPacket.class)) {
            game.when(Minecraft::getInstance).thenReturn(mc);
            when(mc.player.containerMenu.getCarried()).thenReturn(ItemStack.EMPTY);
            sync.when(SyncHandler::appliedGeneration).thenReturn(37L);
            packets.when(() -> RSSidePanelClickPacket.plannedExtraction(anyByte(), anyInt(), anyInt())).thenCallRealMethod();
            packets.when(() -> RSSidePanelClickPacket.sendClick(RSSidePanelClickPacket.ACTION_EXTRACT_STACK,
                    false, id, 37L)).thenReturn(1L);
            assertTrue(press(host, gx(), gy(), 1).isCanceled());
            assertTrue(release(host, gx(), gy(), 1).isCanceled());
            packets.verify(() -> RSSidePanelClickPacket.sendClick(eq(RSSidePanelClickPacket.ACTION_EXTRACT_STACK),
                    eq(false), eq(id), eq(37L)));
            assertEquals(9968, SidePanelState.dataModel.getById(id).getCount());
            keys.when(Screen::hasControlDown).thenReturn(true);
            assertTrue(press(host, gx(), gy(), 0).isCanceled());
            assertTrue(SidePanelState.gridDragging);
            sync.when(SyncHandler::appliedGeneration).thenReturn(38L);
            assertTrue(release(host, gx(), gy(), 0).isCanceled());
            assertFalse(SidePanelState.gridDragging);
            assertEquals(9968, SidePanelState.dataModel.getById(id).getCount());
            when(mc.player.containerMenu.getCarried()).thenReturn(held);
            assertTrue(press(host, gx(), gy(), 0).isCanceled());
            packets.verify(() -> RSSidePanelClickPacket.sendInsert(held, false, 38L));
            assertFalse(SidePanelState.gridDragging);
            assertEquals(8, held.getCount());
            verify(mc.player.containerMenu, never()).setCarried(any());
            assertTrue(release(host, gx(), gy(), 0).isCanceled());
            sync.when(SyncHandler::appliedGeneration).thenReturn(0L);
            assertTrue(press(host, gx(), gy(), 0).isCanceled());
            packets.verify(() -> RSSidePanelClickPacket.sendInsert(any(), anyBoolean(), eq(0L)), never());
        }
    }

    @Test void dragLimitRejectsWholeGestureWithoutAPacketOrLocalDeduction() {
        var host = mock(AbstractContainerScreen.class);
        var mc = client(host);
        List<PanelStack> rows = new ArrayList<>();
        int limit = RSSidePanelClickPacket.MAX_DRAG_ITEMS;
        for (int i = 0; i <= limit; i++)
            rows.add(new PanelStack(UUID.randomUUID(), new ItemStack(Items.IRON_INGOT, 2), i, false));
        var ids = rows.stream().map(PanelStack::getId).toList();
        SidePanelState.dataModel.fullSync(rows, rows.size(), true, "RS");
        try (var game = mockStatic(Minecraft.class); var keys = mockStatic(Screen.class);
             var sync = mockStatic(SyncHandler.class); var wire = mockStatic(PacketRegistrar.class)) {
            game.when(Minecraft::getInstance).thenReturn(mc);
            keys.when(Screen::hasControlDown).thenReturn(true);
            when(mc.player.containerMenu.getCarried()).thenReturn(ItemStack.EMPTY);
            sync.when(SyncHandler::appliedGeneration).thenReturn(37L);
            assertTrue(press(host, gx(), gy(), 0).isCanceled());
            SidePanelState.gridDragKeys.addAll(ids);
            assertTrue(release(host, gx(), gy(), 0).isCanceled());
            assertFalse(SidePanelState.gridDragging);
            verify(mc.player).displayClientMessage(argThat(message -> message != null
                    && message.getContents() instanceof TranslatableContents tr
                    && tr.getKey().equals("rsi.side_panel.drag_too_many")), eq(true));
            wire.verifyNoInteractions();
            assertTrue(ids.stream().allMatch(id -> SidePanelState.dataModel.getById(id).getCount() == 2));

            assertTrue(press(host, gx(), gy(), 0).isCanceled());
            SidePanelState.gridDragKeys.clear();
            SidePanelState.gridDragKeys.addAll(ids.subList(0, limit));
            assertTrue(release(host, gx(), gy(), 0).isCanceled());
            wire.verify(() -> PacketRegistrar.sendToServer(any(RSSidePanelClickPacket.class)));
            assertTrue(ids.subList(0, limit).stream()
                    .allMatch(id -> SidePanelState.dataModel.getById(id).getCount() == 1));
            assertEquals(2, SidePanelState.dataModel.getById(ids.get(limit)).getCount());
            // 无效操作号即使被别的交互入口传入，也不能对服务端未接受的操作做本地扣减。
            var untouched = ids.get(limit);
            SidePanelState.dataModel.predictExtraction(0, untouched, 2, 0);
            SidePanelState.dataModel.predictDistribution(-1L, List.of(untouched), 0);
            assertEquals(2, SidePanelState.dataModel.getById(untouched).getCount());
        }
    }

    @Test void machineIconUsesRegistryKeyRatherThanNbtIdentity() {
        var host = mock(AbstractContainerScreen.class);
        var mc = client(host);
        var machine = new ItemStack(Items.FURNACE);
        machine.setHoverName(Component.literal("一号熔炉"));
        var stock = spy(new PanelStack(UUID.randomUUID(), machine, 0, false));
        doReturn("minecraft:furnace").when(stock).getRegistryId();
        doReturn("minecraft:furnace|display={Name=一号熔炉}").when(stock).searchKey();
        SidePanelState.dataModel.fullSync(List.of(stock), 1, true, "RS");
        var bound = mock(BindingCache.class);
        var icon = SidePanelLayout.machineIcon(gx() - 4, gy() - 4);
        try (var game = mockStatic(Minecraft.class); var keys = mockStatic(Screen.class);
             var sync = mockStatic(SyncHandler.class); var bindings = mockStatic(BindingCache.class);
             var packets = mockStatic(RSSidePanelClickPacket.class)) {
            game.when(Minecraft::getInstance).thenReturn(mc);
            when(mc.player.containerMenu.getCarried()).thenReturn(ItemStack.EMPTY);
            sync.when(SyncHandler::appliedGeneration).thenReturn(37L);
            bindings.when(BindingCache::getInstance).thenReturn(bound);
            assertTrue(press(host, icon.x(), icon.y(), 0).isCanceled());
            verify(bound).getBinding("minecraft:furnace");
        }
    }

    @Test void craftFlagDoesNotHideStockAndTooltipUsesExactProjectedQuantity() {
        var entry = new PanelStack(UUID.randomUUID(), new ItemStack(Items.IRON_INGOT, 1234), 0, true);
        for (int amount : List.of(1234, 1, 0)) {
            var stock = entry.withQuantity(amount, 1, true);
            assertEquals(amount == 1234 ? "1.2K" : Integer.toString(amount), SidePanelRenderer.slotQuantity(stock));
            List<Component> tooltip = new ArrayList<>();
            SidePanelRenderer.appendStorageTooltip(tooltip, stock);
            assertArrayEquals(new Object[]{amount}, ((TranslatableContents) tooltip.get(0).getContents()).getArgs());
            assertEquals("gui.refinedstorage.grid.craft", ((TranslatableContents) tooltip.get(1).getContents()).getKey());
        }
    }

    @Test void compactAndFoldedFootprintsShareVisibleAndClickableGuiCoordinates() {
        SidePanelState.gridSize = 1;
        var grid = SidePanelState.grid();
        assertEquals(4, grid.columns());
        assertEquals(103, grid.width());
        assertEquals(9, SidePanelLayout.grid(3).columns());
        assertEquals(193, SidePanelLayout.grid(2).width());
        SidePanelState.visibleRows = SidePanelState.gridSizeToRows(240);
        assertEquals(2, SidePanelState.visibleRows);
        SidePanelState.panelHidden = true;
        SidePanelState.panelX = SidePanelState.panelY = 500;
        SidePanelState.clampPanelToScreen(320, 240);
        assertEquals(268, SidePanelState.panelX);
        assertEquals(222, SidePanelState.panelY);
        assertTrue(SidePanelState.anyPanelContains(319, 239));
        assertFalse(SidePanelState.anyPanelContains(267, 239));
        SidePanelState.panelHidden = false;
        SidePanelState.clampPanelToScreen(320, 240);
        int x = SidePanelState.panelX, y = SidePanelState.panelY;
        assertEquals(217, x);
        assertEquals(140, y);
        assertFalse(SidePanelState.anyPanelContains(x - 18, y + 18)); // 透明按钮间隙透传
        assertTrue(grid.filter(x, y, 0).y() >= grid.search(x, y).bottom());
        for (int i = 0; i < 3; i++) {
            var button = grid.filter(x, y, i);
            assertTrue(button.w() >= 24 && button.right() <= 320);
            assertTrue(button.bottom() < grid.items(x, y, 2).y());
            assertNotNull(SidePanelRenderer.compactTooltip(false, grid, x, y, button.x(), button.y()));
            if (i > 0) assertTrue(button.x() > grid.filter(x, y, i - 1).right());
        }
        assertTrue(grid.scrollTrack(x, y, 2).x() >= grid.items(x, y, 2).right());
        assertTrue(grid.scrollTrack(x, y, 2).right() <= 320);
    }

    @Test void magnetCapturesHalfASlotAwayAndReleasesBeyondOneSlot() {
        var dock = new SidePanelDock();
        var container = new UiRect(160, 40, 176, 166);
        assertEquals(106, dock.place(95, 65, 52, 18, 640, 360, container).x());
        assertEquals(106, dock.place(86, 65, 52, 18, 640, 360, container).x());
        assertEquals(85, dock.place(85, 65, 52, 18, 640, 360, container).x());
        assertEquals(103, dock.place(103, 260, 52, 18, 640, 360, container).x());
        assertEquals(338, dock.place(334, 65, 123, 100, 640, 360, container).x());
        assertEquals(208, dock.place(160, 211, 52, 18, 640, 360, container).y());
        assertEquals(20, dock.place(160, 17, 52, 18, 640, 360, container).y());
        assertEquals(0, dock.place(5, 260, 52, 18, 640, 360, container).x());
        assertEquals(0, dock.place(10, 260, 52, 18, 640, 360, container).x());
        assertEquals(21, dock.place(21, 260, 52, 18, 640, 360, container).x());
        dock.reset();
        assertEquals(0, dock.place(8, 260, 52, 18, 640, 360, container).x());
    }

    @Test void forgeTitleDragKeepsGrabOffsetSavesPositionAndDoesNotExpandAfterRoundTrip() {
        var host = mock(AbstractContainerScreen.class);
        var mc = client(host);
        var window = mock(Window.class);
        when(mc.getWindow()).thenReturn(window);
        when(window.getGuiScaledWidth()).thenReturn(320);
        when(window.getGuiScaledHeight()).thenReturn(240);
        when(host.getGuiLeft()).thenReturn(160);
        when(host.getGuiTop()).thenReturn(40);
        when(host.getXSize()).thenReturn(120);
        when(host.getYSize()).thenReturn(166);
        SidePanelState.panelX = 80;
        SidePanelState.panelY = 65;
        SidePanelState.panelHidden = true;
        RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
        try (var game = mockStatic(Minecraft.class); var requests = mockStatic(RSSidePanelRequestPacket.class)) {
            game.when(Minecraft::getInstance).thenReturn(mc);
            assertTrue(press(host, 84, 71, 0).isCanceled());
            assertTrue(drag(host, 87, 71, 0).isCanceled());
            assertEquals(83, SidePanelState.panelX);
            assertTrue(drag(host, 107, 71, 0).isCanceled());
            assertEquals(106, SidePanelState.panelX);
            assertTrue(drag(host, 84, 71, 0).isCanceled());
            assertTrue(release(host, 84, 71, 0).isCanceled());
            assertTrue(SidePanelState.panelHidden);
            requests.verifyNoInteractions();
            assertTrue(press(host, 84, 71, 0).isCanceled());
            assertTrue(drag(host, 319, 239, 0).isCanceled());
            assertTrue(release(host, 319, 239, 0).isCanceled());
            assertEquals(268, RSIntegrationConfig.RS_SIDE_PANEL_X.get().intValue());
            assertEquals(222, RSIntegrationConfig.RS_SIDE_PANEL_Y.get().intValue());
            SidePanelState.searchText = "铁";
            assertTrue(press(host, 270, 225, 0).isCanceled());
            assertTrue(release(host, 270, 225, 0).isCanceled());
            assertFalse(SidePanelState.panelHidden);
            assertEquals("铁", SidePanelState.searchText);
            requests.verify(RSSidePanelRequestPacket::sendRequestSync);
        } finally {
            RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        }
    }

    @Test void smallGridWheelAndFourthColumnPressAddressSameUuidAfterScrolling() {
        var host = mock(AbstractContainerScreen.class);
        var mc = client(host);
        SidePanelState.gridSize = 1;
        SidePanelState.visibleRows = 2;
        List<PanelStack> stock = new ArrayList<>();
        for (int i = 0; i < 10; i++) stock.add(new PanelStack(UUID.randomUUID(),
                new ItemStack(Items.IRON_INGOT, i + 1), i, false));
        SidePanelState.dataModel.fullSync(stock, 10, true, "RS");
        try (var game = mockStatic(Minecraft.class); var keys = mockStatic(Screen.class);
             var sync = mockStatic(SyncHandler.class); var packets = mockStatic(RSSidePanelClickPacket.class)) {
            game.when(Minecraft::getInstance).thenReturn(mc);
            when(mc.player.containerMenu.getCarried()).thenReturn(ItemStack.EMPTY);
            sync.when(SyncHandler::appliedGeneration).thenReturn(37L);
            int x = gx() + 3 * SidePanelLayout.SLOT_SIZE;
            var wheel = new ScreenEvent.MouseScrolled.Pre(host, x, gy(), -1) {
                @Override public boolean isCancelable() { return true; }
            };
            RSSidePanelClient.onScreenMouseScrolled(wheel);
            assertTrue(wheel.isCanceled());
            assertEquals(1, SidePanelState.scrollRow);
            var target = SidePanelState.displayList().get(7).getId();
            assertTrue(press(host, x, gy(), 0).isCanceled());
            assertTrue(release(host, x, gy(), 0).isCanceled());
            packets.verify(() -> RSSidePanelClickPacket.sendClick(
                    RSSidePanelClickPacket.ACTION_EXTRACT_ONE, false, target, 37L));
        }
    }

    @Test void stagedFirstPageCanOnlyBePaintedAndCannotDriveWheelJeiOrInventoryActions() {
        var host = mock(AbstractContainerScreen.class);
        var mc = client(host);
        var preview = List.of(new PanelStack(UUID.randomUUID(), new ItemStack(Items.IRON_INGOT), 0, false));
        try (var game = mockStatic(Minecraft.class); var sync = mockStatic(SyncHandler.class);
             var requests = mockStatic(RSSidePanelClickPacket.class); var jei = mockStatic(SidePanelJeiBridge.class)) {
            game.when(Minecraft::getInstance).thenReturn(mc);
            sync.when(SyncHandler::previewRows).thenReturn(preview);
            assertSame(preview, RSSidePanelClient.previewForRender());
            assertTrue(SidePanelState.displayList().isEmpty());
            SidePanelState.lastMouseX = gx();
            SidePanelState.lastMouseY = gy();
            SidePanelState.hoveredSlotIndex = 0; // 上一帧的悬浮也不能用于新一代预览。
            var recipe = new ScreenEvent.KeyPressed.Pre(host, GLFW.GLFW_KEY_R, 0, 0) {
                @Override public boolean isCancelable() { return true; }
            };
            RSSidePanelClient.onScreenKeyPressed(recipe);
            assertFalse(recipe.isCanceled());
            assertTrue(press(host, gx(), gy(), 0).isCanceled());
            assertTrue(release(host, gx(), gy(), 0).isCanceled());
            SidePanelState.scrollRow = 4;
            var wheel = new ScreenEvent.MouseScrolled.Pre(host, gx(), gy(), -1) {
                @Override public boolean isCancelable() { return true; }
            };
            RSSidePanelClient.onScreenMouseScrolled(wheel);
            assertEquals(4, SidePanelState.scrollRow);
            SidePanelState.searchText = "铁";
            assertTrue(RSSidePanelClient.previewForRender().isEmpty());
            SidePanelState.searchText = "";
            SidePanelState.viewType = 2;
            assertTrue(RSSidePanelClient.previewForRender().isEmpty());
            SidePanelState.viewType = 0;
            SidePanelState.panelHidden = true;
            assertTrue(RSSidePanelClient.previewForRender().isEmpty());
            requests.verifyNoInteractions();
            jei.verifyNoInteractions();
        }
    }

    @Test void screenshotScaleOpensBesideHostWithoutDragAndRestoresCustomPosition() {
        var host = mock(AbstractContainerScreen.class);
        var mc = client(host);
        var gui = mock(GuiGraphics.class);
        when(gui.pose()).thenReturn(new PoseStack());
        try (var game = mockStatic(Minecraft.class)) {
            game.when(Minecraft::getInstance).thenReturn(mc);
            // 193 GUI 像素的旧面板在用户截图上约 579 像素。按 3 倍缩放重放窗口与铁砧。
            host.width = 360; host.height = 240;
            bounds(host, 115, 4, 176, 166);
            SidePanelState.panelX = 16; SidePanelState.panelY = 20;
            renderPre(host, gui, 188, 72);
            assertFalse(SidePanelState.isFolded());
            assertEquals(3, SidePanelState.grid().columns());
            assertEquals(113, SidePanelState.panelX + SidePanelState.panelWidth());
            assertFalse(SidePanelState.anyPanelContains(187, 72), "宿主槽位必须可点");
            assertTrue(SidePanelState.anyPanelContains(gx(), gy()));
            assertEquals(2, SidePanelState.exclusionAreas(host).size(), "配方浏览器避开面板和工具栏");
            assertEquals(3, SidePanelState.gridSize, "临时缩列不能改玩家偏好");

            // 同一界面降低 GUI 缩放，恢复理想宽度和原始位置（工具栏须留在屏内）。
            host.width = 640; host.height = 360;
            bounds(host, 232, 74, 176, 166);
            renderPre(host, gui, 240, 80);
            assertEquals(9, SidePanelState.grid().columns());
            assertEquals(20, SidePanelState.panelX);
            assertEquals(20, SidePanelState.panelY);
            // 极宽宿主只够折叠条；全屏甚至不够折叠条时不得偷走宿主输入。
            bounds(host, 62, 0, 556, 360);
            renderPre(host, gui, 60, 19);
            assertTrue(SidePanelState.isFolded()); assertFalse(SidePanelState.panelHidden);
            assertEquals(1, SidePanelState.exclusionAreas(host).size());
            bounds(host, 0, 0, 640, 360);
            renderPre(host, gui, 60, 19);
            assertFalse(SidePanelState.hasRoom());
            assertTrue(SidePanelState.exclusionAreas(host).isEmpty());
            assertFalse(press(host, 20, 20, 0).isCanceled());
            bounds(host, 232, 74, 176, 166);
            renderPre(host, gui, 240, 80);
            assertFalse(SidePanelState.isFolded()); assertTrue(SidePanelState.hasRoom());
        }
    }

    @Test void nativeForegroundPrecedesHostTooltipNoDuplicateSurfaceOrCarriedItem() {
        var host = mock(AbstractContainerScreen.class);
        var mc = client(host);
        var source = mock(GuiGraphics.class);
        var pose = new PoseStack();
        when(source.pose()).thenReturn(pose);
        when(mc.player.containerMenu.getCarried()).thenReturn(new ItemStack(Items.APPLE));
        host.width = 640; host.height = 360;
        bounds(host, 232, 74, 176, 166);
        SidePanelState.panelHidden = true;
        SidePanelState.panelX = 40; SidePanelState.panelY = 30;
        var surfaceCalls = new AtomicInteger();
        try (var game = mockStatic(Minecraft.class); var layers = mockConstruction(PlanGraphics.class, (mock, ctx) -> {
            when(mock.matches(any(), anyFloat(), anyInt(), anyInt())).thenReturn(true);
            doAnswer(call -> {
                var matrix = pose.last().pose();
                assertEquals(0, matrix.m30(), 0.001); assertEquals(0, matrix.m31(), 0.001);
                assertTrue(matrix.m32() > 200);
                assertTrue(matrix.m32() + matrix.m22() * 350 < 382, "图标、标签必须低于原版手持物和提示背景");
                surfaceCalls.incrementAndGet();
                return null;
            }).when(mock).draw(eq(source), any());
        })) {
            game.when(Minecraft::getInstance).thenReturn(mc);
            renderPre(host, source, 42, 35);
            pose.pushPose(); pose.translate(232, 74, 0); // 对应 AbstractContainerScreen.render 原版调用点。
            RSSidePanelClient.onContainerForeground(new ContainerScreenEvent.Render.Foreground(host, source, 42, 35));
            pose.popPose();
            assertEquals(1, surfaceCalls.get());
            assertTrue(nativeTip(source, 42, 35).isCanceled(), "折叠条占有鼠标，宿主幽灵提示不得穿透");
            assertFalse(nativeTip(source, 250, 95).isCanceled(), "宿主提示可完整画到侧栏上方");
            ClientTooltipGuard.begin();
            try { assertFalse(nativeTip(source, 42, 35).isCanceled()); }
            finally { ClientTooltipGuard.end(); }
            RSSidePanelClient.onScreenRenderPost(new ScreenEvent.Render.Post(host, source, 42, 35, 0));
            assertEquals(1, surfaceCalls.get());
            verify(source, never()).renderItem(any(ItemStack.class), anyInt(), anyInt());
            assertEquals(0, pose.last().pose().m32(), 0.001);
            // 不调用 super.render 的第三方容器仍得到一次且只有一次的表面。
            renderPre(host, source, 42, 35);
            RSSidePanelClient.onScreenRenderPost(new ScreenEvent.Render.Post(host, source, 42, 35, 0));
            assertEquals(2, surfaceCalls.get());
            // 未发 Foreground 但已经开始绘制宿主提示：这时再等到 Post，背景又会被后画的面板覆盖。
            renderPre(host, source, 250, 95);
            pose.pushPose(); pose.translate(123, 77, 0);
            assertFalse(nativeTip(source, 250, 95).isCanceled());
            assertEquals(3, surfaceCalls.get());
            assertEquals(123, pose.last().pose().m30(), 0.001);
            pose.popPose();
            RSSidePanelClient.onScreenRenderPost(new ScreenEvent.Render.Post(host, source, 250, 95, 0));
            assertEquals(3, surfaceCalls.get());
            assertEquals(1, layers.constructed().size());
        }
    }

    @Test void everyResponsiveWidthKeepsButtonsSearchHeaderAndSlotsDisjoint() {
        for (int n = 1; n <= 9; n++) {
            var g = SidePanelLayout.columns(n);
            var title = g.title(0, 0); var fold = g.fold(0, 0); var search = g.search(0, 0);
            assertTrue(title.right() < fold.x() && fold.right() <= g.width());
            assertTrue(fold.bottom() < search.y() && search.w() > 21);
            for (int i = 0; i < 3; i++) {
                var filter = g.filter(0, 0, i);
                assertTrue(filter.w() >= 10 && filter.right() <= g.width());
                assertTrue(search.bottom() < filter.y() && filter.bottom() < g.items(0, 0, 2).y());
                if (i > 0) assertTrue(g.filter(0, 0, i - 1).right() < filter.x());
                if (n <= 4) assertNotNull(SidePanelRenderer.compactTooltip(false, g, 0, 0, filter.x(), filter.y()));
            }
            assertTrue(g.items(0, 0, 2).right() <= g.scrollTrack(0, 0, 2).x());
        }
    }

    @Test void networkHeaderUsesClientLanguageNotRawDedicatedServerTranslationKey() {
        assertEquals("Refined Storage", SidePanelRenderer.networkTitle("block.refinedstorage.missing_key"));
        assertEquals("Refined Storage", SidePanelRenderer.networkTitle(""));
        assertEquals("甲仓", SidePanelRenderer.networkTitle("甲仓"));
        assertEquals(Component.translatable("block.minecraft.furnace").getString(),
                SidePanelRenderer.networkTitle("block.minecraft.furnace"));
    }

    private static void bounds(AbstractContainerScreen<?> screen, int x, int y, int w, int h) {
        when(screen.getGuiLeft()).thenReturn(x); when(screen.getGuiTop()).thenReturn(y);
        when(screen.getXSize()).thenReturn(w); when(screen.getYSize()).thenReturn(h);
    }
    private static void renderPre(Screen host, GuiGraphics gui, int x, int y) {
        RSSidePanelClient.onScreenRenderPre(new ScreenEvent.Render.Pre(host, gui, x, y, 0));
    }
    private static RenderTooltipEvent.Pre nativeTip(GuiGraphics gui, int x, int y) {
        var event = new RenderTooltipEvent.Pre(ItemStack.EMPTY, gui, x, y, 640, 360, null, List.of(), null) {
            @Override public boolean isCancelable() { return true; }
        };
        RSSidePanelClient.onRenderTooltipPre(event);
        return event;
    }

    private static Minecraft client(Screen host) {
        var mc = mock(Minecraft.class);
        mc.player = mock(LocalPlayer.class);
        mc.player.containerMenu = mock(AbstractContainerMenu.class);
        mc.screen = host;
        SidePanelState.panelHidden = false;
        SidePanelState.panelVisible = true;
        return mc;
    }

    private static int gx() { return SidePanelState.panelX + SidePanelState.GRID_ITEM_X + 4; }
    private static int gy() { return SidePanelState.panelY + SidePanelState.HEADER_H + 4; }

    private static ScreenEvent.KeyPressed.Pre toggle(Screen screen) {
        var event = new ScreenEvent.KeyPressed.Pre(screen, GLFW.GLFW_KEY_Y, 0, 0) {
            @Override public boolean isCancelable() { return true; }
        };
        RSSidePanelClient.onScreenKeyPressed(event);
        return event;
    }

    private static ScreenEvent.MouseButtonPressed.Pre press(Screen screen, int x, int y, int button) {
        var event = new ScreenEvent.MouseButtonPressed.Pre(screen, x, y, button) {
            @Override public boolean isCancelable() { return true; }
        };
        RSSidePanelClient.onScreenMousePressed(event);
        return event;
    }

    private static ScreenEvent.MouseDragged.Pre drag(Screen screen, int x, int y, int button) {
        var event = new ScreenEvent.MouseDragged.Pre(screen, x, y, button, 1, 1) {
            @Override public boolean isCancelable() { return true; }
        };
        RSSidePanelClient.onScreenMouseDragged(event);
        return event;
    }

    private static ScreenEvent.MouseButtonReleased.Pre release(Screen screen, int x, int y, int button) {
        var event = new ScreenEvent.MouseButtonReleased.Pre(screen, x, y, button) {
            @Override public boolean isCancelable() { return true; }
        };
        RSSidePanelClient.onScreenMouseReleased(event);
        return event;
    }

}
