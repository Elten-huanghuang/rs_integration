package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.inventory.InventoryMenu;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QuestSubmissionEscrowTest extends BootstrapTest {
    @Test
    void combinesStoredAndInventoryItemsWithoutOverbookingAnotherTask() throws Exception {
        ServerPlayer player = mock(ServerPlayer.class);
        var serverField = ServerPlayer.class.getField("server");
        serverField.setAccessible(true);
        serverField.set(player, mock(MinecraftServer.class));
        Inventory inventory = new Inventory(player);
        inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        when(player.getInventory()).thenReturn(inventory);
        StorageBackendId backend = new StorageBackendId("test");
        StorageSession session = mock(StorageSession.class, CALLS_REAL_METHODS);
        when(session.reference()).thenReturn(new StorageReference(backend, "quest-test"));
        ItemStack stored = new ItemStack(Items.IRON_INGOT, 6);
        StorageSnapshot snapshot = new StorageSnapshot(backend,
                List.of(new StoredItem(session.itemKey(stored), 6L)));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(snapshot));
        CraftStorageEndpoint endpoint = () -> session;

        try (QuestSubmissionEscrow escrow = new QuestSubmissionEscrow(player, endpoint)) {
            assertTrue(escrow.reserve(1L, Ingredient.of(Items.IRON_INGOT), 10));
            assertFalse(escrow.reserve(2L, Ingredient.of(Items.IRON_INGOT), 1));
        }
    }

    @Test
    void commitsDifferentAcceptedVariantsWithoutConsumingWrongNbt() throws Exception {
        ServerPlayer player = mock(ServerPlayer.class);
        var serverField = ServerPlayer.class.getField("server");
        serverField.setAccessible(true);
        serverField.set(player, mock(MinecraftServer.class));
        var inventoryMenuField = ServerPlayer.class.getField("inventoryMenu");
        inventoryMenuField.setAccessible(true);
        inventoryMenuField.set(player, mock(InventoryMenu.class));
        player.containerMenu = player.inventoryMenu;
        Inventory inventory = new Inventory(player);
        ItemStack carried = variant("carried", 4);
        ItemStack wrong = variant("wrong", 12);
        inventory.setItem(0, carried);
        inventory.setItem(1, wrong);
        when(player.getInventory()).thenReturn(inventory);
        StorageBackendId backend = new StorageBackendId("test");
        StorageSession session = mock(StorageSession.class, CALLS_REAL_METHODS);
        when(session.reference()).thenReturn(new StorageReference(backend, "quest-variants"));
        ItemStack stored = variant("stored", 6);
        var storedKey = session.itemKey(stored);
        var snapshot = new StorageSnapshot(backend, List.of(new StoredItem(storedKey, 6L)));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(snapshot));
        when(session.extractExact(player, storedKey, 6L, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 6L, List.of(stored)));
        CraftStorageEndpoint endpoint = () -> session;
        var matcher = new QuestTaskIngredient(stack -> stack.getItem() == Items.IRON_INGOT
                && stack.hasTag() && !"wrong".equals(stack.getTag().getString("variant")), List.of(carried));

        try (QuestSubmissionEscrow escrow = new QuestSubmissionEscrow(player, endpoint)) {
            assertFalse(escrow.reserve(1L, matcher, 11));
            assertTrue(escrow.reserve(2L, matcher, 10));
            assertTrue(escrow.commit());
            var entry = escrow.entry(2L);
            List<ItemStack> actual = escrow.committedStacks(entry);
            assertEquals(2, actual.size());
            assertEquals(10, actual.stream().mapToInt(ItemStack::getCount).sum());
            assertEquals(List.of("carried", "stored"), actual.stream()
                    .map(stack -> stack.getTag().getString("variant")).toList());
            assertEquals(12, inventory.getItem(1).getCount());
            escrow.settle(entry);
        }
    }

    private static ItemStack variant(String name, int count) {
        ItemStack stack = new ItemStack(Items.IRON_INGOT, count);
        stack.getOrCreateTag().putString("variant", name);
        return stack;
    }
}
