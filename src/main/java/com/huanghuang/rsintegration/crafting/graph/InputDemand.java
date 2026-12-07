package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.Objects;

public record InputDemand(
        InputPortId id,
        Ingredient ingredient,
        long quantity,
        InputConsumption consumption,
        ItemStack displayHint,
        @Nullable MachineSlotBinding slotBinding
) {
    public InputDemand {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(ingredient, "ingredient");
        Objects.requireNonNull(consumption, "consumption");
        if (quantity <= 0) throw new IllegalArgumentException("input quantity must be positive");
        displayHint = displayHint == null ? ItemStack.EMPTY : displayHint.copyWithCount(1);
    }

    public InputDemand(InputPortId id, Ingredient ingredient, long quantity,
                       InputConsumption consumption, ItemStack displayHint) {
        this(id, ingredient, quantity, consumption, displayHint, null);
    }

    public InputDemand(InputPortId id, Ingredient ingredient, long quantity,
                       DemandRole role, ItemStack displayHint) {
        this(id, ingredient, quantity, InputConsumption.fromDemandRole(role), displayHint);
    }

    public DemandRole role() {
        return consumption.demandRole();
    }
}
