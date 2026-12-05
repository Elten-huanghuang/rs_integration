package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MachineSlotExtractionTest extends BootstrapTest {
    @Test
    void preservesItemsWhenExtractionStopsAndDoesNotTouchAnotherSlot() {
        ItemStackHandler inventory = new ItemStackHandler(2) {
            @Override
            public ItemStack extractItem(int slot, int amount, boolean simulate) {
                if (slot == 0 && getStackInSlot(slot).getCount() <= 2) return ItemStack.EMPTY;
                return super.extractItem(slot, amount, simulate);
            }
        };
        ItemStack output = new ItemStack(Items.MUSHROOM_STEW, 3);
        output.getOrCreateTag().putString("source", "machine");
        inventory.setStackInSlot(0, output.copy());
        inventory.setStackInSlot(1, new ItemStack(Items.COAL, 4));

        var extracted = MachineSlotExtraction.extractVisibleContents(inventory, 0);

        assertEquals(1, extracted.size());
        assertTrue(ItemStack.matches(output.copyWithCount(1), extracted.get(0)));
        assertTrue(ItemStack.matches(output.copyWithCount(2), inventory.getStackInSlot(0)));
        assertTrue(ItemStack.matches(new ItemStack(Items.COAL, 4), inventory.getStackInSlot(1)));
    }
}
