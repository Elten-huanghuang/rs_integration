package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.storage.rs.OwnedPatternMarker;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import javax.annotation.Nullable;
import java.util.UUID;

/** 标准 v6 独立所有权桥；原有 InternalStorageWrite 防护另由既有 Mixin 保留。 */
@Mixin(value = CraftingTask.class, remap = false)
public abstract class OwnedPatternTaskMixin implements OwnedPatternMarker {
    @Shadow @Final private INetwork network;
    @Unique private static final String RSI_PATTERN_NONCE = "RSI_OwnedPatternNonce";
    @Unique @Nullable private UUID rsi$patternNonce;

    @Override public @Nullable UUID rsi$patternNonce() { return rsi$patternNonce; }
    @Override public void rsi$setPatternNonce(UUID nonce) { rsi$patternNonce = nonce; }

    @Inject(method = "<init>(Lcom/refinedmods/refinedstorage/api/network/INetwork;Lnet/minecraft/nbt/CompoundTag;)V",
            at = @At("RETURN"), require = 1)
    private void rsi$readOwnership(INetwork network, CompoundTag tag, CallbackInfo ci) {
        // 损坏标记仍保守冻结，不能把原来有归属的任务当成普通原生单重启。
        if (tag.contains(RSI_PATTERN_NONCE)) {
            rsi$patternNonce = tag.hasUUID(RSI_PATTERN_NONCE) ? tag.getUUID(RSI_PATTERN_NONCE) : new UUID(0, 0);
        }
    }

    @Inject(method = "writeToNbt", at = @At("RETURN"), require = 1)
    private void rsi$writeOwnership(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
        if (rsi$patternNonce != null) cir.getReturnValue().putUUID(RSI_PATTERN_NONCE, rsi$patternNonce);
    }

    @Unique private CraftingTask rsi$task() { return (CraftingTask) (Object) this; }

    @WrapMethod(method = "update()Z", require = 1)
    private boolean rsi$ownedUpdate(Operation<Boolean> original) {
        if (rsi$patternNonce == null) return original.call();
        return OwnedPatternTasks.nativeUpdate(rsi$task(), network, original::call);
    }

    @WrapMethod(method = "onCancelled()V", require = 1)
    private void rsi$ownedCancel(Operation<Void> original) {
        if (rsi$patternNonce == null) { original.call(); return; }
        OwnedPatternTasks.nativeCancel(rsi$task(), network, () -> original.call());
    }

    @WrapMethod(method = "onTrackedInsert(Lnet/minecraft/world/item/ItemStack;I)I", require = 1)
    private int rsi$ownedTrackItem(ItemStack stack, int amount, Operation<Integer> original) {
        if (rsi$patternNonce == null) return original.call(stack, amount);
        return OwnedPatternTasks.trackedItem(rsi$task(), amount, () -> original.call(stack, amount));
    }

    @WrapMethod(method = "onTrackedInsert(Lnet/minecraftforge/fluids/FluidStack;I)I", require = 1)
    private int rsi$ownedTrackFluid(FluidStack stack, int amount, Operation<Integer> original) {
        if (rsi$patternNonce == null) return original.call(stack, amount);
        return OwnedPatternTasks.trackedItem(rsi$task(), amount, () -> original.call(stack, amount));
    }

    // 标准 v6 中该调用仅出现在 ProcessingNode.markReceived 后的 root 分支。
    @WrapOperation(method = "onTrackedInsert(Lnet/minecraft/world/item/ItemStack;I)I",
            at = @At(value = "INVOKE", target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertItem(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;"), require = 1)
    private ItemStack rsi$processingRoot(INetwork targetNetwork, ItemStack stack, int amount, Action action,
                                         Operation<ItemStack> original) {
        if (rsi$patternNonce == null) return original.call(targetNetwork, stack, amount, action);
        int accepted = OwnedPatternTasks.captureRoot(rsi$task(), targetNetwork, stack, amount, action);
        if (accepted == 0) return original.call(targetNetwork, stack, amount, action);
        int left = amount - accepted;
        return left == 0 ? ItemStack.EMPTY : original.call(targetNetwork, stack.copyWithCount(left), left, action);
    }

    @WrapOperation(method = "onCancelled()V", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertItem(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;"), require = 1)
    private ItemStack rsi$cancelItem(INetwork targetNetwork, ItemStack stack, int amount, Action action,
                                     Operation<ItemStack> original) {
        ItemStack remainder = original.call(targetNetwork, stack, amount, action);
        if (rsi$patternNonce != null) OwnedPatternTasks.rejectedItem(rsi$task(), targetNetwork, stack, amount, remainder);
        return remainder;
    }

    @WrapOperation(method = "onCancelled()V", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertFluid(Lnet/minecraftforge/fluids/FluidStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraftforge/fluids/FluidStack;"), require = 1)
    private FluidStack rsi$cancelFluid(INetwork targetNetwork, FluidStack stack, int amount, Action action,
                                     Operation<FluidStack> original) {
        FluidStack remainder = original.call(targetNetwork, stack, amount, action);
        if (rsi$patternNonce != null) OwnedPatternTasks.rejectedFluid(rsi$task(), targetNetwork, stack, amount, remainder);
        return remainder;
    }
}
