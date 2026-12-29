package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.storage.disk.rs.IndexedStackList;
import com.huanghuang.rsintegration.storage.disk.rs.InfiniteDisk;
import com.huanghuang.rsintegration.storage.rs.NativePatternExtractionFence;
import com.huanghuang.rsintegration.storage.rs.NativePatternSourceHookMarker;
import com.huanghuang.rsintegration.storage.rs.NativePatternWriteFence;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.IStorage;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.network.Network;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(value = Network.class, remap = false)
public abstract class UnifiedDiskNetworkContributionMixin implements NativePatternSourceHookMarker {
    @ModifyVariable(method = "insertItem", at = @At("HEAD"), argsOnly = true, require = 1)
    private ItemStack rsi$normalizeEmptyTag(ItemStack resource) {
        return ItemStackUtils.normalizeEmptyTag(resource);
    }

    @WrapOperation(method = {"insertItem", "insertFluid"}, at = @At(value = "INVOKE", target =
            "Lcom/refinedmods/refinedstorage/api/storage/IStorage;insert(Ljava/lang/Object;ILcom/refinedmods/refinedstorage/api/util/Action;)Ljava/lang/Object;"), require = 2)
    private Object rsi$insert(IStorage<Object> storage, Object resource, int amount, Action action, Operation<Object> original) {
        var fence = NativePatternWriteFence.current((INetwork) (Object) this);
        if (fence != null) fence.beforeSource(storage, resource, amount, action);
        Object remainder = original.call(storage, resource, amount, action);
        if (fence != null) fence.afterSource(remainder);
        if (action == Action.PERFORM) {
            rsi$record(storage, resource, amount - (remainder == null ? 0 : rsi$amount(remainder)));
        }
        return remainder;
    }
    @WrapOperation(method = {"extractItem", "extractFluid"}, at = @At(value = "INVOKE", target =
            "Lcom/refinedmods/refinedstorage/api/storage/IStorage;extract(Ljava/lang/Object;IILcom/refinedmods/refinedstorage/api/util/Action;)Ljava/lang/Object;"), require = 2)
    private Object rsi$extract(IStorage<Object> storage, Object resource, int amount, int flags, Action action, Operation<Object> original) {
        INetwork network = (INetwork) (Object) this;
        var fence = NativePatternExtractionFence.current(network, resource);
        if (fence != null && !fence.beforeSource(storage, resource, amount, flags, action)) {
            return NativePatternExtractionFence.emptyResult(resource);
        }
        if (storage instanceof InfiniteDisk<?> disk && !disk.online(network)) {
            return disk.empty();
        }
        Object extracted;
        try {
            extracted = original.call(storage, resource, amount, flags, action);
        } catch (RuntimeException | LinkageError failure) {
            if (fence == null) throw failure;
            // 不再取其它盘，保留本次调用中此前真实收到的精确物料；未知副作用由自有归属冻结。
            fence.sourceThrew(storage, resource, amount);
            return NativePatternExtractionFence.emptyResult(resource);
        }
        if (fence != null && !fence.afterSource(storage, resource, amount, extracted)) {
            return NativePatternExtractionFence.emptyResult(resource);
        }
        if (action == Action.PERFORM && extracted != null) {
            try {
                rsi$record(storage, extracted, -rsi$amount(extracted));
            } catch (RuntimeException | LinkageError failure) {
                if (fence == null) throw failure;
                fence.bookkeepingThrew(storage, resource, amount, extracted);
            }
        }
        return extracted;
    }
    @Unique private int rsi$amount(Object stack) { return stack instanceof ItemStack item ? item.getCount() : ((FluidStack) stack).getAmount(); }
    @Unique @SuppressWarnings("unchecked") private void rsi$record(IStorage<Object> source, Object resource, int change) {
        INetwork network = (INetwork) (Object) this;
        IStorageCache<?> cache = resource instanceof ItemStack ? network.getItemStorageCache() : network.getFluidStorageCache();
        if (change != 0 && cache.getList() instanceof IndexedStackList<?> indexed) {
            ((IndexedStackList<Object>) indexed).changed(source, resource, change);
        }
    }
}
