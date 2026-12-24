package com.huanghuang.rsintegration.feature.resonance.backpack;

import com.huanghuang.rsintegration.core.RsiItems;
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
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;

public class ResonanceBackpackContainer extends AbstractContainerMenu implements ResonanceStorageMenu {
    /** 仅在确认 Refined Storage 存在后调用，避免无 RS 环境触发 RSIntegrationNetwork 类加载。 */
    public static void registerAuthenticatedMenuCheck() {
        RSIntegrationNetwork.registerAuthenticatedMenuCheck(
                menu -> menu instanceof ResonanceBackpackContainer backpack && backpack.usesBackend("refinedstorage"));
    }

    static final int DISK_SLOTS = 36;
    private static final int DISK_ROWS = 4;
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
        layoutSlots(playerInv, true);
    }

    public ResonanceBackpackContainer(int containerId, Inventory playerInv,
                                      FriendlyByteBuf buf) {
        super(RsiItems.RESONANCE_BACKPACK.get(), containerId);
        this.disk = null;
        this.diskInventory = new SimpleContainer(DISK_SLOTS);
        layoutSlots(playerInv, false);
    }

    public boolean usesBackend(String backendId) {
        return disk != null && disk.backendId().equals(backendId);
    }

    private void layoutSlots(Inventory playerInv, boolean serverSide) {
        int startX = 8;

        // Resonance backpack: 3 rows of 9 (y=18,36,54) + 1 hotbar row (y=76, 4px gap)
        for (int row = 0; row < 3; row++) {
            int y = 18 + row * 18;
            for (int col = 0; col < 9; col++) {
                if (serverSide && disk != null) {
                    this.addSlot(new ResonanceSlot(diskInventory,
                            row * 9 + col, startX + col * 18, y));
                } else {
                    this.addSlot(new Slot(diskInventory,
                            row * 9 + col, startX + col * 18, y));
                }
            }
        }
        // Backpack hotbar row (indices 27-35)
        int bpHotY = 76;
        for (int col = 0; col < 9; col++) {
            if (serverSide && disk != null) {
                this.addSlot(new ResonanceSlot(diskInventory,
                        27 + col, startX + col * 18, bpHotY));
            } else {
                this.addSlot(new Slot(diskInventory,
                        27 + col, startX + col * 18, bpHotY));
            }
        }

        // Player inventory: 3 rows — y=107,125,143
        int invY = 107;
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(playerInv, col + row * 9 + 9,
                        startX + col * 18, invY + row * 18));
            }
        }

        // Player hotbar — y=165 (4px gap below player inventory)
        int hotY = 165;
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(playerInv, col, startX + col * 18, hotY));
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
