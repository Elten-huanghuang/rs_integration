package com.huanghuang.rsintegration.feature.autoeat;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.api.RSIAutoEatFoodSources;
import com.huanghuang.rsintegration.api.RSIAutoEatFoodSources.Context;
import com.huanghuang.rsintegration.api.RSIAutoEatFoodSources.Source;
import com.huanghuang.rsintegration.api.RSIAutoEatFoodSources.TakeResult;
import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.runtime.NetworkOutputReception;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.feature.autoeat.client.AutoEatClientEvents;
import com.huanghuang.rsintegration.mods.bd.BeyondDimensionsVersion;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.wintercogs.beyonddimensions.client.gui.DimensionsCraftGUI;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class AutoEatStorageTest extends BootstrapTest {
    @Test
    void refundHandsOnlyTheKnownRemainderToSafeDelivery() {
        ServerPlayer player = mock(ServerPlayer.class);
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        ItemStack refund = new ItemStack(Items.PAPER, 3);
        ItemStack leftover = new ItemStack(Items.PAPER);
        when(endpoint.insert(player, refund, false)).thenReturn(
                StorageOperationResult.inserted(StorageOperationMode.PERFORM, refund, leftover));
        var storage = new AutoEatStorage(endpoint, new StorageSnapshot(new StorageBackendId("test"), List.of()));

        try (var delivery = mockStatic(PlayerUtils.class)) {
            storage.returnStack(player, refund);

            delivery.verify(() -> PlayerUtils.safeGiveToStorage(
                    eq(player), argThat(stack -> ItemStack.matches(stack, leftover)), isNull()));
            verify(endpoint).insert(player, refund, false);
            verifyNoMoreInteractions(endpoint);
        }
    }

    @Test
    void unavailableSourceRefundsFeeWithoutSatisfyingWaitingCraft() {
        ServerPlayer player = mock(ServerPlayer.class);
        StorageSession session = mock(StorageSession.class);
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        ItemStack food = new ItemStack(Items.MUSHROOM_STEW);
        ItemStack fee = new ItemStack(Items.PAPER);
        Context context = new Context(player, Set.of(food.getItem()));
        Source supplier = mock(Source.class);
        when(supplier.candidates(context)).thenReturn(List.of(food));
        when(supplier.takeOne(eq(context), any())).thenReturn(new TakeResult.Unavailable());
        assertTrue(RSIAutoEatFoodSources.register(ResourceLocation.fromNamespaceAndPath("test", "refund"), supplier));

        StorageBackendId backend = new StorageBackendId("test");
        Object network = new Object();
        var resource = TaskOutputReception.resource(fee);
        var mode = StorageOperationMode.PERFORM;
        var stored = new AtomicLong();
        when(endpoint.session()).thenReturn(session);
        when(session.isAvailable()).thenReturn(true);
        when(session.hasPermission(player, StoragePermission.VIEW)).thenReturn(true);
        when(session.hasPermission(player, StoragePermission.EXTRACT)).thenReturn(true);
        when(session.itemKey(any())).thenAnswer(call -> StorageItemKey.fromItemStack(backend, call.getArgument(0)));
        when(endpoint.extractExact(eq(player), any(), eq(1L), eq(false))).thenAnswer(call ->
                StorageOperationResult.extracted(mode, 1,
                        call.getArgument(1, ItemStack.class).is(Items.PAPER) ? List.of(fee) : List.of()));
        when(endpoint.insert(eq(player), any(), eq(false))).thenAnswer(call -> {
            ItemStack refund = call.getArgument(1);
            return NetworkOutputReception.route(network, resource, refund.getCount(), false, remaining -> {
                stored.addAndGet(remaining);
                return StorageOperationResult.inserted(mode, refund, ItemStack.EMPTY);
            });
        });

        var storage = new AutoEatStorage(endpoint, new StorageSnapshot(backend, List.of()));
        try (var reception = TaskOutputReception.open()) {
            reception.bindNetwork(network, () -> true);
            reception.prepare(List.of(new TaskOutputReception.Demand("fee", resource, 1, 1))).activate();
            var batch = new AutoEatFoodBatch(storage, context, fee);
            assertTrue(batch.take(batch.candidates().iterator().next(), stack -> true).isEmpty());
            assertEquals(1, stored.get());
            assertEquals(0, reception.received(resource));
        }
    }

    @Nested
    class ModernBeyondDimensionsControls {
        private boolean suppressInitialBlacklistSync() throws ReflectiveOperationException {
            Field requested = AutoEatClientEvents.class.getDeclaredField("blacklistRequested");
            requested.setAccessible(true);
            boolean previous = requested.getBoolean(null);
            requested.setBoolean(null, true);
            return previous;
        }

        private void restoreBlacklistSync(boolean previous) throws ReflectiveOperationException {
            Field requested = AutoEatClientEvents.class.getDeclaredField("blacklistRequested");
            requested.setAccessible(true);
            requested.setBoolean(null, previous);
        }

        @Test
        void modernBdToggleActivatesButtonsEvenWhenLegacyConfigIsCollapsed() throws Exception {
            RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.COMMON_SPEC.setConfig(CommentedConfig.inMemory());
            ClientSyncedConfig.reset();
            AutoEatClientEvents.resetModernControls();
            boolean previousRequested = suppressInitialBlacklistSync();
            DimensionsCraftGUI screen = mock(DimensionsCraftGUI.class);
            screen.width = 480;
            screen.height = 270;
            List<GuiEventListener> children = new ArrayList<>();
            doReturn(children).when(screen).children();

            Minecraft mc = mock(Minecraft.class);
            mc.screen = screen;

            try (var version = mockStatic(BeyondDimensionsVersion.class);
                 var minecraft = mockStatic(Minecraft.class)) {
                version.when(BeyondDimensionsVersion::isModernTerminalUi).thenReturn(true);
                minecraft.when(Minecraft::getInstance).thenReturn(mc);

                AutoEatClientEvents.installControlsAfterNativeInit(screen, children::add);
                assertEquals(3, children.size());
                for (GuiEventListener child : children) {
                    Button btn = (Button) child;
                    assertFalse(btn.visible, "默认收起时按钮应隐藏");
                    assertFalse(btn.active, "默认收起时按钮应禁用");
                }

                // 点开侧边栏页签后，按钮应同时变为可见且可点击。
                AutoEatClientEvents.toggleModernControls();
                for (GuiEventListener child : children) {
                    Button btn = (Button) child;
                    assertTrue(btn.visible, "展开页签后按钮应可见");
                    assertTrue(btn.active, "展开页签后按钮应可点击");
                }

                // 模拟下一帧重入（Render.Post 刷新）不得把 active 刷回 false。
                AutoEatClientEvents.installControlsAfterNativeInit(screen, children::add);
                assertEquals(3, children.size());
                for (GuiEventListener child : children) {
                    Button btn = (Button) child;
                    assertTrue(btn.visible, "重入刷新后按钮仍应可见");
                    assertTrue(btn.active, "重入刷新后按钮仍应可点击");
                }
                assertEquals(3, AutoEatClientEvents.getGuiExtraAreas(screen).size());

                // 再次关闭页签后同步隐藏并禁用。
                AutoEatClientEvents.toggleModernControls();
                for (GuiEventListener child : children) {
                    Button btn = (Button) child;
                    assertFalse(btn.visible, "收起页签后按钮应隐藏");
                    assertFalse(btn.active, "收起页签后按钮应禁用");
                }
                assertTrue(AutoEatClientEvents.getGuiExtraAreas(screen).isEmpty());
            } finally {
                restoreBlacklistSync(previousRequested);
                AutoEatClientEvents.resetModernControls();
                ClientSyncedConfig.reset();
                RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
                RSIntegrationConfig.COMMON_SPEC.setConfig(null);
            }
        }

        @Test
        void rsGridExtraAreasAreNotSuppressedWhenModernBdPanelIsClosed() throws Exception {
            RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.COMMON_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.AUTO_EAT_MENU_EXPANDED.set(true);
            ClientSyncedConfig.reset();
            AutoEatClientEvents.resetModernControls();
            boolean previousRequested = suppressInitialBlacklistSync();
            GridScreen grid = mock(GridScreen.class);
            grid.width = 480;
            grid.height = 270;
            List<GuiEventListener> children = new ArrayList<>();
            doReturn(children).when(grid).children();

            try (var version = mockStatic(BeyondDimensionsVersion.class)) {
                version.when(BeyondDimensionsVersion::isModernTerminalUi).thenReturn(true);

                AutoEatClientEvents.installControlsAfterNativeInit(grid, children::add);
                assertEquals(4, children.size());
                assertEquals(4, AutoEatClientEvents.getGuiExtraAreas(grid).size(),
                        "RS 网格上的可见按钮不应被现代 BD 面板收起状态屏蔽避让区");
            } finally {
                restoreBlacklistSync(previousRequested);
                AutoEatClientEvents.resetModernControls();
                ClientSyncedConfig.reset();
                RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
                RSIntegrationConfig.COMMON_SPEC.setConfig(null);
            }
        }
    }
}
