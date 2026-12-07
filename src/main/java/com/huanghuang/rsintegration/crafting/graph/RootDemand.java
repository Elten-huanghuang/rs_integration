package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import java.util.List;
import javax.annotation.Nullable;
import java.util.Objects;

public record RootDemand(
        Ingredient ingredient,
        long quantity,
        long unresolvedQuantity,
        ItemStack displayHint,
        List<RootAllocation> allocations,
        DemandRole role,
        @Nullable MachineSlotBinding slotBinding
) {
    public RootDemand(Ingredient ingredient, long quantity, long unresolvedQuantity,
                      ItemStack displayHint, List<RootAllocation> allocations) {
        this(ingredient, quantity, unresolvedQuantity, displayHint, allocations,
                DemandRole.CONSUMED);
    }

    public RootDemand(Ingredient ingredient, long quantity, long unresolvedQuantity,
                      ItemStack displayHint, List<RootAllocation> allocations, DemandRole role) {
        this(ingredient, quantity, unresolvedQuantity, displayHint, allocations, role, null);
    }

    public RootDemand {
        Objects.requireNonNull(ingredient, "ingredient");
        Objects.requireNonNull(role, "role");
        if (quantity <= 0) throw new IllegalArgumentException("root quantity must be positive");
        if (unresolvedQuantity < 0 || unresolvedQuantity > quantity) {
            throw new IllegalArgumentException("invalid unresolved root quantity");
        }
        displayHint = displayHint == null ? ItemStack.EMPTY : displayHint.copyWithCount(1);
        allocations = List.copyOf(allocations);
    }
}
