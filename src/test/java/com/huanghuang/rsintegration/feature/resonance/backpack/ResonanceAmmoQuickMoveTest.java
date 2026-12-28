package com.huanghuang.rsintegration.feature.resonance.backpack;

import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStackRules;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.feature.resonance.disk.ResonanceDiskWrapper;
import com.huanghuang.rsintegration.RSOptionalBootstrap;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.ModIds;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.grid.INetworkAwareGrid;
import com.refinedmods.refinedstorage.api.network.node.INetworkNode;
import com.refinedmods.refinedstorage.blockentity.grid.WirelessGrid;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.item.WirelessGridItem;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import com.refinedmods.refinedstorage.util.NetworkUtils;
import net.minecraftforge.fml.ModList;
import com.refinedmods.refinedstorage.api.IRSAPI;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.refinedmods.refinedstorage.apiimpl.storage.disk.ItemStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.util.Comparer;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.resource.index.CommonAmmoIndex;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;
import java.util.Optional;

import static com.huanghuang.rsintegration.testutil.TaczAmmoTestItems.ammo;
import static com.huanghuang.rsintegration.testutil.TaczAmmoTestItems.nativeAmmo;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ResonanceAmmoQuickMoveTest extends BootstrapTest {
    private MockedStatic<API> apiMock;
    private ResonanceDiskWrapper disk;
    private Inventory inventory;

    @BeforeEach
    void setup() {
        IRSAPI api = mock(IRSAPI.class);
        when(api.getComparer()).thenReturn(new Comparer());
        apiMock = mockStatic(API.class);
        apiMock.when(API::instance).thenReturn(api);
        disk = spy(new ResonanceDiskWrapper(new ItemStorageDisk(null, 2304, UUID.randomUUID())));
        inventory = new Inventory(mock(Player.class));
    }

    @AfterEach
    void closeApi() { apiMock.close(); }

    @Test
    void bothHotbarsUseTheSeparatedVanillaTextureRowsAndOriginalSlotNumbers() {
        var menu = new ResonanceBackpackContainer(0, inventory, disk, null);
        int[] rowStarts = {18, 36, 54, 76, 107, 125, 143, 165};
        for (int i = 0; i < 72; i++) {
            var slot = menu.getSlot(i);
            assertEquals(i < 36 ? i : (i + 9) % 36, slot.getSlotIndex());
            assertEquals(8 + (i % 9) * 18, slot.x);
            assertEquals(rowStarts[i / 9], slot.y);
        }
    }

    @Test
    void sidebarRequiresCurrentNativeTerminalAndTheDiskActuallyDisplayedByTheMenu() {
        var env = RsiTestKit.mockEnv();
        var player = env.player();
        var mods = mock(ModList.class);
        when(mods.isLoaded(ModIds.REFINED_STORAGE)).thenReturn(true);
        when(player.isAlive()).thenReturn(true);
        when(env.menu().stillValid(player)).thenReturn(true);
        when(env.server().getLevel(Level.OVERWORLD)).thenReturn(env.level());
        INetwork first = mock(INetwork.class, RETURNS_DEEP_STUBS);
        INetwork second = mock(INetwork.class, RETURNS_DEEP_STUBS);
        var otherDisk = mock(ResonanceDiskWrapper.class);
        when(first.getItemStorageCache().getStorages()).thenReturn(List.of(otherDisk));
        when(second.getItemStorageCache().getStorages()).thenReturn(List.of(disk));
        try (var loaded = mockStatic(ModList.class); var nodes = mockStatic(NetworkUtils.class)) {
            loaded.when(ModList::get).thenReturn(mods);
            RSOptionalBootstrap.registerResonanceMenuAccess();
            nodes.when(() -> NetworkUtils.getNetworkFromNode(any())).thenCallRealMethod();
            var a = wirelessTerminal(env, nodes, new BlockPos(1, 2, 3), first);
            var b = wirelessTerminal(env, nodes, new BlockPos(4, 5, 6), second);
            RSIntegrationNetwork.rememberResolvedNetwork(player, first);
            RSIntegrationNetwork.rememberActiveSidePanelNetwork(env.playerId(), first);
            var ordinary = new ItemStack(Items.COMPASS);
            ordinary.setTag(a.getTag().copy());
            env.inventory().setItem(0, ordinary);
            assertNull(RSIntegrationNetwork.resolveSidePanelAccess(player));
            env.inventory().setItem(1, a);
            assertSame(first, RSIntegrationNetwork.resolveSidePanelAccess(player)); // 无需先展开侧栏。
            var grid = mock(GridContainerMenu.class);
            var aware = mock(INetworkAwareGrid.class);
            when(aware.getNetwork()).thenReturn(second);
            when(grid.getGrid()).thenReturn(aware);
            when(grid.stillValid(player)).thenReturn(true);
            player.containerMenu = grid;
            assertSame(second, RSIntegrationNetwork.resolveSidePanelAccess(player)); // 当前菜单优先于随身终端。
            when(grid.stillValid(player)).thenReturn(false);
            assertNull(RSIntegrationNetwork.resolveSidePanelAccess(player));

            var remote = mock(WirelessGrid.class);
            when(remote.getNetwork()).thenReturn(second);
            when(grid.getGrid()).thenReturn(remote);
            when(grid.stillValid(player)).thenReturn(true);
            assertNull(RSIntegrationNetwork.resolveSidePanelAccess(player)); // 无线菜单缓存的地址不够。
            env.inventory().offhand.set(0, b);
            assertSame(second, RSIntegrationNetwork.resolveSidePanelAccess(player));
            env.inventory().offhand.set(0, ItemStack.EMPTY);
            assertNull(RSIntegrationNetwork.resolveSidePanelAccess(player));

            player.containerMenu = new ResonanceBackpackContainer(1, env.inventory(), disk, null);
            assertNull(RSIntegrationNetwork.resolveSidePanelAccess(player)); // 同后端但不是同一磁盘。
            env.inventory().offhand.set(0, b);
            assertSame(second, RSIntegrationNetwork.resolveSidePanelAccess(player));
            env.inventory().offhand.set(0, ItemStack.EMPTY);
            assertNull(RSIntegrationNetwork.resolveSidePanelAccess(player));
            env.inventory().setItem(1, ItemStack.EMPTY);
            player.containerMenu = env.menu();
            assertNull(RSIntegrationNetwork.resolveSidePanelAccess(player)); // 旧网络和带标签的普通物品不能续权。
        } finally {
            RSIntegrationNetwork.invalidateNetworkResolution(env.playerId());
        }
    }

    /** 使用 RS 无线网格的真实 applyNetwork 路径，只替代服务端世界里的方块与节点。 */
    private static ItemStack wirelessTerminal(RsiTestKit.MockEnv env, MockedStatic<NetworkUtils> nodes,
                                              BlockPos pos, INetwork network) {
        var terminal = mock(WirelessGridItem.class);
        var stack = spy(new ItemStack(Items.COMPASS));
        doReturn(terminal).when(stack).getItem();
        doCallRealMethod().when(terminal).applyNetwork(eq(env.server()), same(stack), any(), any());
        var tag = stack.getOrCreateTag();
        tag.putString("Dimension", Level.OVERWORLD.location().toString());
        tag.putInt("NodeX", pos.getX());
        tag.putInt("NodeY", pos.getY());
        tag.putInt("NodeZ", pos.getZ());
        var node = mock(INetworkNode.class);
        when(node.getNetwork()).thenReturn(network);
        var block = mock(BlockEntity.class);
        nodes.when(() -> NetworkUtils.getNodeFromBlockEntity(block)).thenReturn(node);
        when(env.level().isLoaded(pos)).thenReturn(true);
        when(env.level().getBlockEntity(pos)).thenReturn(block);
        return stack;
    }

    @Test
    void taggedAmmoStacksButOtherTaggedPassiveItemsRemainSingle() {
        assertFalse(ResonanceStackRules.isLogicallyNonStackable(ammo("tacz:9mm", 64)));
        ItemStack passive = new ItemStack(Items.PAPER, 64);
        passive.getOrCreateTag().putString("effect", "passive");
        assertTrue(ResonanceStackRules.isLogicallyNonStackable(passive));
        assertTrue(ResonanceStackRules.isLogicallyNonStackable(new ItemStack(Items.DIAMOND_SWORD)));
    }

    @Test
    void realTaczAmmoWithDynamicStackSizeSplitsWithoutLosingRounds() {
        CommonAmmoIndex ammoIndex = mock(CommonAmmoIndex.class);
        when(ammoIndex.getStackSize()).thenReturn(128);
        try (MockedStatic<TimelessAPI> resources = mockStatic(TimelessAPI.class)) {
            resources.when(() -> TimelessAPI.getCommonAmmoIndex(new ResourceLocation("tacz", "9mm")))
                    .thenReturn(Optional.of(ammoIndex));
            ItemStack original = nativeAmmo("tacz:9mm", 128);
            assertEquals(128, original.getMaxStackSize());
            assertFalse(ResonanceStackRules.isLogicallyNonStackable(original));
            inventory.setItem(9, original);
            ResonanceBackpackContainer menu = menu();

            menu.quickMoveStack(null, 36);

            assertTrue(inventory.getItem(9).isEmpty());
            assertEquals(128, disk.getStored());
            assertEquals(2, disk.storedStacks().size());
            assertEquals(64, menu.getSlot(0).getItem().getCount());
            assertEquals(64, menu.getSlot(1).getItem().getCount());
        }
    }

    @Test
    void shiftStoresAndRetrievesTheWholeAmmoStackWithoutLosingNbt() {
        ItemStack original = ammo("tacz:9mm", 64);
        original.getOrCreateTag().putString("custom", "retained");
        inventory.setItem(9, original.copy());
        ResonanceBackpackContainer menu = menu();

        assertEquals(64, menu.quickMoveStack(null, 36).getCount());
        assertTrue(inventory.getItem(9).isEmpty());
        assertEquals(64, disk.getStored());
        assertEquals(1, disk.storedStacks().size());
        assertTrue(ItemStack.isSameItemSameTags(original, menu.getSlot(0).getItem()));
        assertEquals(64, menu.quickMoveStack(null, 0).getCount());
        assertEquals(0, disk.getStored());
        assertEquals(64, inventory.countItem(original.getItem()));
        assertTrue(ItemStack.isSameItemSameTags(original, inventory.getItem(8)));
    }

    @Test
    void shiftFillsExistingAmmoBeforeUsingAnotherSlotAndKeepsCalibersSeparate() {
        disk.insertView(7, ammo("tacz:9mm", 60), 60, false);
        disk.insertView(1, ammo("tacz:556x45", 20), 20, false);
        inventory.setItem(9, ammo("tacz:9mm", 10));
        ResonanceBackpackContainer menu = menu();

        menu.quickMoveStack(null, 36);

        assertEquals(64, menu.getSlot(7).getItem().getCount());
        assertEquals(6, menu.getSlot(0).getItem().getCount());
        assertEquals(20, menu.getSlot(1).getItem().getCount());
        assertEquals("tacz:556x45", menu.getSlot(1).getItem().getTag().getString("AmmoId"));
        assertEquals(90, disk.getStored());
    }

    @Test
    void fullLogicalSlotsKeepTheUnacceptedAmmoInThePlayerInventory() {
        for (int slot = 0; slot < 36; slot++) disk.insertView(slot, ammo("tacz:9mm", 64), 64, false);
        // 留出 4 个位置，但不留空槽。
        disk.extractExactView(0, ammo("tacz:9mm", 64), 4, false);
        inventory.setItem(9, ammo("tacz:9mm", 10));
        ResonanceBackpackContainer menu = menu();

        menu.quickMoveStack(null, 36);

        assertEquals(6, inventory.getItem(9).getCount());
        assertEquals(2304, disk.getStored());
        assertTrue(menu.quickMoveStack(null, 36).isEmpty());
        assertEquals(6, inventory.getItem(9).getCount());
    }

    @Test
    void rejectedDiskWritesLeaveTheSourceStackIntact() {
        inventory.setItem(9, ammo("tacz:9mm", 64));
        ResonanceBackpackContainer menu = menu();
        doReturn(ResonanceStorageView.SlotMutationResult.REJECTED)
                .when(disk).reconcileSlotView(anyInt(), any(), any());

        assertTrue(menu.quickMoveStack(null, 36).isEmpty());
        assertEquals(64, inventory.getItem(9).getCount());
        assertEquals(0, disk.getStored());
    }

    @Test
    void taggedSingleSlotItemsKeepOverflowInsteadOfTruncatingIt() {
        ItemStack stack = new ItemStack(Items.PAPER, 64);
        stack.getOrCreateTag().putString("effect", "passive");
        inventory.setItem(9, stack);
        ResonanceBackpackContainer menu = menu();

        menu.quickMoveStack(null, 36);

        assertEquals(36, disk.getStored());
        assertEquals(28, inventory.getItem(9).getCount());
        assertTrue(disk.storedStacks().stream().allMatch(stored -> stored.stack().getCount() == 1));
    }

    private ResonanceBackpackContainer menu() {
        return new ResonanceBackpackContainer(0, inventory, disk, null);
    }
}
