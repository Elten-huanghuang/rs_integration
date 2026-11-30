package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.storage.rs.CraftableListIdReuse;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.api.util.StackListResult;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.IdentityHashMap;
import java.util.Map;

@Mixin(value = CraftingManager.class, remap = false)
public abstract class CraftableIdRebuildMixin {
    @WrapOperation(method = "invalidate", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/util/IStackList;clear()V"), require = 2)
    private void rsi$rememberCraftableIds(IStackList<?> list, Operation<Void> original,
                                         @Share("rsi$previousCraftables") LocalRef<Map<IStackList<?>, IStackList<?>>> previous) {
        if (list instanceof CraftableListIdReuse && !list.isEmpty()) {
            if (previous.get() == null) previous.set(new IdentityHashMap<>());
            previous.get().put(list, list.copy());
        }
        original.call(list);
    }

    @SuppressWarnings("unchecked")
    @WrapOperation(method = "invalidate", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/util/IStackList;add(Ljava/lang/Object;)Lcom/refinedmods/refinedstorage/api/util/StackListResult;"),
            require = 2)
    private <T> StackListResult<T> rsi$reuseCraftableId(IStackList<T> list, T stack,
                                                       Operation<StackListResult<T>> original,
                                                       @Share("rsi$previousCraftables") LocalRef<Map<IStackList<?>, IStackList<?>>> previous) {
        if (list instanceof CraftableListIdReuse reuse && previous.get() != null) {
            IStackList<T> before = (IStackList<T>) previous.get().get(list);
            var match = before == null ? null : before.getEntry(stack, IComparer.COMPARE_NBT);
            if (match != null) {
                // 预览和提交共用编号；只保留重建前后仍能精确匹配的产物。
                reuse.rsi$setCraftableId(match.getId());
                try {
                    return original.call(list, stack);
                } finally {
                    reuse.rsi$setCraftableId(null);
                }
            }
        }
        return original.call(list, stack);
    }
}
