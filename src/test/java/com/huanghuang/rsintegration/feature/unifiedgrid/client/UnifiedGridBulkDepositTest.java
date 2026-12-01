package com.huanghuang.rsintegration.feature.unifiedgrid.client;

import com.huanghuang.rsintegration.client.input.RSIKeyBindings;
import com.huanghuang.rsintegration.mods.rs.RSBulkTransferPacket;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.INetworkAwareGrid;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.container.slot.legacy.LegacyDisabledSlot;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;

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
}
