package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.storage.rs.NativePatternWriteFence;
import com.huanghuang.rsintegration.storage.rs.NativePatternWriteHookMarker;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.AccessType;
import com.refinedmods.refinedstorage.api.storage.IStorage;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.network.Network;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 新功能可选的精确写回方法帧；只修改当前自有写入的目的盘选择，不替换原生写入。 */
@Mixin(value = Network.class, remap = false)
public abstract class NativePatternWriteNetworkMixin implements NativePatternWriteHookMarker {
    @WrapMethod(method = "insertItem(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;", require = 1)
    private ItemStack rsi$ownedWriteItem(ItemStack resource, int count, Action action, Operation<ItemStack> original) {
        var frame = NativePatternWriteFence.enter((INetwork) (Object) this, resource, count, action);
        if (frame == null) return original.call(resource, count, action);
        try { return original.call(resource, count, action); }
        finally { frame.leave(); }
    }

    @WrapMethod(method = "insertFluid(Lnet/minecraftforge/fluids/FluidStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraftforge/fluids/FluidStack;", require = 1)
    private FluidStack rsi$ownedWriteFluid(FluidStack resource, int count, Action action, Operation<FluidStack> original) {
        var frame = NativePatternWriteFence.enter((INetwork) (Object) this, resource, count, action);
        if (frame == null) return original.call(resource, count, action);
        try { return original.call(resource, count, action); }
        finally { frame.leave(); }
    }

    @WrapOperation(method = {"insertItem", "insertFluid"}, at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/storage/IStorage;getAccessType()Lcom/refinedmods/refinedstorage/api/storage/AccessType;"),
            require = 2)
    private AccessType rsi$ownedDestination(IStorage<?> source, Operation<AccessType> original) {
        var frame = NativePatternWriteFence.current((INetwork) (Object) this);
        return frame != null && !frame.acceptsDestination(source) ? AccessType.EXTRACT : original.call(source);
    }
}
