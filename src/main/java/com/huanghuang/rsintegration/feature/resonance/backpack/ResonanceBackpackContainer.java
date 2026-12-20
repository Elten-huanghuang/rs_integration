package com.huanghuang.rsintegration.feature.resonance.backpack;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageMenu;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStackRules;

public class ResonanceBackpackContainer extends AbstractContainerMenu implements ResonanceStorageMenu {
    /** 仅在确认 Refined Storage 存在后调用，避免无 RS 环境触发 RSIntegrationNetwork 类加载。 */
    public static void registerAuthenticatedMenuCheck() {
        com.huanghuang.rsintegration.network.RSIntegrationNetwork.registerAuthenticatedMenuCheck(
                menu -> menu instanceof ResonanceBackpackContainer backpack && backpack.usesBackend("refinedstorage"));
    }

    static final int DISK_SLOTS = 36;
    private static final int INV_SLOTS = 36;

    private final Container diskInventory;
    final ResonanceStorageView disk;

    public ResonanceBackpackContainer(int containerId, Inventory playerInv,
                                      ResonanceStorageView disk) {
        this(containerId, playerInv, disk, RsiItems.RESONANCE_BACKPACK.get());
    }

    ResonanceBackpackContainer(int containerId, Inventory playerInv,
                              ResonanceStorageView disk, MenuType<?> menuType) {
        super(menuType, containerId);
        this.disk = disk;
        this.diskInventory = new ResonanceDiskInventory(disk,
                playerInv.player instanceof ServerPlayer serverPlayer ? serverPlayer : null);
        classicGrid = false;
        layoutSlots(playerInv, true);
    }

    public ResonanceBackpackContainer(int containerId, Inventory playerInv,
                                      FriendlyByteBuf buf) {
        super(RsiItems.RESONANCE_BACKPACK.get(), containerId);
        this.disk = null;
        this.diskInventory = new SimpleContainer(DISK_SLOTS);
        classicGrid = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        layoutSlots(playerInv, false);
    }

    public boolean usesBackend(String backendId) {
        return disk != null && disk.backendId().equals(backendId);
    }

    final boolean classicGrid;
    static final int CLASSIC_COLUMN = 172;
    static final int COLUMN_WIDTH = 226;
    static final int GRID_LEFT = 20;
    static final int GRID_TOP = 66;

    private void layoutSlots(Inventory playerInv, boolean serverSide) {
        // Keep wire indices unchanged: disk 0..35, inventory 36..62, hotbar 63..71.
        for (int side = 0; side < 2; side++) {
            for (int i = 0; i < DISK_SLOTS; i++) {
                int x = classicGrid ? 8 + side * CLASSIC_COLUMN + (i % 9) * 18 : GRID_LEFT + side * COLUMN_WIDTH + (i % 9) * 22;
                int y = classicGrid ? 40 + (i / 9) * 18 + (i >= 27 ? 4 : 0) : GRID_TOP + (i / 9) * 22 + (i >= 27 ? 6 : 0);
                if (side == 0) {
                    addSlot(serverSide && disk != null ? new ResonanceSlot(diskInventory, i, x, y)
                            : new Slot(diskInventory, i, x, y));
                } else {
                    addSlot(new Slot(playerInv, (i + 9) % INV_SLOTS, x, y));
                }
            }
        }
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        ItemStack stack = this.slots.get(index).getItem();
        if (stack.isEmpty()) return ItemStack.EMPTY;

        ItemStack original = stack.copy();
        if (index < DISK_SLOTS) {
            // Debit the disk before crediting the player. Mutating the live slot stack
            // first lets a rejected disk write duplicate everything already moved.
            Slot source = this.slots.get(index);
            int debitCount = ResonanceStackRules.isLogicallyNonStackable(original)
                    ? 1 : original.getCount();
            ItemStack debited = source.remove(debitCount);
            if (debited.isEmpty()) return ItemStack.EMPTY;
            ItemStack remainder = debited.copy();
            moveItemStackTo(remainder, DISK_SLOTS, DISK_SLOTS + INV_SLOTS, true);
            if (!remainder.isEmpty()) source.set(remainder);
            if (remainder.getCount() == debited.getCount()) return ItemStack.EMPTY;
            source.setChanged();
            return debited.copyWithCount(debited.getCount() - remainder.getCount());
        }

        if (diskInventory instanceof ResonanceDiskInventory resonanceInventory) {
            ItemStack remaining = resonanceInventory.insertFromInventory(stack);
            if (remaining.getCount() == original.getCount()) return ItemStack.EMPTY;
            stack.setCount(remaining.getCount());
        } else if (!moveItemStackTo(stack, 0, DISK_SLOTS, false)) {
            return ItemStack.EMPTY;
        }
        if (stack.isEmpty()) this.slots.get(index).set(ItemStack.EMPTY);
        else this.slots.get(index).setChanged();
        return original;
    }

    @Override
    public boolean stillValid(Player player) {
        return player.isAlive();
    }

    @Override
    public void broadcastChanges() {
        if (diskInventory instanceof ResonanceDiskInventory resonanceInventory) {
            resonanceInventory.reloadIfRevisionChanged();
        }
        super.broadcastChanges();
    }

    public int getStoredCount() {
        if (disk != null) return disk.getStored();
        // Client side: vanilla menu-sync fills the display container with real
        // counts, so sum item counts rather than non-empty slots to match the
        // server's getStored() semantics.
        int count = 0;
        for (int i = 0; i < DISK_SLOTS; i++)
            count += diskInventory.getItem(i).getCount();
        return count;
    }

    public int getCapacity() {
        if (disk != null) return disk.getCapacity();
        return 2304;
    }
}
