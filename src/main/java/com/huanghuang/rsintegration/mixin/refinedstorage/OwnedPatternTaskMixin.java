package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.storage.rs.OwnedPatternMarker;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import com.huanghuang.rsintegration.storage.rs.NativePatternWriteFence;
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
    @Unique private static final String RSI_PATTERN_OWNER = "RSI_OwnedPattern";
    @Unique @Nullable private UUID rsi$patternNonce;
    @Unique @Nullable private UUID rsi$patternOwner;
    @Unique @Nullable private UUID rsi$patternParent;
    @Unique @Nullable private UUID rsi$patternNetwork;

    @Override public @Nullable UUID rsi$patternNonce() { return rsi$patternNonce; }
    @Override public @Nullable UUID rsi$patternOwner() { return rsi$patternOwner; }
    @Override public @Nullable UUID rsi$patternParent() { return rsi$patternParent; }
    @Override public @Nullable UUID rsi$patternNetwork() { return rsi$patternNetwork; }

    @Override public void rsi$setPatternOwnership(UUID nonce, UUID owner, UUID parent, UUID network) {
        rsi$patternNonce = nonce; rsi$patternOwner = owner; rsi$patternParent = parent; rsi$patternNetwork = network;
    }

    @Inject(method = "<init>(Lcom/refinedmods/refinedstorage/api/network/INetwork;Lnet/minecraft/nbt/CompoundTag;)V",
            at = @At("RETURN"), require = 1)
    private void rsi$readOwnership(INetwork network, CompoundTag tag, CallbackInfo ci) {
        // 旧版或损坏标记依然冻结，不能作为普通任务自动继续。
        if (tag.contains(RSI_PATTERN_NONCE) || tag.contains(RSI_PATTERN_OWNER)) {
            rsi$patternNonce = tag.hasUUID(RSI_PATTERN_NONCE) ? tag.getUUID(RSI_PATTERN_NONCE) : new UUID(0, 0);
            CompoundTag owner = tag.getCompound(RSI_PATTERN_OWNER);
            if (owner.hasUUID("nonce") && rsi$patternNonce.equals(owner.getUUID("nonce"))
                    && owner.hasUUID("owner") && owner.hasUUID("parent") && owner.hasUUID("anchor")) {
                rsi$patternOwner = owner.getUUID("owner");
                rsi$patternParent = owner.getUUID("parent");
                rsi$patternNetwork = owner.getUUID("anchor");
            }
        }
    }

    @Inject(method = "writeToNbt", at = @At("RETURN"), require = 1)
    private void rsi$writeOwnership(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
        if (rsi$patternNonce == null) return;
        CompoundTag saved = cir.getReturnValue();
        saved.putUUID(RSI_PATTERN_NONCE, rsi$patternNonce);
        if (rsi$patternOwner != null && rsi$patternParent != null && rsi$patternNetwork != null) {
            CompoundTag owner = new CompoundTag();
            owner.putUUID("nonce", rsi$patternNonce);
            owner.putUUID("owner", rsi$patternOwner);
            owner.putUUID("parent", rsi$patternParent);
            owner.putUUID("anchor", rsi$patternNetwork);
            saved.put(RSI_PATTERN_OWNER, owner);
            OwnedPatternTasks.recordTaskCheckpoint(rsi$task(), network, saved);
        }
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
        if (!OwnedPatternTasks.canWriteOwned(rsi$task(), targetNetwork)) return stack.copyWithCount(amount);
        int accepted = OwnedPatternTasks.captureRoot(rsi$task(), targetNetwork, stack, amount, action);
        int left = amount - accepted;
        if (left == 0) return ItemStack.EMPTY;
        ItemStack offered = accepted == 0 ? stack : stack.copyWithCount(left);
        return NativePatternWriteFence.item(targetNetwork, offered, left, action,
                OwnedPatternTasks::noteUnifiedDiskUse, () -> original.call(targetNetwork, offered, left, action));
    }

    @WrapOperation(method = "onTrackedInsert(Lnet/minecraftforge/fluids/FluidStack;I)I",
            at = @At(value = "INVOKE", target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertFluid(Lnet/minecraftforge/fluids/FluidStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraftforge/fluids/FluidStack;"), require = 1)
    private FluidStack rsi$processingFluidRoot(INetwork targetNetwork, FluidStack stack, int amount, Action action,
                                              Operation<FluidStack> original) {
        if (rsi$patternNonce == null) return original.call(targetNetwork, stack, amount, action);
        if (!OwnedPatternTasks.canWriteOwned(rsi$task(), targetNetwork)) return new FluidStack(stack, amount);
        return NativePatternWriteFence.fluid(targetNetwork, stack, amount, action,
                OwnedPatternTasks::noteUnifiedDiskUse, () -> original.call(targetNetwork, stack, amount, action));
    }

    // v6 在节点全部结束后逐项将内部剩余物写入网络；只限制自有任务目的写入。
    @WrapOperation(method = "update()Z", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertItem(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;"), require = 1)
    private ItemStack rsi$flushItem(INetwork targetNetwork, ItemStack stack, int amount, Action action,
                                    Operation<ItemStack> original) {
        if (rsi$patternNonce == null) return original.call(targetNetwork, stack, amount, action);
        if (!OwnedPatternTasks.canWriteOwned(rsi$task(), targetNetwork)) return stack.copyWithCount(amount);
        return NativePatternWriteFence.item(targetNetwork, stack, amount, action,
                OwnedPatternTasks::noteUnifiedDiskUse, () -> original.call(targetNetwork, stack, amount, action));
    }

    @WrapOperation(method = "update()Z", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertFluid(Lnet/minecraftforge/fluids/FluidStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraftforge/fluids/FluidStack;"), require = 1)
    private FluidStack rsi$flushFluid(INetwork targetNetwork, FluidStack stack, int amount, Action action,
                                      Operation<FluidStack> original) {
        if (rsi$patternNonce == null) return original.call(targetNetwork, stack, amount, action);
        if (!OwnedPatternTasks.canWriteOwned(rsi$task(), targetNetwork)) return new FluidStack(stack, amount);
        return NativePatternWriteFence.fluid(targetNetwork, stack, amount, action,
                OwnedPatternTasks::noteUnifiedDiskUse, () -> original.call(targetNetwork, stack, amount, action));
    }

    @WrapOperation(method = "onCancelled()V", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertItem(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;"), require = 1)
    private ItemStack rsi$cancelItem(INetwork targetNetwork, ItemStack stack, int amount, Action action,
                                     Operation<ItemStack> original) {
        ItemStack remainder = rsi$patternNonce == null ? original.call(targetNetwork, stack, amount, action)
                : !OwnedPatternTasks.canWriteOwned(rsi$task(), targetNetwork) ? stack.copyWithCount(amount)
                : NativePatternWriteFence.item(targetNetwork, stack, amount, action,
                        OwnedPatternTasks::noteUnifiedDiskUse, () -> original.call(targetNetwork, stack, amount, action));
        if (rsi$patternNonce != null) OwnedPatternTasks.rejectedItem(rsi$task(), targetNetwork, stack, amount, remainder);
        return remainder;
    }

    @WrapOperation(method = "onCancelled()V", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertFluid(Lnet/minecraftforge/fluids/FluidStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraftforge/fluids/FluidStack;"), require = 1)
    private FluidStack rsi$cancelFluid(INetwork targetNetwork, FluidStack stack, int amount, Action action,
                                     Operation<FluidStack> original) {
        FluidStack remainder = rsi$patternNonce == null ? original.call(targetNetwork, stack, amount, action)
                : !OwnedPatternTasks.canWriteOwned(rsi$task(), targetNetwork) ? new FluidStack(stack, amount)
                : NativePatternWriteFence.fluid(targetNetwork, stack, amount, action,
                        OwnedPatternTasks::noteUnifiedDiskUse, () -> original.call(targetNetwork, stack, amount, action));
        if (rsi$patternNonce != null) OwnedPatternTasks.rejectedFluid(rsi$task(), targetNetwork, stack, amount, remainder);
        return remainder;
    }
}
