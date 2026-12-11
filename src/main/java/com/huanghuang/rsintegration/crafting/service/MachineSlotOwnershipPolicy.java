package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import net.minecraft.world.item.ItemStack;

public final class MachineSlotOwnershipPolicy {
    private MachineSlotOwnershipPolicy() {}

    /** 只允许移除高于操作前基线、且归本次操作的数量。物品类型或 NBT 变化后不再允许移除。 */
    public static int removableAddedCount(ItemStack baseline, ItemStack supplied,
                                          int addedCount, ItemStack current) {
        if (addedCount <= 0 || supplied == null || supplied.isEmpty()
                || current == null || current.isEmpty()
                || !MaterialMatcher.equivalentRuntimeFragment(supplied, current)) {
            return 0;
        }
        int baselineCount = 0;
        if (baseline != null && !baseline.isEmpty()) {
            if (!MaterialMatcher.equivalentRuntimeFragment(baseline, current)) return 0;
            baselineCount = baseline.getCount();
        }
        return Math.min(addedCount, Math.max(0, current.getCount() - baselineCount));
    }
}
