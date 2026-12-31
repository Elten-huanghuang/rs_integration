package com.huanghuang.rsintegration.mods.rs.monitor;

import com.huanghuang.rsintegration.crafting.batch.CraftStartedPacket;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftOutputProgress;
import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorNavigationResultPacket;
import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorOpenPacket;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.RSContainerMenus;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener;
import com.refinedmods.refinedstorage.apiimpl.network.node.GridNetworkNode;
import com.refinedmods.refinedstorage.blockentity.data.BlockEntitySynchronizationManager;
import com.refinedmods.refinedstorage.blockentity.grid.GridBlockEntity;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraftforge.registries.RegistryObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class ModsRsMonitorConsolidatedTest {
    @Nested
    class MonitorPacketTest extends BootstrapTest {
        @Test void navigationPacketsPreserveExactNetworkAndOptionalReturnTarget() {
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            var network = new StorageReference(new StorageBackendId("refinedstorage"), "v1|minecraft:overworld@0,64,0");
            try {
                for (var request : List.of(new MonitorOpenPacket(1, network, null, -1),
                        new MonitorOpenPacket(2, null, UUID.randomUUID(), -1),
                        new MonitorOpenPacket(3, null, null, -1),
                        new MonitorOpenPacket(4, null, null, 17),
                        new MonitorOpenPacket(5, network, null, -1, true))) {
                    request.encode(buffer);
                    assertEquals(request, MonitorOpenPacket.decode(buffer));
                }
                for (var request : List.of(new RsReturnToCraftingTerminalPacket(17, GlobalPos.of(Level.NETHER, new BlockPos(1, 64, -4))),
                        new RsReturnToCraftingTerminalPacket(18, null))) {
                    request.encode(buffer);
                    assertEquals(request, RsReturnToCraftingTerminalPacket.decode(buffer));
                }
                var open = new RsOpenCraftingMonitorPacket(GlobalPos.of(Level.END, new BlockPos(1, 64, -4)));
                open.encode(buffer);
                assertEquals(open, RsOpenCraftingMonitorPacket.decode(buffer));
                var selection = new RsNetworkMonitorSelectPacket(17, UUID.randomUUID());
                selection.encode(buffer);
                assertEquals(selection, RsNetworkMonitorSelectPacket.decode(buffer));
                var result = new MonitorNavigationResultPacket(12, MonitorNavigationResultPacket.Result.GENERIC, network);
                result.encode(buffer);
                assertEquals(result, MonitorNavigationResultPacket.decode(buffer));
                var count = new MonitorNavigationResultPacket(13, MonitorNavigationResultPacket.Result.COUNT, network, 3);
                count.encode(buffer);
                assertEquals(count, MonitorNavigationResultPacket.decode(buffer));
                assertThrows(IllegalArgumentException.class, () -> new MonitorOpenPacket(5, null, null, 17, true));
                assertFalse(buffer.isReadable());
                assertThrows(IllegalArgumentException.class, () -> new MonitorOpenPacket(4, network, UUID.randomUUID(), -1));
                assertThrows(IllegalArgumentException.class, () -> new MonitorOpenPacket(0, null, null, -1));
                assertThrows(IllegalArgumentException.class, () -> new MonitorOpenPacket(4, network, null, 17));
            } finally { buffer.release(); }
        }

        @Test void nativeMenuScopeAndActionRoundTrip() {
            var network = new StorageReference(new StorageBackendId("refinedstorage"), "v1|minecraft:overworld@0,64,0");
            var scope = new MonitorScopeState.Scope(UUID.randomUUID(), 20, network, List.of(UUID.randomUUID()));
            var packet = new RsMonitorScopePacket(17, scope);
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                packet.encode(buffer);
                assertEquals(packet, RsMonitorScopePacket.decode(buffer));
                assertFalse(buffer.isReadable());
                var cancel = new RsMonitorCancelPacket(17, scope.session(), scope.crafts().get(0));
                cancel.encode(buffer);
                assertEquals(cancel, RsMonitorCancelPacket.decode(buffer));
                new RsMonitorScopePacket(17, new MonitorScopeState.Scope(scope.session(), 21, null, List.of())).encode(buffer);
                assertNull(RsMonitorScopePacket.decode(buffer).scope().network());
                assertFalse(buffer.isReadable());
            } finally { buffer.release(); }
        }

        @Test void acceptancePreservesPreviewIdentityAndQuantitiesBeyondInt() {
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            UUID craft = UUID.randomUUID();
            var output = new CraftOutputProgress(3_000_000_000L, Long.MAX_VALUE);
            try {
                var network = new StorageReference(new StorageBackendId("beyonddimensions"), "42");
                new CraftStartedPacket(craft, 23, true, new ItemStack(Items.DIAMOND), output, Long.MAX_VALUE, network).encode(buffer);
                var decoded = CraftStartedPacket.decode(buffer);
                assertEquals(craft, decoded.craftId());
                assertEquals(Long.MAX_VALUE, decoded.previewRequestId());
                assertEquals(output, decoded.outputProgress());
                assertEquals(network, decoded.network());
                assertEquals(Items.DIAMOND, decoded.target().getItem());
                assertFalse(buffer.isReadable());
                new CraftStartedPacket(craft, 1, false).encode(buffer);
                assertEquals(0L, CraftStartedPacket.decode(buffer).previewRequestId());
            } finally { buffer.release(); }
        }

        @Test void malformedScopeCannotAllocateAnUnboundedList() {
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                buffer.writeVarInt(1).writeUUID(UUID.randomUUID()).writeVarLong(1).writeBoolean(false);
                buffer.writeVarInt(Integer.MAX_VALUE);
                assertThrows(IllegalArgumentException.class, () -> RsMonitorScopePacket.decode(buffer));
            } finally { buffer.release(); }
        }
    }

    @Nested
    class MonitorScopeStateTest {
        private final StorageReference network = new StorageReference(new StorageBackendId("refinedstorage"), "network-a");

        @Test void unchangedOrdersDoNotPublishAgainAndDisconnectRevokesActions() {
            var state = new MonitorScopeState();
            UUID craft = UUID.randomUUID();
            var initial = state.update(network, List.of(craft));
            assertNotNull(initial);
            assertNull(state.update(network, List.of(craft)));
            assertTrue(state.allows(initial.session(), craft, network));
            var offline = state.update(null, List.of());
            assertEquals(initial.session(), offline.session());
            assertEquals(initial.revision() + 1, offline.revision());
            assertFalse(state.allows(initial.session(), craft, network));
            assertFalse(state.allows(initial.session(), craft, null));
        }

        @Test void olderAndOtherMenuPacketsCannotRestoreRevokedOrders() {
            var server = new MonitorScopeState();
            var client = new MonitorScopeState();
            UUID craft = UUID.randomUUID();
            var first = server.update(network, List.of(craft));
            assertTrue(client.accept(first));
            var next = server.update(network, List.of());
            assertTrue(client.accept(next));
            assertFalse(client.accept(first));
            assertFalse(client.accept(next));
            assertFalse(client.accept(new MonitorScopeState.Scope(UUID.randomUUID(), 99, network, List.of(craft))));
            assertTrue(client.current().crafts().isEmpty());
        }

        @Test void anotherNetworkOrBackendCannotAuthorizeTheSameCraftId() {
            var state = new MonitorScopeState();
            UUID craft = UUID.randomUUID();
            var scope = state.update(network, List.of(craft));
            assertFalse(state.allows(scope.session(), UUID.randomUUID(), network));
            assertFalse(state.allows(UUID.randomUUID(), craft, network));
            assertFalse(state.allows(scope.session(), craft,
                    new StorageReference(network.backendId(), "network-b")));
            assertFalse(state.allows(scope.session(), craft,
                    new StorageReference(new StorageBackendId("beyonddimensions"), "network-a")));
        }

        @Test void scopeOwnsItsListAndRejectsInvalidMembership() {
            var ids = new ArrayList<UUID>();
            UUID craft = UUID.randomUUID();
            ids.add(craft);
            var scope = new MonitorScopeState.Scope(UUID.randomUUID(), 1, network, ids);
            ids.clear();
            assertEquals(List.of(craft), scope.crafts());
            assertThrows(IllegalArgumentException.class, () ->
                    new MonitorScopeState.Scope(UUID.randomUUID(), 0, network, List.of()));
            assertThrows(IllegalArgumentException.class, () ->
                    new MonitorScopeState.Scope(UUID.randomUUID(), 1, null, List.of(craft)));
            assertThrows(IllegalArgumentException.class, () ->
                    new MonitorScopeState.Scope(UUID.randomUUID(), 1, network, List.of(craft, craft)));
        }
    }

    @Nested
    class RemoteCraftingGridTest extends BootstrapTest {
        private Field registryValue;
        private Object originalFilter;

        @Test
        void remoteScreenBindsLayoutProviderBeforeSlotInitialization() {
            var menu = mock(RemoteCraftingGridMenu.class);
            var inventory = mock(Inventory.class);
            Component title = Component.literal("远程合成终端");
            try (var screens = mockConstruction(GridScreen.class)) {
                GridScreen screen = RsMonitorNavigationClient.createRemoteScreen(menu, inventory, title);

                assertSame(screens.constructed().get(0), screen);
                verify(menu).setScreenInfoProvider(screen);
                verify(menu, never()).initSlots();
            }
        }

        @BeforeEach void registerNativeFilterForTest() throws Exception {
            registryValue = RegistryObject.class.getDeclaredField("value");
            registryValue.setAccessible(true);
            originalFilter = registryValue.get(RSItems.FILTER);
            registryValue.set(RSItems.FILTER, Items.PAPER);
        }

        @AfterEach void restoreNativeFilter() throws Exception {
            registryValue.set(RSItems.FILTER, originalFilter);
        }

        @Test void clientViewHasNativeSlotsAndSendsSettingsThroughTheExistingRsChannel() {
            var view = new RemoteCraftingGridView();
            assertEquals(GridType.CRAFTING, view.getGridType());
            assertEquals(9, view.getCraftingMatrix().getContainerSize());
            assertEquals(4, view.getFilter().getSlots());
            view.getCraftingMatrix().setItem(0, new ItemStack(Items.DIAMOND, 3));
            assertEquals(3, view.getCraftingMatrix().getItem(0).getCount());
            try (var sync = mockStatic(BlockEntitySynchronizationManager.class)) {
                view.onSortingTypeChanged(1);
                sync.verify(() -> BlockEntitySynchronizationManager.setParameter(GridBlockEntity.SORTING_TYPE, 1));
                view.onTabPageChanged(-1);
                view.onTabPageChanged(100);
                sync.verifyNoMoreInteractions();
            }
        }

        @Test void actualRemoteMenuKeepsTheRealInventoryAndCleansNativeListenersWhenTargetUnloads() throws Exception {
            var value = RegistryObject.class.getDeclaredField("value");
            value.setAccessible(true);
            Object originalType = value.get(RSContainerMenus.GRID);
            value.set(RSContainerMenus.GRID, mock(MenuType.class));
            try {
                var player = mock(ServerPlayer.class);
                var local = mock(ServerLevel.class);
                var remote = mock(ServerLevel.class);
                var network = mock(INetwork.class, RETURNS_DEEP_STUBS);
                var block = mock(GridBlockEntity.class);
                var node = mock(GridNetworkNode.class);
                var storage = mock(IStorageCache.class);
                var listener = mock(IStorageCacheListener.class);
                var contents = new RemoteCraftingGridView();
                BlockPos position = new BlockPos(10, 64, 20);
                GlobalPos terminal = GlobalPos.of(Level.NETHER, position);
                when(player.level()).thenReturn(local);
                when(player.getCommandSenderWorld()).thenReturn(local);
                when(player.getInventory()).thenReturn(new Inventory(player));
                when(block.getLevel()).thenReturn(remote);
                when(block.getBlockPos()).thenReturn(position);
                when(block.getNode()).thenReturn(node);
                when(block.getDataManager()).thenReturn(mock(BlockEntitySynchronizationManager.class));
                when(remote.isLoaded(position)).thenReturn(true);
                when(remote.getBlockEntity(position)).thenReturn(block);
                when(node.getNetwork()).thenReturn(network);
                when(node.getGridType()).thenReturn(GridType.CRAFTING);
                when(node.isGridActive()).thenReturn(true);
                when(node.getFilter()).thenReturn(contents.getFilter());
                when(node.getCraftingMatrix()).thenReturn(contents.getCraftingMatrix());
                when(node.getCraftingResult()).thenReturn(contents.getCraftingResult());
                when(node.getStorageCache()).thenReturn(storage);
                when(node.createListener(player)).thenReturn(listener);
                when(network.canRun()).thenReturn(true);
                when(network.getSecurityManager().hasPermission(any(), eq(player))).thenReturn(true);
                var menu = new RemoteCraftingGridMenu(node, block, player, 17, terminal);
                player.containerMenu = menu;

                assertSame(node, menu.getGrid());
                assertSame(block, menu.getBlockEntity());
                assertEquals(terminal, menu.terminal());
                assertTrue(menu.stillValid(player));
                assertSame(contents.getCraftingMatrix(), menu.getGrid().getCraftingMatrix());
                menu.broadcastChanges();
                menu.broadcastChanges();
                verify(storage, times(1)).addListener(listener);
                when(network.getSecurityManager().hasPermission(Permission.MODIFY, player)).thenReturn(false);
                assertFalse(menu.stillValid(player));
                when(network.getSecurityManager().hasPermission(Permission.MODIFY, player)).thenReturn(true);
                when(remote.isLoaded(position)).thenReturn(false);
                assertFalse(menu.stillValid(player));
                menu.removed(player);
                verify(storage).removeListener(listener);
                verify(node).removeCraftingListener(menu);
                verifyNoInteractions(local);
            } finally {
                value.set(RSContainerMenus.GRID, originalType);
            }
        }
    }

}
