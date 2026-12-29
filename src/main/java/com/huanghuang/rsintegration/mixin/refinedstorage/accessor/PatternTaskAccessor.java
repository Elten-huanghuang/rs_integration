package com.huanghuang.rsintegration.mixin.refinedstorage.accessor;

import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.NodeList;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 与原有仅FTB联动的 accessor 分离，不改变原生任务；只读取标准 v6 计算结果。 */
@Mixin(value = CraftingTask.class, remap = false)
public interface PatternTaskAccessor {
    @Accessor("network")
    INetwork rsi$getPatternNetwork();

    @Accessor("nodes")
    NodeList rsi$getNodes();

    @Accessor("toExtractInitial")
    IStackList<ItemStack> rsi$getToExtractInitial();

    @Accessor("toExtractInitialFluids")
    IStackList<FluidStack> rsi$getToExtractInitialFluids();
    @Accessor("internalStorage")
    IStorageDisk<ItemStack> rsi$getInitialHoldingItems();

    @Accessor("internalFluidStorage")
    IStorageDisk<FluidStack> rsi$getInitialHoldingFluids();
}