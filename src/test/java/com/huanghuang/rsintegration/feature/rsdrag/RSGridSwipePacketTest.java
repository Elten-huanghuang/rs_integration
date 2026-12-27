package com.huanghuang.rsintegration.feature.rsdrag;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelFeatureFlag;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelNetworkHandler;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.apiimpl.util.ItemStackList;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.INetworkAwareGrid;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RSGridSwipePacketTest extends BootstrapTest {
    private final ServerPlayer player = mock(ServerPlayer.class);
    private final Inventory inventory = new Inventory(player);
    private final GridContainerMenu menu = mock(GridContainerMenu.class);
    private final INetworkAwareGrid grid = mock(INetworkAwareGrid.class);
    private final INetwork network = mock(INetwork.class);
    private final MinecraftServer server = mock(MinecraftServer.class);
    private final ItemStack stone = new ItemStack(Items.STONE);

    RSGridSwipePacketTest() {
        player.containerMenu = menu;
        when(player.level()).thenReturn(mock(ServerLevel.class));
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.getInventory()).thenReturn(inventory);
        when(menu.getGrid()).thenReturn(grid);
        when(menu.stillValid(player)).thenReturn(true);
        when(grid.getGridType()).thenReturn(GridType.NORMAL);
        when(grid.isGridActive()).thenReturn(true);
        when(grid.getNetwork()).thenReturn(network);
        when(network.canRun()).thenReturn(true);
        var players = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(players);
        when(players.getPlayer(player.getUUID())).thenReturn(player);
    }

    @AfterEach
    void clear() {
        RSDragQueue.onStop(null);
    }

    @Test
    void swipeSurvivesDisabledPanelReloadAndOnlyReportsRealTransfersAfterLastSlice() {
        var endpoint = mock(CraftStorageEndpoint.class);
        try (var panel = mockStatic(RSSidePanelFeatureFlag.class);
             var storage = mockStatic(CraftStorageEndpoints.class)) {
            panel.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(false);
            storage.when(() -> CraftStorageEndpoints.fromResolvedNetwork(network)).thenReturn(endpoint);
            storage.when(() -> CraftStorageEndpoints.extractExact(eq(endpoint), eq(player), any(), eq(1), anyBoolean()))
                    .thenAnswer(call -> stone.copy());
            RSGridSwipePacket.handle(player, new RSGridSwipePacket(menu.containerId, Collections.nCopies(129, stone)));
            RSSidePanelNetworkHandler.onSidePanelConfigReload();
            RSDragQueue.advanceDragJobs(server);
            assertTrue(inventory.countItem(Items.STONE) > 0 && inventory.countItem(Items.STONE) < 129);
            verify(player, never()).displayClientMessage(any(), anyBoolean());
            for (int i = 0; i < 128 && inventory.countItem(Items.STONE) < 129; i++) {
                RSDragQueue.advanceDragJobs(server);
            }
            assertEquals(129, inventory.countItem(Items.STONE));
            verify(player).displayClientMessage(argThat(message ->
                    message.getContents() instanceof TranslatableContents text
                            && text.getKey().equals("rsi.swipe.extracted") && text.getArgs()[0].equals(129)), eq(true));
        }
    }

    @Test
    void closingGridCancelsSwipeWithoutCancellingAnotherSourceForSamePlayer() {
        try (var storage = mockStatic(CraftStorageEndpoints.class)) {
            storage.when(() -> CraftStorageEndpoints.extractExact(any(), eq(player), any(), eq(1), anyBoolean()))
                    .thenAnswer(call -> stone.copy());
            RSGridSwipePacket.handle(player, new RSGridSwipePacket(menu.containerId, List.of(stone)));
            var results = new ArrayList<RSDragQueue.Result>();
            new RSDragQueue().submit(player, List.of(stone), current -> network, (current, result) -> results.add(result));
            player.containerMenu = mock(InventoryMenu.class);
            RSDragQueue.advanceDragJobs(server);
            RSDragQueue.advanceDragJobs(server);
            assertEquals(1, inventory.countItem(Items.STONE));
            assertEquals(List.of(new RSDragQueue.Result(RSDragQueue.Outcome.COMPLETE, 1)), results);
            verify(player).displayClientMessage(argThat(message ->
                    message.getContents() instanceof TranslatableContents text
                            && text.getKey().equals("rsi.swipe.failed")), eq(true));
        }
    }

    @Test
    void sidebarRowsResolveFromCurrentNetworkAtTheirTurnWithoutRebindingMissingIds() {
        var list = new ItemStackList();
        var stock = new ItemStack(Items.IRON_PICKAXE, 1024);
        stock.getOrCreateTag().putInt("variant", 7);
        var id = list.add(stock).getId();
        @SuppressWarnings("unchecked")
        IStorageCache<ItemStack> cache = mock(IStorageCache.class);
        when(cache.getList()).thenReturn(list);
        when(network.getItemStorageCache()).thenReturn(cache);
        var reply = new ArrayList<RSDragQueue.Result>();
        var queue = new RSDragQueue();
        try (var storage = mockStatic(CraftStorageEndpoints.class)) {
            var endpoint = mock(CraftStorageEndpoint.class);
            storage.when(() -> CraftStorageEndpoints.fromResolvedNetwork(network)).thenReturn(endpoint);
            storage.when(() -> CraftStorageEndpoints.extractExact(eq(endpoint), eq(player),
                    argThat(template -> template != null && template.getCount() == 1
                            && ItemStack.isSameItemSameTags(template, stock)), eq(1), anyBoolean()))
                    .thenAnswer(call -> stock.copyWithCount(1));
            queue.submitRows(player, List.of(UUID.randomUUID(), id), current -> network,
                    (current, outcome) -> reply.add(outcome));
            for (int i = 0; i < 2 && reply.isEmpty(); i++) RSDragQueue.advanceDragJobs(server);
            assertEquals(1, inventory.countItem(Items.IRON_PICKAXE));
            assertEquals(List.of(new RSDragQueue.Result(RSDragQueue.Outcome.PARTIAL, 1)), reply);
            var authorized = new boolean[]{true};
            queue.submitRows(player, List.of(id), current -> authorized[0] ? network : null,
                    (current, outcome) -> reply.add(outcome));
            authorized[0] = false;
            RSDragQueue.advanceDragJobs(server);
            assertEquals(1, inventory.countItem(Items.IRON_PICKAXE));
            assertEquals(new RSDragQueue.Result(RSDragQueue.Outcome.EMPTY, 0), reply.get(1));
        }
    }

    @Test
    void rejectsPatternGridAndWrongContainer() {
        when(grid.getGridType()).thenReturn(GridType.PATTERN);
        RSGridSwipePacket.handle(player, new RSGridSwipePacket(menu.containerId, List.of(stone)));
        RSGridSwipePacket.handle(player, new RSGridSwipePacket(menu.containerId + 1, List.of(stone)));
        verify(grid, never()).getNetwork();
        verify(player, times(2)).displayClientMessage(any(), eq(true));
    }

    @Test
    void serverSwipeSwitchOverridesClient() {
        try (var config = mockStatic(RSIntegrationConfig.class)) {
            config.when(() -> RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC,
                    RSIntegrationConfig.ENABLE_RS_GRID_SWIPE_EXTRACT)).thenReturn(false);
            RSGridSwipePacket.handle(player, new RSGridSwipePacket(menu.containerId, List.of(stone)));
            verify(grid, never()).getNetwork();
            verify(player).displayClientMessage(any(), eq(true));
        }
    }

    @Test
    void codecPreservesMenuAndRejectsOversizedBatchBeforeReadingStacks() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            new RSGridSwipePacket(15, List.of(stone)).encode(buf);
            var decoded = RSGridSwipePacket.decode(buf);
            assertEquals(15, decoded.containerId());
            assertTrue(decoded.items().get(0).is(Items.STONE));
            buf.writeVarInt(15);
            buf.writeVarInt(RSDragQueue.MAX_ITEMS + 1);
            assertThrows(IllegalArgumentException.class, () -> RSGridSwipePacket.decode(buf));
        } finally {
            buf.release();
        }
    }
}
