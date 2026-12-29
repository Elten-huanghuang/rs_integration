package com.huanghuang.rsintegration.network.binding;

import com.huanghuang.rsintegration.crafting.runtime.MachineDispatchPlanner;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MachineFavoritesSavedDataTest {
    @Test
    void enforcesPerPlayerLimitAndPreservesInsertionOrder() {
        MachineFavoritesSavedData data = new MachineFavoritesSavedData();
        UUID player = UUID.randomUUID();
        for (int index = 0; index < MachineFavoritesSavedData.MAX_FAVORITES; index++) {
            assertEquals(MachineFavoritesSavedData.ToggleResult.ADDED,
                    data.toggle(player, key(index)));
        }

        assertEquals(MachineFavoritesSavedData.ToggleResult.LIMIT_REACHED,
                data.toggle(player, key(99)));
        assertEquals(MachineFavoritesSavedData.MAX_FAVORITES,
                data.getFavorites(player).size());
        assertEquals(key(0), data.getFavorites(player).get(0));
    }

    @Test
    void keepsPlayersIsolatedAndRemovesOnlyTheRequestedMachine() {
        MachineFavoritesSavedData data = new MachineFavoritesSavedData();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        data.toggle(first, key(1));
        data.toggle(first, key(2));
        data.toggle(second, key(3));

        assertTrue(data.remove(first, key(1)));
        assertEquals(java.util.List.of(key(2)), data.getFavorites(first));
        assertEquals(java.util.List.of(key(3)), data.getFavorites(second));
        assertFalse(data.remove(first, key(1)));
    }

    @Test
    void removesFavoritesAtUnboundMachineEvenWhenLegacyBlockKeyDiffers() {
        MachineFavoritesSavedData data = new MachineFavoritesSavedData();
        UUID player = UUID.randomUUID();
        ResourceLocation dimension = new ResourceLocation("minecraft", "overworld");
        BlockPos machinePos = new BlockPos(12, 64, -9);
        MachineFavoriteKey legacy = new MachineFavoriteKey(dimension, machinePos,
                "oldmod||block.oldmod.machine");
        MachineFavoriteKey other = key(3);
        data.toggle(player, legacy);
        data.toggle(player, other);

        assertTrue(data.removeAt(player, dimension, machinePos));
        assertEquals(java.util.List.of(other), data.getFavorites(player));
    }

    @Test
    void roundTripsSavedData() {
        MachineFavoritesSavedData original = new MachineFavoritesSavedData();
        UUID player = UUID.randomUUID();
        original.toggle(player, key(4));
        original.toggle(player, key(5));
        original.toggleBlocked(player, key(6));

        CompoundTag encoded = original.save(new CompoundTag());
        MachineFavoritesSavedData decoded = MachineFavoritesSavedData.load(encoded);

        assertEquals(original.getFavorites(player), decoded.getFavorites(player));
        assertEquals(original.getBlocked(player), decoded.getBlocked(player));
    }

    @Test
    void blockedMachinesAreIndependentFromFavoritesAndRemovedByPosition() {
        MachineFavoritesSavedData data = new MachineFavoritesSavedData();
        UUID player = UUID.randomUUID();
        MachineFavoriteKey blocked = key(7);
        MachineFavoriteKey favorite = key(8);

        assertEquals(MachineFavoritesSavedData.ToggleResult.ADDED,
                data.toggleBlocked(player, blocked));
        data.toggle(player, favorite);
        assertTrue(data.isBlocked(player, blocked));
        assertEquals(java.util.List.of(blocked), data.getBlocked(player));
        assertEquals(java.util.List.of(favorite), data.getFavorites(player));

        assertTrue(data.removeAt(player, blocked.dimension(), blocked.pos()));
        assertFalse(data.isBlocked(player, blocked));
        assertEquals(java.util.List.of(favorite), data.getFavorites(player));
    }

    @Test
    void batchBlocklistUpdatesOnlyChangedEntriesAndSavesOncePerOperation() {
        MachineFavoritesSavedData data = new MachineFavoritesSavedData();
        UUID player = UUID.randomUUID();
        MachineFavoriteKey first = key(10);
        MachineFavoriteKey second = key(11);
        data.toggleBlocked(player, first);

        assertEquals(1, data.setBlocked(player, List.of(first, second), true));
        assertEquals(List.of(first, second), data.getBlocked(player));
        assertEquals(0, data.setBlocked(player, List.of(first, second), true));
        assertEquals(2, data.setBlocked(player, List.of(first, second), false));
        assertTrue(data.getBlocked(player).isEmpty());
    }

    private static MachineFavoriteKey key(int index) {
        return new MachineFavoriteKey(new ResourceLocation("minecraft", "overworld"),
                new BlockPos(index, 64, -index), "block.example.machine_" + index);
    }

    @Test
    void prioritiesPersistAndOnlyReorderPeersWithStableFallbackAndImmediateUpdates() {
        var data = new MachineFavoritesSavedData();
        UUID player = UUID.randomUUID();
        var first = key(1);
        var second = new MachineFavoriteKey(first.dimension(), first.pos().above(), first.blockKey());
        var other = key(3);
        var a = new BoundMachine(first.dimension(), first.pos(), null, first.blockKey());
        var b = new BoundMachine(second.dimension(), second.pos(), null, second.blockKey());
        var c = new BoundMachine(other.dimension(), other.pos(), null, other.blockKey());
        var machines = new ArrayList<>(List.of(b, c, a));
        AltarBindingRegistry.orderByPriority(machines, data.priorities(player));
        assertEquals(List.of(b, c, a), machines);
        assertTrue(data.setPriority(player, second, 8));
        assertTrue(data.setPriority(player, other, 9));
        assertFalse(data.setPriority(player, first, Integer.MIN_VALUE));
        var loaded = MachineFavoritesSavedData.load(data.save(new CompoundTag()));
        AltarBindingRegistry.orderByPriority(machines, loaded.priorities(player));
        assertEquals(List.of(b, c, a), machines);
        assertTrue(loaded.priorities(UUID.randomUUID()).isEmpty());
        var fallback = MachineDispatchPlanner.filterCandidates(machines, m -> m != b, m -> m != c);
        assertEquals(List.of(a), fallback.usable());
        assertTrue(MachineDispatchPlanner.filterCandidates(machines, m -> false, m -> true).usable().isEmpty());
        assertEquals(data.priorityFingerprint(player), loaded.priorityFingerprint(player));
        assertTrue(loaded.setPriority(player, first, 10));
        assertFalse(data.priorityFingerprint(player) == loaded.priorityFingerprint(player));
        AltarBindingRegistry.orderByPriority(machines, loaded.priorities(player));
        assertEquals(List.of(a, c, b), machines);
        assertTrue(loaded.removeAt(player, first.dimension(), first.pos()));
        assertFalse(loaded.priorities(player).containsKey(first));
        AltarBindingRegistry.orderByPriority(machines, loaded.priorities(player));
        assertEquals(List.of(b, c, a), machines);
    }

    @Test
    void defaultAndEqualPriorityPreserveLocalDimensionAndDontDirtyNoOps() {
        var data = new MachineFavoritesSavedData();
        UUID player = UUID.randomUUID();
        var remote = key(1);
        var local = new MachineFavoriteKey(new ResourceLocation("minecraft", "the_nether"),
                remote.pos(), remote.blockKey());
        var a = new BoundMachine(local.dimension(), local.pos(), null, local.blockKey());
        var b = new BoundMachine(remote.dimension(), remote.pos(), null, remote.blockKey());
        var ordered = new ArrayList<>(List.of(a, b));
        AltarBindingRegistry.orderByPriority(ordered, data.priorities(player));
        assertEquals(List.of(a, b), ordered);
        assertTrue(data.setPriority(player, local, 9));
        assertTrue(data.setPriority(player, remote, 9));
        AltarBindingRegistry.orderByPriority(ordered, data.priorities(player));
        assertEquals(List.of(a, b), ordered);
        assertTrue(data.setPriority(player, remote, MachineFavoritesSavedData.MAX_PRIORITY));
        data.setDirty(false);
        assertFalse(data.setPriority(player, remote, MachineFavoritesSavedData.MAX_PRIORITY + 1));
        assertFalse(data.setPriority(player, remote, MachineFavoritesSavedData.MAX_PRIORITY));
        assertFalse(data.isDirty());
        AltarBindingRegistry.orderByPriority(ordered, data.priorities(player));
        assertEquals(List.of(b, a), ordered);
    }

    @Test
    void destroyingBindingClearsOfflinePreferencesAcrossPlayersOnlyAtThatPosition() {
        var data = new MachineFavoritesSavedData();
        UUID player1 = UUID.randomUUID();
        UUID player2 = UUID.randomUUID();
        var removed = key(1);
        var unaffected = key(2);
        data.toggle(player1, removed);
        data.toggleBlocked(player2, removed);
        data.setPriority(player2, removed, -12);
        data.toggle(player2, unaffected);
        data.removeEverywhereAt(removed.dimension(), removed.pos());
        assertTrue(data.getFavorites(player1).isEmpty());
        assertTrue(data.getBlocked(player2).isEmpty());
        assertTrue(data.priorities(player2).isEmpty());
        assertEquals(List.of(unaffected), data.getFavorites(player2));
    }

}
