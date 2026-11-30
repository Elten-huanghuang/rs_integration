package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.storage.rs.CraftableListIdReuse;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import com.refinedmods.refinedstorage.apiimpl.util.FluidStackList;
import com.refinedmods.refinedstorage.apiimpl.util.ItemStackList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import javax.annotation.Nullable;
import java.util.UUID;

@Mixin(value = {ItemStackList.class, FluidStackList.class}, remap = false)
public abstract class CraftableStackListMixin implements CraftableListIdReuse {
    @Unique private UUID rsi$craftableId;

    @Override
    public void rsi$setCraftableId(@Nullable UUID id) {
        rsi$craftableId = id;
    }

    @WrapOperation(method = "add", at = @At(value = "NEW",
            target = "(Ljava/lang/Object;)Lcom/refinedmods/refinedstorage/api/util/StackListEntry;"), require = 1)
    private StackListEntry<?> rsi$createEntry(Object stack, Operation<StackListEntry<?>> original) {
        return rsi$craftableId == null ? original.call(stack) : new StackListEntry<>(rsi$craftableId, stack);
    }
}
