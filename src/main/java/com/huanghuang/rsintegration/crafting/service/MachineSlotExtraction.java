package com.huanghuang.rsintegration.crafting.service;

import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.List;

/** 只从调用方有权清理的槽位取出实物。 */
public final class MachineSlotExtraction {
    private MachineSlotExtraction() {}

    public static List<ItemStack> extractVisibleContents(IItemHandler inventory, int slot) {
        int remaining = inventory.getStackInSlot(slot).getCount();
        if (remaining == 0) return List.of();

        List<ItemStack> extracted = new ArrayList<>();
        // 单次提取可能受物品堆叠上限限制；取不动时保留剩余物品。
        while (remaining > 0) {
            ItemStack stack = inventory.extractItem(slot, remaining, false);
            if (stack.isEmpty()) break;
            remaining -= stack.getCount();
            extracted.add(stack);
        }
        return List.copyOf(extracted);
    }
}
