package com.huanghuang.rsintegration.mods.rs;

import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.refinedmods.refinedstorage.RS;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.IGrid;
import com.refinedmods.refinedstorage.api.network.grid.INetworkAwareGrid;
import com.refinedmods.refinedstorage.api.network.grid.handler.IItemGridHandler;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.blockentity.grid.portable.IPortableGrid;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.container.slot.legacy.LegacyDisabledSlot;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.UUID;
import java.util.function.IntFunction;

public final class RSBulkTransfer {
    private RSBulkTransfer() {}

    public static boolean supports(IGrid grid) {
        return (grid.getGridType() == GridType.NORMAL || grid.getGridType() == GridType.CRAFTING)
                && (grid instanceof INetworkAwareGrid || grid instanceof IPortableGrid);
    }

    public static void extract(ServerPlayer player, GridContainerMenu menu, UUID id) {
        if (!canTransfer(player, menu)) return;
        IGrid grid = menu.getGrid();
        if (grid instanceof INetworkAwareGrid connected) {
            INetwork network = connected.getNetwork();
            if (!permitted(player, network, Permission.EXTRACT)) return;
            ItemStack stored = network.getItemStorageCache().getList().get(id);
            if (stored == null || stored.isEmpty()) return;
            ItemStack key = stored.copyWithCount(1);
            Inventory inventory = player.getInventory();
            int offhandBefore = inventory.getItem(Inventory.SLOT_OFFHAND).getCount();
            int moved = fill(inventory, key, amount -> {
                if (!canTransfer(player, menu) || connected.getNetwork() != network) return ItemStack.EMPTY;
                network.getItemStorageTracker().changed(player, key);
                ItemStack extracted = network.extractItem(key, amount, IComparer.COMPARE_NBT, Action.PERFORM);
                var manager = network.getNetworkItemManager();
                if (!extracted.isEmpty() && manager.getItem(player) != null)
                    manager.drainEnergy(player, RS.SERVER_CONFIG.getWirelessGrid().getExtractUsage());
                return extracted;
            });
            finishExtract(player, moved, offhandBefore);
        } else if (grid instanceof IPortableGrid portable && portable.getStorage() != null) {
            ItemStack stored = portable.getItemCache().getList().get(id);
            if (stored == null || stored.isEmpty()) return;
            ItemStack key = stored.copyWithCount(1);
            var disk = portable.getItemStorage();
            Inventory inventory = player.getInventory();
            int offhandBefore = inventory.getItem(Inventory.SLOT_OFFHAND).getCount();
            int moved = fill(inventory, key, amount -> {
                if (!canTransfer(player, menu) || portable.getItemStorage() != disk) return ItemStack.EMPTY;
                portable.getItemStorageTracker().changed(player, key);
                ItemStack extracted = disk.extract(key, amount, IComparer.COMPARE_NBT, Action.PERFORM);
                if (!extracted.isEmpty()) portable.drainEnergy(RS.SERVER_CONFIG.getPortableGrid().getExtractUsage());
                return extracted;
            });
            finishExtract(player, moved, offhandBefore);
        }
    }

    static int fill(Inventory inventory, ItemStack key, IntFunction<ItemStack> extract) {
        int moved = 0;
        // 和 AE 一样先找能合并的槽位，找不到才占用空格，最多迭代背包的槽位数。
        for (int i = 0; i < inventory.items.size(); i++) {
            int slot = inventory.getSlotWithRemainingSpace(key);
            if (slot == -1) slot = inventory.getFreeSlot();
            if (slot == -1) break;
            ItemStack current = inventory.getItem(slot);
            int room = Math.min(key.getMaxStackSize(), inventory.getMaxStackSize()) - current.getCount();
            if (room <= 0) break;
            ItemStack extracted = extract.apply(room);
            if (extracted.isEmpty()) break;
            if (current.isEmpty()) inventory.setItem(slot, extracted);
            else current.grow(extracted.getCount());
            moved += extracted.getCount();
        }
        return moved;
    }

    public static void deposit(ServerPlayer player, GridContainerMenu menu, int slotId) {
        if (!canTransfer(player, menu) || slotId < 0 || slotId >= menu.slots.size()) return;
        IGrid grid = menu.getGrid();
        if (grid instanceof INetworkAwareGrid connected
                && !permitted(player, connected.getNetwork(), Permission.INSERT)) return;
        Inventory inventory = player.getInventory();
        Slot clicked = menu.slots.get(slotId);
        if (!isInventorySlot(inventory, clicked) || !clicked.mayPickup(player)) return;

        IItemGridHandler handler = grid.getItemHandler();
        if (handler == null) return;
        // 主背包与快捷栏是两个独立区域。沿用原生存入处理，但不经过合成栏、过滤槽或磁盘槽。
        boolean hotbar = Inventory.isHotbarSlot(clicked.getSlotIndex());
        int moved = 0;
        for (Slot slot : menu.slots) {
            if (!canTransfer(player, menu)) break;
            if (!isInventorySlot(inventory, slot) || hotbar != Inventory.isHotbarSlot(slot.getSlotIndex())
                    || !slot.hasItem() || !slot.mayPickup(player)) continue;
            ItemStack stack = slot.getItem();
            ItemStack remaining = handler.onInsert(player, stack.copy(), false);
            if (remaining.getCount() < stack.getCount()) {
                moved += stack.getCount() - remaining.getCount();
                slot.set(remaining);
            }
        }
        finish(player, moved);
        // 与 RS 原生 Shift 点击一样立即同步，但整批只同步一次。
        if (moved > 0 && player.containerMenu == menu) menu.broadcastChanges();
    }

    public static boolean isInventorySlot(Inventory inventory, Slot slot) {
        return slot.container == inventory && !(slot instanceof LegacyDisabledSlot) && slot.getSlotIndex() >= 0
                && slot.getSlotIndex() < inventory.items.size() && slot.isActive();
    }

    private static boolean canTransfer(ServerPlayer player, GridContainerMenu menu) {
        return player.containerMenu == menu && supports(menu.getGrid()) && menu.stillValid(player)
                && menu.getGrid().isGridActive();
    }

    private static boolean permitted(ServerPlayer player, INetwork network, Permission permission) {
        return network != null && network.canRun() && network.getSecurityManager().hasPermission(permission, player);
    }

    private static void finish(ServerPlayer player, int moved) {
        if (moved <= 0) return;
        player.getInventory().setChanged();
        MaterialSources.invalidateFor(player);
    }

    private static void finishExtract(ServerPlayer player, int moved, int offhandBefore) {
        finish(player, moved);
        // 原版合堆也会补已有的副手堆，但副手不是 RS 容器的同步槽。
        ItemStack offhand = player.getInventory().getItem(Inventory.SLOT_OFFHAND);
        if (offhand.getCount() != offhandBefore)
            player.connection.send(new ClientboundContainerSetSlotPacket(-2, 0, Inventory.SLOT_OFFHAND, offhand));
    }
}
