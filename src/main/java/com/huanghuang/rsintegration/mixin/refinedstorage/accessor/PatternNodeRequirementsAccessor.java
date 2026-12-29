package com.huanghuang.rsintegration.mixin.refinedstorage.accessor;

import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.NodeRequirements;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** 只读原生实际选择的累计端口账；公开单批模拟及NBT都不能无损提供此信息。 */
@Mixin(value = NodeRequirements.class, remap = false)
public interface PatternNodeRequirementsAccessor {
    @Accessor("itemRequirements")
    Map<Integer, IStackList<ItemStack>> rsi$getItemRequirements();

    @Accessor("fluidRequirements")
    Map<Integer, IStackList<FluidStack>> rsi$getFluidRequirements();

    @Accessor("itemsNeededPerCraft")
    Map<Integer, Integer> rsi$getItemsNeededPerCraft();

    @Accessor("fluidsNeededPerCraft")
    Map<Integer, Integer> rsi$getFluidsNeededPerCraft();
}