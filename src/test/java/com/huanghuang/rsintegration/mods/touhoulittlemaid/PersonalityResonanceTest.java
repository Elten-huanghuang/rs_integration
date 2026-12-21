package com.huanghuang.rsintegration.mods.touhoulittlemaid;

import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView.StoredStack;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceInventoryBridge;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalityResonanceTest extends BootstrapTest {
    private final ServerPlayer player = mock(ServerPlayer.class);
    private final ResonanceStorageView disk = mock(ResonanceStorageView.class);
    private final ItemStack template = new ItemStack(Items.BUNDLE);
    private final PersonalityResonance.Device device = new PersonalityResonance.Device(player, disk, 4, template);

    @Test
    void unavailableDeviceCannotConsumeMaid() {
        when(disk.extractExactView(4, template, 1, false)).thenReturn(ItemStack.EMPTY);
        assertFalse(device.store(stack -> fail("提取失败时不应收纳女仆")));
        verify(disk, never()).insertView(anyInt(), any(), anyInt(), anyBoolean());
    }

    @Test
    void returnsUpdatedDeviceToOriginalSlotWithoutChangingSnapshot() {
        var actual = template.copy();
        when(disk.extractExactView(4, template, 1, false)).thenReturn(actual);
        when(disk.insertView(4, actual, 1, false)).thenReturn(ItemStack.EMPTY);
        assertTrue(device.store(stack -> {
            stack.getOrCreateTag().putString("occupant", "maid");
            return true;
        }));
        assertFalse(template.hasTag());
        assertEquals("maid", actual.getTag().getString("occupant"));
        verify(disk).insertView(4, actual, 1, false);
        verify(disk).markDirty(player);
        verify(player, never()).getInventory();
    }

    @Test
    void rejectedWriteReturnsUpdatedDeviceWithoutBackendSlotTag() {
        var inventory = mock(Inventory.class);
        when(player.getInventory()).thenReturn(inventory);
        var actual = template.copy();
        when(disk.extractExactView(4, template, 1, false)).thenReturn(actual);
        when(disk.insertView(4, actual, 1, false)).thenAnswer(call -> {
            var rejected = actual.copy();
            rejected.getOrCreateTag().putInt("RSISlot", 4);
            return rejected;
        });
        assertTrue(device.store(stack -> {
            stack.getOrCreateTag().putString("occupant", "maid");
            return true;
        }));
        verify(inventory).placeItemBackInInventory(argThat(stack ->
                "maid".equals(stack.getTag().getString("occupant")) && !stack.getTag().contains("RSISlot")));
    }

    @Test
    void failedCallbackStillReturnsDevice() {
        var actual = template.copy();
        when(disk.extractExactView(4, template, 1, false)).thenReturn(actual);
        when(disk.insertView(4, actual, 1, false)).thenReturn(ItemStack.EMPTY);
        assertThrows(IllegalStateException.class, () -> device.store(stack -> { throw new IllegalStateException(); }));
        verify(disk).insertView(4, actual, 1, false);
    }

    @Test
    void collectsOnlyRecordsAcrossDisksInOriginalOrder() {
        var other = mock(ResonanceStorageView.class);
        when(disk.storedStacks()).thenReturn(List.of(new StoredStack(0, new ItemStack(Items.STONE)),
                new StoredStack(2, new ItemStack(Items.MUSIC_DISC_CAT))));
        when(other.storedStacks()).thenReturn(List.of(new StoredStack(3, new ItemStack(Items.MUSIC_DISC_13))));
        try (var bridge = mockStatic(ResonanceInventoryBridge.class)) {
            bridge.when(() -> ResonanceInventoryBridge.getViews(player)).thenReturn(List.of(disk, other));
            assertEquals(List.of(Items.MUSIC_DISC_CAT, Items.MUSIC_DISC_13),
                    PersonalityResonance.records(player).stream().map(ItemStack::getItem).toList());
        }
    }
}
