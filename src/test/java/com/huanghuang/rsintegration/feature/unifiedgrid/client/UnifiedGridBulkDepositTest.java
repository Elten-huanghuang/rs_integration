package com.huanghuang.rsintegration.feature.unifiedgrid.client;

import com.huanghuang.rsintegration.client.input.RSIKeyBindings;
import com.huanghuang.rsintegration.mods.rs.RSBulkTransferPacket;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.INetworkAwareGrid;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.container.slot.legacy.LegacyDisabledSlot;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.refinedmods.refinedstorage.util.ItemStackKey;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UnifiedGridBulkDepositTest extends BootstrapTest {
    @ParameterizedTest
    @EnumSource(value = ClickType.class, names = {"PICKUP", "QUICK_MOVE", "PICKUP_ALL"})
    void sendsOneRegionRequestForAnEmptyPlayerSlotAndLeavesFocusAlone(ClickType type) {
        Fixture f = new Fixture();
        Slot empty = new Slot(f.inventory, 12, 0, 0);
        empty.index = 42;
        assertFalse(empty.hasItem());

        try (MockedStatic<RSIKeyBindings> keys = mockStatic(RSIKeyBindings.class)) {
            keys.when(RSIKeyBindings::isBulkTransferHeld).thenReturn(true);
            assertTrue(f.click(empty, 0, type));
        }

        assertEquals(List.of(RSBulkTransferPacket.deposit(f.menu.containerId, empty.index)), f.sent);
        verify(f.screen, never()).setFocused(nullable(GuiEventListener.class));
    }

    @ParameterizedTest
    @EnumSource(value = ClickType.class, names = {"PICKUP", "QUICK_MOVE", "PICKUP_ALL"},
            mode = EnumSource.Mode.EXCLUDE)
    void nonClickSlotActionsAreNotInterceptedEvenWithButtonZero(ClickType type) {
        Fixture f = new Fixture();
        try (MockedStatic<RSIKeyBindings> keys = mockStatic(RSIKeyBindings.class)) {
            keys.when(RSIKeyBindings::isBulkTransferHeld).thenReturn(true);
            assertFalse(f.click(new Slot(f.inventory, 0, 0, 0), 0, type));
        }
        assertTrue(f.sent.isEmpty());
    }

    @Test
    void onlyHandlesLeftClickWithTheBindingHeldOnAnEnabledPlayerSlot() {
        Fixture f = new Fixture();
        Slot hotbar = new Slot(f.inventory, 0, 0, 0);
        try (MockedStatic<RSIKeyBindings> keys = mockStatic(RSIKeyBindings.class)) {
            assertFalse(f.click(hotbar, 0, ClickType.PICKUP));
            keys.when(RSIKeyBindings::isBulkTransferHeld).thenReturn(true);
            assertFalse(f.click(hotbar, 1, ClickType.PICKUP));
            assertFalse(f.click(null, 0, ClickType.PICKUP));
            assertFalse(f.click(new Slot(new SimpleContainer(1), 0, 0, 0), 0, ClickType.PICKUP));
            assertFalse(f.click(new LegacyDisabledSlot(f.inventory, 0, 0, 0), 0, ClickType.PICKUP));
            assertFalse(f.click(new Slot(f.inventory, Inventory.SLOT_OFFHAND, 0, 0), 0, ClickType.PICKUP));
        }
        assertTrue(f.sent.isEmpty());
    }

    private static final class Fixture {
        private final GridScreen screen = mock(GridScreen.class);
        private final GridContainerMenu menu = mock(GridContainerMenu.class);
        private final Inventory inventory = new Inventory(null);
        private final List<RSBulkTransferPacket> sent = new ArrayList<>();

        private Fixture() {
            Player player = mock(Player.class);
            INetworkAwareGrid grid = mock(INetworkAwareGrid.class);
            when(player.getInventory()).thenReturn(inventory);
            when(screen.getGrid()).thenReturn(grid);
            when(grid.getGridType()).thenReturn(GridType.NORMAL);
            when(grid.isGridActive()).thenReturn(true);
            when(screen.getMenu()).thenReturn(menu);
            when(menu.getPlayer()).thenReturn(player);
        }

        private boolean click(Slot slot, int button, ClickType type) {
            return UnifiedGridClient.bulkDeposit(screen, slot, button, type, sent::add);
        }
    }

    @Nested
    class JeiTrackerTests {
        @ParameterizedTest
        @ValueSource(longs = {123L, Long.MAX_VALUE})
        void preservesRemainderAfterAnInitiallyOverflowingTotalDecreases(long otherQuantity) {
            LongItemGridStack hugeStone = new LongItemGridStack(
                    UUID.randomUUID(), null, new ItemStack(Items.STONE), false, null, Long.MAX_VALUE);
            ItemStack emptyTagStone = new ItemStack(Items.STONE);
            emptyTagStone.setTag(new CompoundTag());
            LongItemGridStack otherStone = new LongItemGridStack(
                    UUID.randomUUID(), null, emptyTagStone, false, null, otherQuantity);

            Map<ItemStackKey, Integer> stored = new HashMap<>();
            Consumer<UnifiedGridView.QuantityChange> listener = attachTracker(stored, hugeStone, otherStone);
            ItemStackKey key = UnifiedGridJeiTracker.normalizedKey(new ItemStack(Items.STONE));

            assertEquals(1, stored.size());
            assertEquals(Integer.MAX_VALUE, stored.get(key));

            // 超出 long 上限的总数也必须保留余量，移除第一个条目后仍能恢复准确数量。
            listener.accept(new UnifiedGridView.QuantityChange(hugeStone, Long.MAX_VALUE, 0L));
            assertEquals((int) Math.min(Integer.MAX_VALUE, otherQuantity), stored.get(key));
            listener.accept(new UnifiedGridView.QuantityChange(otherStone, otherQuantity, 7L));
            assertEquals(7, stored.get(key));
        }

        @Test
        void preservesRemainderAfterAQuantityIncreaseOverflowsLong() {
            LongItemGridStack hugeStone = new LongItemGridStack(
                    UUID.randomUUID(), null, new ItemStack(Items.STONE), false, null, Long.MAX_VALUE);
            ItemStack emptyTagStone = new ItemStack(Items.STONE);
            emptyTagStone.setTag(new CompoundTag());
            LongItemGridStack otherStone = new LongItemGridStack(
                    UUID.randomUUID(), null, emptyTagStone, false, null, 0L);

            Map<ItemStackKey, Integer> stored = new HashMap<>();
            Consumer<UnifiedGridView.QuantityChange> listener = attachTracker(stored, hugeStone, otherStone);
            ItemStackKey key = UnifiedGridJeiTracker.normalizedKey(new ItemStack(Items.STONE));

            assertEquals(Integer.MAX_VALUE, stored.get(key));
            listener.accept(new UnifiedGridView.QuantityChange(otherStone, 0L, Long.MAX_VALUE));
            assertEquals(Integer.MAX_VALUE, stored.get(key));
            listener.accept(new UnifiedGridView.QuantityChange(hugeStone, Long.MAX_VALUE, 0L));
            assertEquals(Integer.MAX_VALUE, stored.get(key));
            listener.accept(new UnifiedGridView.QuantityChange(otherStone, Long.MAX_VALUE, 7L));
            assertEquals(7, stored.get(key));
            listener.accept(new UnifiedGridView.QuantityChange(otherStone, 7L, 0L));
            assertEquals(0, stored.get(key));
        }

        private Consumer<UnifiedGridView.QuantityChange> attachTracker(
                Map<ItemStackKey, Integer> stored, LongItemGridStack... stacks) {
            UnifiedGridView view = mock(UnifiedGridView.class);
            AtomicReference<Consumer<UnifiedGridView.QuantityChange>> listener = new AtomicReference<>();
            doAnswer(inv -> {
                listener.set(inv.getArgument(0));
                return null;
            }).when(view).addQuantityListener(any());
            when(view.getAllStacks()).thenReturn(List.of(stacks));
            UnifiedGridJeiTracker.attach(view, stored);
            return listener.get();
        }

        @Test
        void keepsSingleNormalizedExactKeyAndTracksLongQuantitiesWithoutUnderflow() {
            UnifiedGridView view = mock(UnifiedGridView.class);
            AtomicReference<Consumer<UnifiedGridView.QuantityChange>> listener = new AtomicReference<>();
            doAnswer(inv -> {
                listener.set(inv.getArgument(0));
                return null;
            }).when(view).addQuantityListener(any());

            ItemStack emptyTagStone = new ItemStack(Items.STONE, 1);
            emptyTagStone.setTag(new CompoundTag());
            LongItemGridStack hugeStone = new LongItemGridStack(
                    UUID.randomUUID(), null, emptyTagStone, false, null, 3_000_000_000L);

            ItemStack enchantedSword = new ItemStack(Items.DIAMOND_SWORD, 1);
            enchantedSword.getOrCreateTag().putInt("custom", 1);
            LongItemGridStack taggedSword = new LongItemGridStack(
                    UUID.randomUUID(), null, enchantedSword, false, null, 5L);

            when(view.getAllStacks()).thenReturn(List.of(hugeStone, taggedSword));

            Map<ItemStackKey, Integer> stored = new HashMap<>();
            UnifiedGridJeiTracker.attach(view, stored);

            // 空 tag 归一化到无 tag key；带非空 NBT 仅写入独立精确 key，不额外写入无 tag fallback key。
            assertEquals(2, stored.size());
            assertEquals(Integer.MAX_VALUE, stored.get(UnifiedGridJeiTracker.normalizedKey(new ItemStack(Items.STONE, 1))));
            assertEquals(5, stored.get(UnifiedGridJeiTracker.normalizedKey(enchantedSword)));
            assertNull(stored.get(UnifiedGridJeiTracker.normalizedKey(new ItemStack(Items.DIAMOND_SWORD, 1))));

            // 初始 30 亿减少 25 亿后应为 5 亿，不能因 int 截断而错算归零。
            listener.get().accept(new UnifiedGridView.QuantityChange(hugeStone, 3_000_000_000L, 500_000_000L));
            assertEquals(500_000_000, stored.get(UnifiedGridJeiTracker.normalizedKey(new ItemStack(Items.STONE, 1))));
        }
    }
}
