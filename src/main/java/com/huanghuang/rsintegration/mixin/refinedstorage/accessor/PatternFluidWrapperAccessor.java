package com.huanghuang.rsintegration.mixin.refinedstorage.accessor;

import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.network.node.storage.FluidStorageWrapperStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.network.node.diskdrive.FluidDriveWrapperStorageDisk;
import net.minecraftforge.fluids.FluidStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 标准储存方块及驱动器只转发给其实际父盘；不能仅凭包装类推定来源可信。 */
@Mixin(value = {FluidStorageWrapperStorageDisk.class, FluidDriveWrapperStorageDisk.class}, remap = false)
public interface PatternFluidWrapperAccessor {
    @Accessor("parent")
    IStorageDisk<FluidStack> rsi$getPatternParent();
}
