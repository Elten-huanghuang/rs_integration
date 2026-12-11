package com.huanghuang.rsintegration.util.inventory;

import com.huanghuang.rsintegration.crafting.support.MaterialAvailabilityCache;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.util.FakePlayer;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** 纯玩家背包写入与槽位同步原语，不依赖物品/流体恢复或存储端点实现。 */
public final class PlayerInventorySupport {

    private static final Map<UUID, Set<Integer>> DEFERRED_INVENTORY_SYNC =
            new ConcurrentHashMap<>();

    private PlayerInventorySupport() {}

    public static ItemStack insertIntoPlayerInventory(ServerPlayer player, ItemStack stack) {
        List<ItemStack> before = snapshotInventory(player);
        ItemStack remainder = insertMaxSizedChunks(stack, player.getInventory()::add);
        player.getInventory().setChanged();
        MaterialAvailabilityCache.invalidate(player.getUUID());
        broadcastInventoryChanges(player, before);
        return remainder;
    }

    public static ItemStack insertMaxSizedChunks(ItemStack stack, Consumer<ItemStack> insertion) {
        if (stack.isEmpty()) return ItemStack.EMPTY;

        ItemStack pending = stack.copy();
        int remainderCount = 0;
        int maxStackSize = Math.max(1, pending.getMaxStackSize());
        while (!pending.isEmpty()) {
            ItemStack chunk = pending.split(Math.min(maxStackSize, pending.getCount()));
            insertion.accept(chunk);
            remainderCount += chunk.getCount();
        }
        return remainderCount == 0 ? ItemStack.EMPTY : stack.copyWithCount(remainderCount);
    }

    public static void broadcastInventoryChanges(ServerPlayer player) {
        broadcastInventoryChanges(player, null);
    }

    public static void broadcastInventoryChanges(ServerPlayer player, @Nullable List<ItemStack> before) {
        if (player.containerMenu != player.inventoryMenu) {
            player.inventoryMenu.setRemoteCarried(player.inventoryMenu.getCarried());
        }
        player.inventoryMenu.broadcastChanges();
        if (player.containerMenu != player.inventoryMenu) {
            player.containerMenu.broadcastChanges();
        }
        if (player.connection == null || player.hasDisconnected() || player instanceof FakePlayer) return;

        Set<Integer> slots = new LinkedHashSet<>();
        int size = player.getInventory().getContainerSize();
        for (int slot = 0; slot < size; slot++) {
            ItemStack current = player.getInventory().getItem(slot);
            if (before != null && slot < before.size()
                    && ItemStack.matches(before.get(slot), current)) continue;
            slots.add(slot);
        }

        int selected = player.getInventory().selected;
        if (selected >= 0 && selected < size) slots.add(selected);
        if (before == null) {
            player.inventoryMenu.sendAllDataToRemote();
        } else {
            for (int slot : slots) {
                player.connection.send(new ClientboundContainerSetSlotPacket(
                        ClientboundContainerSetSlotPacket.PLAYER_INVENTORY,
                        0, slot, player.getInventory().getItem(slot).copy()));
            }
        }
        if (!slots.isEmpty()) {
            DEFERRED_INVENTORY_SYNC.computeIfAbsent(player.getUUID(),
                    ignored -> ConcurrentHashMap.newKeySet()).addAll(slots);
        }
    }

    public static void flushDeferredInventorySync(ServerPlayer player) {
        if (player == null) return;
        Set<Integer> slots = DEFERRED_INVENTORY_SYNC.remove(player.getUUID());
        if (slots == null || slots.isEmpty() || player.connection == null
                || player.hasDisconnected() || player instanceof FakePlayer) return;
        for (int slot : slots) {
            if (slot < 0 || slot >= player.getInventory().getContainerSize()) continue;
            player.connection.send(new ClientboundContainerSetSlotPacket(
                    ClientboundContainerSetSlotPacket.PLAYER_INVENTORY,
                    0, slot, player.getInventory().getItem(slot).copy()));
        }
    }

    public static void clearDeferredInventorySync(UUID playerId) {
        if (playerId != null) DEFERRED_INVENTORY_SYNC.remove(playerId);
    }

    public static void clearAllDeferredInventorySync() {
        DEFERRED_INVENTORY_SYNC.clear();
    }

    public static List<ItemStack> snapshotInventory(ServerPlayer player) {
        int size = player.getInventory().getContainerSize();
        List<ItemStack> snapshot = new ArrayList<>(size);
        for (int slot = 0; slot < size; slot++) {
            snapshot.add(player.getInventory().getItem(slot).copy());
        }
        return snapshot;
    }
}
