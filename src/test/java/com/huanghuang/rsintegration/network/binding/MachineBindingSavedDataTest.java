package com.huanghuang.rsintegration.network.binding;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MachineBindingSavedDataTest {
    private static final ResourceLocation OVERWORLD =
            new ResourceLocation("minecraft", "overworld");

    @Test
    void switchingFurnaceModeUpdatesEveryMatchingBookButKeepsIdentity() {
        MachineBindingSavedData data = new MachineBindingSavedData();
        BlockPos pos = new BlockPos(8, 64, 9);
        String id = "block.betterfurnacesreforged.iron_furnace";
        UUID first = UUID.randomUUID(), second = UUID.randomUUID(), stale = UUID.randomUUID();
        MachineEndpointId endpoint = MachineEndpointId.create();
        String registryKey = "betterfurnacesreforged:iron_furnace";
        String oldKey = "vanilla_furnace||" + id;
        var oldEntry = new BindingStorage.BindingEntry(OVERWORLD, pos, oldKey, registryKey, null);
        data.put(first, endpoint, oldEntry.withCustomName("主炉"));
        data.put(second, MachineEndpointId.create(), oldEntry);
        data.put(stale, MachineEndpointId.create(),
                new BindingStorage.BindingEntry(OVERWORLD, pos, oldKey, "example:other", null));
        long revision = data.endpoints(first).get(0).revision();
        var prefs = new MachineFavoritesSavedData();
        UUID offlinePlayer = UUID.randomUUID();
        var oldFavorite = new MachineFavoriteKey(OVERWORLD, pos, oldKey);
        var expectedFavorite = new MachineFavoriteKey(OVERWORLD, pos, "vanilla_smoker||" + id);
        var unrelated = new MachineFavoriteKey(OVERWORLD, pos.east(), oldKey);
        prefs.toggle(offlinePlayer, oldFavorite);
        prefs.toggle(offlinePlayer, unrelated);
        prefs.toggleBlocked(offlinePlayer, oldFavorite);
        prefs.setPriority(offlinePlayer, oldFavorite, 56);

        assertFalse(data.updateMachinePrefix(OVERWORLD, pos, "block.example.another", registryKey,
                "vanilla_smoker", prefs));
        assertTrue(data.updateMachinePrefix(OVERWORLD, pos, id, registryKey, "vanilla_smoker", prefs));
        assertFalse(data.updateMachinePrefix(OVERWORLD, pos, id, registryKey, "vanilla_smoker", prefs));
        assertTrue(data.endpoints(first).get(0).revision() > revision);
        assertEquals("主炉", data.bindings(first).get(0).customName());
        assertEquals(endpoint, data.endpointId(first, OVERWORLD, pos));
        assertEquals("vanilla_smoker||" + id, data.bindings(second).get(0).blockKey());
        assertEquals(oldKey, data.bindings(stale).get(0).blockKey());

        var restored = MachineFavoritesSavedData.load(prefs.save(new CompoundTag()));
        assertEquals(List.of(expectedFavorite, unrelated), restored.getFavorites(offlinePlayer));
        assertTrue(restored.isBlocked(offlinePlayer, expectedFavorite));
        assertFalse(restored.isBlocked(offlinePlayer, oldFavorite));
        assertEquals(56, restored.priority(offlinePlayer, expectedFavorite));
        assertEquals(0, restored.priority(offlinePlayer, oldFavorite));

        assertTrue(data.updateMachinePrefix(OVERWORLD, pos, id, registryKey, "vanilla_furnace", restored));
        assertEquals(List.of(oldFavorite, unrelated), restored.getFavorites(offlinePlayer));
        assertEquals(56, restored.priority(offlinePlayer, oldFavorite));
        restored.removeEverywhereAt(OVERWORLD, pos);
        data.remove(first, OVERWORLD, pos);
        data.put(first, MachineEndpointId.create(), oldEntry);
        assertEquals(List.of(unrelated), restored.getFavorites(offlinePlayer));
        assertFalse(restored.isBlocked(offlinePlayer, oldFavorite));
        assertEquals(0, restored.priority(offlinePlayer, oldFavorite));
    }

    @Test
    void renamePersistsWithoutChangingMachineIdentityAndCanBeReset() {
        MachineBindingSavedData data = new MachineBindingSavedData();
        UUID bookId = UUID.randomUUID();
        UUID otherBook = UUID.randomUUID();
        MachineEndpointId endpointId = MachineEndpointId.create();
        BlockPos pos = new BlockPos(8, 64, 9);
        data.put(bookId, endpointId, entry(pos, "furnace"));
        data.put(otherBook, MachineEndpointId.create(), entry(pos, "furnace"));
        long revision = data.endpoints(bookId).get(0).revision();

        assertTrue(data.rename(bookId, endpointId, "  一楼熔炉  "));
        assertFalse(data.rename(bookId, MachineEndpointId.create(), "错误端点"));
        assertFalse(data.rename(bookId, endpointId, "一楼熔炉"));
        assertEquals("", data.bindings(otherBook).get(0).customName());
        assertEquals("furnace", data.bindings(bookId).get(0).blockKey());
        assertTrue(data.endpoints(bookId).get(0).revision() > revision);

        MachineBindingSavedData loaded = MachineBindingSavedData.load(data.save(new CompoundTag()));
        assertEquals("一楼熔炉", loaded.bindings(bookId).get(0).customName());
        assertEquals(endpointId, loaded.endpointId(bookId, OVERWORLD, pos));
        loaded.put(bookId, MachineEndpointId.create(), entry(pos, "updated_furnace"));
        assertEquals("一楼熔炉", loaded.bindings(bookId).get(0).customName(),
                "重新绑定不应覆盖自定义名称");
        assertTrue(loaded.rename(bookId, endpointId, "  "));
        assertEquals("", loaded.bindings(bookId).get(0).customName());
        assertEquals(endpointId, loaded.endpointId(bookId, OVERWORLD, pos));
    }

    @Test
    void customNamesFilterControlCharactersAndRespectTheLengthLimit() {
        assertEquals("机器名称", BindingStorage.normalizeCustomName("  机器\n名称\u0000  "));
        assertEquals("a".repeat(64), BindingStorage.normalizeCustomName("a".repeat(100)));
        assertEquals("a".repeat(63), BindingStorage.normalizeCustomName("a".repeat(63) + "😀"));
        assertEquals("", entry(BlockPos.ZERO, "old").customName());
    }

    @Test
    void updatesKeepStableEndpointIdentityAndOwnerIndex() {
        MachineBindingSavedData data = new MachineBindingSavedData();
        UUID bookId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        BlockPos pos = new BlockPos(12, 64, -8);
        MachineEndpointId firstId = MachineEndpointId.create();

        assertTrue(data.put(bookId, ownerId, firstId, entry(pos, "first")));
        MachineEndpointId storedId = data.endpointId(bookId, OVERWORLD, pos);
        long firstRevision = data.endpoints(bookId).get(0).revision();
        assertEquals(firstId, storedId);

        assertTrue(data.put(bookId, ownerId, MachineEndpointId.create(),
                entry(pos, "renamed")));
        assertEquals(storedId, data.endpointId(bookId, OVERWORLD, pos));
        assertEquals("renamed", data.endpoints(bookId).get(0).entry().blockKey());
        assertEquals(bookId, data.endpoints(bookId).get(0).bookId());
        assertTrue(data.endpoints(bookId).get(0).revision() > firstRevision);
        assertTrue(data.booksForOwner(ownerId).contains(bookId));
    }

    @Test
    void roundTripPreservesEndpointIdsOwnersAndSequence() {
        MachineBindingSavedData original = new MachineBindingSavedData();
        UUID firstBook = UUID.randomUUID();
        UUID secondBook = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        MachineEndpointId firstEndpoint = MachineEndpointId.create();
        MachineEndpointId secondEndpoint = MachineEndpointId.create();

        original.put(firstBook, ownerId, firstEndpoint,
                entry(new BlockPos(1, 2, 3), "first"));
        original.put(secondBook, ownerId, secondEndpoint,
                entry(new BlockPos(4, 5, 6), "second"));

        MachineBindingSavedData decoded =
                MachineBindingSavedData.load(original.save(new CompoundTag()));

        assertEquals(firstEndpoint,
                decoded.endpointId(firstBook, OVERWORLD, new BlockPos(1, 2, 3)));
        assertEquals(secondEndpoint,
                decoded.endpointId(secondBook, OVERWORLD, new BlockPos(4, 5, 6)));
        assertTrue(decoded.booksForOwner(ownerId).containsAll(
                List.of(firstBook, secondBook)));
        assertTrue(decoded.endpoints(firstBook).get(0).sequence()
                < decoded.endpoints(secondBook).get(0).sequence());
    }

    @Test
    void removingMachineEverywhereDoesNotLeakOwnerBooks() {
        MachineBindingSavedData data = new MachineBindingSavedData();
        UUID ownerId = UUID.randomUUID();
        UUID firstBook = UUID.randomUUID();
        UUID secondBook = UUID.randomUUID();
        BlockPos removedPos = new BlockPos(7, 70, 9);

        data.put(firstBook, ownerId, MachineEndpointId.create(), entry(removedPos, "first"));
        data.put(secondBook, ownerId, MachineEndpointId.create(), entry(removedPos, "second"));

        assertEquals(2, data.removeEverywhere(OVERWORLD, removedPos));
        assertEquals(0, data.size(firstBook));
        assertEquals(0, data.size(secondBook));
        assertFalse(data.booksForOwner(ownerId).contains(firstBook));
        assertTrue(data.booksForOwner(ownerId).isEmpty());
    }

    @Test
    void endpointCandidatesDoNotReuseIdsAcrossDifferentLocations() {
        MachineBindingSavedData data = new MachineBindingSavedData();
        UUID bookId = UUID.randomUUID();
        MachineEndpointId first = MachineEndpointId.create();
        MachineEndpointId second = MachineEndpointId.create();

        data.put(bookId, first, entry(new BlockPos(1, 1, 1), "first"));
        data.put(bookId, second, entry(new BlockPos(2, 2, 2), "second"));

        assertNotEquals(first, second);
        assertEquals(first, data.endpointId(bookId, OVERWORLD, new BlockPos(1, 1, 1)));
        assertEquals(second, data.endpointId(bookId, OVERWORLD, new BlockPos(2, 2, 2)));
    }

    private static BindingStorage.BindingEntry entry(BlockPos pos, String blockKey) {
        return new BindingStorage.BindingEntry(
                OVERWORLD, pos, blockKey, "example:" + blockKey, null);
    }
}
