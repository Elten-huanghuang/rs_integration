package com.huanghuang.rsintegration.mods.apprenticecodex;

import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 装炉失败时，仅把未装入和确实从机器取出的原始物品交还账本。 */
final class EssenceSmokerLoad {
    private EssenceSmokerLoad() {}

    record Result(boolean started, boolean completeRecovery, List<ItemStack> recovered) {}

    static Result start(ItemStack catalyst, List<ItemStack> materials, BooleanSupplier placeCatalyst,
                        Predicate<ItemStack> placeMaterial, BooleanSupplier ignite,
                        Supplier<ItemStack> popMaterial, Supplier<ItemStack> popCatalyst) {
        if (!placeCatalyst.getAsBoolean()) return new Result(false, true, List.of());
        int placed = 0;
        while (placed < materials.size() && placeMaterial.test(materials.get(placed).copy())) placed++;
        if (placed == materials.size() && ignite.getAsBoolean()) return new Result(true, false, List.of());

        var recovered = new ArrayList<>(materials.subList(placed, materials.size()));
        for (int i = placed - 1; i >= 0; i--) {
            ItemStack removed = popMaterial.get();
            if (ItemStack.matches(materials.get(i), removed)) recovered.add(removed.copy());
        }
        ItemStack removed = popCatalyst.get();
        if (ItemStack.matches(catalyst, removed)) recovered.add(removed.copy());
        return new Result(false, recovered.size() == materials.size() + 1, List.copyOf(recovered));
    }
}
