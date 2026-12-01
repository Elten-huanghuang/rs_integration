package com.huanghuang.rsintegration.mods.rs;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.INetworkAwareGrid;
import com.refinedmods.refinedstorage.api.network.grid.handler.IItemGridHandler;
import com.refinedmods.refinedstorage.api.network.item.INetworkItemManager;
import com.refinedmods.refinedstorage.api.network.security.ISecurityManager;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.tracker.IStorageTracker;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.container.slot.legacy.LegacyDisabledSlot;
import io.netty.buffer.Unpooled;
import net.minecraft.core.NonNullList;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import net.minecraft.world.item.enchantment.Enchantments;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RSBulkTransferTest extends BootstrapTest {
    @Test
    void fillsEmptyInventoryWithoutAStackToSeedIt() {
        Inventory inventory = new Inventory(null);
        ItemStack key = new ItemStack(Items.COBBLESTONE);

        assertEquals(36 * 64, RSBulkTransfer.fill(inventory, key, key::copyWithCount));
        assertTrue(inventory.items.stream().allMatch(stack -> stack.is(Items.COBBLESTONE) && stack.getCount() == 64));
    }

    @Test
    void topsOffExistingStacksBeforeUsingEmptySlotsAndStopsWhenStockRunsOut() {
        Inventory inventory = new Inventory(null);
        ItemStack key = new ItemStack(Items.COBBLESTONE);
        inventory.setItem(12, new ItemStack(Items.COBBLESTONE, 60));
        inventory.setItem(15, new ItemStack(Items.COBBLESTONE, 62));
        List<Integer> requests = new ArrayList<>();
        IntFunction<ItemStack> extract = stock(key, 70);

        assertEquals(70, RSBulkTransfer.fill(inventory, key, count -> {
            requests.add(count);
            return extract.apply(count);
        }));
        assertEquals(List.of(4, 2, 64, 64), requests);
        assertEquals(64, inventory.getItem(12).getCount());
        assertEquals(64, inventory.getItem(15).getCount());
        assertEquals(64, inventory.getItem(0).getCount());
        assertTrue(inventory.getItem(1).isEmpty());
    }

    @Test
    void takesOnlyWhatFitsAndNeverExtractsFromAFullInventory() {
        Inventory inventory = new Inventory(null);
        inventory.items.replaceAll(ignored -> new ItemStack(Items.DIRT, 64));
        ItemStack key = new ItemStack(Items.COBBLESTONE);
        inventory.setItem(20, key.copyWithCount(63));

        assertEquals(1, RSBulkTransfer.fill(inventory, key, count -> {
            assertEquals(1, count);
            return key.copyWithCount(count);
        }));
        assertEquals(0, RSBulkTransfer.fill(inventory, key, count -> fail("背包满时不能扣库存")));
    }

    @Test
    void unstackableTotemsOccupyOneSlotEach() {
        Inventory inventory = new Inventory(null);
        ItemStack key = new ItemStack(Items.TOTEM_OF_UNDYING);

        assertEquals(36, RSBulkTransfer.fill(inventory, key, key::copyWithCount));
        assertTrue(inventory.items.stream().allMatch(stack -> stack.is(Items.TOTEM_OF_UNDYING) && stack.getCount() == 1));
    }

    @Test
    void packetResolvesTheExactEnchantedBookFromTheCurrentGrid() {
        Fixture f = new Fixture();
        ItemStack wanted = EnchantedBookItem.createForEnchantment(new EnchantmentInstance(Enchantments.MENDING, 1));
        ItemStack other = EnchantedBookItem.createForEnchantment(new EnchantmentInstance(Enchantments.SHARPNESS, 5));
        f.inventory.setItem(0, other);
        UUID id = UUID.randomUUID();
        when(f.items.get(id)).thenReturn(wanted.copyWithCount(3));
        IntFunction<ItemStack> extract = stock(wanted, 3);
        when(f.network.extractItem(any(), anyInt(), eq(IComparer.COMPARE_NBT), eq(Action.PERFORM)))
                .thenAnswer(call -> {
                    assertTrue(ItemStack.isSameItemSameTags(wanted, call.getArgument(0)));
                    return extract.apply(call.getArgument(1));
                });

        RSBulkTransferPacket.extract(0, id).handle(f.player);

        assertSame(other, f.inventory.getItem(0));
        for (int i = 1; i <= 3; i++) assertTrue(ItemStack.matches(wanted, f.inventory.getItem(i)));
        assertTrue(f.inventory.getItem(4).isEmpty());
    }

    @Test
    void unknownItemStaleMenuAndMissingPermissionNeverWithdraw() {
        Fixture f = new Fixture();
        UUID id = UUID.randomUUID();
        RSBulkTransferPacket.extract(0, id).handle(f.player);
        when(f.items.get(id)).thenReturn(new ItemStack(Items.COBBLESTONE, 8));
        RSBulkTransferPacket.extract(1, id).handle(f.player);
        when(f.security.hasPermission(Permission.EXTRACT, f.player)).thenReturn(false);
        RSBulkTransferPacket.extract(0, id).handle(f.player);

        verify(f.network, never()).extractItem(any(), anyInt(), anyInt(), any());
        assertTrue(f.inventory.isEmpty());
    }

    @Test
    void depositOnlyTouchesTheClickedRegionAndKeepsRejectedItems() {
        Fixture f = new Fixture();
        IItemGridHandler insert = mock(IItemGridHandler.class);
        when(f.grid.getItemHandler()).thenReturn(insert);
        when(insert.onInsert(eq(f.player), any(), eq(false))).thenAnswer(call -> {
            ItemStack stack = call.getArgument(1);
            return stack.is(Items.COBBLESTONE) ? stack.copyWithCount(3) : ItemStack.EMPTY;
        });
        f.inventory.setItem(0, new ItemStack(Items.TOTEM_OF_UNDYING));
        f.inventory.setItem(9, new ItemStack(Items.COBBLESTONE, 12));
        f.inventory.setItem(10, new ItemStack(Items.DIAMOND));
        f.inventory.setItem(11, new ItemStack(Items.COMPASS));
        f.menu.slots.add(new Slot(new SimpleContainer(1), 0, 0, 0));
        f.menu.slots.add(new Slot(f.inventory, 9, 0, 0));
        f.menu.slots.add(new Slot(f.inventory, 10, 0, 0));
        f.menu.slots.add(new LegacyDisabledSlot(f.inventory, 11, 0, 0));
        f.menu.slots.add(new Slot(f.inventory, 0, 0, 0));
        f.menu.slots.add(new Slot(f.inventory, 12, 0, 0));
        f.menu.slots.add(new Slot(f.inventory, 1, 0, 0));

        RSBulkTransferPacket.deposit(0, 0).handle(f.player);
        verifyNoInteractions(insert);
        RSBulkTransferPacket.deposit(0, 5).handle(f.player);
        assertEquals(3, f.inventory.getItem(9).getCount());
        assertTrue(f.inventory.getItem(10).isEmpty());
        assertTrue(f.inventory.getItem(11).is(Items.COMPASS));
        assertTrue(f.inventory.getItem(0).is(Items.TOTEM_OF_UNDYING));
        verify(f.menu).broadcastChanges();
        RSBulkTransferPacket.deposit(0, 6).handle(f.player);
        assertTrue(f.inventory.getItem(0).isEmpty());
        assertEquals(3, f.inventory.getItem(9).getCount());
        verify(f.menu, times(2)).broadcastChanges();
    }

    @Test
    void packetRoundTripsBothDirectionsWithoutAClientQuantity() {
        for (RSBulkTransferPacket packet : List.of(RSBulkTransferPacket.extract(5, UUID.randomUUID()),
                RSBulkTransferPacket.deposit(5, 37))) {
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                RSBulkTransferPacket.encode(packet, buf);
                assertEquals(packet, RSBulkTransferPacket.decode(buf));
                assertFalse(buf.isReadable());
            } finally {
                buf.release();
            }
        }
    }

    private static IntFunction<ItemStack> stock(ItemStack key, int count) {
        AtomicInteger remaining = new AtomicInteger(count);
        return amount -> key.copyWithCount(Math.min(amount,
                remaining.getAndUpdate(before -> Math.max(0, before - amount))));
    }

    private static final class Fixture {
        final ServerPlayer player = mock(ServerPlayer.class);
        final Inventory inventory = new Inventory(player);
        final GridContainerMenu menu = mock(GridContainerMenu.class);
        final INetworkAwareGrid grid = mock(INetworkAwareGrid.class);
        final INetwork network = mock(INetwork.class);
        final ISecurityManager security = mock(ISecurityManager.class);
        final IStackList<ItemStack> items = mock(IStackList.class);

        Fixture() {
            player.containerMenu = menu;
            when(player.getInventory()).thenReturn(inventory);
            when(player.getUUID()).thenReturn(UUID.randomUUID());
            when(menu.getGrid()).thenReturn(grid);
            when(menu.stillValid(player)).thenReturn(true);
            // Mockito 不调用原版菜单构造器。
            try {
                var slots = GridContainerMenu.class.getField("slots");
                slots.setAccessible(true);
                slots.set(menu, NonNullList.create());
            } catch (ReflectiveOperationException exception) {
                throw new AssertionError(exception);
            }
            when(grid.getGridType()).thenReturn(GridType.NORMAL);
            when(grid.isGridActive()).thenReturn(true);
            when(grid.getNetwork()).thenReturn(network);
            when(network.canRun()).thenReturn(true);
            when(network.getSecurityManager()).thenReturn(security);
            when(network.getNetworkItemManager()).thenReturn(mock(INetworkItemManager.class));
            when(network.getItemStorageTracker()).thenReturn(mock(IStorageTracker.class));
            when(security.hasPermission(any(), eq(player))).thenReturn(true);
            IStorageCache<ItemStack> cache = mock(IStorageCache.class);
            when(network.getItemStorageCache()).thenReturn(cache);
            when(cache.getList()).thenReturn(items);
        }
    }
}
