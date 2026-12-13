package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.crafting.endpoint.InternalStorageWrite;
import com.huanghuang.rsintegration.storage.disk.rs.DiskManipulatorBatchController;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.network.node.diskmanipulator.DiskManipulatorNetworkNode;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 将磁盘操纵器的单次搬运转为受时间预算约束的分片批处理；批处理逻辑已收口到 {@link DiskManipulatorBatchController}。 */
@Mixin(value = DiskManipulatorNetworkNode.class, remap = false)
public abstract class DiskManipulatorThroughputMixin {
    @Shadow
    private void moveDriveToOutput(int slot) {}

    @Unique
    private final DiskManipulatorBatchController rsi$controller = new DiskManipulatorBatchController();

    @ModifyExpressionValue(method = "update", at = @At(value = "INVOKE", target =
            "Lcom/refinedmods/refinedstorage/inventory/item/UpgradeItemHandler;getSpeed()I"), require = 1)
    private int rsi$useBatchSpeed(int original) {
        if (!RSStorageConfig.enabled(RSStorageConfig.FAST_DISK_MANIPULATOR)) {
            rsi$controller.clearSessions();
            return original;
        }
        return 1;
    }

    @Inject(method = "insertItemIntoNetwork", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$insertItems(IStorageDisk<ItemStack> disk, CallbackInfo ci) {
        if (!RSStorageConfig.enabled(RSStorageConfig.FAST_DISK_MANIPULATOR)) {
            rsi$controller.clearItemInsert();
            return;
        }
        rsi$controller.batchInsertItems((DiskManipulatorNetworkNode) (Object) this, disk);
        ci.cancel();
    }

    @Inject(method = "extractItemFromNetwork", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$extractItems(IStorageDisk<ItemStack> disk, int slot, CallbackInfo ci) {
        if (!RSStorageConfig.enabled(RSStorageConfig.FAST_DISK_MANIPULATOR)) {
            rsi$controller.clearItemExtract();
            return;
        }
        rsi$controller.batchExtractItems((DiskManipulatorNetworkNode) (Object) this, disk, slot,
                this::moveDriveToOutput);
        ci.cancel();
    }

    @Inject(method = "insertFluidIntoNetwork", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$insertFluids(IStorageDisk<FluidStack> disk, int slot, CallbackInfo ci) {
        if (!RSStorageConfig.enabled(RSStorageConfig.FAST_DISK_MANIPULATOR)) {
            rsi$controller.clearFluidInsert();
            return;
        }
        rsi$controller.batchInsertFluids((DiskManipulatorNetworkNode) (Object) this, disk, slot,
                this::moveDriveToOutput);
        ci.cancel();
    }

    @Inject(method = "extractFluidFromNetwork", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$extractFluids(IStorageDisk<FluidStack> disk, int slot, CallbackInfo ci) {
        if (!RSStorageConfig.enabled(RSStorageConfig.FAST_DISK_MANIPULATOR)) {
            rsi$controller.clearFluidExtract();
            return;
        }
        rsi$controller.batchExtractFluids((DiskManipulatorNetworkNode) (Object) this, disk, slot,
                this::moveDriveToOutput);
        ci.cancel();
    }

    // 原版速度下只隔离磁盘拒收的反向退回；主动导入 RS 仍可供任务认领。
    @WrapOperation(method = "extractItemFromNetwork", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertItem(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;"), require = 1)
    private ItemStack rsi$returnRejectedItems(INetwork network, ItemStack stack, int amount, Action action,
                                              Operation<ItemStack> original) {
        return InternalStorageWrite.run(() -> original.call(network, stack, amount, action));
    }

    @WrapOperation(method = "extractFluidFromNetwork", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertFluid(Lnet/minecraftforge/fluids/FluidStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraftforge/fluids/FluidStack;"), require = 1)
    private FluidStack rsi$returnRejectedFluids(INetwork network, FluidStack stack, int amount, Action action,
                                                Operation<FluidStack> original) {
        return InternalStorageWrite.run(() -> original.call(network, stack, amount, action));
    }
}
